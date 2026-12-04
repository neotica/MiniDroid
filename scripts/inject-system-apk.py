#!/usr/bin/env python3
"""
Customize an Android 1.6 / 2.2 (Donut / Froyo) YAFFS2 system.img (2048-byte pages + 64-byte OOB):
  1. Append an APK directly into /system/app/<name>.apk
  2. Append a one-time Launcher shortcut hook to /system/etc/init.goldfish.sh
     so the bundled app appears on the stock Home screen right next to Browser.

Usage:
    python3 scripts/inject-system-apk.py <stock_system.img> <apk_path> <out_system.img> [TargetName.apk] [--screen 1|2]
"""
import argparse
import os
import struct
from typing import Optional

PAGE_DATA = 2048
PAGE_OOB = 64
PAGE_TOTAL = PAGE_DATA + PAGE_OOB


def make_pin_hook(default_screen: int) -> str:
    return f"""
# Default guest locale to English (US) on first boot (respects later user changes)
if ls /data/misc/.locale_en_init >/dev/null 2>&1; then
    :
else
    setprop persist.sys.language en
    setprop persist.sys.country US
    echo 1 > /data/misc/.locale_en_init
fi

# Pin built-in HoloMarket on stock Home screen next to Browser (or center screen {default_screen})
if ls /data/misc/.holomarket_pinned >/dev/null 2>&1; then
    :
else
(
    DB=/data/data/com.android.launcher/databases/launcher.db
    for t in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20 21 22 23 24 25 26 27 28 29 30; do
        if ls "$DB" >/dev/null 2>&1; then
            cnt=`sqlite3 "$DB" "SELECT count(*) FROM favorites;" 2>/dev/null`
            case "$cnt" in
                ""|0) ;;
                *)
                    has=`sqlite3 "$DB" "SELECT count(*) FROM favorites WHERE intent LIKE '%id.neotica.holomarket%';" 2>/dev/null`
                    case "$has" in
                        0)
                            scr={default_screen}; cx=3; cy=3
                            brow=`sqlite3 "$DB" "SELECT screen,cellX,cellY FROM favorites WHERE container=-100 AND intent LIKE '%BrowserActivity%' LIMIT 1;" 2>/dev/null`
                            case "$brow" in
                                *'|'*'|'*)
                                    OLDIFS="$IFS"; IFS='|'
                                    set -- $brow
                                    IFS="$OLDIFS"
                                    scr="$1"; bx="$2"; by="$3"
                                    case "$bx" in
                                        0) cx=1; cy="$by" ;;
                                        1) cx=2; cy="$by" ;;
                                        2) cx=3; cy="$by" ;;
                                        3) cx=2; cy="$by" ;;
                                    esac
                                    ;;
                            esac
                            occ=`sqlite3 "$DB" "SELECT count(*) FROM favorites WHERE container=-100 AND screen=$scr AND cellX=$cx AND cellY=$cy;" 2>/dev/null`
                            case "$occ" in
                                0) ;;
                                *) cx=1; cy=2 ;;
                            esac
                            sqlite3 "$DB" "INSERT INTO favorites (title,intent,container,screen,cellX,cellY,spanX,spanY,itemType) VALUES ('HoloMarket','#Intent;action=android.intent.action.MAIN;category=android.intent.category.LAUNCHER;launchFlags=0x10200000;component=id.neotica.holomarket/.feature.home.ui.MainActivity;end',-100,$scr,$cx,$cy,1,1,0);" 2>/dev/null
                            ps | while read u p rest; do
                                case "$rest" in
                                    *android.process.acore*|*com.android.launcher*) kill "$p" 2>/dev/null ;;
                                esac
                            done
                            ;;
                    esac
                    echo 1 > /data/misc/.holomarket_pinned
                    break
                    ;;
            esac
        fi
        sleep 2
    done
) &
fi
"""


def scan_yaffs2(img: bytes):
    n_pages = len(img) // PAGE_TOTAL
    app_oid = None
    template_hdr = None
    init_sh_oid = None
    build_prop_oid = None
    max_oid = 0
    max_seq = 0x1000

    for p in range(n_pages):
        off = p * PAGE_TOTAL
        oob = img[off + PAGE_DATA : off + PAGE_TOTAL]
        seq, oid, cid, nbytes = struct.unpack_from("<IIII", oob, 0)
        if seq != 0xFFFFFFFF and seq > max_seq:
            max_seq = seq
        if oid < 0x100000 and oid > max_oid:
            max_oid = oid
        if cid == 0 and nbytes == 0xFFFF:
            obj_type, parent_id = struct.unpack_from("<II", img, off)
            name = img[off + 10 : off + 266].split(b"\x00", 1)[0].decode("latin1", "replace")
            if obj_type == 3 and parent_id == 1 and name == "app":
                app_oid = oid
            elif obj_type == 1 and app_oid is not None and parent_id == app_oid and template_hdr is None:
                template_hdr = bytearray(img[off : off + PAGE_DATA])
            elif obj_type == 1 and name == "init.goldfish.sh":
                init_sh_oid = oid
            elif obj_type == 1 and parent_id == 1 and name == "build.prop":
                build_prop_oid = oid

    if app_oid is None or template_hdr is None:
        raise RuntimeError("Could not locate /app directory or template file header in YAFFS2 image")
    return app_oid, template_hdr, init_sh_oid, build_prop_oid, max_oid, max_seq


