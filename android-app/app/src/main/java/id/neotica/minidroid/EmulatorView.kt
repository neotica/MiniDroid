package id.neotica.minidroid

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.text.InputType
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import kotlin.math.abs

/**
 * Displays the guest framebuffer with aspect-ratio preservation (or inside an optional
 * interactive simulator DeviceSkin such as the HTC Dream / G1), maps touch input 1:1 to
 * Goldfish touchscreen coordinates, and forwards IME/keyboard + hardware skin button input.
 */
class EmulatorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var vncClient: VncClient? = null
    var isScreenOff: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    var deviceSkin: DeviceSkinSpec = DeviceSkins.NONE
        set(value) {
            if (field.id != value.id) {
                field = value
                clearSkinInteraction()
                recycleSkinBitmap()
                updateDstRect(width, height)
                invalidate()
            }
        }
    var alignTop: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                updateDstRect(width, height)
                invalidate()
            }
        }
    var wrapAspectHeight: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    private var bitmap: Bitmap = Bitmap.createBitmap(GuestProfile.width, GuestProfile.height, Bitmap.Config.RGB_565)
    private val bitmapLock = Any()
    private val srcRect = Rect(0, 0, GuestProfile.width, GuestProfile.height)
    private val dstRect = RectF()
    private val frameRect = RectF()
    private var frameSkinRect = SkinRect(0f, 0f, 0f, 0f)
    private var skinBitmap: Bitmap? = null
    private var skinBitmapId: String = ""
    private val circularClipPath = Path()
    private val paint = Paint().apply {
        isFilterBitmap = true
        isAntiAlias = false
    }
    private val borderPaint = Paint().apply {
        color = Color.parseColor("#2E343E")
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val screenBgPaint = Paint().apply {
        color = Color.BLACK
    }
    private val watchBezelPaint = Paint().apply {
        color = Color.parseColor("#37474F")
        style = Paint.Style.STROKE
        strokeWidth = 8f
        isAntiAlias = true
    }
    private val recDstRect = RectF()
    private val recClipPath = Path()
    private val recPaint = Paint().apply {
        isFilterBitmap = false
        isAntiAlias = false
    }
    private var lastTouchX = -1
    private var lastTouchY = -1
    private var touchingScreen = false

    // Interactive hardware skin button / trackball touch state
    private var pressedSkinButton: SkinButton? = null
    private var skinLongPressFired = false
    private var trackballLastX = 0f
    private var trackballLastY = 0f
    private var trackballMoved = false
    private val skinLongPressRunnable = Runnable {
        val btn = pressedSkinButton ?: return@Runnable
        val client = vncClient ?: return@Runnable
        when (btn.action) {
            SkinButtonAction.HOME -> {
                skinLongPressFired = true
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                client.holdKey(0xFF50, 750L) // Long-press Home -> Recent Apps
            }
            SkinButtonAction.POWER_END -> {
                skinLongPressFired = true
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                val lockKey = if (GuestProfile.apiLevel <= 7) 0xFF57 else 0xFFC4
                client.holdKey(lockKey, 1000L) // Long-press Power/End -> Power Off dialog
            }
            else -> Unit
        }
    }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        setBackgroundColor(Color.parseColor("#0D0F12"))
    }

    fun updateFrame(rgb565Bytes: ByteArray, w: Int, h: Int) {
        var sizeChanged = false
        synchronized(bitmapLock) {
            if (bitmap.width != w || bitmap.height != h) {
                bitmap.recycle()
                bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
                srcRect.set(0, 0, w, h)
                updateDstRect(width, height)
                sizeChanged = true
            }
            val expectedBytes = w * h * 2
            if (rgb565Bytes.size >= expectedBytes) {
                bitmap.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(rgb565Bytes, 0, expectedBytes))
            }
        }
        if (sizeChanged && wrapAspectHeight) {
            post { requestLayout() }
        }
        postInvalidateOnAnimation()
    }

    fun captureFramebuffer(): Bitmap {
        synchronized(bitmapLock) {
            return bitmap.copy(Bitmap.Config.ARGB_8888, false)
        }
    }

    fun framebufferSize(): Pair<Int, Int> {
        synchronized(bitmapLock) {
            return bitmap.width.coerceAtLeast(1) to bitmap.height.coerceAtLeast(1)
        }
    }

    fun drawFramebufferForRecording(canvas: Canvas, outW: Int, outH: Int) {
        synchronized(bitmapLock) {
            val fbW = bitmap.width.coerceAtLeast(1)
            val fbH = bitmap.height.coerceAtLeast(1)
            canvas.drawColor(Color.parseColor("#0D0F12"))
            val scale = minOf(outW.toFloat() / fbW, outH.toFloat() / fbH)
            val drawW = fbW * scale
            val drawH = fbH * scale
            val left = (outW - drawW) / 2f
            val top = (outH - drawH) / 2f
            recDstRect.set(left, top, left + drawW, top + drawH)
            recPaint.isFilterBitmap = (scale != scale.toInt().toFloat())
            if (GuestProfile.isCircular) {
                recClipPath.reset()
                recClipPath.addOval(recDstRect, Path.Direction.CW)
                val save = canvas.save()
                canvas.clipPath(recClipPath)
                if (isScreenOff) {
                    canvas.drawRect(recDstRect, screenBgPaint)
                } else {
                    canvas.drawBitmap(bitmap, srcRect, recDstRect, recPaint)
                }
                canvas.restoreToCount(save)
                canvas.drawOval(recDstRect, watchBezelPaint)
            } else {
                if (isScreenOff) {
                    canvas.drawRect(recDstRect, screenBgPaint)
                } else {
                    canvas.drawBitmap(bitmap, srcRect, recDstRect, recPaint)
                }
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (!wrapAspectHeight || MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val fbW: Int
        val fbH: Int
        synchronized(bitmapLock) {
            fbW = bitmap.width.coerceAtLeast(1)
            fbH = bitmap.height.coerceAtLeast(1)
        }
        val idealH = (w.toLong() * fbH / fbW).toInt().coerceAtLeast(1)
        val hMode = MeasureSpec.getMode(heightMeasureSpec)
        val hSize = MeasureSpec.getSize(heightMeasureSpec)
        val finalH = when (hMode) {
            MeasureSpec.EXACTLY -> hSize
            MeasureSpec.AT_MOST -> minOf(idealH, (hSize * 0.52f).toInt().coerceAtLeast(1))
            else -> idealH
        }
        setMeasuredDimension(w, finalH)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateDstRect(w, h)
    }

    private fun clearSkinInteraction() {
        removeCallbacks(skinLongPressRunnable)
        pressedSkinButton = null
        skinLongPressFired = false
        trackballMoved = false
    }

    private fun recycleSkinBitmap() {
        skinBitmap?.recycle()
        skinBitmap = null
        skinBitmapId = ""
    }

    override fun onDetachedFromWindow() {
        clearSkinInteraction()
        recycleSkinBitmap()
        super.onDetachedFromWindow()
    }

    private fun updateDstRect(viewW: Int, viewH: Int) {
        if (viewW <= 0 || viewH <= 0) return
        val fbW = bitmap.width.toFloat()
        val fbH = bitmap.height.toFloat()
        val activeSkin = deviceSkin
        if (activeSkin.isFrame && !GuestProfile.isCircular) {
            val pad = 4f * resources.displayMetrics.density
            val fRect = DeviceSkins.computeFrameRect(viewW.toFloat(), viewH.toFloat(), activeSkin, pad)
            frameSkinRect = fRect
            frameRect.set(fRect.left, fRect.top, fRect.right, fRect.bottom)

            val opening = DeviceSkins.mapSkinRectToView(activeSkin, fRect, activeSkin.screenRect)
            val openW = opening.width.coerceAtLeast(1f)
            val openH = opening.height.coerceAtLeast(1f)
            val scale = minOf(openW / fbW, openH / fbH)
            val drawW = fbW * scale
            val drawH = fbH * scale
            val left = opening.left + (openW - drawW) * 0.5f
            val top = opening.top + (openH - drawH) * 0.5f
            dstRect.set(left, top, left + drawW, top + drawH)
            circularClipPath.reset()

            val targetW = frameRect.width().toInt().coerceAtLeast(1)
            val targetH = frameRect.height().toInt().coerceAtLeast(1)
            val cur = skinBitmap
            if (cur == null || skinBitmapId != activeSkin.id || cur.width != targetW || cur.height != targetH) {
                recycleSkinBitmap()
                skinBitmap = DeviceSkinRenderer.renderFrameBitmap(context, activeSkin, targetW, targetH)
                skinBitmapId = activeSkin.id
            }
            return
        }

        frameRect.setEmpty()
        val pad = if (GuestProfile.isCircular) 16f else 0f
        val availW = (viewW - pad * 2f).coerceAtLeast(1f)
        val availH = (viewH - pad * 2f).coerceAtLeast(1f)
        val scale = minOf(availW / fbW, availH / fbH)
        val drawW = fbW * scale
        val drawH = fbH * scale
        val left = (viewW - drawW) / 2f
        val top = if (alignTop) pad else (viewH - drawH) / 2f
        dstRect.set(left, top, left + drawW, top + drawH)
        circularClipPath.reset()
        if (GuestProfile.isCircular) {
            circularClipPath.addOval(dstRect, Path.Direction.CW)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        synchronized(bitmapLock) {
            if (dstRect.isEmpty) updateDstRect(width, height)
            val activeSkin = deviceSkin
            if (activeSkin.isFrame && !GuestProfile.isCircular) {
                // Fill display opening with black behind non-2:3 screens (or when screen is off)
                val opening = DeviceSkins.mapSkinRectToView(activeSkin, frameSkinRect, activeSkin.screenRect)
                canvas.drawRect(opening.left, opening.top, opening.right, opening.bottom, screenBgPaint)
                if (!isScreenOff) {
                    canvas.drawBitmap(bitmap, srcRect, dstRect, paint)
                }
                skinBitmap?.let { frameBmp ->
                    canvas.drawBitmap(frameBmp, null, frameRect, paint)
                }
                pressedSkinButton?.let { pressed ->
                    DeviceSkinRenderer.drawPressedOverlay(canvas, activeSkin, frameRect, pressed)
                }
            } else if (GuestProfile.isCircular) {
                val save = canvas.save()
                canvas.clipPath(circularClipPath)
                if (isScreenOff) {
                    canvas.drawRect(dstRect, screenBgPaint)
                } else {
                    canvas.drawBitmap(bitmap, srcRect, dstRect, paint)
                }
                canvas.restoreToCount(save)
                canvas.drawOval(dstRect, watchBezelPaint)
            } else {
                if (isScreenOff) {
                    canvas.drawRect(dstRect, screenBgPaint)
                } else {
                    canvas.drawBitmap(bitmap, srcRect, dstRect, paint)
                }
                canvas.drawRect(dstRect, borderPaint)
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val client = vncClient ?: return true
        if (dstRect.width() <= 0f || dstRect.height() <= 0f) return true

        val activeSkin = deviceSkin
        if (activeSkin.isFrame && !GuestProfile.isCircular) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val hitBtn = DeviceSkins.hitTestButton(activeSkin, frameSkinRect, event.x, event.y)
                    if (hitBtn != null) {
                        touchingScreen = false
                        pressedSkinButton = hitBtn
                        skinLongPressFired = false
                        trackballMoved = false
                        trackballLastX = event.x
                        trackballLastY = event.y
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        if (hitBtn.action == SkinButtonAction.HOME || hitBtn.action == SkinButtonAction.POWER_END) {
                            postDelayed(skinLongPressRunnable, 550L)
                        }
                        invalidate()
                        return true
                    }
                    if (!dstRect.contains(event.x, event.y)) {
                        // Touch landed on non-interactive bezel; ignore cleanly
                        touchingScreen = false
                        return true
                    }
                    touchingScreen = true
                }
                MotionEvent.ACTION_MOVE -> {
                    val btn = pressedSkinButton
                    if (btn != null) {
                        if (btn.action == SkinButtonAction.TRACKBALL) {
                            val stepPx = 18f * resources.displayMetrics.density
                            val dx = event.x - trackballLastX
                            val dy = event.y - trackballLastY
                            if (abs(dx) >= stepPx || abs(dy) >= stepPx) {
                                trackballMoved = true
                                if (abs(dx) >= abs(dy)) {
                                    client.tapKey(if (dx > 0f) 0xFF53 else 0xFF51) // Right / Left
                                } else {
                                    client.tapKey(if (dy > 0f) 0xFF54 else 0xFF52) // Down / Up
                                }
                                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                trackballLastX = event.x
                                trackballLastY = event.y
                            }
                        } else {
                            val stillHit = DeviceSkins.hitTestButton(activeSkin, frameSkinRect, event.x, event.y)
                            if (stillHit?.id != btn.id) {
                                clearSkinInteraction()
                                invalidate()
                            }
                        }
                        return true
                    }
                    if (!touchingScreen) return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val btn = pressedSkinButton
                    if (btn != null) {
                        val isCancel = event.actionMasked == MotionEvent.ACTION_CANCEL
                        val firedLong = skinLongPressFired
                        val movedBall = trackballMoved
                        clearSkinInteraction()
                        invalidate()
                        if (!isCancel && !firedLong) {
                            when (btn.action) {
                                SkinButtonAction.CALL -> client.tapKey(0xFFC0) // F3 -> CALL
                                SkinButtonAction.HOME -> client.tapKey(0xFF50)
                                SkinButtonAction.MENU -> client.tapKey(0xFFBE)
                                SkinButtonAction.BACK -> client.tapKey(0xFF1B)
                                SkinButtonAction.POWER_END -> {
                                    val lockKey = if (GuestProfile.apiLevel <= 7) 0xFF57 else 0xFFC4
                                    client.tapKey(lockKey)
                                }
                                SkinButtonAction.TRACKBALL -> {
                                    if (!movedBall) {
                                        client.tapKey(0xFF8D) // DPAD_CENTER / OK
                                    }
                                }
                            }
                        }
                        return true
                    }
                    if (!touchingScreen) return true
                }
            }
        }

        val gx = (((event.x - dstRect.left) / dstRect.width()) * client.fbWidth).toInt()
            .coerceIn(0, client.fbWidth - 1)
        val gy = (((event.y - dstRect.top) / dstRect.height()) * client.fbHeight).toInt()
            .coerceIn(0, client.fbHeight - 1)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                requestFocus()
                lastTouchX = gx
                lastTouchY = gy
                client.sendPointer(gx, gy, pressed = true)
            }
            MotionEvent.ACTION_MOVE -> {
                if (gx != lastTouchX || gy != lastTouchY) {
                    lastTouchX = gx
                    lastTouchY = gy
                    client.sendPointer(gx, gy, pressed = true)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touchingScreen = false
                lastTouchX = -1
                lastTouchY = -1
                client.sendPointer(gx, gy, pressed = false)
            }
        }
        return true
    }

    override fun onCheckIsTextEditor(): Boolean = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
        return object : BaseInputConnection(this, false) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                val str = text?.toString() ?: return true
                for (ch in str) {
                    sendCharToGuest(ch)
                }
                return true
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                if (beforeLength > 0) {
                    repeat(beforeLength) {
                        vncClient?.tapKey(0xFF08) // Backspace
                    }
                }
                return true
            }

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                handleAndroidKeyEvent(event)
                return true
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (handleAndroidKeyEvent(event)) return true
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (handleAndroidKeyEvent(event)) return true
        return super.onKeyUp(keyCode, event)
    }

    private fun handleAndroidKeyEvent(event: KeyEvent): Boolean {
        val client = vncClient ?: return false
        val down = event.action == KeyEvent.ACTION_DOWN
        val keysym = when (event.keyCode) {
            KeyEvent.KEYCODE_DEL -> 0xFF08
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> 0xFF0D
            KeyEvent.KEYCODE_TAB -> 0xFF09
            KeyEvent.KEYCODE_ESCAPE -> 0xFF1B
            KeyEvent.KEYCODE_DPAD_UP -> 0xFF52
            KeyEvent.KEYCODE_DPAD_DOWN -> 0xFF54
            KeyEvent.KEYCODE_DPAD_LEFT -> 0xFF51
            KeyEvent.KEYCODE_DPAD_RIGHT -> 0xFF53
            KeyEvent.KEYCODE_DPAD_CENTER -> 0xFF8D
            else -> {
                val unicode = event.unicodeChar
                if (unicode in 0x20..0x7E) unicode else 0
            }
        }
        if (keysym == 0) return false
        client.sendKey(keysym, down)
        return true
    }

    private fun sendCharToGuest(ch: Char) {
        val client = vncClient ?: return
        when (ch) {
            '\n' -> client.tapKey(0xFF0D)
            '\b' -> client.tapKey(0xFF08)
            else -> {
                val code = ch.code
                if (code in 0x20..0x7E) {
                    client.tapKey(code)
                }
            }
        }
    }
}
