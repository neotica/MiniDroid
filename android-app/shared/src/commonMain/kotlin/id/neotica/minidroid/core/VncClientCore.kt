package id.neotica.minidroid.core

import id.neotica.minidroid.core.platform.PlatformIoException
import id.neotica.minidroid.core.platform.PlatformLock
import id.neotica.minidroid.core.platform.PlatformScheduler
import id.neotica.minidroid.core.platform.PlatformSocket
import id.neotica.minidroid.core.platform.sleepMs
import id.neotica.minidroid.core.platform.startBackgroundThread
import id.neotica.minidroid.core.platform.withLock
import kotlin.concurrent.Volatile

/**
 * Pure-Kotlin RFB 3.8 (VNC) client shared across Android and macOS Desktop.
 * Streams native 16-bit little-endian RGB565 pixels directly into a framebuffer ByteArray
 * and sends absolute pointer + X11 keysym events on a dedicated non-blocking serial scheduler.
 */
class VncClientCore(
    private val host: String = "127.0.0.1",
    private val port: Int,
    private val onConnected: (width: Int, height: Int) -> Unit,
    private val onFrame: (rgb565Bytes: ByteArray, width: Int, height: Int) -> Unit,
    private val onDisconnected: (String) -> Unit
) {
    @Volatile
    private var running = false

    @Volatile
    private var activeSocket: PlatformSocket? = null
    private val writeLock = PlatformLock()
    private var writer: PlatformScheduler? = null

    @Volatile
    var fbWidth: Int = 320
        private set

    @Volatile
    var fbHeight: Int = 480
        private set

    fun start() {
        if (running) return
        running = true
        writer = PlatformScheduler("MiniDroidVncWriter")
        startBackgroundThread("MiniDroidVnc") {
            runLoop()
        }
    }

    fun stop() {
        running = false
        writer?.shutdown()
        writer = null
        activeSocket?.close()
        activeSocket = null
    }

    fun sendPointer(x: Int, y: Int, pressed: Boolean) {
        val cx = x.coerceIn(0, (fbWidth - 1).coerceAtLeast(0))
        val cy = y.coerceIn(0, (fbHeight - 1).coerceAtLeast(0))
        val mask = if (pressed) 1 else 0
        writer?.execute { writePointerNow(cx, cy, mask) }
    }

    fun sendKey(keysym: Int, down: Boolean) {
        writer?.execute { writeKeyNow(keysym, down) }
    }

    fun tapKey(keysym: Int) {
        holdKey(keysym, 45L)
    }

    fun holdKey(keysym: Int, holdMs: Long = 750L) {
        val exec = writer ?: return
        exec.execute { writeKeyNow(keysym, true) }
        exec.scheduleOnce(holdMs) { writeKeyNow(keysym, false) }
    }

    private fun writePointerNow(cx: Int, cy: Int, mask: Int) {
        val pkt = ByteArray(6)
        pkt[0] = 5
        pkt[1] = mask.toByte()
        ByteUtils.putBeShort(pkt, 2, cx)
        ByteUtils.putBeShort(pkt, 4, cy)
        writeLock.withLock {
            val s = activeSocket ?: return
            try {
                s.write(pkt)
                s.flush()
            } catch (_: Exception) {
            }
        }
    }

    private fun writeKeyNow(keysym: Int, down: Boolean) {
        val pkt = ByteArray(8)
        pkt[0] = 4
        pkt[1] = if (down) 1 else 0
        ByteUtils.putBeShort(pkt, 2, 0)
        ByteUtils.putBeInt(pkt, 4, keysym)
        writeLock.withLock {
            val s = activeSocket ?: return
            try {
                s.write(pkt)
                s.flush()
            } catch (_: Exception) {
            }
        }
    }

    private fun runLoop() {
        while (running) {
            try {
                connectAndStream()
            } catch (e: Exception) {
                if (running) {
                    onDisconnected(e.message ?: "Reconnecting...")
                    sleepMs(600L)
                }
            } finally {
                val old = writeLock.withLock {
                    val s = activeSocket
                    activeSocket = null
                    s
                }
                old?.close()
            }
        }
    }

    private fun connectAndStream() {
        val sock = PlatformSocket.connect(host, port, 2000)
        sock.setTcpNoDelay(true)
        sock.setReadTimeoutMs(10_000)

        val tmp4 = ByteArray(4)
        fun readU8(): Int {
            sock.readFully(tmp4, 0, 1)
            return tmp4[0].toInt() and 0xFF
        }
        fun readU16(): Int {
            sock.readFully(tmp4, 0, 2)
            return ByteUtils.getBeShort(tmp4, 0)
        }
        fun readI32(): Int {
            sock.readFully(tmp4, 0, 4)
            return ByteUtils.getBeInt(tmp4, 0)
        }
        fun skipFully(count: Int) {
            var rem = count
            val scratch = ByteArray(minOf(count.coerceAtLeast(1), 4096))
            while (rem > 0) {
                val n = minOf(rem, scratch.size)
                sock.readFully(scratch, 0, n)
                rem -= n
            }
        }

        try {
            // 1. ProtocolVersion handshake
            val ver = ByteArray(12)
            sock.readFully(ver, 0, 12)
            sock.write(ByteUtils.asciiToBytes("RFB 003.008\n"))
            sock.flush()

            // 2. Security handshake (SecurityType 1 = None)
            val numSec = readU8()
            if (numSec == 0) {
                val reasonLen = readI32()
                val reason = ByteArray(reasonLen).also { sock.readFully(it, 0, reasonLen) }
                throw PlatformIoException("VNC rejected: ${ByteUtils.bytesToLatin1(reason)}")
            }
            val secTypes = ByteArray(numSec).also { sock.readFully(it, 0, numSec) }
            if (!secTypes.contains(1.toByte())) {
                throw PlatformIoException("VNC server did not offer None auth")
            }
            sock.write(byteArrayOf(1))
            sock.flush()
            val secResult = readI32()
            if (secResult != 0) {
                throw PlatformIoException("VNC auth failed: $secResult")
            }

            // 3. ClientInit (shared = 1)
            sock.write(byteArrayOf(1))
            sock.flush()

            // 4. ServerInit
            val w = readU16()
            val h = readU16()
            skipFully(16) // server pixel format
            val nameLen = readI32()
            if (nameLen > 0) {
                skipFully(nameLen)
            }

            fbWidth = w
            fbHeight = h
            val fbBytes = ByteArray(w * h * 2)
            var rawBuf = ByteArray(w * h * 2)

            // 5. SetPixelFormat (16bpp LE RGB565) + 6. SetEncodings (Raw=0, CopyRect=1)
            val initPkt = ByteArray(20 + 12)
            initPkt[0] = 0 // SetPixelFormat
            initPkt[4] = 16 // bits-per-pixel
            initPkt[5] = 16 // depth
            initPkt[6] = 0  // big-endian = false
            initPkt[7] = 1  // true-colour = true
            ByteUtils.putBeShort(initPkt, 8, 31)  // red-max
            ByteUtils.putBeShort(initPkt, 10, 63) // green-max
            ByteUtils.putBeShort(initPkt, 12, 31) // blue-max
            initPkt[14] = 11 // red-shift
            initPkt[15] = 5  // green-shift
            initPkt[16] = 0  // blue-shift

            initPkt[20] = 2 // SetEncodings
            ByteUtils.putBeShort(initPkt, 22, 2)
            ByteUtils.putBeInt(initPkt, 24, 0) // Raw
            ByteUtils.putBeInt(initPkt, 28, 1) // CopyRect

            writeLock.withLock {
                sock.write(initPkt)
                sock.flush()
                activeSocket = sock
            }

            onConnected(w, h)
            sock.setReadTimeoutMs(0) // Do not time out while screen is idle between frames
            requestUpdate(incremental = false, w = w, h = h)

            val dstStride = w * 2
            val rectHdr = ByteArray(12)
            while (running) {
                when (val msgType = readU8()) {
                    0 -> { // FramebufferUpdate
                        readU8() // padding
                        val numRects = readU16()
                        for (i in 0 until numRects) {
                            sock.readFully(rectHdr, 0, 12)
                            val rx = ByteUtils.getBeShort(rectHdr, 0)
                            val ry = ByteUtils.getBeShort(rectHdr, 2)
                            val rw = ByteUtils.getBeShort(rectHdr, 4)
                            val rh = ByteUtils.getBeShort(rectHdr, 6)
                            val enc = ByteUtils.getBeInt(rectHdr, 8)
                            when (enc) {
                                0 -> { // Raw (little-endian RGB565, 2 bytes/pixel)
                                    val rowBytes = rw * 2
                                    val bytesNeeded = rh * rowBytes
                                    if (rx == 0 && rw == w && ry >= 0 && ry + rh <= h) {
                                        sock.readFully(fbBytes, ry * dstStride, bytesNeeded)
                                    } else {
                                        if (rawBuf.size < bytesNeeded) {
                                            rawBuf = ByteArray(bytesNeeded)
                                        }
                                        sock.readFully(rawBuf, 0, bytesNeeded)
                                        val copyCols = minOf(rw, w - rx).coerceAtLeast(0)
                                        val copyBytes = copyCols * 2
                                        if (copyBytes > 0) {
                                            for (row in 0 until rh) {
                                                val dy = ry + row
                                                if (dy in 0 until h) {
                                                    val srcOff = row * rowBytes
                                                    rawBuf.copyInto(
                                                        fbBytes,
                                                        destinationOffset = dy * dstStride + rx * 2,
                                                        startIndex = srcOff,
                                                        endIndex = srcOff + copyBytes
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                                1 -> { // CopyRect
                                    val sx = readU16()
                                    val sy = readU16()
                                    val rowBytes = rw * 2
                                    val bytesNeeded = rh * rowBytes
                                    if (rawBuf.size < bytesNeeded) {
                                        rawBuf = ByteArray(bytesNeeded)
                                    }
                                    val srcCols = minOf(rw, w - sx).coerceAtLeast(0)
                                    val dstCols = minOf(rw, w - rx).coerceAtLeast(0)
                                    val copyBytes = minOf(srcCols, dstCols) * 2
                                    if (copyBytes > 0) {
                                        for (row in 0 until rh) {
                                            val sRow = sy + row
                                            if (sRow in 0 until h) {
                                                val srcOff = sRow * dstStride + sx * 2
                                                fbBytes.copyInto(
                                                    rawBuf,
                                                    destinationOffset = row * rowBytes,
                                                    startIndex = srcOff,
                                                    endIndex = srcOff + copyBytes
                                                )
                                            }
                                        }
                                        for (row in 0 until rh) {
                                            val dRow = ry + row
                                            if (dRow in 0 until h) {
                                                val srcOff = row * rowBytes
                                                rawBuf.copyInto(
                                                    fbBytes,
                                                    destinationOffset = dRow * dstStride + rx * 2,
                                                    startIndex = srcOff,
                                                    endIndex = srcOff + copyBytes
                                                )
                                            }
                                        }
                                    }
                                }
                                else -> throw PlatformIoException("Unsupported VNC encoding: $enc")
                            }
                        }
                        if (numRects > 0) {
                            onFrame(fbBytes, w, h)
                        }
                        requestUpdate(incremental = true, w = w, h = h)
                    }
                    1 -> { // SetColourMapEntries
                        readU8()
                        readU16()
                        val count = readU16()
                        skipFully(count * 6)
                    }
                    2 -> { // Bell
                    }
                    3 -> { // ServerCutText
                        skipFully(3)
                        val len = readI32()
                        if (len > 0) skipFully(len)
                    }
                    else -> throw PlatformIoException("Unknown RFB message type: $msgType")
                }
            }
        } catch (e: Exception) {
            sock.close()
            throw e
        }
    }

    private fun requestUpdate(incremental: Boolean, w: Int, h: Int) {
        val pkt = ByteArray(10)
        pkt[0] = 3 // FramebufferUpdateRequest
        pkt[1] = if (incremental) 1 else 0
        ByteUtils.putBeShort(pkt, 2, 0)
        ByteUtils.putBeShort(pkt, 4, 0)
        ByteUtils.putBeShort(pkt, 6, w)
        ByteUtils.putBeShort(pkt, 8, h)
        writeLock.withLock {
            val s = activeSocket ?: return
            s.write(pkt)
            s.flush()
        }
    }
}

/**
 * Fast 65536-entry LUT converter from native little-endian RGB565 to RGBA8888 (for macOS CGImage/Metal).
 */
object Rgb565Converter {
    private val rLut = ByteArray(65536)
    private val gLut = ByteArray(65536)
    private val bLut = ByteArray(65536)

    init {
        for (p in 0 until 65536) {
            val r5 = (p ushr 11) and 0x1F
            val g6 = (p ushr 5) and 0x3F
            val b5 = p and 0x1F
            rLut[p] = ((r5 shl 3) or (r5 ushr 2)).toByte()
            gLut[p] = ((g6 shl 2) or (g6 ushr 4)).toByte()
            bLut[p] = ((b5 shl 3) or (b5 ushr 2)).toByte()
        }
    }

    fun convertToRgba8888(rgb565Le: ByteArray, dstRgba: ByteArray, pixelCount: Int) {
        val n = minOf(pixelCount, rgb565Le.size / 2, dstRgba.size / 4)
        var s = 0
        var d = 0
        for (i in 0 until n) {
            val p = (rgb565Le[s].toInt() and 0xFF) or ((rgb565Le[s + 1].toInt() and 0xFF) shl 8)
            dstRgba[d] = rLut[p]
            dstRgba[d + 1] = gLut[p]
            dstRgba[d + 2] = bLut[p]
            dstRgba[d + 3] = 0xFF.toByte()
            s += 2
            d += 4
        }
    }
}
