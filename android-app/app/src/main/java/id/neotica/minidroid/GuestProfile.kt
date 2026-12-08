package id.neotica.minidroid

/**
 * Active guest OS profile supplied by the selected Gradle product flavor
 * (e.g. donut -> Android 1.6, gingerbread -> Android 2.3).
 */
object GuestProfile {
    val flavorName: String get() = BuildConfig.FLAVOR
    val appTitle: String get() = BuildConfig.GUEST_APP_TITLE
    val osName: String get() = BuildConfig.GUEST_OS_NAME
    val codename: String get() = BuildConfig.GUEST_CODENAME
    val emoji: String get() = BuildConfig.GUEST_EMOJI
    val accentColorHex: String get() = BuildConfig.GUEST_ACCENT_COLOR
    val apiLevel: Int get() = BuildConfig.GUEST_API_LEVEL
    val cpu: String get() = BuildConfig.GUEST_CPU
    val ramMb: Int get() = BuildConfig.GUEST_RAM_MB
    val width: Int get() = BuildConfig.GUEST_WIDTH
    val height: Int get() = BuildConfig.GUEST_HEIGHT
    val lcdDensity: Int get() = BuildConfig.GUEST_LCD_DENSITY
    val isCircular: Boolean get() = BuildConfig.GUEST_IS_CIRCULAR
    val romVersion: Int get() = BuildConfig.GUEST_ROM_VERSION
    val portOffset: Int get() = BuildConfig.GUEST_PORT_OFFSET
    val kernelAppend: String get() = BuildConfig.GUEST_KERNEL_APPEND
}
