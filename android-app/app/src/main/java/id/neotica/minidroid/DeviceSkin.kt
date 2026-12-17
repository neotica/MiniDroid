package id.neotica.minidroid

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import kotlin.math.hypot

/**
 * Hardware button actions supported by interactive simulator device skins.
 */
enum class SkinButtonAction {
    HOME,
    MENU,
    TRACKBALL,
    BACK,
    POWER_END
}

/**
 * Pure JVM-safe rectangle in virtual skin coordinates (0..frameWidth, 0..frameHeight).
 */
data class SkinRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f

    fun contains(x: Float, y: Float): Boolean = x in left..right && y in top..bottom
}

data class SkinButton(
    val id: String,
    val label: String,
    val action: SkinButtonAction,
    val rect: SkinRect,
    val isCircular: Boolean = false
)

/**
 * Declarative definition of an optional simulator device skin (e.g. HTC Dream / T-Mobile G1).
 * New classic devices (Motorola Droid, Nexus One, etc.) can be added by registering another
 * DeviceSkinSpec and its procedural or image renderer in DeviceSkinRenderer.
 */
data class DeviceSkinSpec(
    val id: String,
    val displayName: String,
    val subtitle: String,
    val frameWidth: Float,
    val frameHeight: Float,
    val screenRect: SkinRect,
    val buttons: List<SkinButton>,
    val hasBuiltInNavKeys: Boolean
) {
    val isFrame: Boolean get() = frameWidth > 0f && frameHeight > 0f
}

object DeviceSkins {
    private const val PREFS = "minidroid_prefs"
    private const val KEY_DEVICE_SKIN = "device_skin_id"

    val NONE = DeviceSkinSpec(
        id = "none",
        displayName = "None (Clean)",
        subtitle = "Full screen area without a device frame",
        frameWidth = 0f,
        frameHeight = 0f,
        screenRect = SkinRect(0f, 0f, 0f, 0f),
        buttons = emptyList(),
        hasBuiltInNavKeys = false
    )

    /**
     * HTC Dream / T-Mobile G1 (2008) — the first commercial Android phone.
     * Virtual coordinate space: 416 x 760, with an exact 320 x 480 (2:3) display opening
     * and an interactive angled chin with Home, Menu, pearl Trackball, Back, and End/Power.
     */
    val HTC_G1 = DeviceSkinSpec(
        id = "htc_g1",
        displayName = "HTC Dream / G1 (2008)",
        subtitle = "Classic chin, hardware keys & interactive trackball",
        frameWidth = 416f,
        frameHeight = 760f,
        screenRect = SkinRect(left = 48f, top = 94f, right = 368f, bottom = 574f),
        buttons = listOf(
            SkinButton(
                id = "home",
                label = "Home",
                action = SkinButtonAction.HOME,
                rect = SkinRect(24f, 636f, 90f, 708f)
            ),
            SkinButton(
                id = "menu",
                label = "Menu",
                action = SkinButtonAction.MENU,
                rect = SkinRect(96f, 636f, 162f, 708f)
            ),
            SkinButton(
                id = "trackball",
                label = "Trackball",
                action = SkinButtonAction.TRACKBALL,
                rect = SkinRect(172f, 636f, 244f, 708f),
                isCircular = true
            ),
            SkinButton(
                id = "back",
                label = "Back",
                action = SkinButtonAction.BACK,
                rect = SkinRect(254f, 636f, 320f, 708f)
            ),
            SkinButton(
                id = "power_end",
                label = "Lock / End",
                action = SkinButtonAction.POWER_END,
                rect = SkinRect(326f, 636f, 392f, 708f)
            )
        ),
        hasBuiltInNavKeys = true
    )

    val all: List<DeviceSkinSpec> = listOf(NONE, HTC_G1)

    fun findById(id: String?): DeviceSkinSpec {
        return all.firstOrNull { it.id == id } ?: NONE
    }

