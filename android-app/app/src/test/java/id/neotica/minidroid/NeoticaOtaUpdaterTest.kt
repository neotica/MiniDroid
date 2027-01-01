package id.neotica.minidroid

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.GZIPOutputStream

class NeoticaOtaUpdaterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parseExpectedSha256MatchesStandardAndBinaryFormats() {
        val shaDonut = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        val shaFroyo = "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210"
        val sums = """
            $shaDonut  NeoticaOS-1.6-donut-firmware-0.6.0.tar.gz
            $shaFroyo *dist/NeoticaOS-2.2-froyo-firmware-0.3.0.tar.gz
        """.trimIndent()

        assertEquals(shaDonut, NeoticaOtaUpdater.parseExpectedSha256(sums, "NeoticaOS-1.6-donut-firmware-0.6.0.tar.gz"))
        assertEquals(shaFroyo, NeoticaOtaUpdater.parseExpectedSha256(sums, "NeoticaOS-2.2-froyo-firmware-0.3.0.tar.gz"))
        assertNull(NeoticaOtaUpdater.parseExpectedSha256(sums, "other.tar.gz"))
    }

    @Test
    fun extractTarGzExtractsSelectedFirmwareFilesAndIgnoresOthers() {
        val tarGz = tempFolder.newFile("NeoticaOS-1.6-donut-firmware-0.6.0.tar.gz")
        val kernelBytes = "FAKE-KERNEL-IMAGE".toByteArray()
        val systemBytes = ByteArray(2112 * 3) { (it % 251).toByte() }
        val buildPropBytes = "ro.neotica.os=NeoticaOS\nro.neotica.version=0.6.0\n".toByteArray()
        val extraBytes = "should-be-skipped".toByteArray()

        GZIPOutputStream(FileOutputStream(tarGz)).use { gz ->
            gz.write(makeTarDirHeader("NeoticaOS-1.6-donut-firmware-0.6.0"))
            gz.write(makeTarFileEntry("NeoticaOS-1.6-donut-firmware-0.6.0/MANIFEST.txt", extraBytes))
            gz.write(makeTarFileEntry("NeoticaOS-1.6-donut-firmware-0.6.0/kernel-qemu", kernelBytes))
            gz.write(makeTarFileEntry("NeoticaOS-1.6-donut-firmware-0.6.0/system.img", systemBytes))
            gz.write(makeTarFileEntry("NeoticaOS-1.6-donut-firmware-0.6.0/build.prop", buildPropBytes))
            // Two 512-byte zero blocks for EOF
            gz.write(ByteArray(1024))
        }

        val destDir = tempFolder.newFolder("extracted")
        val result = NeoticaOtaUpdater.extractTarGz(
            tarGzFile = tarGz,
            targetNames = setOf("kernel-qemu", "system.img", "build.prop"),
            destDir = destDir
        )

        assertEquals(setOf("kernel-qemu", "system.img", "build.prop"), result.keys)
        assertArrayEquals(kernelBytes, result["kernel-qemu"]!!.readBytes())
        assertArrayEquals(systemBytes, result["system.img"]!!.readBytes())
        assertArrayEquals(buildPropBytes, result["build.prop"]!!.readBytes())
        assertTrue(!File(destDir, "MANIFEST.txt").exists())
    }

    @Test
    fun extractTarGzHandlesGnuLongNameEntries() {
        val tarGz = tempFolder.newFile("longname.tar.gz")
        val ramdiskBytes = ByteArray(1025) { (it * 7).toByte() }
        val longPath = "very/deep/nested/directory/structure/that/exceeds/one/hundred/characters/in/total/length/prefix/ramdisk.img"
        assertTrue(longPath.length > 100)

        GZIPOutputStream(FileOutputStream(tarGz)).use { gz ->
            gz.write(makeGnuLongNameEntry(longPath))
            gz.write(makeTarFileEntry("truncated-name", ramdiskBytes))
            gz.write(ByteArray(1024))
        }

        val destDir = tempFolder.newFolder("extracted-long")
        val result = NeoticaOtaUpdater.extractTarGz(
            tarGzFile = tarGz,
            targetNames = setOf("ramdisk.img"),
            destDir = destDir
        )
        assertNotNull(result["ramdisk.img"])
        assertArrayEquals(ramdiskBytes, result["ramdisk.img"]!!.readBytes())
    }

    private fun makeTarDirHeader(name: String): ByteArray {
        val hdr = ByteArray(512)
        writeAscii(hdr, 0, name, 100)
        writeOctal(hdr, 100, 0b111101101L, 8) // 0755
        writeOctal(hdr, 124, 0L, 12)
        hdr[156] = '5'.code.toByte()
        writeAscii(hdr, 257, "ustar", 6)
        finalizeTarChecksum(hdr)
        return hdr
    }

    private fun makeGnuLongNameEntry(longName: String): ByteArray {
        val payload = (longName + "\u0000").toByteArray(Charsets.UTF_8)
        val hdr = ByteArray(512)
        writeAscii(hdr, 0, "././@LongLink", 100)
        writeOctal(hdr, 124, payload.size.toLong(), 12)
        hdr[156] = 'L'.code.toByte()
        writeAscii(hdr, 257, "ustar ", 6)
        finalizeTarChecksum(hdr)
        return concatWithPadding(hdr, payload)
    }

    private fun makeTarFileEntry(name: String, content: ByteArray): ByteArray {
        val hdr = ByteArray(512)
        writeAscii(hdr, 0, name, 100)
        writeOctal(hdr, 100, 0b110100100L, 8) // 0644
        writeOctal(hdr, 124, content.size.toLong(), 12)
        hdr[156] = '0'.code.toByte()
        writeAscii(hdr, 257, "ustar", 6)
        finalizeTarChecksum(hdr)
        return concatWithPadding(hdr, content)
    }

    private fun concatWithPadding(header: ByteArray, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(header)
        out.write(content)
        val pad = (512 - (content.size % 512)) % 512
        if (pad > 0) out.write(ByteArray(pad))
        return out.toByteArray()
    }

    private fun writeAscii(buf: ByteArray, offset: Int, text: String, maxLen: Int) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        System.arraycopy(bytes, 0, buf, offset, minOf(bytes.size, maxLen))
    }

    private fun writeOctal(buf: ByteArray, offset: Int, value: Long, width: Int) {
        val oct = java.lang.Long.toOctalString(value).padStart(width - 1, '0')
        writeAscii(buf, offset, oct, width - 1)
        buf[offset + width - 1] = 0
    }

    private fun finalizeTarChecksum(header: ByteArray) {
        for (i in 148 until 156) header[i] = ' '.code.toByte()
        var sum = 0
        for (b in header) sum += (b.toInt() and 0xFF)
        val oct = Integer.toOctalString(sum).padStart(6, '0')
        writeAscii(header, 148, oct, 6)
        header[154] = 0
        header[155] = ' '.code.toByte()
    }
}