def pad_to_block_boundary(out: bytearray):
    pages_now = len(out) // PAGE_TOTAL
    rem = pages_now % 64
    if rem != 0:
        out.extend(b"\xff" * ((64 - rem) * PAGE_TOTAL))


def read_yaffs2_file(out: bytearray, target_oid: int):
    n_pages = len(out) // PAGE_TOTAL
    hdr_page = None
    chunks = {}
    orig_size = 0
    for p in range(n_pages):
        off = p * PAGE_TOTAL
        seq, oid, cid, nbytes = struct.unpack_from("<IIII", out, off + PAGE_DATA)
        if oid == target_oid:
            if cid == 0 and nbytes == 0xFFFF:
                hdr_page = p
                orig_size = struct.unpack_from("<I", out, off + 0x124)[0]
            elif cid > 0:
                chunks[cid] = bytes(out[off : off + nbytes])
    if hdr_page is None:
        return None, b""
    return hdr_page, b"".join(chunks[k] for k in sorted(chunks))[:orig_size]


def write_yaffs2_file_update(out: bytearray, target_oid: int, hdr_page: int, new_data: bytes, new_seq: int):
    pad_to_block_boundary(out)
    hdr = bytearray(out[hdr_page * PAGE_TOTAL : hdr_page * PAGE_TOTAL + PAGE_DATA])
    struct.pack_into("<I", hdr, 0x124, len(new_data))
    hdr_oob = bytearray(PAGE_OOB)
    struct.pack_into("<IIII", hdr_oob, 0, new_seq, target_oid, 0, 0xFFFF)
    out.extend(hdr)
    out.extend(hdr_oob)

    cid = 1
    for off in range(0, len(new_data), PAGE_DATA):
        piece = new_data[off : off + PAGE_DATA]
        page = bytearray(b"\xff" * PAGE_DATA)
        page[: len(piece)] = piece
        oob = bytearray(PAGE_OOB)
        struct.pack_into("<IIII", oob, 0, new_seq, target_oid, cid, len(piece))
        out.extend(page)
        out.extend(oob)
        cid += 1


def patch_build_prop(out: bytearray, build_prop_oid: int, new_seq: int, heapsize: Optional[str] = None):
    hdr_page, orig = read_yaffs2_file(out, build_prop_oid)
    if hdr_page is None:
        return False
    lines = orig.decode("utf-8", "replace").splitlines()
    out_lines = []
    saw_lang = False
    saw_region = False
    saw_heap = False
    for line in lines:
        if line.startswith("ro.product.locale.language="):
            out_lines.append("ro.product.locale.language=en")
            saw_lang = True
        elif line.startswith("ro.product.locale.region="):
            out_lines.append("ro.product.locale.region=US")
            saw_region = True
        elif heapsize and line.startswith("dalvik.vm.heapsize="):
            out_lines.append(f"dalvik.vm.heapsize={heapsize}")
            saw_heap = True
        else:
            out_lines.append(line)
    if not saw_lang:
        out_lines.append("ro.product.locale.language=en")
    if not saw_region:
        out_lines.append("ro.product.locale.region=US")
    if heapsize and not saw_heap:
        out_lines.append(f"dalvik.vm.heapsize={heapsize}")
    new_bytes = ("\n".join(out_lines) + "\n").encode("utf-8")
    if new_bytes == orig:
        print(f"/system/build.prop already up to date (oid={build_prop_oid})")
        return False
    write_yaffs2_file_update(out, build_prop_oid, hdr_page, new_bytes, new_seq)
    extra = f", heapsize={heapsize}" if heapsize else ""
    print(f"Patched /system/build.prop (locale=en_US{extra}, {len(orig)} -> {len(new_bytes)} bytes, oid={build_prop_oid}, seq={hex(new_seq)})")
    return True