    fun isCompatibleWithGuest(
        skin: DeviceSkinSpec,
        guestWidth: Int,
        guestHeight: Int,
        isCircular: Boolean
    ): Boolean {
        if (!skin.isFrame) return true
        if (isCircular) return false
        return guestWidth <= guestHeight
    }

    fun availableForGuest(
        guestWidth: Int,
        guestHeight: Int,
        isCircular: Boolean
    ): List<DeviceSkinSpec> {
        return all.filter { isCompatibleWithGuest(it, guestWidth, guestHeight, isCircular) }
    }

    fun getSelected(context: Context): DeviceSkinSpec {
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_DEVICE_SKIN, NONE.id)
        val skin = findById(saved)
        return if (isCompatibleWithGuest(skin, GuestProfile.width, GuestProfile.height, GuestProfile.isCircular)) {
            skin
        } else {
            NONE
        }
    }

    fun setSelected(context: Context, skin: DeviceSkinSpec) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_DEVICE_SKIN, skin.id)
            .apply()
    }

    /**
     * Computes where the outer device frame and inner guest display opening sit inside a view.
     */
    fun computeFrameRect(viewW: Float, viewH: Float, skin: DeviceSkinSpec, pad: Float = 8f): SkinRect {
        if (!skin.isFrame || viewW <= 0f || viewH <= 0f) {
            return SkinRect(0f, 0f, viewW, viewH)
        }
        val availW = (viewW - pad * 2f).coerceAtLeast(1f)
        val availH = (viewH - pad * 2f).coerceAtLeast(1f)
        val scale = minOf(availW / skin.frameWidth, availH / skin.frameHeight)
        val drawW = skin.frameWidth * scale
        val drawH = skin.frameHeight * scale
        val left = (viewW - drawW) * 0.5f
        val top = (viewH - drawH) * 0.5f
        return SkinRect(left, top, left + drawW, top + drawH)
    }

    fun mapSkinRectToView(skin: DeviceSkinSpec, frameRect: SkinRect, sub: SkinRect): SkinRect {
        if (!skin.isFrame) return frameRect
        val sx = frameRect.width / skin.frameWidth
        val sy = frameRect.height / skin.frameHeight
        return SkinRect(
            left = frameRect.left + sub.left * sx,
            top = frameRect.top + sub.top * sy,
            right = frameRect.left + sub.right * sx,
            bottom = frameRect.top + sub.bottom * sy
        )
    }

    fun hitTestButton(skin: DeviceSkinSpec, frameRect: SkinRect, x: Float, y: Float): SkinButton? {
        if (!skin.isFrame || frameRect.width <= 0f || frameRect.height <= 0f) return null
        val skinX = (x - frameRect.left) * (skin.frameWidth / frameRect.width)
        val skinY = (y - frameRect.top) * (skin.frameHeight / frameRect.height)
        for (btn in skin.buttons) {
            if (btn.isCircular) {
                val r = minOf(btn.rect.width, btn.rect.height) * 0.5f + 4f
                if (hypot((skinX - btn.rect.centerX).toDouble(), (skinY - btn.rect.centerY).toDouble()) <= r) {
                    return btn
                }
            } else {
                // Slight generous padding (+2 virtual units) for comfortable thumb taps
                if (skinX >= btn.rect.left - 2f && skinX <= btn.rect.right + 2f &&
                    skinY >= btn.rect.top - 4f && skinY <= btn.rect.bottom + 4f
                ) {
                    return btn
                }
            }
        }
        return null
    }
}

/**
 * Renders cached high-DPI procedural device frames onto an offscreen Bitmap so onDraw()
 * stays fast (a single blit per frame).
 */
object DeviceSkinRenderer {

