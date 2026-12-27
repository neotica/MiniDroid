package id.neotica.minidroid.hub

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL

enum class DeviceCategory(val label: String) {
    PHONE_TABLET("Phones & Tablets"),
    WEAR("Wear OS / Smartwatches"),
    NEOTICA_OS("NeoticaOS Custom Firmware")
}

data class FlavorSpec(
    val id: String,
    val title: String,
    val osName: String,
    val codename: String,
    val apiLevel: Int,
    val emoji: String,
    val accentColorHex: String,
    val packageName: String,
    val displaySummary: String,
    val category: DeviceCategory,
    val releaseApkPrefix: String,
    val portOffset: Int
) {
    /** Loopback port bound by EmulatorService's SharedHttpServer while the VM is running. */
    val httpProbePort: Int get() = 18080 + portOffset
}

data class ReleaseInfo(
    val tagName: String,
    val htmlUrl: String,
    val assetUrlsByFlavor: Map<String, String>
) {
    val cleanVersion: String get() = tagName.removePrefix("v").trim()
}

object MiniDroidCatalog {
    const val RELEASES_URL = "https://github.com/neotica/MiniDroid/releases"
    private const val LATEST_RELEASE_API = "https://api.github.com/repos/neotica/MiniDroid/releases/latest"

    val all: List<FlavorSpec> = listOf(
        FlavorSpec(
            id = "sooner",
            title = "MiniDroid Sooner",
            osName = "Android M3",
            codename = "Sooner",
            apiLevel = 0,
            emoji = "\uD83E\uDD16",
            accentColorHex = "#546E7A",
            packageName = "id.neotica.minidroid.sooner",
            displaySummary = "320\u00D7240 \u2022 ARMv5 \u2022 128 MB",
            category = DeviceCategory.PHONE_TABLET,
            releaseApkPrefix = "MiniDroid-sooner-",
            portOffset = 90
        ),
        FlavorSpec(
            id = "base",
            title = "MiniDroid 1.0",
            osName = "Android 1.0",
            codename = "Base",
            apiLevel = 1,
            emoji = "\uD83C\uDF4E",
            accentColorHex = "#7CB342",
            packageName = "id.neotica.minidroid.base",
            displaySummary = "320\u00D7480 \u2022 ARMv5 \u2022 128 MB",
            category = DeviceCategory.PHONE_TABLET,
            releaseApkPrefix = "MiniDroid-1.0-",
            portOffset = 100
        ),
        FlavorSpec(
            id = "cupcake",
            title = "MiniDroid 1.5",
            osName = "Android 1.5",
            codename = "Cupcake",
            apiLevel = 3,
            emoji = "\uD83E\uDDC1",
            accentColorHex = "#EC407A",
            packageName = "id.neotica.minidroid.cupcake",
            displaySummary = "320\u00D7480 \u2022 ARMv5 \u2022 128 MB",
            category = DeviceCategory.PHONE_TABLET,
            releaseApkPrefix = "MiniDroid-cupcake-",
            portOffset = 50
        ),
        FlavorSpec(
            id = "donut",
            title = "MiniDroid 1.6",
            osName = "Android 1.6",
            codename = "Donut",
            apiLevel = 4,
            emoji = "\uD83C\uDF69",
            accentColorHex = "#FF7043",
            packageName = "id.neotica.minidroid.donut",
            displaySummary = "320\u00D7480 \u2022 ARMv5 \u2022 128 MB",
            category = DeviceCategory.PHONE_TABLET,
            releaseApkPrefix = "MiniDroid-donut-",
            portOffset = 0
        ),
        FlavorSpec(
            id = "eclair",
            title = "MiniDroid 2.1",
            osName = "Android 2.1",
            codename = "Eclair",
            apiLevel = 7,
            emoji = "\uD83C\uDF6B",
            accentColorHex = "#8D6E63",
            packageName = "id.neotica.minidroid.eclair",
            displaySummary = "320\u00D7480 \u2022 ARMv5 \u2022 256 MB",
            category = DeviceCategory.PHONE_TABLET,
            releaseApkPrefix = "MiniDroid-eclair-",
            portOffset = 60
        ),
        FlavorSpec(
            id = "froyo",
            title = "MiniDroid 2.2",
            osName = "Android 2.2",
            codename = "Froyo",
            apiLevel = 8,
            emoji = "\uD83C\uDF66",
            accentColorHex = "#26C6DA",
            packageName = "id.neotica.minidroid.froyo",
            displaySummary = "320\u00D7480 \u2022 ARMv5 \u2022 256 MB",
            category = DeviceCategory.PHONE_TABLET,
            releaseApkPrefix = "MiniDroid-froyo-",
            portOffset = 10
        ),
        FlavorSpec(
            id = "gingerbread",
            title = "MiniDroid 2.3",
            osName = "Android 2.3.3",
            codename = "Gingerbread",
            apiLevel = 10,
            emoji = "\uD83C\uDF6A",
            accentColorHex = "#D84315",
            packageName = "id.neotica.minidroid.gingerbread",
            displaySummary = "320\u00D7480 \u2022 ARMv5 \u2022 256 MB",
            category = DeviceCategory.PHONE_TABLET,
            releaseApkPrefix = "MiniDroid-gingerbread-",
            portOffset = 30
        ),
        FlavorSpec(
            id = "honeycomb",
            title = "MiniDroid 3.2",
            osName = "Android 3.2",
            codename = "Honeycomb",
            apiLevel = 13,
            emoji = "\uD83C\uDF6F",
            accentColorHex = "#00838F",
            packageName = "id.neotica.minidroid.honeycomb",
            displaySummary = "1024\u00D7600 \u2022 ARMv5 \u2022 512 MB",
            category = DeviceCategory.PHONE_TABLET,
            releaseApkPrefix = "MiniDroid-honeycomb-",
            portOffset = 20
        ),
        FlavorSpec(
            id = "ics",
            title = "MiniDroid 4.0",
            osName = "Android 4.0.3",
            codename = "Ice Cream Sandwich",
            apiLevel = 15,
            emoji = "\uD83C\uDF68",
            accentColorHex = "#1E88E5",
            packageName = "id.neotica.minidroid.ics",
            displaySummary = "480\u00D7800 \u2022 ARMv7 \u2022 512 MB",
            category = DeviceCategory.PHONE_TABLET,
            releaseApkPrefix = "MiniDroid-ics-",
            portOffset = 40
        ),
        FlavorSpec(
            id = "wear",
            title = "MiniWear",
            osName = "Android Wear 4.4W",
            codename = "KitKat Wear",
            apiLevel = 20,
            emoji = "\u231A",
            accentColorHex = "#00897B",
            packageName = "id.neotica.minidroid.wear",
            displaySummary = "320\u00D7320 Round \u2022 ARMv7 \u2022 512 MB",
            category = DeviceCategory.WEAR,
            releaseApkPrefix = "MiniWear-v",
            portOffset = 70
        ),
        FlavorSpec(
            id = "wear71",
            title = "MiniWear 7.1",
            osName = "Wear OS 7.1",
            codename = "Nougat Wear",
            apiLevel = 25,
            emoji = "\u231A",
            accentColorHex = "#2962FF",
            packageName = "id.neotica.minidroid.wear71",
            displaySummary = "320\u00D7320 Round \u2022 ARMv7 \u2022 512 MB",
            category = DeviceCategory.WEAR,
            releaseApkPrefix = "MiniWear-7.1-",
            portOffset = 80
        ),
        FlavorSpec(
            id = "neoticaDonut",
            title = "NeoticaOS 1.6",
            osName = "NeoticaOS 1.6",
            codename = "Neotica Donut",
            apiLevel = 4,
            emoji = "\u2728",
            accentColorHex = "#5A65B8",
            packageName = "id.neotica.minidroid.neotica.donut",
            displaySummary = "320\u00D7480 \u2022 ARMv5 \u2022 128 MB \u2022 Custom AOSP",
            category = DeviceCategory.NEOTICA_OS,
            releaseApkPrefix = "NeoticaOS-1.6-",
            portOffset = 110
        ),
        FlavorSpec(
            id = "neoticaFroyo",
            title = "NeoticaOS 2.2",
            osName = "NeoticaOS 2.2",
            codename = "Neotica Froyo",
            apiLevel = 8,
            emoji = "\u2728",
            accentColorHex = "#5A65B8",
            packageName = "id.neotica.minidroid.neotica.froyo",
            displaySummary = "320\u00D7480 \u2022 ARMv5 \u2022 256 MB \u2022 Custom AOSP",
            category = DeviceCategory.NEOTICA_OS,
            releaseApkPrefix = "NeoticaOS-2.2-",
            portOffset = 120
        )
    )

