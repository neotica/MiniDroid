package id.neotica.minidroid.core.platform

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Calendar
import java.util.Date
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread

actual class PlatformLock actual constructor() {
    private val delegate = ReentrantLock()
    actual fun lock() = delegate.lock()
    actual fun unlock() = delegate.unlock()
}

actual fun currentTimeMillis(): Long = System.currentTimeMillis()

actual fun elapsedRealtimeMs(): Long = System.nanoTime() / 1_000_000L

actual fun currentNitzTimestamp(): NitzTime {
    val nowMs = System.currentTimeMillis()
    val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = nowMs }
    val localTz = TimeZone.getDefault()
    val offsetQuarters = localTz.getOffset(nowMs) / (15 * 60 * 1000)
    val dst = if (localTz.inDaylightTime(Date(nowMs))) 1 else 0
    return NitzTime(
        yearTwoDigits = utc.get(Calendar.YEAR) % 100,
        month = utc.get(Calendar.MONTH) + 1,
        day = utc.get(Calendar.DAY_OF_MONTH),
        hour = utc.get(Calendar.HOUR_OF_DAY),
        minute = utc.get(Calendar.MINUTE),
        second = utc.get(Calendar.SECOND),
        offsetQuarters = offsetQuarters,
        dst = dst,
        tzId = localTz.id
    )
}

actual fun startBackgroundThread(name: String, block: () -> Unit) {
    thread(name = name, isDaemon = true) { block() }
}

actual fun sleepMs(ms: Long) {
    try {
        Thread.sleep(ms)
    } catch (_: InterruptedException) {
    }
}

actual class PlatformTaskHandle(private val future: ScheduledFuture<*>?) {
    actual fun cancel() {
        future?.cancel(false)
    }
}

actual class PlatformScheduler actual constructor(name: String) {
    private val exec: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, name).apply { isDaemon = true }
    }

    actual fun execute(block: () -> Unit) {
        try {
            exec.execute(block)
        } catch (_: Exception) {
        }
    }

    actual fun scheduleOnce(delayMs: Long, block: () -> Unit): PlatformTaskHandle {
        return try {
            PlatformTaskHandle(exec.schedule(block, delayMs, TimeUnit.MILLISECONDS))
        } catch (_: Exception) {
            PlatformTaskHandle(null)
        }
    }

    actual fun scheduleFixedDelay(initialDelayMs: Long, periodMs: Long, block: () -> Unit): PlatformTaskHandle {
        return try {
            PlatformTaskHandle(exec.scheduleWithFixedDelay(block, initialDelayMs, periodMs, TimeUnit.MILLISECONDS))
        } catch (_: Exception) {
            PlatformTaskHandle(null)
        }
    }

    actual fun shutdown() {
        exec.shutdownNow()
    }
}

actual class PlatformSocket internal constructor(private val socket: Socket) {
    private val input = BufferedInputStream(socket.getInputStream(), 256 * 1024)
    private val output = BufferedOutputStream(socket.getOutputStream(), 16 * 1024)

    actual val isClosed: Boolean
        get() = socket.isClosed

    actual fun setTcpNoDelay(enabled: Boolean) {
        try {
            socket.tcpNoDelay = enabled
        } catch (_: Exception) {
        }
    }

    actual fun setReadTimeoutMs(timeoutMs: Int) {
        try {
            socket.soTimeout = timeoutMs
        } catch (_: Exception) {
        }
    }

    actual fun read(buf: ByteArray, offset: Int, length: Int): Int {
        return try {
            input.read(buf, offset, length)
        } catch (e: SocketTimeoutException) {
            throw PlatformSocketTimeoutException(e.message ?: "Read timed out")
        } catch (e: IOException) {
            throw PlatformIoException(e.message ?: "Socket read failed", e)
        }
    }

    actual fun readFully(buf: ByteArray, offset: Int, length: Int) {
        var done = 0
        while (done < length) {
            val n = read(buf, offset + done, length - done)
            if (n < 0) throw PlatformIoException("Unexpected EOF", EOFException())
            done += n
        }
    }

    actual fun write(buf: ByteArray, offset: Int, length: Int) {
        try {
            output.write(buf, offset, length)
        } catch (e: IOException) {
            throw PlatformIoException(e.message ?: "Socket write failed", e)
        }
    }

    actual fun flush() {
        try {
            output.flush()
        } catch (e: IOException) {
            throw PlatformIoException(e.message ?: "Socket flush failed", e)
        }
    }

    actual fun close() {
        try {
            socket.close()
        } catch (_: Exception) {
        }
    }

    actual companion object {
        actual fun connect(host: String, port: Int, timeoutMs: Int): PlatformSocket {
            val sock = Socket()
            try {
                sock.connect(InetSocketAddress(host, port), timeoutMs)
                return PlatformSocket(sock)
            } catch (e: SocketTimeoutException) {
                try {
                    sock.close()
                } catch (_: Exception) {
                }
                throw PlatformSocketTimeoutException(e.message ?: "Connect timed out")
            } catch (e: IOException) {
                try {
                    sock.close()
                } catch (_: Exception) {
                }
                throw PlatformIoException(e.message ?: "Connect failed", e)
            }
        }
    }
}

actual class PlatformServerSocket internal constructor(private val server: ServerSocket) {
    actual fun accept(): PlatformSocket {
        return try {
            PlatformSocket(server.accept())
        } catch (e: IOException) {
            throw PlatformIoException(e.message ?: "Accept failed", e)
        }
    }

    actual fun close() {
        try {
            server.close()
        } catch (_: Exception) {
        }
    }

    actual companion object {
        actual fun bindLoopback(port: Int, backlog: Int): PlatformServerSocket {
            return try {
                val ss = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), backlog)
                }
                PlatformServerSocket(ss)
            } catch (e: IOException) {
                throw PlatformIoException(e.message ?: "Bind failed on 127.0.0.1:$port", e)
            }
        }
    }
}

actual fun writeSparseFile(path: String, totalBytes: Long, chunks: List<Pair<Long, ByteArray>>) {
    val target = File(path)
    target.parentFile?.mkdirs()
    val tmp = File(target.parentFile, "${target.name}.tmp")
    if (tmp.exists()) tmp.delete()

    RandomAccessFile(tmp, "rw").use { raf ->
        raf.setLength(totalBytes)
        for ((offset, data) in chunks) {
            raf.seek(offset)
            raf.write(data)
        }
        raf.fd.sync()
    }

    if (target.exists()) target.delete()
    if (!tmp.renameTo(target)) {
        tmp.copyTo(target, overwrite = true)
        tmp.delete()
    }
}
