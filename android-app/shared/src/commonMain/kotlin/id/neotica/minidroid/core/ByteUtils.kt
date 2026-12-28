package id.neotica.minidroid.core

import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Pure-Kotlin byte manipulation, ASCII/Latin-1 encoding, hex formatting, and growable byte buffer
 * utilities so protocol code runs identically across Android, JVM, and macOS Kotlin/Native.
 */
object ByteUtils {
    private const val HEX = "0123456789abcdef"

    fun hex2(value: Int): String {
        val v = value and 0xFF
        return charArrayOf(HEX[(v ushr 4) and 0xF], HEX[v and 0xF]).concatToString()
    }

    fun hex4(value: Int): String {
        val v = value and 0xFFFF
        return charArrayOf(
            HEX[(v ushr 12) and 0xF],
            HEX[(v ushr 8) and 0xF],
            HEX[(v ushr 4) and 0xF],
            HEX[v and 0xF]
        ).concatToString()
    }

    fun dec2(value: Int): String {
        val v = value.coerceIn(0, 99)
        return charArrayOf(('0'.code + v / 10).toChar(), ('0'.code + v % 10).toChar()).concatToString()
    }

    /**
     * Locale-independent fixed decimal formatting (e.g. formatFixed(8.495f, 4) -> "8.4950").
     */
    fun formatFixed(value: Float, decimals: Int): String {
        if (value.isNaN() || value.isInfinite()) return "0"
        var scale = 1L
        repeat(decimals) { scale *= 10L }
        val scaled = (value.toDouble() * scale).roundToLong()
        val neg = scaled < 0L
        val absVal = abs(scaled)
        val intPart = absVal / scale
        val fracPart = (absVal % scale).toString().padStart(decimals, '0')
        return buildString {
            if (neg) append('-')
            append(intPart)
            if (decimals > 0) {
                append('.')
                append(fracPart)
            }
        }
    }

    fun asciiToBytes(s: String): ByteArray = ByteArray(s.length) { i -> (s[i].code and 0x7F).toByte() }

    fun latin1ToBytes(s: String): ByteArray = ByteArray(s.length) { i -> (s[i].code and 0xFF).toByte() }

    fun bytesToLatin1(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): String {
        val chars = CharArray(length) { i -> (bytes[offset + i].toInt() and 0xFF).toChar() }
        return chars.concatToString()
    }

    fun putLeShort(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value and 0xFF).toByte()
        dst[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    fun putLeInt(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value and 0xFF).toByte()
        dst[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        dst[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        dst[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    fun getLeInt(src: ByteArray, offset: Int = 0): Int {
        return (src[offset].toInt() and 0xFF) or
            ((src[offset + 1].toInt() and 0xFF) shl 8) or
            ((src[offset + 2].toInt() and 0xFF) shl 16) or
            ((src[offset + 3].toInt() and 0xFF) shl 24)
    }

    fun putBeShort(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = ((value ushr 8) and 0xFF).toByte()
        dst[offset + 1] = (value and 0xFF).toByte()
    }

    fun putBeInt(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = ((value ushr 24) and 0xFF).toByte()
        dst[offset + 1] = ((value ushr 16) and 0xFF).toByte()
        dst[offset + 2] = ((value ushr 8) and 0xFF).toByte()
        dst[offset + 3] = (value and 0xFF).toByte()
    }

    fun getBeShort(src: ByteArray, offset: Int = 0): Int {
        return ((src[offset].toInt() and 0xFF) shl 8) or
            (src[offset + 1].toInt() and 0xFF)
    }

    fun getBeInt(src: ByteArray, offset: Int = 0): Int {
        return ((src[offset].toInt() and 0xFF) shl 24) or
            ((src[offset + 1].toInt() and 0xFF) shl 16) or
            ((src[offset + 2].toInt() and 0xFF) shl 8) or
            (src[offset + 3].toInt() and 0xFF)
    }
}

/**
 * Pure-Kotlin growable byte accumulator (replacement for java.io.ByteArrayOutputStream).
 */
class ResizableByteBuffer(initialCapacity: Int = 256) {
    private var data = ByteArray(initialCapacity.coerceAtLeast(16))
    var size: Int = 0
        private set

    fun write(src: ByteArray, offset: Int = 0, length: Int = src.size - offset) {
        if (length <= 0) return
        ensureCapacity(size + length)
        src.copyInto(data, destinationOffset = size, startIndex = offset, endIndex = offset + length)
        size += length
    }

    fun toByteArray(): ByteArray = data.copyOf(size)

    fun reset() {
        size = 0
    }

    private fun ensureCapacity(needed: Int) {
        if (needed <= data.size) return
        var newCap = data.size * 2
        while (newCap < needed) newCap *= 2
        data = data.copyOf(newCap)
    }
}
