package id.neotica.minidroid

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Pure-Kotlin RFB 3.8 (VNC) client tailored for local QEMU (-vnc 127.0.0.1:1).
 * Streams native 16-bit little-endian RGB565 pixels directly into a framebuffer byte array
 * (matching Goldfish's native framebuffer and Android's Bitmap.Config.RGB_565 with zero
 * per-pixel conversion) and sends absolute touch pointer events + X11 keysyms back to
 * Goldfish on a dedicated single-threaded non-blocking writer executor.
 */
class VncClient(
    private val host: String = "127.0.0.1",
    private val port: Int = EmulatorService.VNC_PORT,
    private val onConnected: (width: Int, height: Int) -> Unit,
    private val onFrame: (rgb565Bytes: ByteArray, width: Int, height: Int) -> Unit,
    private val onDisconnected: (String) -> Unit
) {
    @Volatile
    private var running = false
    private var socket: Socket? = null
    private var out: DataOutputStream? = null
    private val writeLock = Any()
    private var writer: ScheduledExecutorService? = null

    @Volatile
    var fbWidth: Int = 320
        private set

    @Volatile
    var fbHeight: Int = 480
        private set

    fun start() {
        if (running) return
        running = true
        writer = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "MiniDroidVncWriter").apply { isDaemon = true }
        }
        thread(name = "MiniDroidVnc", isDaemon = true) {
            runLoop()
        }
    }

    fun stop() {
        running = false
        writer?.shutdownNow()
        writer = null
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
    }

    fun sendPointer(x: Int, y: Int, pressed: Boolean) {
        val cx = x.coerceIn(0, (fbWidth - 1).coerceAtLeast(0))
        val cy = y.coerceIn(0, (fbHeight - 1).coerceAtLeast(0))
        val mask = if (pressed) 1 else 0
        val exec = writer ?: return
        try {
            exec.execute {
                writePointerNow(cx, cy, mask)
            }
        } catch (_: Exception) {
        }
    }

    fun sendKey(keysym: Int, down: Boolean) {
        val exec = writer ?: return
        try {
            exec.execute {
                writeKeyNow(keysym, down)
            }
        } catch (_: Exception) {
        }
    }

    fun tapKey(keysym: Int) {
        holdKey(keysym, 45L)
    }

    fun holdKey(keysym: Int, holdMs: Long = 750L) {
        val exec = writer ?: return
        try {
            exec.execute { writeKeyNow(keysym, true) }
            exec.schedule({ writeKeyNow(keysym, false) }, holdMs, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
        }
    }

    private fun writePointerNow(cx: Int, cy: Int, mask: Int) {
        synchronized(writeLock) {
            val o = out ?: return
            try {
                o.writeByte(5) // PointerEvent
                o.writeByte(mask)
                o.writeShort(cx)
                o.writeShort(cy)
                o.flush()
            } catch (_: Exception) {
            }
        }
    }

    private fun writeKeyNow(keysym: Int, down: Boolean) {
        synchronized(writeLock) {
            val o = out ?: return
            try {
                o.writeByte(4) // KeyEvent
                o.writeByte(if (down) 1 else 0)
                o.writeShort(0) // padding
                o.writeInt(keysym)
                o.flush()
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
                    try {
                        Thread.sleep(600)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            } finally {
                synchronized(writeLock) { out = null }
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
                socket = null
            }
        }
    }

    private fun connectAndStream() {
        val sock = Socket()
        sock.connect(InetSocketAddress(host, port), 2000)
        sock.tcpNoDelay = true
        sock.soTimeout = 10_000
        socket = sock

        val input = DataInputStream(BufferedInputStream(sock.getInputStream(), 256 * 1024))
        val output = DataOutputStream(BufferedOutputStream(sock.getOutputStream(), 16 * 1024))

        // 1. ProtocolVersion handshake
        val ver = ByteArray(12)
        input.readFully(ver)
        output.write("RFB 003.008\n".toByteArray(Charsets.US_ASCII))
        output.flush()

        // 2. Security handshake (SecurityType 1 = None)
        val numSec = input.readUnsignedByte()
        if (numSec == 0) {
            val reasonLen = input.readInt()
            val reason = ByteArray(reasonLen).also { input.readFully(it) }
            throw IOException("VNC rejected: ${String(reason)}")
        }
        val secTypes = ByteArray(numSec).also { input.readFully(it) }
        if (!secTypes.contains(1.toByte())) {
            throw IOException("VNC server did not offer None auth")
        }
        output.writeByte(1)
        output.flush()
        val secResult = input.readInt()
        if (secResult != 0) {
            throw IOException("VNC auth failed: $secResult")
        }

        // 3. ClientInit (shared = 1)
        output.writeByte(1)
        output.flush()

        // 4. ServerInit
        val w = input.readUnsignedShort()
        val h = input.readUnsignedShort()
        val pfSkip = ByteArray(16)
        input.readFully(pfSkip)
        val nameLen = input.readInt()
        if (nameLen > 0) {
            val nameBuf = ByteArray(nameLen)
            input.readFully(nameBuf)
        }

        fbWidth = w
        fbHeight = h
        val fbBytes = ByteArray(w * h * 2)
        var rawBuf = ByteArray(w * h * 2)

        // 5. SetPixelFormat: 16bpp, little-endian RGB565 (native Goldfish & Android RGB_565 layout)
        synchronized(writeLock) {
            output.writeByte(0) // SetPixelFormat
            output.writeByte(0)
            output.writeShort(0)
            output.writeByte(16)   // bits-per-pixel
            output.writeByte(16)   // depth
            output.writeByte(0)    // big-endian = false
            output.writeByte(1)    // true-colour = true
            output.writeShort(31)  // red-max (5 bits)
            output.writeShort(63)  // green-max (6 bits)
            output.writeShort(31)  // blue-max (5 bits)
            output.writeByte(11)   // red-shift
            output.writeByte(5)    // green-shift
            output.writeByte(0)    // blue-shift
            output.writeByte(0)
            output.writeShort(0)

            // 6. SetEncodings: Raw (0), CopyRect (1)
            output.writeByte(2)
            output.writeByte(0)
            output.writeShort(2)
            output.writeInt(0)
            output.writeInt(1)
            output.flush()
            out = output
        }

        onConnected(w, h)
        sock.soTimeout = 0 // Do not time out while screen is idle between frames
        requestUpdate(incremental = false, w = w, h = h)

        val dstStride = w * 2
        while (running) {
            val msgType = input.readUnsignedByte()
            when (msgType) {
                0 -> { // FramebufferUpdate
                    input.readUnsignedByte() // padding
                    val numRects = input.readUnsignedShort()
                    for (i in 0 until numRects) {
                        val rx = input.readUnsignedShort()
                        val ry = input.readUnsignedShort()
                        val rw = input.readUnsignedShort()
                        val rh = input.readUnsignedShort()
                        val enc = input.readInt()
                        when (enc) {
                            0 -> { // Raw (little-endian RGB565, 2 bytes/pixel)
                                val rowBytes = rw * 2
                                val bytesNeeded = rh * rowBytes
                                if (rx == 0 && rw == w && ry >= 0 && ry + rh <= h) {
                                    input.readFully(fbBytes, ry * dstStride, bytesNeeded)
                                } else {
                                    if (rawBuf.size < bytesNeeded) {
                                        rawBuf = ByteArray(bytesNeeded)
                                    }
                                    input.readFully(rawBuf, 0, bytesNeeded)
                                    val copyCols = minOf(rw, w - rx).coerceAtLeast(0)
                                    val copyBytes = copyCols * 2
                                    if (copyBytes > 0) {
                                        for (row in 0 until rh) {
                                            val dy = ry + row
                                            if (dy in 0 until h) {
                                                System.arraycopy(
                                                    rawBuf,
                                                    row * rowBytes,
                                                    fbBytes,
                                                    dy * dstStride + rx * 2,
                                                    copyBytes
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            1 -> { // CopyRect
                                val sx = input.readUnsignedShort()
                                val sy = input.readUnsignedShort()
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
                                            System.arraycopy(
                                                fbBytes,
                                                sRow * dstStride + sx * 2,
                                                rawBuf,
                                                row * rowBytes,
                                                copyBytes
                                            )
                                        }
                                    }
                                    for (row in 0 until rh) {
                                        val dRow = ry + row
                                        if (dRow in 0 until h) {
                                            System.arraycopy(
                                                rawBuf,
                                                row * rowBytes,
                                                fbBytes,
                                                dRow * dstStride + rx * 2,
                                                copyBytes
                                            )
                                        }
                                    }
                                }
                            }
                            else -> throw IOException("Unsupported VNC encoding: $enc")
                        }
                    }
                    if (numRects > 0) {
                        onFrame(fbBytes, w, h)
                    }
                    requestUpdate(incremental = true, w = w, h = h)
                }
                1 -> { // SetColourMapEntries
                    input.readUnsignedByte()
                    input.readUnsignedShort()
                    val count = input.readUnsignedShort()
                    input.skipBytes(count * 6)
                }
                2 -> { // Bell
                }
                3 -> { // ServerCutText
                    input.skipBytes(3)
                    val len = input.readInt()
                    if (len > 0) {
                        val skip = ByteArray(len)
                        input.readFully(skip)
                    }
                }
                else -> throw IOException("Unknown RFB message type: $msgType")
            }
        }
    }

    private fun requestUpdate(incremental: Boolean, w: Int, h: Int) {
        synchronized(writeLock) {
            val o = out ?: return
            o.writeByte(3) // FramebufferUpdateRequest
            o.writeByte(if (incremental) 1 else 0)
            o.writeShort(0)
            o.writeShort(0)
            o.writeShort(w)
            o.writeShort(h)
            o.flush()
        }
    }
}