    fun renderFrameBitmap(skin: DeviceSkinSpec, targetWidthPx: Int, targetHeightPx: Int): Bitmap? {
        if (!skin.isFrame || targetWidthPx <= 0 || targetHeightPx <= 0) return null
        val bmp = Bitmap.createBitmap(targetWidthPx, targetHeightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val sx = targetWidthPx / skin.frameWidth
        val sy = targetHeightPx / skin.frameHeight
        canvas.save()
        canvas.scale(sx, sy)
        when (skin.id) {
            DeviceSkins.HTC_G1.id -> drawHtcG1Frame(canvas, skin)
        }
        canvas.restore()
        return bmp
    }

    fun drawPressedOverlay(
        canvas: Canvas,
        skin: DeviceSkinSpec,
        frameRect: RectF,
        pressed: SkinButton
    ) {
        if (!skin.isFrame || frameRect.isEmpty) return
        val sx = frameRect.width() / skin.frameWidth
        val sy = frameRect.height() / skin.frameHeight
        val r = RectF(
            frameRect.left + pressed.rect.left * sx,
            frameRect.top + pressed.rect.top * sy,
            frameRect.left + pressed.rect.right * sx,
            frameRect.top + pressed.rect.bottom * sy
        )
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = when (pressed.action) {
                SkinButtonAction.POWER_END -> Color.argb(95, 239, 83, 80)
                SkinButtonAction.TRACKBALL -> Color.argb(105, 156, 204, 101)
                else -> Color.argb(85, 156, 204, 101)
            }
            style = Paint.Style.FILL
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = when (pressed.action) {
                SkinButtonAction.POWER_END -> Color.argb(200, 255, 138, 128)
                else -> Color.argb(210, 156, 204, 101)
            }
            style = Paint.Style.STROKE
            strokeWidth = (2.2f * sx).coerceAtLeast(2f)
        }
        if (pressed.isCircular) {
            val radius = minOf(r.width(), r.height()) * 0.5f
            canvas.drawCircle(r.centerX(), r.centerY(), radius, fillPaint)
            canvas.drawCircle(r.centerX(), r.centerY(), radius, strokePaint)
        } else {
            val cr = 12f * sx
            canvas.drawRoundRect(r, cr, cr, fillPaint)
            canvas.drawRoundRect(r, cr, cr, strokePaint)
        }
    }

    private fun drawHtcG1Frame(canvas: Canvas, skin: DeviceSkinSpec) {
        val w = skin.frameWidth
        val h = skin.frameHeight

        // 1. Outer chassis silhouette (matte graphite/black HTC Dream body)
        val bodyRect = RectF(6f, 4f, w - 6f, h - 4f)
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, w, h,
                intArrayOf(
                    Color.parseColor("#2A2E35"),
                    Color.parseColor("#181B20"),
                    Color.parseColor("#111317"),
                    Color.parseColor("#22262D")
                ),
                floatArrayOf(0f, 0.35f, 0.78f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(bodyRect, 42f, 42f, bodyPaint)

        // Subtle metallic outer rim highlight
        val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.6f
            shader = LinearGradient(
                0f, 0f, 0f, h,
                intArrayOf(
                    Color.parseColor("#6B7280"),
                    Color.parseColor("#343942"),
                    Color.parseColor("#4B5563")
                ),
                null,
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(RectF(7.5f, 5.5f, w - 7.5f, h - 5.5f), 40.5f, 40.5f, rimPaint)

        // 2. Inner glossy upper face (screen surround)
        val upperFace = RectF(18f, 16f, w - 18f, 594f)
        val upperFacePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 16f, 0f, 594f,
                Color.parseColor("#14171C"),
                Color.parseColor("#0B0D10"),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(upperFace, 30f, 30f, upperFacePaint)

        // 3. Top earpiece speaker grille (recessed metallic pill + micro-perforations)
        val speakerOuter = RectF(w * 0.5f - 54f, 31f, w * 0.5f + 54f, 47f)
        val speakerRecessPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#08090C")
        }
        val speakerRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f
            color = Color.parseColor("#4B525E")
        }
        canvas.drawRoundRect(speakerOuter, 8f, 8f, speakerRecessPaint)
        canvas.drawRoundRect(speakerOuter, 8f, 8f, speakerRimPaint)

        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#353B45")
        }
        var dx = speakerOuter.left + 9f
        while (dx <= speakerOuter.right - 9f) {
            canvas.drawCircle(dx, speakerOuter.centerY() - 2.4f, 1.3f, dotPaint)
            canvas.drawCircle(dx, speakerOuter.centerY() + 2.4f, 1.3f, dotPaint)
            dx += 6f
        }

