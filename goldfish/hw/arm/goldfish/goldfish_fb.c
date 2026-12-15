/*
 * Android Goldfish RGB565 framebuffer device.
 * Ported from AOSP external/qemu (donut-release2) to QEMU 11.
 */

#include "qemu/osdep.h"
#include "qemu/log.h"
#include "qemu/timer.h"
#include "qemu/bswap.h"
#include "system/address-spaces.h"
#include "ui/console.h"
#include "goldfish_device.h"

enum {
    FB_GET_WIDTH       = 0x00,
    FB_GET_HEIGHT      = 0x04,
    FB_INT_STATUS      = 0x08,
    FB_INT_ENABLE      = 0x0c,
    FB_SET_BASE        = 0x10,
    FB_SET_ROTATION    = 0x14,
    FB_SET_BLANK       = 0x18,
    FB_GET_PHYS_WIDTH  = 0x1c,
    FB_GET_PHYS_HEIGHT = 0x20,

    FB_INT_VSYNC            = 1U << 0,
    FB_INT_BASE_UPDATE_DONE = 1U << 1,
};

typedef struct GoldfishFbState {
    GoldfishDevice dev;
    GoldfishBus *bus;
    QemuConsole *con;
    QEMUTimer *update_timer;

    int width;
    int height;
    int phys_width_mm;
    int phys_height_mm;

    uint32_t fb_base;
    bool base_valid;
    bool fb_dirty;
    bool full_redraw;
    bool need_int;
    bool blank;
    uint32_t idle_ticks;
    uint32_t int_status;
    uint32_t int_enable;
    uint32_t set_rotation;
    uint32_t rotation;

    uint8_t *raw_buf;
    uint8_t *prev_raw_buf;
} GoldfishFbState;

/* Precomputed RGB565 -> xRGB8888 lookup table (256 KB, initialized once).
 * Bit-replication expansion guarantees exact lossless round-trip when VNC
 * encodes back to 16-bit RGB565, with zero integer divisions in the hot path. */
static uint32_t rgb565_lut[65536];
static bool rgb565_lut_ready;

static void goldfish_fb_init_lut(void)
{
    if (rgb565_lut_ready) {
        return;
    }
    for (uint32_t p = 0; p < 65536; p++) {
        uint32_t r5 = (p >> 11) & 0x1f;
        uint32_t g6 = (p >> 5) & 0x3f;
        uint32_t b5 = p & 0x1f;
        uint32_t r = (r5 << 3) | (r5 >> 2);
        uint32_t g = (g6 << 2) | (g6 >> 4);
        uint32_t b = (b5 << 3) | (b5 >> 2);
        rgb565_lut[p] = (r << 16) | (g << 8) | b;
    }
    rgb565_lut_ready = true;
}

static void goldfish_fb_update_irq(GoldfishFbState *s)
{
    goldfish_device_set_irq(s->bus, &s->dev, 0,
                            (s->int_status & s->int_enable) != 0);
}

static void goldfish_fb_complete_frame(GoldfishFbState *s)
{
    if (!s->base_valid || s->fb_base == 0) {
        return;
    }

    if (s->need_int) {
        s->int_status |= FB_INT_BASE_UPDATE_DONE;
        s->need_int = false;
    }
    if (s->int_enable & FB_INT_VSYNC) {
        s->int_status |= FB_INT_VSYNC;
    }
    goldfish_fb_update_irq(s);
}

static void goldfish_fb_timer_cb(void *opaque)
{
    GoldfishFbState *s = opaque;
    goldfish_fb_complete_frame(s);
    if (s->con) {
        qemu_console_hw_update(s->con);
    }
}

static bool goldfish_fb_gfx_update(void *opaque)
{
    GoldfishFbState *s = opaque;
    DisplaySurface *surface = qemu_console_surface(s->con);
    size_t row_bytes = (size_t)s->width * 2;
    size_t fb_bytes = row_bytes * (size_t)s->height;

    if (surface_width(surface) != s->width ||
        surface_height(surface) != s->height) {
        qemu_console_resize(s->con, s->width, s->height);
        surface = qemu_console_surface(s->con);
        s->full_redraw = true;
    }

    if (!s->base_valid || s->fb_base == 0) {
        return true;
    }

    goldfish_fb_complete_frame(s);

    uint8_t *dst_base = surface_data(surface);
    int dst_stride = surface_stride(surface);

    if (s->blank) {
        if (s->full_redraw || s->fb_dirty) {
            memset(dst_base, 0, (size_t)dst_stride * (size_t)s->height);
            memset(s->prev_raw_buf, 0, fb_bytes);
            qemu_console_update_full(s->con);
            s->fb_dirty = false;
            s->full_redraw = false;
            s->idle_ticks = 0;
        }
        return true;
    }

    if (!s->fb_dirty && !s->full_redraw) {
        /* Skip most idle VNC refresh ticks to avoid holding the BQL at 33 Hz
         * when no page flip occurred, while still polling at ~4 Hz to catch
         * any rare single-buffered direct framebuffer writes. */
        if (++s->idle_ticks < 8) {
            return true;
        }
        s->idle_ticks = 0;
    } else {
        s->idle_ticks = 0;
    }

    address_space_read(&address_space_memory, s->fb_base,
                       MEMTXATTRS_UNSPECIFIED, s->raw_buf, fb_bytes);

    bool force = s->full_redraw;
    s->fb_dirty = false;
    s->full_redraw = false;

    if (!force && memcmp(s->raw_buf, s->prev_raw_buf, fb_bytes) == 0) {
        return true;
    }

    int y_first = -1;
    int y_last = -1;
    int x_first = s->width;
    int x_last = -1;

    for (int y = 0; y < s->height; y++) {
        const uint8_t *src = s->raw_buf + (size_t)y * row_bytes;
        uint8_t *prev = s->prev_raw_buf + (size_t)y * row_bytes;

        if (!force && memcmp(src, prev, row_bytes) == 0) {
            continue;
        }

        uint32_t *dst = (uint32_t *)(dst_base + (size_t)y * (size_t)dst_stride);
        if (force) {
            for (int x = 0; x < s->width; x++) {
                dst[x] = rgb565_lut[lduw_le_p(src + x * 2)];
            }
            x_first = 0;
            x_last = s->width - 1;
        } else {
            for (int x = 0; x < s->width; x++) {
                uint16_t p = lduw_le_p(src + x * 2);
                uint16_t old_p = lduw_le_p(prev + x * 2);
                if (p != old_p) {
                    dst[x] = rgb565_lut[p];
                    if (x < x_first) {
                        x_first = x;
                    }
                    if (x > x_last) {
                        x_last = x;
                    }
                }
            }
        }
        memcpy(prev, src, row_bytes);

        if (y_first < 0) {
            y_first = y;
        }
        y_last = y;
    }

    if (y_first >= 0 && x_last >= x_first) {
        qemu_console_update(s->con, x_first, y_first,
                            x_last - x_first + 1, y_last - y_first + 1);
    }

    return true;
}

