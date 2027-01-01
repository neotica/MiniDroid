package id.neotica.minidroid

import android.content.Context
import id.neotica.minidroid.core.FlavorCatalog
import id.neotica.minidroid.core.NeoticaReleaseUtils
import id.neotica.minidroid.core.RomSource
import org.json.JSONArray
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.GZIPInputStream

data class NeoticaReleaseInfo(
    val tagName: String,
    val releaseName: String,
    val assetName: String,
    val downloadUrl: String,
    val assetSizeBytes: Long,
    val sha256SumsUrl: String?,
    val releaseNotes: String,
    val publishedAt: String
) {
    val displayVersion: String get() = NeoticaReleaseUtils.displayVersion(tagName)
}

data class StagedNeoticaOta(
    val stageDir: File,
    val kernel: File,
    val ramdisk: File,
    val system: File,
    val userdata: File?,
    val release: NeoticaReleaseInfo,
    val fingerprint: String
)

class OtaCancelledException : IOException("Update cancelled")

/**
 * Zero-dependency in-app Over-The-Air (OTA) firmware updater for NeoticaOS flavors.
 *
 * Fetches firmware tarballs directly from `neotica-systems/NeoticaOS` GitHub Releases,
 * verifies SHA-256 against `SHA256SUMS.txt`, extracts images into a staging directory while
 * QEMU is still running, and atomically swaps `kernel-qemu`, `ramdisk.img`, and `system.img`
 * once the VM is stopped (preserving `userdata.img` and `sdcard.img`).
 */
object NeoticaOtaUpdater {

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 20_000
    private const val MAX_REDIRECTS = 5
    private const val YAFFS2_PAGE_WITH_OOB = 2112L

    private val TARGET_FILES = setOf(
        "kernel-qemu",
        "ramdisk.img",
        "system.img",
        "userdata.img",
        "build.prop"
    )

    private fun activeNeoticaSource(): RomSource.NeoticaRelease? {
        return FlavorCatalog.findById(GuestProfile.flavorName)?.romSource as? RomSource.NeoticaRelease
    }

    fun isSupported(): Boolean = activeNeoticaSource() != null