        // Subtle notification LED pinhole on right side of top bezel
        val ledOuter = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1F2937") }
        val ledGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                w - 58f, 39f, 5.5f,
                Color.parseColor("#8BC34A"),
                Color.parseColor("#1B5E20"),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(w - 58f, 39f, 5.5f, ledOuter)
        canvas.drawCircle(w - 58f, 39f, 3.3f, ledGlow)

        // Classic subtle "G1" silkscreen mark above the display
        val brandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#7D8594")
            textSize = 15f
            letterSpacing = 0.22f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        canvas.drawText("G1", w * 0.5f, 75f, brandPaint)

        // 4. Signature G1 angled chin plate + brushed chrome divider bar
        val chinDividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                18f, 600f, w - 18f, 600f,
                intArrayOf(
                    Color.parseColor("#2E333C"),
                    Color.parseColor("#6E7785"),
                    Color.parseColor("#9AA3B2"),
                    Color.parseColor("#6E7785"),
                    Color.parseColor("#2E333C")
                ),
                floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(RectF(20f, 598f, w - 20f, 603f), 2.5f, 2.5f, chinDividerPaint)

        val chinPlate = RectF(16f, 608f, w - 16f, h - 18f)
        val chinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 608f, 0f, h - 18f,
                intArrayOf(
                    Color.parseColor("#2A2F37"),
                    Color.parseColor("#1C2026"),
                    Color.parseColor("#14171C")
                ),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(chinPlate, 28f, 28f, chinPaint)

