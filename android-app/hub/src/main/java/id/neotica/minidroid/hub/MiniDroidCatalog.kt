package id.neotica.minidroid.hub

import id.neotica.minidroid.core.FlavorCatalog
import id.neotica.minidroid.core.GuestCategory
import id.neotica.minidroid.core.RomSource
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL

enum class DeviceCategory(val label: String) {
    PHONE_TABLET(GuestCategory.PHONE_TABLET.label),
    WEAR(GuestCategory.WEAR.label),
    NEOTICA_OS(GuestCategory.NEOTICA_OS.label)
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
    const val RELEASES_URL = FlavorCatalog.RELEASES_URL
    private const val LATEST_RELEASE_API = FlavorCatalog.LATEST_RELEASE_API

    val all: List<FlavorSpec> = FlavorCatalog.mobile.map { spec ->
        FlavorSpec(
            id = spec.id,
            title = spec.title,
            osName = spec.osName,
            codename = spec.codename,
            apiLevel = spec.apiLevel,
            emoji = spec.emoji,
            accentColorHex = spec.accentColorHex,
            packageName = spec.packageName,
            displaySummary = spec.displaySummary,
            category = when (spec.category) {
                GuestCategory.PHONE_TABLET -> DeviceCategory.PHONE_TABLET
                GuestCategory.WEAR -> DeviceCategory.WEAR
                GuestCategory.NEOTICA_OS -> DeviceCategory.NEOTICA_OS
            },
            releaseApkPrefix = spec.releaseApkPrefix,
            portOffset = spec.portOffset
        )
    }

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
    fun compareVersions(a: String, b: String): Int = FlavorCatalog.compareVersions(a, b)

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

    /**
     * Fetches the latest NeoticaOS firmware release tag for each NeoticaOS mobile flavor directly
     * from `neotica-systems/NeoticaOS` GitHub Releases (e.g. `neoticaDonut -> donut-v0.6.0`).
     */
    fun fetchLatestNeoticaFirmware(): Map<String, String> {
        val neoticaSpecs = FlavorCatalog.mobile.mapNotNull { spec ->
            val src = spec.romSource as? RomSource.NeoticaRelease ?: return@mapNotNull null
            spec.id to src
        }
        if (neoticaSpecs.isEmpty()) return emptyMap()

        val result = mutableMapOf<String, String>()
        val byRepo = neoticaSpecs.groupBy { it.second.repo }
        for ((repo, specs) in byRepo) {
            var conn: HttpURLConnection? = null
            try {
                val url = "https://api.github.com/repos/$repo/releases?per_page=30"
                conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 6_000
                    readTimeout = 6_000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "MiniDroid-Hub/${BuildConfig.VERSION_NAME}")
                }
                if (conn.responseCode != HttpURLConnection.HTTP_OK) continue
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val releases = JSONArray(body)
                for ((flavorId, source) in specs) {
                    val tag = findLatestMatchingTag(releases, source.assetFilter, includePrerelease = false)
                        ?: findLatestMatchingTag(releases, source.assetFilter, includePrerelease = true)
                    if (tag != null) {
                        result[flavorId] = tag
                    }
                }
            } catch (_: Exception) {
                // Offline or rate-limited; skip gracefully
            } finally {
                conn?.disconnect()
            }
        }
        return result
    }

    private fun findLatestMatchingTag(
        releases: JSONArray,
        assetFilter: String,
        includePrerelease: Boolean
    ): String? {
        for (i in 0 until releases.length()) {
            val rel = releases.optJSONObject(i) ?: continue
            if (rel.optBoolean("draft", false)) continue
            if (!includePrerelease && rel.optBoolean("prerelease", false)) continue
            val assets = rel.optJSONArray("assets") ?: continue
            for (j in 0 until assets.length()) {
                val asset = assets.optJSONObject(j) ?: continue
                val name = asset.optString("name", "")
                if (name.contains(assetFilter) && name.endsWith(".tar.gz")) {
                    val tag = rel.optString("tag_name", "").trim()
                    if (tag.isNotEmpty()) return tag
                }
            }
        }
        return null
    }
}
