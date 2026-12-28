package id.neotica.minidroid.core

/**
 * Shared X11 / RFB keysym constants mapped by Goldfish's goldfish_events.c + Android qwerty.kl.
 */
object GuestKeyMap {
    const val KEYSYM_BACKSPACE = 0xFF08
    const val KEYSYM_TAB = 0xFF09
    const val KEYSYM_ENTER = 0xFF0D
    const val KEYSYM_BACK = 0xFF1B        // Escape -> KEY_BACK
    const val KEYSYM_HOME = 0xFF50        // Home -> KEY_HOME
    const val KEYSYM_DPAD_LEFT = 0xFF51
    const val KEYSYM_DPAD_UP = 0xFF52
    const val KEYSYM_DPAD_RIGHT = 0xFF53
    const val KEYSYM_DPAD_DOWN = 0xFF54
    const val KEYSYM_END = 0xFF57         // End -> KEY_END (ENDCALL, locks Android 1.0–2.1)
    const val KEYSYM_DPAD_CENTER = 0xFF8D // KP_Enter -> KEY_CENTER
    const val KEYSYM_MENU = 0xFFBE        // F1 -> KEY_MENU
    const val KEYSYM_CALL = 0xFFC0        // F3 -> KEY_SEND (Call)
    const val KEYSYM_SEARCH = 0xFFC2      // F5 -> KEY_SEARCH
    const val KEYSYM_CAMERA = 0xFFC3      // F6 -> KEY_CAMERA
    const val KEYSYM_POWER = 0xFFC4       // F7 -> KEY_POWER (locks Android 2.2+)
    const val KEYSYM_VOLUME_DOWN = 0xFFC5 // F8 -> KEY_VOLUMEDOWN
    const val KEYSYM_VOLUME_UP = 0xFFC6   // F9 -> KEY_VOLUMEUP

    /**
     * Android 1.0–2.1 (API <= 7) uses ENDCALL (KEY_END) as the Lock/Power button,
     * while Android 2.2+ (API >= 8) uses KEY_POWER.
     */
    fun lockPowerKeysym(apiLevel: Int): Int =
        if (apiLevel <= 7) KEYSYM_END else KEYSYM_POWER

    fun keysymForSkinButton(action: SkinButtonAction, apiLevel: Int): Int? = when (action) {
        SkinButtonAction.CALL -> KEYSYM_CALL
        SkinButtonAction.HOME -> KEYSYM_HOME
        SkinButtonAction.MENU -> KEYSYM_MENU
        SkinButtonAction.BACK -> KEYSYM_BACK
        SkinButtonAction.POWER_END -> lockPowerKeysym(apiLevel)
        SkinButtonAction.TRACKBALL -> KEYSYM_DPAD_CENTER
    }
}
