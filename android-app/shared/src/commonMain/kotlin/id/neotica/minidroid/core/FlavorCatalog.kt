package id.neotica.minidroid.core

enum class GuestCategory(val label: String) {
    PHONE_TABLET("Phones & Tablets"),
    WEAR("Wear OS / Smartwatches"),
    NEOTICA_OS("NeoticaOS Custom Firmware")
}

sealed class RomSource {
    data class NeoticaRelease(
        val repo: String = "neotica-systems/NeoticaOS",
        val assetFilter: String
    ) : RomSource()

    data class AndroidSdkZip(
        val urls: List<String>,
        val defaultScreen: Int = 2,
        val heapSize: String = "24m",
        val skipHoloMarket: Boolean = false
    ) : RomSource()
}

data class GuestFlavorSpec(
    val id: String,
    val title: String,
    val osName: String,
    val codename: String,
    val apiLevel: Int,
    val emoji: String,
    val accentColorHex: String,
    val packageName: String,
    val cpu: String,
    val ramMb: Int,
    val width: Int,
    val height: Int,
    val lcdDensity: Int,
    val isCircular: Boolean,
    val portOffset: Int,
    val kernelAppend: String,
    val displaySummary: String,
    val category: GuestCategory,
    val releaseApkPrefix: String,
    val romSource: RomSource,
    val desktopOnly: Boolean = false
) {
    val vncDisplay: Int get() = 1 + portOffset
    val vncPort: Int get() = 5900 + vncDisplay
    val adbPort: Int get() = 15555 + portOffset
    val qemudPort: Int get() = 15556 + portOffset
    val audioPort: Int get() = 15558 + portOffset

    /** Loopback port bound by EmulatorService's SharedHttpServer while the VM is running. */
    val httpProbePort: Int get() = 18080 + portOffset
}

object FlavorCatalog {
    const val RELEASES_URL = "https://github.com/neotica/MiniDroid/releases"
    const val LATEST_RELEASE_API = "https://api.github.com/repos/neotica/MiniDroid/releases/latest"

    private const val STANDARD_APPEND =
        "qemu=1 console=ttyS0 android.checkjni=0 android.ndns=1 android.qemud=ttyS1 android.ril=ttyS1"
    private const val GLES0_APPEND =
        "qemu=1 console=ttyS0 android.checkjni=0 android.ndns=1 android.qemud=ttyS1 android.ril=ttyS1 qemu.gles=0"
    private const val GLES0_PERMISSIVE_APPEND =
        "qemu=1 androidboot.selinux=permissive console=ttyS0 android.checkjni=0 android.ndns=1 android.qemud=ttyS1 android.ril=ttyS1 qemu.gles=0"