def patch_init_goldfish_sh(out: bytearray, init_sh_oid: int, hook_text: str, new_seq: int):
    hdr_page, orig_script = read_yaffs2_file(out, init_sh_oid)
    if hdr_page is None:
        raise RuntimeError("Could not locate init.goldfish.sh header page")

    if b".holomarket_pinned" in orig_script:
        return

    # Prepend ARM alignment fixup (UM_FIXUP=2) right after the shebang so unaligned 32-bit
    # loads (e.g. Android 3.2 libnativehelper Memory.peekInt on ARM926) are fixed up by the
    # kernel instead of triggering SIGBUS under modern QEMU's strict SCTLR.A enforcement.
    align_fix = b"\n# Fix up unaligned ARMv5 accesses instead of sending SIGBUS\necho 2 > /proc/cpu/alignment 2>/dev/null\n"
    if orig_script.startswith(b"#!"):
        nl = orig_script.find(b"\n")
        if nl != -1:
            patched_orig = orig_script[: nl + 1] + align_fix + orig_script[nl + 1 :]
        else:
            patched_orig = orig_script + align_fix
    else:
        patched_orig = align_fix + orig_script

    new_script = patched_orig.rstrip(b"\n") + b"\n" + hook_text.encode("ascii")
    write_yaffs2_file_update(out, init_sh_oid, hdr_page, new_script, new_seq)
    print(f"Patched /system/etc/init.goldfish.sh ({len(orig_script)} -> {len(new_script)} bytes, oid={init_sh_oid}, seq={hex(new_seq)})")


def inject_apk(
    src_img_path: str,
    apk_path: str,
    out_img_path: str,
    target_name: str,
    default_screen: int = 1,
    pin_holomarket: bool = True,
    heapsize: Optional[str] = None,
):
    img = open(src_img_path, "rb").read()
    if len(img) % PAGE_TOTAL != 0:
        raise RuntimeError(f"Unexpected YAFFS2 image size (not multiple of {PAGE_TOTAL}): {len(img)}")

    apk = open(apk_path, "rb").read()
    app_oid, hdr, init_sh_oid, build_prop_oid, max_oid, max_seq = scan_yaffs2(img)
    new_oid = max_oid + 1

    name_bytes = target_name.encode("ascii")
    if len(name_bytes) > 254:
        raise ValueError("Target filename too long")
    hdr[10:266] = b"\x00" * 256
    hdr[10 : 10 + len(name_bytes)] = name_bytes
    struct.pack_into("<I", hdr, 0x04, app_oid)     # parentObjectId = /app
    struct.pack_into("<I", hdr, 0x10C, 0o100644)   # yst_mode = regular file 0644
    struct.pack_into("<I", hdr, 0x110, 0)          # yst_uid = root
    struct.pack_into("<I", hdr, 0x114, 0)          # yst_gid = root
    struct.pack_into("<I", hdr, 0x124, len(apk))   # fileSize

    out = bytearray(img)
    pad_to_block_boundary(out)
    next_seq = max_seq + 1
    apk_seq = next_seq

    # Append header page (chunkId = 0, byteCount = 0xffff)
    hdr_oob = bytearray(PAGE_OOB)
    struct.pack_into("<IIII", hdr_oob, 0, apk_seq, new_oid, 0, 0xFFFF)
    out.extend(hdr)
    out.extend(hdr_oob)

    # Append data pages (chunkId = 1..N)
    chunk_id = 1
    for off in range(0, len(apk), PAGE_DATA):
        piece = apk[off : off + PAGE_DATA]
        page = bytearray(b"\xff" * PAGE_DATA)
        page[: len(piece)] = piece
        oob = bytearray(PAGE_OOB)
        struct.pack_into("<IIII", oob, 0, apk_seq, new_oid, chunk_id, len(piece))
        out.extend(page)
        out.extend(oob)
        chunk_id += 1

    next_seq += 1
    if build_prop_oid is not None:
        if patch_build_prop(out, build_prop_oid, next_seq, heapsize=heapsize):
            next_seq += 1

    if pin_holomarket and init_sh_oid is not None:
        patch_init_goldfish_sh(out, init_sh_oid, make_pin_hook(default_screen), next_seq)

    with open(out_img_path, "wb") as f:
        f.write(out)

    print(
        f"Injected /system/app/{target_name} ({len(apk)} bytes, oid={new_oid}, seq={hex(apk_seq)}, "
        f"{chunk_id} pages) -> {out_img_path} ({len(out)} bytes)"
    )


if __name__ == "__main__":
    ap = argparse.ArgumentParser(description="Inject an APK and optional Home pin into Android YAFFS2 system.img")
    ap.add_argument("src_img", help="Path to stock system.img")
    ap.add_argument("apk_path", help="Path to APK to inject into /system/app/")
    ap.add_argument("out_img", help="Path to output system.img")
    ap.add_argument("target_name", nargs="?", default=None, help="Filename inside /system/app/ (default: basename of apk_path)")
    ap.add_argument("--screen", type=int, default=1, help="Default Home screen index (1 for Donut, 2 for Froyo)")
    ap.add_argument("--heapsize", default=None, help="Optional dalvik.vm.heapsize override in /system/build.prop (e.g. 48m)")
    ap.add_argument("--no-pin", action="store_true", help="Do not patch init.goldfish.sh to pin HoloMarket")
    args = ap.parse_args()
    name = args.target_name or os.path.basename(args.apk_path)
    inject_apk(
        args.src_img,
        args.apk_path,
        args.out_img,
        name,
        default_screen=args.screen,
        pin_holomarket=not args.no_pin,
        heapsize=args.heapsize,
    )