        val chinBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.4f
            color = Color.parseColor("#3E4552")
        }
        canvas.drawRoundRect(chinPlate, 28f, 28f, chinBorder)

        // 5. Render each physical chin button & center pearl trackball
        for (btn in skin.buttons) {
            if (btn.action == SkinButtonAction.TRACKBALL) {
                drawTrackball(canvas, btn.rect)
            } else {
                drawChinKey(canvas, btn)
            }
        }

        // Tiny microphone pinhole at bottom-left of chin
        canvas.drawCircle(52f, h - 29f, 2.2f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0A0C0F")
        })

        // 6. Display bezel recess & transparent cutout for live guest framebuffer
        val sr = skin.screenRect
        val bezelFrame = RectF(sr.left - 5f, sr.top - 5f, sr.right + 5f, sr.bottom + 5f)
        canvas.drawRoundRect(bezelFrame, 7f, 7f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#050608")
        })
        canvas.drawRoundRect(bezelFrame, 7f, 7f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f
            color = Color.parseColor("#323844")
        })

        // Punch transparent hole over exact screenRect so live guest pixels draw cleanly underneath
        val clearPaint = Paint().apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }
        canvas.drawRect(sr.left, sr.top, sr.right, sr.bottom, clearPaint)
    }

    private fun drawChinKey(canvas: Canvas, btn: SkinButton) {
        val r = RectF(btn.rect.left, btn.rect.top, btn.rect.right, btn.rect.bottom)

        // Tactile keycap bevel
        val keyBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                r.left, r.top, r.left, r.bottom,
                Color.parseColor("#303641"),
                Color.parseColor("#1A1E24"),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(r, 12f, 12f, keyBg)

        val keyStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.4f
            color = Color.parseColor("#474F5E")
        }
        canvas.drawRoundRect(r, 12f, 12f, keyStroke)

        val cx = r.centerX()
        val cy = r.centerY()

        when (btn.action) {
            SkinButtonAction.HOME -> {
                // Classic white G1 house icon
                val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.parseColor("#E5E9F0")
                    style = Paint.Style.STROKE
                    strokeWidth = 2.6f
                    strokeJoin = Paint.Join.ROUND
                    strokeCap = Paint.Cap.ROUND
                }
                val roof = Path().apply {
                    moveTo(cx - 13f, cy - 1f)
                    lineTo(cx, cy - 12f)
                    lineTo(cx + 13f, cy - 1f)
                }
                val house = Path().apply {
                    moveTo(cx - 9f, cy - 2f)
                    lineTo(cx - 9f, cy + 11f)
                    lineTo(cx + 9f, cy + 11f)
                    lineTo(cx + 9f, cy - 2f)
                }
                canvas.drawPath(roof, iconPaint)
                canvas.drawPath(house, iconPaint)
                // Tiny door notch
                canvas.drawLine(cx, cy + 5f, cx, cy + 11f, iconPaint)
            }

            SkinButtonAction.MENU -> {
                val txtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.parseColor("#E5E9F0")
                    textSize = 13.5f
                    letterSpacing = 0.08f
                    textAlign = Paint.Align.CENTER
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                }
                val fm = txtPaint.fontMetrics
                canvas.drawText("MENU", cx, cy - (fm.ascent + fm.descent) * 0.5f, txtPaint)
            }

            SkinButtonAction.BACK -> {
                // Classic G1 curved return arrow
                val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.parseColor("#E5E9F0")
                    style = Paint.Style.STROKE
                    strokeWidth = 2.7f
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                }
                val curve = Path().apply {
                    moveTo(cx - 10f, cy - 4f)
                    lineTo(cx + 4f, cy - 4f)
                    arcTo(RectF(cx - 2f, cy - 4f, cx + 11f, cy + 9f), -90f, 180f, false)
                    lineTo(cx - 5f, cy + 9f)
                }
                val head = Path().apply {
                    moveTo(cx - 5f, cy - 9.5f)
                    lineTo(cx - 11.5f, cy - 4f)
                    lineTo(cx - 5f, cy + 1.5f)
                }
                canvas.drawPath(curve, arrowPaint)
                canvas.drawPath(head, arrowPaint)
            }

            SkinButtonAction.POWER_END -> {
                // Classic G1 red End/Power symbol
                val redPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.parseColor("#EF5350")
                    style = Paint.Style.STROKE
                    strokeWidth = 2.8f
                    strokeCap = Paint.Cap.ROUND
                }
                canvas.drawArc(RectF(cx - 10f, cy - 9f, cx + 10f, cy + 11f), -55f, 290f, false, redPaint)
                canvas.drawLine(cx, cy - 12f, cx, cy - 1f, redPaint)
            }

            SkinButtonAction.TRACKBALL -> Unit
        }
    }

    private fun drawTrackball(canvas: Canvas, rect: SkinRect) {
        val cx = rect.centerX
        val cy = rect.centerY
        val outerR = minOf(rect.width, rect.height) * 0.5f

        // Recessed chrome socket ring
        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                cx - outerR, cy - outerR, cx + outerR, cy + outerR,
                Color.parseColor("#7A8291"),
                Color.parseColor("#2A2F38"),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(cx, cy, outerR, ringPaint)

        // Dark socket cavity
        canvas.drawCircle(cx, cy, outerR - 4.5f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0D0F13")
        })

        // Iconic glowing pearl-white G1 trackball sphere
        val ballR = outerR - 8.5f
        val ballPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx - ballR * 0.28f, cy - ballR * 0.30f, ballR * 1.15f,
                intArrayOf(
                    Color.parseColor("#FFFFFF"),
                    Color.parseColor("#DCE3EE"),
                    Color.parseColor("#9DA8BA"),
                    Color.parseColor("#5C6575")
                ),
                floatArrayOf(0f, 0.42f, 0.78f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(cx, cy, ballR, ballPaint)

        // Crisp specular glint
        canvas.drawCircle(
            cx - ballR * 0.30f,
            cy - ballR * 0.32f,
            ballR * 0.22f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(190, 255, 255, 255) }
        )
    }
}
