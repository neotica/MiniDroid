@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package id.neotica.minidroid.core

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.create
import platform.posix.memcpy

/**
 * Zero-copy / single-memcpy bridges between Kotlin/Native ByteArray and Foundation NSData (Swift Data)
 * so SwiftUI can blit VNC frames, stream AVAudioEngine PCM, and push APKs without per-byte ObjC boxing.
 */
object MacosBridge {
    private var rgbaScratch = ByteArray(0)

    fun byteArrayToNSData(bytes: ByteArray, length: Int = bytes.size): NSData {
        val len = length.coerceIn(0, bytes.size)
        if (len == 0) return NSData()
        return bytes.usePinned { pinned ->
            NSData.create(bytes = pinned.addressOf(0), length = len.convert())
        }
    }

    fun nsDataToByteArray(data: NSData): ByteArray {
        val len = data.length.toInt()
        if (len <= 0) return ByteArray(0)
        val out = ByteArray(len)
        val src = data.bytes ?: return ByteArray(0)
        out.usePinned { pinned ->
            memcpy(pinned.addressOf(0), src, len.convert())
        }
        return out
    }

    /**
     * Converts native little-endian RGB565 framebuffer bytes to RGBA8888 NSData (Swift Data)
     * suitable for direct CGDataProvider -> CGImage rendering in SwiftUI.
     */
    fun rgb565ToRgbaNSData(rgb565Le: ByteArray, width: Int, height: Int): NSData {
        val pixels = width * height
        val needed = pixels * 4
        if (needed <= 0) return NSData()
        if (rgbaScratch.size < needed) {
            rgbaScratch = ByteArray(needed)
        }
        Rgb565Converter.convertToRgba8888(rgb565Le, rgbaScratch, pixels)
        return rgbaScratch.usePinned { pinned ->
            NSData.create(bytes = pinned.addressOf(0), length = needed.convert())
        }
    }
}