    /**
     * Silent lookup used on app startup; returns null when offline, rate-limited, or unsupported.
     */
    fun fetchLatestRelease(): NeoticaReleaseInfo? {
        return try {
            fetchLatestReleaseOrThrow()
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Queries GitHub Releases for the latest NeoticaOS firmware matching the active flavor.
     */
    @Throws(IOException::class)
    fun fetchLatestReleaseOrThrow(): NeoticaReleaseInfo {
        val source = activeNeoticaSource()
            ?: throw IOException("OTA updates are only supported on NeoticaOS flavors.")
        val apiUrl = "https://api.github.com/repos/${source.repo}/releases?per_page=30"
        val userAgent = "MiniDroid/${BuildConfig.VERSION_NAME}"
        val body = httpGetText(apiUrl, userAgent, accept = "application/vnd.github+json")
        return parseLatestReleaseJson(body, source.assetFilter)
            ?: throw IOException("No NeoticaOS firmware matching '${source.assetFilter}' was found in ${source.repo}.")
    }

    /**
     * Pure JSON parser exposed internally for unit tests.
     */
    internal fun parseLatestReleaseJson(jsonBody: String, assetFilter: String): NeoticaReleaseInfo? {
        val releases = JSONArray(jsonBody)

        fun scan(includePrerelease: Boolean): NeoticaReleaseInfo? {
            for (i in 0 until releases.length()) {
                val rel = releases.optJSONObject(i) ?: continue
                if (rel.optBoolean("draft", false)) continue
                if (!includePrerelease && rel.optBoolean("prerelease", false)) continue
                val assets = rel.optJSONArray("assets") ?: continue
                var tarName: String? = null
                var tarUrl: String? = null
                var tarSize = 0L
                var shaUrl: String? = null
                for (j in 0 until assets.length()) {
                    val asset = assets.optJSONObject(j) ?: continue
                    val name = asset.optString("name", "")
                    val url = asset.optString("browser_download_url", "")
                    if (name.isEmpty() || url.isEmpty()) continue
                    if (name == "SHA256SUMS.txt") {
                        shaUrl = url
                    } else if (name.contains(assetFilter) && name.endsWith(".tar.gz")) {
                        tarName = name
                        tarUrl = url
                        tarSize = asset.optLong("size", 0L)
                    }
                }
                if (tarName != null && tarUrl != null) {
                    val tag = rel.optString("tag_name", "").trim()
                    if (tag.isEmpty()) continue
                    return NeoticaReleaseInfo(
                        tagName = tag,
                        releaseName = rel.optString("name", tag).ifBlank { tag },
                        assetName = tarName,
                        downloadUrl = tarUrl,
                        assetSizeBytes = tarSize,
                        sha256SumsUrl = shaUrl,
                        releaseNotes = rel.optString("body", "").trim(),
                        publishedAt = rel.optString("published_at", "").trim()
                    )
                }
            }
            return null
        }

        return scan(includePrerelease = false) ?: scan(includePrerelease = true)
    }

    /**
     * Parses `SHA256SUMS.txt` and returns the lowercase 64-char hex digest for [assetName], if present.
     */
    internal fun parseExpectedSha256(sumsText: String, assetName: String): String? {
        for (rawLine in sumsText.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val parts = line.split(Regex("\\s+"), limit = 2)
            if (parts.size < 2) continue
            val hash = parts[0].lowercase(Locale.US)
            val fileToken = parts[1].trim().removePrefix("*")
            if (hash.length == 64 && hash.all { it in '0'..'9' || it in 'a'..'f' }) {
                if (fileToken == assetName || fileToken.endsWith("/$assetName")) {
                    return hash
                }
            }
        }
        return null
    }

    /**
     * Downloads, verifies SHA-256, extracts, and validates a NeoticaOS firmware tarball into a
     * staging directory under `context.cacheDir` without touching live QEMU image files.
     */
    @Throws(IOException::class)
    fun downloadAndStage(
        context: Context,
        release: NeoticaReleaseInfo,
        isCancelled: () -> Boolean = { false },
        onProgress: (stage: String, percent: Int?) -> Unit
    ): StagedNeoticaOta {
        val stageDir = File(context.cacheDir, "neotica-ota-stage")
        stageDir.deleteRecursively()
        if (!stageDir.mkdirs() && !stageDir.isDirectory) {
            throw IOException("Could not create OTA staging directory.")
        }

        try {
            val userAgent = "MiniDroid/${BuildConfig.VERSION_NAME}"
            val tarFile = File(stageDir, release.assetName)

            onProgress("Connecting to GitHub Releases...", null)
            val actualSha256 = downloadFileWithSha256(
                urlStr = release.downloadUrl,
                destFile = tarFile,
                expectedSizeBytes = release.assetSizeBytes,
                userAgent = userAgent,
                isCancelled = isCancelled,
                onDownloadProgress = { downloaded, total ->
                    val dlMb = downloaded / (1024.0 * 1024.0)
                    if (total > 0L) {
                        val totalMb = total / (1024.0 * 1024.0)
                        val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                        onProgress(
                            String.format(Locale.US, "Downloading %s (%.1f / %.1f MB)...", release.displayVersion, dlMb, totalMb),
                            pct
                        )
                    } else {
                        onProgress(
                            String.format(Locale.US, "Downloading %s (%.1f MB)...", release.displayVersion, dlMb),
                            null
                        )
                    }
                }
            )

            if (isCancelled()) throw OtaCancelledException()

            if (release.sha256SumsUrl != null) {
                onProgress("Verifying SHA-256 checksum...", null)
                val sumsText = httpGetText(release.sha256SumsUrl, userAgent, accept = "text/plain")
                val expectedSha = parseExpectedSha256(sumsText, release.assetName)
                if (expectedSha != null && expectedSha != actualSha256) {
                    throw IOException("SHA-256 checksum mismatch (expected ${expectedSha.take(12)}..., got ${actualSha256.take(12)}...).")
                }
            }

            if (isCancelled()) throw OtaCancelledException()

            onProgress("Extracting firmware images...", null)
            val extractDir = File(stageDir, "extracted").apply { mkdirs() }
            val extracted = extractTarGz(tarFile, TARGET_FILES, extractDir, isCancelled)
            // Free archive space immediately after extraction
            tarFile.delete()

            val kernel = extracted["kernel-qemu"]?.takeIf { it.length() > 0L }
                ?: throw IOException("Firmware archive is missing kernel-qemu.")
            val ramdisk = extracted["ramdisk.img"]?.takeIf { it.length() > 0L }
                ?: throw IOException("Firmware archive is missing ramdisk.img.")
            val system = extracted["system.img"]?.takeIf { it.length() > 0L }
                ?: throw IOException("Firmware archive is missing system.img.")
            val userdata = extracted["userdata.img"]?.takeIf { it.length() > 0L }
            val buildProp = extracted["build.prop"]

            onProgress("Validating firmware integrity...", null)
            if (!isExt4Image(system) && system.length() % YAFFS2_PAGE_WITH_OOB != 0L) {
                throw IOException("Invalid system.img alignment (${system.length()} bytes is not a multiple of $YAFFS2_PAGE_WITH_OOB).")
            }
            if (buildProp != null && buildProp.exists()) {
                val propText = buildProp.readText()
                if (!propText.contains("ro.neotica.os=NeoticaOS")) {
                    throw IOException("Firmware build.prop failed NeoticaOS verification.")
                }
            }

            val fingerprint = "${NeoticaReleaseUtils.OTA_PREFIX}${release.tagName}:${actualSha256.take(16)}"
            return StagedNeoticaOta(
                stageDir = stageDir,
                kernel = kernel,
                ramdisk = ramdisk,
                system = system,
                userdata = userdata,
                release = release,
                fingerprint = fingerprint
            )
        } catch (e: Exception) {
            stageDir.deleteRecursively()
            throw e
        }
    }

    /**
     * Atomically installs a previously verified [StagedNeoticaOta] into `ImageInstaller.imagesDir`.
     * Call ONLY after stopping QEMU so image files are not open.
     * Preserves `userdata.img` and `sdcard.img`; clears `cache.img` for clean Dalvik rebuild.
     */
    @Throws(IOException::class)
    fun applyStagedUpdate(context: Context, staged: StagedNeoticaOta) {
        try {
            replaceFileAtomically(staged.kernel, ImageInstaller.kernelFile(context))
            replaceFileAtomically(staged.ramdisk, ImageInstaller.ramdiskFile(context))
            replaceFileAtomically(staged.system, ImageInstaller.systemFile(context))
            if (staged.userdata != null && staged.userdata.exists() && staged.userdata.length() > 0L) {
                replaceFileAtomically(staged.userdata, ImageInstaller.userdataOtaBaseFile(context))
            }
            ImageInstaller.cacheFile(context).takeIf { it.exists() }?.delete()
            ImageInstaller.romVersionFile(context).writeText(GuestProfile.romVersion.toString())
            ImageInstaller.romFingerprintFile(context).writeText(staged.fingerprint)
        } finally {
            staged.stageDir.deleteRecursively()
        }
    }

    private fun replaceFileAtomically(source: File, target: File) {
        val parent = target.parentFile ?: throw IOException("Target has no parent directory: $target")
        parent.mkdirs()
        val tmp = File(parent, "${target.name}.ota.tmp")
        if (tmp.exists()) tmp.delete()
        source.copyTo(tmp, overwrite = true)
        if (!tmp.renameTo(target)) {
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }
    }

    private fun isExt4Image(file: File): Boolean {
        if (file.length() < 1024L + 58L) return false
        return try {
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(1024L + 56L)
                val b0 = raf.read()
                val b1 = raf.read()
                b0 == 0x53 && b1 == 0xEF
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun openFollowingRedirects(
        initialUrl: String,
        userAgent: String,
        accept: String?
    ): HttpURLConnection {
        var currentUrl = initialUrl
        val initialHost = URL(initialUrl).host
        for (hop in 0..MAX_REDIRECTS) {
            val url = URL(currentUrl)
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", userAgent)
                if (accept != null && url.host == initialHost) {
                    setRequestProperty("Accept", accept)
                }
            }
            val code = conn.responseCode
            if (code in setOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) {
                    throw IOException("HTTP $code redirect missing Location header.")
                }
                currentUrl = URL(url, loc).toString()
                continue
            }
            return conn
        }
        throw IOException("Too many HTTP redirects.")
    }

    private fun httpGetText(urlStr: String, userAgent: String, accept: String?): String {
        val conn = openFollowingRedirects(urlStr, userAgent, accept)
        try {
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                throw IOException("HTTP $code from ${conn.url.host}")
            }
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadFileWithSha256(
        urlStr: String,
        destFile: File,
        expectedSizeBytes: Long,
        userAgent: String,
        isCancelled: () -> Boolean,
        onDownloadProgress: (downloaded: Long, total: Long) -> Unit
    ): String {
        val conn = openFollowingRedirects(urlStr, userAgent, accept = null)
        try {
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                throw IOException("Download failed with HTTP $code")
            }
            val headerLen = conn.contentLengthLong
            val total = when {
                headerLen > 0L -> headerLen
                expectedSizeBytes > 0L -> expectedSizeBytes
                else -> -1L
            }
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(64 * 1024)
            var downloaded = 0L
            var lastReported = 0L
            conn.inputStream.use { input ->
                FileOutputStream(destFile).use { output ->
                    while (true) {
                        if (isCancelled()) throw OtaCancelledException()
                        val read = input.read(buf)
                        if (read <= 0) break
                        output.write(buf, 0, read)
                        digest.update(buf, 0, read)
                        downloaded += read
                        if (downloaded - lastReported >= 256 * 1024 || (total > 0 && downloaded >= total)) {
                            lastReported = downloaded
                            onDownloadProgress(downloaded, total)
                        }
                    }
                }
            }
            onDownloadProgress(downloaded, total)
            return digest.digest().joinToString("") { "%02x".format(it) }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Pure-Kotlin POSIX ustar / GNU-longname / PAX `.tar.gz` extractor.
     * Only extracts regular files whose base filename is in [targetNames] directly into [destDir],
     * preventing any path traversal while needing zero third-party compression libraries.
     */
    @Throws(IOException::class)
    internal fun extractTarGz(
        tarGzFile: File,
        targetNames: Set<String>,
        destDir: File,
        isCancelled: () -> Boolean = { false }
    ): Map<String, File> {
        destDir.mkdirs()
        val extracted = mutableMapOf<String, File>()
        val header = ByteArray(512)
        val ioBuf = ByteArray(64 * 1024)

        var pendingLongName: String? = null
        var pendingPaxPath: String? = null
        var pendingPaxSize: Long? = null
        var globalPaxPath: String? = null

        GZIPInputStream(BufferedInputStream(FileInputStream(tarGzFile), 64 * 1024), 64 * 1024).use { tarIn ->
            while (true) {
                if (isCancelled()) throw OtaCancelledException()
                val headerRead = readFullyOrEof(tarIn, header)
                if (headerRead == 0) break
                if (headerRead < 512) {
                    throw EOFException("Truncated tar header ($headerRead bytes)")
                }
                if (isAllZero(header)) {
                    // End-of-archive marker (two 512-byte zero blocks)
                    break
                }

                val typeFlag = header[156].toInt() and 0xFF
                val headerSize = parseTarSize(header, 124, 12)
                val entrySize = pendingPaxSize ?: headerSize
                val rawName = parseTarPath(header)
                val effectivePath = pendingPaxPath ?: pendingLongName ?: globalPaxPath ?: rawName
                pendingLongName = null
                pendingPaxPath = null
                pendingPaxSize = null

                when (typeFlag) {
                    'L'.code -> {
                        // GNU long filename header
                        val data = readExactBytes(tarIn, entrySize.toInt())
                        pendingLongName = String(data, Charsets.UTF_8).trimEnd('\u0000')
                    }
                    'x'.code, 'g'.code -> {
                        // PAX extended header
                        val data = readExactBytes(tarIn, entrySize.toInt())
                        val pax = parsePaxRecords(String(data, Charsets.UTF_8))
                        if (typeFlag == 'x'.code) {
                            pax["path"]?.let { pendingPaxPath = it }
                            pax["size"]?.toLongOrNull()?.let { pendingPaxSize = it }
                        } else {
                            pax["path"]?.let { globalPaxPath = it }
                        }
                    }
                    0, '0'.code -> {
                        val baseName = effectivePath.trimEnd('/').substringAfterLast('/')
                        if (baseName in targetNames) {
                            val outFile = File(destDir, baseName)
                            FileOutputStream(outFile).use { out ->
                                var remaining = entrySize
                                while (remaining > 0L) {
                                    if (isCancelled()) throw OtaCancelledException()
                                    val toRead = minOf(remaining, ioBuf.size.toLong()).toInt()
                                    val n = tarIn.read(ioBuf, 0, toRead)
                                    if (n < 0) throw EOFException("Unexpected EOF extracting $baseName")
                                    out.write(ioBuf, 0, n)
                                    remaining -= n
                                }
                            }
                            extracted[baseName] = outFile
                        } else {
                            skipExact(tarIn, entrySize, ioBuf)
                        }
                    }
                    else -> {
                        skipExact(tarIn, entrySize, ioBuf)
                    }
                }

                val pad = ((512L - (entrySize % 512L)) % 512L)
                if (pad > 0L) {
                    skipExact(tarIn, pad, ioBuf)
                }
            }
        }
        return extracted
    }

    private fun readFullyOrEof(input: InputStream, dst: ByteArray): Int {
        var total = 0
        while (total < dst.size) {
            val n = input.read(dst, total, dst.size - total)
            if (n < 0) return total
            total += n
        }
        return total
    }

    private fun readExactBytes(input: InputStream, count: Int): ByteArray {
        val out = ByteArrayOutputStream(count.coerceAtLeast(0))
        val buf = ByteArray(minOf(count.coerceAtLeast(1), 8192))
        var remaining = count
        while (remaining > 0) {
            val n = input.read(buf, 0, minOf(remaining, buf.size))
            if (n < 0) throw EOFException("Unexpected EOF in tar metadata entry")
            out.write(buf, 0, n)
            remaining -= n
        }
        return out.toByteArray()
    }

    private fun skipExact(input: InputStream, count: Long, scratch: ByteArray) {
        var remaining = count
        while (remaining > 0L) {
            val toRead = minOf(remaining, scratch.size.toLong()).toInt()
            val n = input.read(scratch, 0, toRead)
            if (n < 0) throw EOFException("Unexpected EOF skipping tar entry")
            remaining -= n
        }
    }

    private fun isAllZero(block: ByteArray): Boolean {
        for (b in block) {
            if (b.toInt() != 0) return false
        }
        return true
    }

    private fun readNullTerminatedAscii(buf: ByteArray, offset: Int, maxLen: Int): String {
        var end = offset
        val limit = offset + maxLen
        while (end < limit && buf[end].toInt() != 0) {
            end++
        }
        return String(buf, offset, end - offset, Charsets.UTF_8)
    }

    private fun parseTarPath(header: ByteArray): String {
        val name = readNullTerminatedAscii(header, 0, 100)
        val magic = readNullTerminatedAscii(header, 257, 6)
        if (magic.startsWith("ustar")) {
            val prefix = readNullTerminatedAscii(header, 345, 155)
            if (prefix.isNotEmpty()) {
                return "$prefix/$name"
            }
        }
        return name
    }

    private fun parseTarSize(header: ByteArray, offset: Int, length: Int): Long {
        val first = header[offset].toInt() and 0xFF
        if ((first and 0x80) != 0) {
            // GNU base-256 binary size encoding
            var value = (first and 0x7F).toLong()
            for (i in 1 until length) {
                value = (value shl 8) or (header[offset + i].toInt() and 0xFF).toLong()
            }
            return value
        }
        val str = readNullTerminatedAscii(header, offset, length).trim()
        if (str.isEmpty()) return 0L
        return str.toLong(8)
    }

    private fun parsePaxRecords(text: String): Map<String, String> {
        val result = mutableMapOf<String, String>()
        var idx = 0
        while (idx < text.length) {
            val spaceIdx = text.indexOf(' ', idx)
            if (spaceIdx <= idx) break
            val recLen = text.substring(idx, spaceIdx).toIntOrNull() ?: break
            if (recLen <= 0 || idx + recLen > text.length) break
            val body = text.substring(spaceIdx + 1, idx + recLen).trimEnd('\n')
            val eqIdx = body.indexOf('=')
            if (eqIdx > 0) {
                result[body.substring(0, eqIdx)] = body.substring(eqIdx + 1)
            }
            idx += recLen
        }
        return result
    }
}
