package id.neotica.minidroid.core

import kotlin.math.hypot

/**
 * Hardware button actions supported by interactive simulator device skins.
 */
enum class SkinButtonAction {
    CALL,
    HOME,
    MENU,
    TRACKBALL,
    BACK,
    POWER_END
}

/**
 * Platform-independent rectangle in virtual skin coordinates (0..frameWidth, 0..frameHeight).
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
 * Declarative definition of an optional simulator device skin (e.g. HTC Dream Black / White).
 * Shared across Android and macOS SwiftUI so both use identical frame proportions, cutouts,
 * and interactive button hitboxes.
 */
data class DeviceSkinSpec(
    val id: String,
    val displayName: String,
    val subtitle: String,
    val frameWidth: Float,
    val frameHeight: Float,
    val screenRect: SkinRect,
    val buttons: List<SkinButton>,
    val hasBuiltInNavKeys: Boolean,
    val assetPath: String? = null
) {
    val isFrame: Boolean get() = frameWidth > 0f && frameHeight > 0f
}

object DeviceSkinCatalog {
    val NONE = DeviceSkinSpec(
        id = "none",
        displayName = "None (Clean)",
        subtitle = "Full screen area without a device frame",
        frameWidth = 0f,
        frameHeight = 0f,
        screenRect = SkinRect(0f, 0f, 0f, 0f),
        buttons = emptyList(),
        hasBuiltInNavKeys = false,
        assetPath = null
    )

    private val HTC_DREAM_BLACK_SCREEN = SkinRect(left = 39f, top = 84f, right = 359f, bottom = 564f)

    private val HTC_DREAM_BLACK_BUTTONS = listOf(
        SkinButton(
            id = "call",
            label = "Call",
            action = SkinButtonAction.CALL,
            rect = SkinRect(37f, 692f, 83f, 739f),
            isCircular = true
        ),
        SkinButton(
            id = "home",
            label = "Home",
            action = SkinButtonAction.HOME,
            rect = SkinRect(102f, 692f, 148f, 739f),
            isCircular = true
        ),
        SkinButton(
            id = "menu",
            label = "Menu",
            action = SkinButtonAction.MENU,
            rect = SkinRect(148f, 637f, 246f, 670f),
            isCircular = false
        ),
        SkinButton(
            id = "trackball",
            label = "Trackball",
            action = SkinButtonAction.TRACKBALL,
            rect = SkinRect(174f, 692f, 220f, 739f),
            isCircular = true
        ),
        SkinButton(
            id = "back",
            label = "Back",
            action = SkinButtonAction.BACK,
            rect = SkinRect(246f, 693f, 292f, 740f),
            isCircular = true
        ),
        SkinButton(
            id = "power_end",
            label = "Lock / End",
            action = SkinButtonAction.POWER_END,
            rect = SkinRect(311f, 693f, 357f, 740f),
            isCircular = true
        )
    )

    /**
     * HTC Dream / T-Mobile G1 (Black, 2008) — photographic hardware skin (394 x 806) with an
     * exact 320 x 480 HVGA display cutout and interactive Call, Home, Menu, Trackball, Back,
     * and End/Power buttons.
     */
    val HTC_DREAM_BLACK = DeviceSkinSpec(
        id = "htc_dream_black",
        displayName = "HTC Dream (Black)",
        subtitle = "T-Mobile G1 black frame with working hardware keys",
        frameWidth = 394f,
        frameHeight = 806f,
        screenRect = HTC_DREAM_BLACK_SCREEN,
        buttons = HTC_DREAM_BLACK_BUTTONS,
        hasBuiltInNavKeys = true,
        assetPath = "skins/htc_dream_black.png"
    )

    /**
     * HTC Dream / T-Mobile G1 (White, 2008) — photographic pearl-white hardware skin (400 x 814)
     * with an exact 320 x 480 HVGA display cutout and interactive chin keys + trackball.
     */
    val HTC_DREAM_WHITE = DeviceSkinSpec(
        id = "htc_dream_white",
        displayName = "HTC Dream (White)",
        subtitle = "T-Mobile G1 white frame with working hardware keys",
        frameWidth = 400f,
        frameHeight = 814f,
        screenRect = SkinRect(left = 38f, top = 84f, right = 358f, bottom = 564f),
        buttons = listOf(
            SkinButton(
                id = "call",
                label = "Call",
                action = SkinButtonAction.CALL,
                rect = SkinRect(35f, 697f, 81f, 744f),
                isCircular = true
            ),
            SkinButton(
                id = "home",
                label = "Home",
                action = SkinButtonAction.HOME,
                rect = SkinRect(102f, 698f, 148f, 745f),
                isCircular = true
            ),
            SkinButton(
                id = "menu",
                label = "Menu",
                action = SkinButtonAction.MENU,
                rect = SkinRect(150f, 645f, 248f, 678f),
                isCircular = false
            ),
            SkinButton(
                id = "trackball",
                label = "Trackball",
                action = SkinButtonAction.TRACKBALL,
                rect = SkinRect(175f, 699f, 221f, 746f),
                isCircular = true
            ),
            SkinButton(
                id = "back",
                label = "Back",
                action = SkinButtonAction.BACK,
                rect = SkinRect(248f, 700f, 294f, 747f),
                isCircular = true
            ),
            SkinButton(
                id = "power_end",
                label = "Lock / End",
                action = SkinButtonAction.POWER_END,
                rect = SkinRect(315f, 700f, 361f, 747f),
                isCircular = true
            )
        ),
        hasBuiltInNavKeys = true,
        assetPath = "skins/htc_dream_white.png"
    )

    val all: List<DeviceSkinSpec> = listOf(NONE, HTC_DREAM_BLACK, HTC_DREAM_WHITE)

    fun findById(id: String?): DeviceSkinSpec {
        // Migrate legacy v1.0.8 procedural skin ID seamlessly to the Black HTC Dream photo skin.
        if (id == "htc_g1") return HTC_DREAM_BLACK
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

    /**
     * Computes where the outer device frame sits inside a view of dimensions [viewW] x [viewH].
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
                val r = minOf(btn.rect.width, btn.rect.height) * 0.5f + 6f
                if (hypot((skinX - btn.rect.centerX).toDouble(), (skinY - btn.rect.centerY).toDouble()) <= r) {
                    return btn
                }
            } else {
                // Generous padding for comfortable taps/clicks
                if (skinX >= btn.rect.left - 4f && skinX <= btn.rect.right + 4f &&
                    skinY >= btn.rect.top - 6f && skinY <= btn.rect.bottom + 6f
                ) {
                    return btn
                }
            }
        }
        return null
    }
}