    /**
     * Checks whether a flavor's EmulatorService is currently running by probing its
     * per-flavor loopback SharedHttpServer port (127.0.0.1:(18080 + portOffset)).
     */
    fun isFlavorRunning(spec: FlavorSpec): Boolean {
        return try {
            Socket().use { sock ->
                sock.connect(InetSocketAddress("127.0.0.1", spec.httpProbePort), 120)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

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

    /**
     * Fetches the latest MiniDroid release metadata from GitHub Releases.
     * Returns null if offline or rate-limited.
     */
    fun fetchLatestRelease(): ReleaseInfo? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6_000
                readTimeout = 6_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "MiniDroid-Hub/${BuildConfig.VERSION_NAME}")
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val tag = json.optString("tag_name", "").trim()
            if (tag.isEmpty()) return null
            val htmlUrl = json.optString("html_url", RELEASES_URL).ifBlank { RELEASES_URL }
            val assetUrls = mutableMapOf<String, String>()
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name", "")
                    val url = asset.optString("browser_download_url", "")
                    if (!name.endsWith(".apk") || url.isBlank()) continue
                    for (spec in all) {
                        if (name.startsWith(spec.releaseApkPrefix)) {
                            assetUrls[spec.id] = url
                        }
                    }
                }
            }
            ReleaseInfo(tagName = tag, htmlUrl = htmlUrl, assetUrlsByFlavor = assetUrls)
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