static void goldfish_fb_invalidate(void *opaque)
{
    GoldfishFbState *s = opaque;
    s->full_redraw = true;
}

static const GraphicHwOps goldfish_fb_gfx_ops = {
    .invalidate = goldfish_fb_invalidate,
    .gfx_update = goldfish_fb_gfx_update,
};

static uint64_t goldfish_fb_read(void *opaque, hwaddr offset, unsigned size)
{
    GoldfishFbState *s = opaque;

    switch (offset) {
    case FB_GET_WIDTH:
        return (uint32_t)s->width;
    case FB_GET_HEIGHT:
        return (uint32_t)s->height;
    case FB_INT_STATUS: {
        uint32_t ret = s->int_status & s->int_enable;
        if (ret) {
            s->int_status &= ~ret;
            goldfish_fb_update_irq(s);
        }
        return ret;
    }
    case FB_GET_PHYS_WIDTH:
        return (uint32_t)s->phys_width_mm;
    case FB_GET_PHYS_HEIGHT:
        return (uint32_t)s->phys_height_mm;
    default:
        qemu_log_mask(LOG_GUEST_ERROR,
                      "goldfish_fb_read: bad offset 0x%" HWADDR_PRIx "\n",
                      offset);
        return 0;
    }
}

static void goldfish_fb_write(void *opaque, hwaddr offset,
                              uint64_t val, unsigned size)
{
    GoldfishFbState *s = opaque;

    switch (offset) {
    case FB_INT_ENABLE:
        s->int_enable = (uint32_t)val;
        goldfish_fb_update_irq(s);
        break;
    case FB_SET_BASE:
        s->fb_base = (uint32_t)val;
        s->int_status &= ~FB_INT_BASE_UPDATE_DONE;
        s->fb_dirty = true;
        s->need_int = true;
        s->base_valid = true;
        s->rotation = s->set_rotation;
        goldfish_fb_update_irq(s);
        /* Ensure BASE_UPDATE_DONE completes within 16 ms even if no VNC/GUI
         * client is connected yet (prevents SurfaceFlinger boot stalls). */
        if (!timer_pending(s->update_timer)) {
            timer_mod_ns(s->update_timer,
                         qemu_clock_get_ns(QEMU_CLOCK_VIRTUAL) + 16000000LL);
        }
        break;
    case FB_SET_ROTATION:
        s->set_rotation = (uint32_t)(val & 3);
        break;
    case FB_SET_BLANK:
        s->blank = (val != 0);
        s->full_redraw = true;
        break;
    default:
        qemu_log_mask(LOG_GUEST_ERROR,
                      "goldfish_fb_write: bad offset 0x%" HWADDR_PRIx "\n",
                      offset);
        break;
    }
}

static const MemoryRegionOps goldfish_fb_ops = {
    .read = goldfish_fb_read,
    .write = goldfish_fb_write,
    .endianness = DEVICE_NATIVE_ENDIAN,
};

void goldfish_fb_create(GoldfishBus *bus, int id, int width, int height)
{
    GoldfishFbState *s = g_new0(GoldfishFbState, 1);

    goldfish_fb_init_lut();

    s->bus = bus;
    s->width = width > 0 ? width : 320;
    s->height = height > 0 ? height : 480;
    /* 160 dpi physical size in millimeters */
    s->phys_width_mm = (s->width * 254 + 800) / 1600;
    s->phys_height_mm = (s->height * 254 + 800) / 1600;
    size_t fb_bytes = (size_t)s->width * (size_t)s->height * 2;
    s->raw_buf = g_malloc0(fb_bytes);
    s->prev_raw_buf = g_malloc0(fb_bytes);
    s->full_redraw = true;

    s->dev.name = "goldfish_fb";
    s->dev.id = id;
    s->dev.size = 0x1000;
    s->dev.irq_count = 1;

    s->update_timer = timer_new_ns(QEMU_CLOCK_VIRTUAL, goldfish_fb_timer_cb, s);
    s->con = qemu_graphic_console_create(NULL, 0, &goldfish_fb_gfx_ops, s);
    qemu_console_resize(s->con, s->width, s->height);

    goldfish_bus_add_device(bus, &s->dev, &goldfish_fb_ops, s);
}