    val all: List<GuestFlavorSpec> = listOf(
        GuestFlavorSpec(
            id = "sooner",
            title = "MiniDroid Sooner",
            osName = "Android M3",
            codename = "Sooner",
            apiLevel = 0,
            emoji = "\uD83E\uDD16",
            accentColorHex = "#546E7A",
            packageName = "id.neotica.minidroid.sooner",
            cpu = "arm926",
            ramMb = 128,
            width = 320,
            height = 240,
            lcdDensity = 160,
            isCircular = false,
            portOffset = 90,
            kernelAppend = "qemu=1 console=ttyS0 android.checkjni=0 android.ndns=1",
            displaySummary = "320\u00D7240 \u2022 ARMv5 \u2022 128 MB",
            category = GuestCategory.PHONE_TABLET,
            releaseApkPrefix = "MiniDroid-sooner-",
            romSource = RomSource.AndroidSdkZip(
                urls = listOf(
                    "https://archive.org/download/android_1.x_sdk_archive/Android%201.0/m3-rc37/android_sdk_windows_m3-rc37a.zip",
                    "https://archive.org/download/android_1.x_sdk_archive/Android%201.0/m3-rc22/android_sdk_linux_m3-rc22a.zip"
                ),
                defaultScreen = 0,
                heapSize = "16m",
                skipHoloMarket = true
            )
        ),
        GuestFlavorSpec(
            id = "base",
            title = "MiniDroid 1.0",
            osName = "Android 1.0",
            codename = "Base",
            apiLevel = 1,
            emoji = "\uD83C\uDF4E",
            accentColorHex = "#7CB342",
            packageName = "id.neotica.minidroid.base",
            cpu = "arm926",
            ramMb = 128,
            width = 320,
            height = 480,
            lcdDensity = 160,
            isCircular = false,
            portOffset = 100,
            kernelAppend = STANDARD_APPEND,
            displaySummary = "320\u00D7480 \u2022 ARMv5 \u2022 128 MB",
            category = GuestCategory.PHONE_TABLET,
            releaseApkPrefix = "MiniDroid-1.0-",
            romSource = RomSource.AndroidSdkZip(
                urls = listOf(
                    "https://archive.org/download/android_1.x_sdk_archive/Android%201.0/1.0_r2/android-sdk-linux_x86-1.0_r2.zip",
                    "https://archive.org/download/android_1.x_sdk_archive/Android%201.0/1.0_r1/android-sdk-linux_x86-1.0_r1.zip"
                ),
                defaultScreen = 1,
                heapSize = "16m",
                skipHoloMarket = true
            )
        ),
        GuestFlavorSpec(
            id = "cupcake",
            title = "MiniDroid 1.5",
            osName = "Android 1.5",
            codename = "Cupcake",
            apiLevel = 3,
            emoji = "\uD83E\uDDC1",
            accentColorHex = "#EC407A",
            packageName = "id.neotica.minidroid.cupcake",
            cpu = "arm926",
            ramMb = 128,
            width = 320,
            height = 480,
            lcdDensity = 160,
            isCircular = false,
            portOffset = 50,
            kernelAppend = STANDARD_APPEND,
            displaySummary = "320\u00D7480 \u2022 ARMv5 \u2022 128 MB",
            category = GuestCategory.PHONE_TABLET,
            releaseApkPrefix = "MiniDroid-cupcake-",
            romSource = RomSource.AndroidSdkZip(
                urls = listOf("https://dl.google.com/android/repository/android-1.5_r04-linux.zip"),
                defaultScreen = 1,
                heapSize = "16m"
            )
        ),
        GuestFlavorSpec(
            id = "donut",
            title = "MiniDroid 1.6",
            osName = "Android 1.6",
            codename = "Donut",
            apiLevel = 4,
            emoji = "\uD83C\uDF69",
            accentColorHex = "#FF7043",
            packageName = "id.neotica.minidroid.donut",
            cpu = "arm926",
            ramMb = 128,
            width = 320,
            height = 480,
            lcdDensity = 160,
            isCircular = false,
            portOffset = 0,
            kernelAppend = STANDARD_APPEND,
            displaySummary = "320\u00D7480 \u2022 ARMv5 \u2022 128 MB",
            category = GuestCategory.PHONE_TABLET,
            releaseApkPrefix = "MiniDroid-donut-",
            romSource = RomSource.AndroidSdkZip(
                urls = listOf("https://dl.google.com/android/repository/android-1.6_r03-linux.zip"),
                defaultScreen = 1,
                heapSize = "16m"
            )
        ),
        GuestFlavorSpec(
            id = "eclair",
            title = "MiniDroid 2.1",
            osName = "Android 2.1",
            codename = "Eclair",
            apiLevel = 7,
            emoji = "\uD83C\uDF6B",
            accentColorHex = "#8D6E63",
            packageName = "id.neotica.minidroid.eclair",
            cpu = "arm926",
            ramMb = 256,
            width = 320,
            height = 480,
            lcdDensity = 160,
            isCircular = false,
            portOffset = 60,
            kernelAppend = STANDARD_APPEND,
            displaySummary = "320\u00D7480 \u2022 ARMv5 \u2022 256 MB",
            category = GuestCategory.PHONE_TABLET,
            releaseApkPrefix = "MiniDroid-eclair-",
            romSource = RomSource.AndroidSdkZip(
                urls = listOf(
                    "https://dl.google.com/android/repository/android-2.1_r03-linux.zip",
                    "https://dl.google.com/android/repository/android-2.1_r02-linux.zip"
                ),
                defaultScreen = 2,
                heapSize = "24m"
            )
        ),
        GuestFlavorSpec(
            id = "froyo",
            title = "MiniDroid 2.2",
            osName = "Android 2.2",
            codename = "Froyo",
            apiLevel = 8,
            emoji = "\uD83C\uDF66",
            accentColorHex = "#26C6DA",
            packageName = "id.neotica.minidroid.froyo",
            cpu = "arm926",
            ramMb = 256,
            width = 320,
            height = 480,
            lcdDensity = 160,
            isCircular = false,
            portOffset = 10,
            kernelAppend = STANDARD_APPEND,
            displaySummary = "320\u00D7480 \u2022 ARMv5 \u2022 256 MB",
            category = GuestCategory.PHONE_TABLET,
            releaseApkPrefix = "MiniDroid-froyo-",
            romSource = RomSource.AndroidSdkZip(
                urls = listOf(
                    "https://dl.google.com/android/repository/android-2.2_r03-linux.zip",
                    "https://dl.google.com/android/repository/android-2.2_r02-linux.zip"
                ),
                defaultScreen = 2,
                heapSize = "24m"
            )
        ),
        GuestFlavorSpec(
            id = "gingerbread",
            title = "MiniDroid 2.3",
            osName = "Android 2.3.3",
            codename = "Gingerbread",
            apiLevel = 10,
            emoji = "\uD83C\uDF6A",
            accentColorHex = "#D84315",
            packageName = "id.neotica.minidroid.gingerbread",
            cpu = "arm926",
            ramMb = 256,
            width = 320,
            height = 480,
            lcdDensity = 160,
            isCircular = false,
            portOffset = 30,
            kernelAppend = STANDARD_APPEND,
            displaySummary = "320\u00D7480 \u2022 ARMv5 \u2022 256 MB",
            category = GuestCategory.PHONE_TABLET,
            releaseApkPrefix = "MiniDroid-gingerbread-",
            romSource = RomSource.AndroidSdkZip(
                urls = listOf(
                    "https://dl.google.com/android/repository/android-2.3.3_r02-linux.zip",
                    "https://dl.google.com/android/repository/android-2.3.3_r01-linux.zip"
                ),
                defaultScreen = 2,
                heapSize = "24m"
            )
        ),
        GuestFlavorSpec(
            id = "honeycomb",
            title = "MiniDroid 3.2",
            osName = "Android 3.2",
            codename = "Honeycomb",
            apiLevel = 13,
            emoji = "\uD83C\uDF6F",
            accentColorHex = "#00838F",
            packageName = "id.neotica.minidroid.honeycomb",
            cpu = "arm926",
            ramMb = 512,
            width = 1024,
            height = 600,
            lcdDensity = 160,
            isCircular = false,
            portOffset = 20,
            kernelAppend = STANDARD_APPEND,
            displaySummary = "1024\u00D7600 \u2022 ARMv5 \u2022 512 MB",
            category = GuestCategory.PHONE_TABLET,
            releaseApkPrefix = "MiniDroid-honeycomb-",
            romSource = RomSource.AndroidSdkZip(
                urls = listOf(
                    "https://dl.google.com/android/repository/android-3.2_r01-linux.zip",
                    "https://dl.google.com/android/repository/android-3.2_r01.zip"
                ),
                defaultScreen = 2,
                heapSize = "48m"
            )
        ),
        GuestFlavorSpec(
            id = "ics",
            title = "MiniDroid 4.0",
            osName = "Android 4.0.3",
            codename = "Ice Cream Sandwich",
            apiLevel = 15,
            emoji = "\uD83C\uDF68",
            accentColorHex = "#1E88E5",
            packageName = "id.neotica.minidroid.ics",
            cpu = "cortex-a8",
            ramMb = 512,
            width = 480,
            height = 800,
            lcdDensity = 160,
            isCircular = false,
            portOffset = 40,
            kernelAppend = GLES0_APPEND,
            displaySummary = "480\u00D7800 \u2022 ARMv7 \u2022 512 MB",
            category = GuestCategory.PHONE_TABLET,
            releaseApkPrefix = "MiniDroid-ics-",
            romSource = RomSource.AndroidSdkZip(
                urls = listOf(
                    "https://dl.google.com/android/repository/sys-img/android/sysimg_armv7a-15_r02.zip",
                    "https://dl.google.com/android/repository/sys-img/android/sysimg_armv7a-15_r03.zip"
                ),
                defaultScreen = 2,
                heapSize = "48m"
            )
        ),
        GuestFlavorSpec(
            id = "wear",
            title = "MiniWear",
            osName = "Android Wear 4.4W",
            codename = "KitKat Wear",
            apiLevel = 20,
            emoji = "\u231A",
            accentColorHex = "#00897B",
            packageName = "id.neotica.minidroid.wear",
            cpu = "cortex-a8",
            ramMb = 512,
            width = 320,
            height = 320,
            lcdDensity = 240,
            isCircular = true,
            portOffset = 70,
            kernelAppend = GLES0_APPEND,
            displaySummary = "320\u00D7320 Round \u2022 ARMv7 \u2022 512 MB",
            category = GuestCategory.WEAR,
            releaseApkPrefix = "MiniWear-v",
            romSource = RomSource.AndroidSdkZip(
                urls = listOf(
                    "https://dl.google.com/android/repository/sys-img/android-wear/armeabi-v7a-20_r04.zip",
                    "https://dl.google.com/android/repository/sys-img/android-wear/sysimg_wear_arm-20_r04.zip"
                ),
                defaultScreen = 0,
                heapSize = "48m",
                skipHoloMarket = true
            )
        ),
        GuestFlavorSpec(
            id = "wear71",
            title = "MiniWear 7.1",
            osName = "Wear OS 7.1",
            codename = "Nougat Wear",
            apiLevel = 25,
            emoji = "\u231A",
            accentColorHex = "#2962FF",
            packageName = "id.neotica.minidroid.wear71",
            cpu = "cortex-a8",
            ramMb = 512,
            width = 320,
            height = 320,
            lcdDensity = 240,
            isCircular = true,
            portOffset = 80,
            kernelAppend = "qemu=1 androidboot.hardware=goldfish androidboot.selinux=permissive console=ttyS0 android.checkjni=0 android.ndns=1 android.qemud=ttyS1 android.ril=ttyS1 qemu.gles=0",
            displaySummary = "320\u00D7320 Round \u2022 ARMv7 \u2022 512 MB",
            category = GuestCategory.WEAR,
            releaseApkPrefix = "MiniWear-7.1-",
            romSource = RomSource.AndroidSdkZip(
                urls = listOf(
                    "https://dl.google.com/android/repository/sys-img/android-wear/armeabi-v7a-25_r03.zip"
                ),
                defaultScreen = 0,
                heapSize = "48m",
                skipHoloMarket = true
            )
        ),
        GuestFlavorSpec(
            id = "neoticaDonut",
            title = "NeoticaOS 1.6",
            osName = "NeoticaOS 1.6",
            codename = "Neotica Donut",
            apiLevel = 4,
            emoji = "\u2728",
            accentColorHex = "#5A65B8",
            packageName = "id.neotica.minidroid.neotica.donut",
            cpu = "arm926",
            ramMb = 128,
            width = 320,
            height = 480,
            lcdDensity = 160,
            isCircular = false,
            portOffset = 110,
            kernelAppend = STANDARD_APPEND,
            displaySummary = "320\u00D7480 \u2022 ARMv5 \u2022 128 MB \u2022 Custom AOSP",
            category = GuestCategory.NEOTICA_OS,
            releaseApkPrefix = "NeoticaOS-1.6-",
            romSource = RomSource.NeoticaRelease(assetFilter = "1.6-donut-firmware")
        ),
        GuestFlavorSpec(
            id = "neoticaFroyo",
            title = "NeoticaOS 2.2",
            osName = "NeoticaOS 2.2",
            codename = "Neotica Froyo",
            apiLevel = 8,
            emoji = "\u2728",
            accentColorHex = "#5A65B8",
            packageName = "id.neotica.minidroid.neotica.froyo",
            cpu = "arm926",
            ramMb = 256,
            width = 320,
            height = 480,
            lcdDensity = 160,
            isCircular = false,
            portOffset = 120,
            kernelAppend = STANDARD_APPEND,
            displaySummary = "320\u00D7480 \u2022 ARMv5 \u2022 256 MB \u2022 Custom AOSP",
            category = GuestCategory.NEOTICA_OS,
            releaseApkPrefix = "NeoticaOS-2.2-",
            romSource = RomSource.NeoticaRelease(assetFilter = "2.2-froyo-firmware")
        ),
        // Desktop-only high-spec Android targets (ARMv7a + 512 MB + ext4; excluded from mobile Hub)
        GuestFlavorSpec(
            id = "jellybean41",
            title = "MiniDroid 4.1",
            osName = "Android 4.1.2",
            codename = "Jelly Bean",
            apiLevel = 16,
            emoji = "\uD83C\uDF6C",
            accentColorHex = "#039BE5",
            packageName = "id.neotica.minidroid.jellybean41",
            cpu = "cortex-a8",
            ramMb = 512,
            width = 480,
            height = 800,
            lcdDensity = 240,
            isCircular = false,
            portOffset = 130,
            kernelAppend = GLES0_APPEND,
            displaySummary = "480\u00D7800 \u2022 ARMv7 \u2022 512 MB \u2022 Desktop Only",
            category = GuestCategory.PHONE_TABLET,
            releaseApkPrefix = "MiniDroid-jb41-",
            romSource = RomSource.AndroidSdkZip(
                urls = listOf(
                    "https://dl.google.com/android/repository/sys-img/android/armeabi-v7a-16_r06.zip"
                ),
                defaultScreen = 2,
                heapSize = "48m",
                skipHoloMarket = true
            ),
            desktopOnly = true
        ),
        GuestFlavorSpec(
            id = "jellybean42",
            title = "MiniDroid 4.2",
            osName = "Android 4.2.2",
            codename = "Jelly Bean",
            apiLevel = 17,
            emoji = "\uD83C\uDF6C",
            accentColorHex = "#0277BD",
            packageName = "id.neotica.minidroid.jellybean42",
            cpu = "cortex-a8",
            ramMb = 512,
            width = 480,
            height = 800,
            lcdDensity = 240,
            isCircular = false,
            portOffset = 140,
            kernelAppend = GLES0_APPEND,
            displaySummary = "480\u00D7800 \u2022 ARMv7 \u2022 512 MB \u2022 Desktop Only",
            category = GuestCategory.PHONE_TABLET,
            releaseApkPrefix = "MiniDroid-jb42-",
            romSource = RomSource.AndroidSdkZip(
                urls = listOf(
                    "https://dl.google.com/android/repository/sys-img/android/armeabi-v7a-17_r06.zip"
                ),
                defaultScreen = 2,
                heapSize = "48m",
                skipHoloMarket = true
            ),
            desktopOnly = true
        ),
        GuestFlavorSpec(
            id = "kitkat",
            title = "MiniDroid 4.4",
            osName = "Android 4.4.2",
            codename = "KitKat",
            apiLevel = 19,
            emoji = "\uD83C\uDF6B",
            accentColorHex = "#C62828",
            packageName = "id.neotica.minidroid.kitkat",
            cpu = "cortex-a8",
            ramMb = 512,
            width = 480,
            height = 800,
            lcdDensity = 240,
            isCircular = false,
            portOffset = 150,
            kernelAppend = GLES0_PERMISSIVE_APPEND,
            displaySummary = "480\u00D7800 \u2022 ARMv7 \u2022 512 MB \u2022 Desktop Only",
            category = GuestCategory.PHONE_TABLET,
            releaseApkPrefix = "MiniDroid-kitkat-",
            romSource = RomSource.AndroidSdkZip(
                urls = listOf(
                    "https://dl.google.com/android/repository/sys-img/android/armeabi-v7a-19_r05.zip"
                ),
                defaultScreen = 2,
                heapSize = "48m",
                skipHoloMarket = true
            ),
            desktopOnly = true
        )
    )

    /** Flavors shipped for Android mobile devices (excludes heavier desktop-only targets). */
    val mobile: List<GuestFlavorSpec> = all.filter { !it.desktopOnly }

    /** Heavier targets enabled exclusively on MiniDroid Desktop (macOS). */
    val desktopExclusive: List<GuestFlavorSpec> = all.filter { it.desktopOnly }

    fun findById(id: String?): GuestFlavorSpec? = all.firstOrNull { it.id == id }

    /**
     * Compares dotted semantic version strings (e.g. "0.2.11" vs "0.2.12").
     * Returns negative if a < b, 0 if equal, positive if a > b.
     */
    fun compareVersions(a: String, b: String): Int {
        val partsA = a.removePrefix("v").trim().split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val partsB = b.removePrefix("v").trim().split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val maxLen = maxOf(partsA.size, partsB.size)
        for (i in 0 until maxLen) {
            val va = partsA.getOrElse(i) { 0 }
            val vb = partsB.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }
}
