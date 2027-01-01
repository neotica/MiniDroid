package id.neotica.minidroid.core

/**
 * Shared version/fingerprint helpers for NeoticaOS over-the-air (OTA) firmware updates
 * across Android (:app, :hub) and macOS Desktop (MiniDroidCore.xcframework).
 *
 * Fingerprint conventions:
 *  - Bundled in Android APK: `donut-v0.6.0:<hash16>` or `froyo-v0.3.0:<hash16>`
 *  - Installed via Android OTA: `ota:donut-v0.6.0:<hash16>`
 *  - Installed via macOS RomManager: `donut-v0.6.0` or `local:<filename>`
 */
object NeoticaReleaseUtils {
    const val OTA_PREFIX = "ota:"
    const val LOCAL_PREFIX = "local:"
    const val DEFAULT_NEOTICA_REPO = "neotica-systems/NeoticaOS"

    fun isOtaFingerprint(fingerprint: String?): Boolean {
        return fingerprint?.trim()?.startsWith(OTA_PREFIX) == true
    }

    fun isLocalFingerprint(fingerprint: String?): Boolean {
        return fingerprint?.trim()?.startsWith(LOCAL_PREFIX) == true
    }

    /**
     * Extracts the GitHub release tag (e.g. "donut-v0.6.0" or "v0.5.2") from a stored
     * fingerprint or raw tag string. Returns null for local imports or blank inputs.
     */
    fun extractTagFromFingerprint(fingerprint: String?): String? {
        val trimmed = fingerprint?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.startsWith(LOCAL_PREFIX)) return null
        val withoutOta = trimmed.removePrefix(OTA_PREFIX)
        val tag = withoutOta.substringBefore(':').trim()
        return tag.ifEmpty { null }
    }

    /**
     * Extracts a dotted numeric semver string (e.g. "0.6.0") from a release tag or fingerprint
     * such as "donut-v0.6.0", "froyo-v0.3.0:225987f9d078be31", "ota:donut-v0.6.0:abcd", or "v0.5.2".
     * Returns null for non-versioned strings like "installed" or "local:custom.tar.gz".
     */
    fun extractSemverFromTag(tagOrFingerprint: String?): String? {
        val tag = extractTagFromFingerprint(tagOrFingerprint) ?: return null
        val lower = tag.lowercase()
        val dashVIdx = lower.lastIndexOf("-v")
        val rawCandidate = when {
            dashVIdx >= 0 && dashVIdx + 2 < tag.length -> tag.substring(dashVIdx + 2)
            lower.startsWith("v") && tag.length > 1 -> tag.substring(1)
            else -> tag
        }
        val numericPrefix = rawCandidate.takeWhile { it.isDigit() || it == '.' }.trimEnd('.')
        if (numericPrefix.isEmpty() || !numericPrefix.first().isDigit() || !numericPrefix.contains('.')) {
            return null
        }
        return numericPrefix
    }

    /**
     * Returns true when [candidateTag] represents a strictly newer NeoticaOS release than
     * [currentTagOrFingerprint]. Local dev imports (`local:...`) never auto-flag as outdated.
     */
    fun isNewerNeoticaTag(candidateTag: String, currentTagOrFingerprint: String?): Boolean {
        val candidateSemver = extractSemverFromTag(candidateTag) ?: return false
        if (isLocalFingerprint(currentTagOrFingerprint)) return false
        val currentSemver = extractSemverFromTag(currentTagOrFingerprint) ?: return true
        return FlavorCatalog.compareVersions(candidateSemver, currentSemver) > 0
    }

    /**
     * Decides whether Android's ImageInstaller should overwrite extracted ROM images from the
     * APK's bundled assets.
     *
     * If the user previously installed a firmware via in-app OTA (`ota:...`), bundled APK assets
     * MUST NOT downgrade it; they only overwrite if the APK bundles a strictly newer release.
     */
    fun shouldRefreshRomFromBundledAssets(
        storedRomVersion: Int,
        bundledRomVersion: Int,
        storedFingerprint: String?,
        bundledFingerprint: String?
    ): Boolean {
        if (isOtaFingerprint(storedFingerprint)) {
            val bundledTag = extractTagFromFingerprint(bundledFingerprint) ?: return false
            return isNewerNeoticaTag(bundledTag, storedFingerprint)
        }
        return storedRomVersion < bundledRomVersion ||
            (bundledFingerprint != null && bundledFingerprint != storedFingerprint)
    }

    /**
     * Human-friendly label for UI badges/dialogs, e.g. "v0.6.0", "v0.3.0", or filename for local imports.
     */
    fun displayVersion(tagOrFingerprint: String?): String {
        val trimmed = tagOrFingerprint?.trim().orEmpty()
        if (trimmed.isEmpty()) return "Unknown"
        if (trimmed.startsWith(LOCAL_PREFIX)) {
            return trimmed.removePrefix(LOCAL_PREFIX).ifEmpty { "Local build" }
        }
        val semver = extractSemverFromTag(trimmed)
        if (semver != null) return "v$semver"
        return extractTagFromFingerprint(trimmed) ?: trimmed
    }
}
