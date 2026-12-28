package id.neotica.minidroid

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import id.neotica.minidroid.core.DeviceSkinCatalog

typealias SkinButtonAction = id.neotica.minidroid.core.SkinButtonAction
typealias SkinRect = id.neotica.minidroid.core.SkinRect
typealias SkinButton = id.neotica.minidroid.core.SkinButton
typealias DeviceSkinSpec = id.neotica.minidroid.core.DeviceSkinSpec

/**
 * Android skin catalog wrapper delegating all skin specs and geometry to shared KMP DeviceSkinCatalog
 * while persisting user skin selection in SharedPreferences.
 */
object DeviceSkins {
    private const val PREFS = "minidroid_prefs"
    private const val KEY_DEVICE_SKIN = "device_skin_id"

    val NONE: DeviceSkinSpec get() = DeviceSkinCatalog.NONE
    val HTC_DREAM_BLACK: DeviceSkinSpec get() = DeviceSkinCatalog.HTC_DREAM_BLACK
    val HTC_DREAM_WHITE: DeviceSkinSpec get() = DeviceSkinCatalog.HTC_DREAM_WHITE
    val all: List<DeviceSkinSpec> get() = DeviceSkinCatalog.all

    fun findById(id: String?): DeviceSkinSpec = DeviceSkinCatalog.findById(id)

    fun isCompatibleWithGuest(
        skin: DeviceSkinSpec,
        guestWidth: Int,
        guestHeight: Int,
        isCircular: Boolean
    ): Boolean = DeviceSkinCatalog.isCompatibleWithGuest(skin, guestWidth, guestHeight, isCircular)

    fun availableForGuest(
        guestWidth: Int,
        guestHeight: Int,
        isCircular: Boolean
    ): List<DeviceSkinSpec> = DeviceSkinCatalog.availableForGuest(guestWidth, guestHeight, isCircular)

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

    fun computeFrameRect(viewW: Float, viewH: Float, skin: DeviceSkinSpec, pad: Float = 8f): SkinRect =
        DeviceSkinCatalog.computeFrameRect(viewW, viewH, skin, pad)

    fun mapSkinRectToView(skin: DeviceSkinSpec, frameRect: SkinRect, sub: SkinRect): SkinRect =
        DeviceSkinCatalog.mapSkinRectToView(skin, frameRect, sub)

    fun hitTestButton(skin: DeviceSkinSpec, frameRect: SkinRect, x: Float, y: Float): SkinButton? =
        DeviceSkinCatalog.hitTestButton(skin, frameRect, x, y)
}

/**
 * Loads and caches device skin frame Bitmaps from Android app assets and renders pressed-button feedback.
 */
object DeviceSkinRenderer {

    private val pressedFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(85, 165, 214, 167)
        style = Paint.Style.FILL
    }

    private val pressedStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(190, 165, 214, 167)
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }

    fun renderFrameBitmap(
        context: Context,
        skin: DeviceSkinSpec,
        targetWidthPx: Int,
        targetHeightPx: Int
    ): Bitmap? {
        if (!skin.isFrame || targetWidthPx <= 0 || targetHeightPx <= 0) return null
        val path = skin.assetPath ?: return null
        val decoded = try {
            context.assets.open(path).use { stream ->
                BitmapFactory.decodeStream(stream)
            }
        } catch (_: Exception) {
            null
        } ?: return null

        if (decoded.width == targetWidthPx && decoded.height == targetHeightPx) {
            return decoded
        }
        val scaled = Bitmap.createScaledBitmap(decoded, targetWidthPx, targetHeightPx, true)
        if (scaled !== decoded) {
            decoded.recycle()
        }
        return scaled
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
        if (pressed.isCircular) {
            val radius = minOf(r.width(), r.height()) * 0.5f
            canvas.drawCircle(r.centerX(), r.centerY(), radius, pressedFillPaint)
            canvas.drawCircle(r.centerX(), r.centerY(), radius, pressedStrokePaint)
        } else {
            val corner = 6f * sx
            canvas.drawRoundRect(r, corner, corner, pressedFillPaint)
            canvas.drawRoundRect(r, corner, corner, pressedStrokePaint)
        }
    }
}
