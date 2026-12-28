@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package id.neotica.minidroid.core.platform

import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarIdentifierGregorian
import platform.Foundation.NSCalendarUnitDay
import platform.Foundation.NSCalendarUnitHour
import platform.Foundation.NSCalendarUnitMinute
import platform.Foundation.NSCalendarUnitMonth
import platform.Foundation.NSCalendarUnitSecond
import platform.Foundation.NSCalendarUnitYear
import platform.Foundation.NSDate
import platform.Foundation.NSFileManager
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSRecursiveLock
import platform.Foundation.NSThread
import platform.Foundation.NSTimeZone
import platform.Foundation.localTimeZone
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.timeZoneWithName
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.dispatch_after
import platform.darwin.dispatch_async
import platform.darwin.dispatch_queue_create
import platform.darwin.dispatch_queue_t
import platform.darwin.dispatch_time
import platform.posix.AF_INET
import platform.posix.EAGAIN
import platform.posix.EINPROGRESS
import platform.posix.EINTR
import platform.posix.EWOULDBLOCK
import platform.posix.F_GETFL
import platform.posix.F_SETFL
import platform.posix.IPPROTO_TCP
import platform.posix.O_CREAT
import platform.posix.O_NONBLOCK
import platform.posix.O_RDWR
import platform.posix.O_TRUNC
import platform.posix.POLLOUT
import platform.posix.SHUT_RDWR
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_ERROR
import platform.posix.SO_NOSIGPIPE
import platform.posix.SO_RCVTIMEO
import platform.posix.SO_REUSEADDR
import platform.posix.TCP_NODELAY
import platform.posix.accept
import platform.posix.bind
import platform.posix.close
import platform.posix.connect
import platform.posix.errno
import platform.posix.fcntl
import platform.posix.fsync
import platform.posix.ftruncate
import platform.posix.getsockopt
import platform.posix.listen
import platform.posix.memcpy
import platform.posix.memset
import platform.posix.open
import platform.posix.poll
import platform.posix.pollfd
import platform.posix.pwrite
import platform.posix.read
import platform.posix.rename
import platform.posix.setsockopt
import platform.posix.shutdown
import platform.posix.sockaddr
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.socklen_tVar
import platform.posix.timeval
import platform.posix.unlink
import platform.posix.write
import kotlin.concurrent.Volatile

private fun hostToNet16(port: Int): UShort =
    (((port and 0xFF) shl 8) or ((port ushr 8) and 0xFF)).toUShort()

private fun parseIpv4Bytes(host: String): ByteArray? {
    val ip = if (host == "localhost") "127.0.0.1" else host
    val parts = ip.split('.')
    if (parts.size != 4) return null
    val out = ByteArray(4)
    for (i in 0 until 4) {
        val v = parts[i].toIntOrNull() ?: return null
        if (v !in 0..255) return null
        out[i] = v.toByte()
    }
    return out
}

actual class PlatformLock actual constructor() {
    private val delegate = NSRecursiveLock()
    actual fun lock() {
        delegate.lock()
    }
    actual fun unlock() {
        delegate.unlock()
    }
}

actual fun currentTimeMillis(): Long = (NSDate().timeIntervalSince1970 * 1000.0).toLong()

actual fun elapsedRealtimeMs(): Long = (NSProcessInfo.processInfo.systemUptime * 1000.0).toLong()

actual fun currentNitzTimestamp(): NitzTime {
    val now = NSDate()
    val cal = NSCalendar(calendarIdentifier = NSCalendarIdentifierGregorian)
    val utcTz = NSTimeZone.timeZoneWithName("UTC")
    if (utcTz != null) {
        cal.timeZone = utcTz
    }
    val units = NSCalendarUnitYear or NSCalendarUnitMonth or NSCalendarUnitDay or
        NSCalendarUnitHour or NSCalendarUnitMinute or NSCalendarUnitSecond
    val comps = cal.components(units, fromDate = now)
    val localTz = NSTimeZone.localTimeZone
    val offsetQuarters = (localTz.secondsFromGMTForDate(now) / (15 * 60)).toInt()
    val dst = if (localTz.isDaylightSavingTimeForDate(now)) 1 else 0
    return NitzTime(
        yearTwoDigits = (comps.year % 100).toInt(),
        month = comps.month.toInt(),
        day = comps.day.toInt(),
        hour = comps.hour.toInt(),
        minute = comps.minute.toInt(),
        second = comps.second.toInt(),
        offsetQuarters = offsetQuarters,
        dst = dst,
        tzId = localTz.name
    )
}

actual fun startBackgroundThread(name: String, block: () -> Unit) {
    NSThread.detachNewThreadWithBlock {
        NSThread.currentThread.name = name
        block()
    }
}

actual fun sleepMs(ms: Long) {
    if (ms > 0L) {
        NSThread.sleepForTimeInterval(ms.toDouble() / 1000.0)
    }
}

internal class CancelToken {
    @Volatile
    var cancelled: Boolean = false
}

actual class PlatformTaskHandle internal constructor(private val token: CancelToken) {
    actual fun cancel() {
        token.cancelled = true
    }
}

actual class PlatformScheduler actual constructor(name: String) {
    private val queue: dispatch_queue_t = dispatch_queue_create(name, null)

    @Volatile
    private var stopped: Boolean = false

    actual fun execute(block: () -> Unit) {
        if (stopped) return
        dispatch_async(queue) {
            if (!stopped) {
                block()
            }
        }
    }

    actual fun scheduleOnce(delayMs: Long, block: () -> Unit): PlatformTaskHandle {
        val token = CancelToken()
        if (stopped) {
            token.cancelled = true
            return PlatformTaskHandle(token)
        }
        val whenTime = dispatch_time(DISPATCH_TIME_NOW, delayMs.coerceAtLeast(0L) * 1_000_000L)
        dispatch_after(whenTime, queue) {
            if (!stopped && !token.cancelled) {
                block()
            }
        }
        return PlatformTaskHandle(token)
    }

    actual fun scheduleFixedDelay(initialDelayMs: Long, periodMs: Long, block: () -> Unit): PlatformTaskHandle {
        val token = CancelToken()
        if (stopped) {
            token.cancelled = true
            return PlatformTaskHandle(token)
        }
        val safePeriod = periodMs.coerceAtLeast(1L)

        fun scheduleNext(delay: Long) {
            val whenTime = dispatch_time(DISPATCH_TIME_NOW, delay.coerceAtLeast(0L) * 1_000_000L)
            dispatch_after(whenTime, queue) {
                if (stopped || token.cancelled) return@dispatch_after
                try {
                    block()
                } catch (_: Exception) {
                }
                if (!stopped && !token.cancelled) {
                    scheduleNext(safePeriod)
                }
            }
        }

        scheduleNext(initialDelayMs)
        return PlatformTaskHandle(token)
    }

    actual fun shutdown() {
        stopped = true
    }
}

actual class PlatformSocket internal constructor(private val fd: Int) {
    private val closeLock = PlatformLock()

    @Volatile
    private var closed: Boolean = false
    private val writeLock = PlatformLock()
    private val outBuf = ByteArray(16 * 1024)
    private var outPos = 0

    init {
        memScoped {
            val one = alloc<IntVar>()
            one.value = 1
            setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, one.ptr, sizeOf<IntVar>().convert())
        }
    }

    actual val isClosed: Boolean
        get() = closed

    actual fun setTcpNoDelay(enabled: Boolean) {
        if (isClosed) return
        memScoped {
            val flag = alloc<IntVar>()
            flag.value = if (enabled) 1 else 0
            setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, flag.ptr, sizeOf<IntVar>().convert())
        }
    }

    actual fun setReadTimeoutMs(timeoutMs: Int) {
        if (isClosed) return
        memScoped {
            val tv = alloc<timeval>()
            val clamped = timeoutMs.coerceAtLeast(0)
            tv.tv_sec = (clamped / 1000).convert()
            tv.tv_usec = ((clamped % 1000) * 1000).convert()
            setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, tv.ptr, sizeOf<timeval>().convert())
        }
    }

    actual fun read(buf: ByteArray, offset: Int, length: Int): Int {
        if (length <= 0) return 0
        if (isClosed) throw PlatformIoException("Socket closed")
        while (true) {
            val n = buf.usePinned { pinned ->
                read(fd, pinned.addressOf(offset), length.convert()).toInt()
            }
            if (n > 0) return n
            if (n == 0) return -1
            val err = errno
            if (err == EINTR) continue
            if (err == EAGAIN || err == EWOULDBLOCK) {
                throw PlatformSocketTimeoutException("Read timed out")
            }
            throw PlatformIoException("Socket read failed (errno=$err)")
        }
    }

    actual fun readFully(buf: ByteArray, offset: Int, length: Int) {
        var done = 0
        while (done < length) {
            val n = read(buf, offset + done, length - done)
            if (n < 0) throw PlatformIoException("Unexpected EOF")
            done += n
        }
    }

    actual fun write(buf: ByteArray, offset: Int, length: Int) {
        if (length <= 0) return
        if (isClosed) throw PlatformIoException("Socket closed")
        writeLock.withLock {
            if (length >= outBuf.size) {
                flushLocked()
                writeRawAll(buf, offset, length)
            } else {
                if (outPos + length > outBuf.size) {
                    flushLocked()
                }
                buf.copyInto(outBuf, destinationOffset = outPos, startIndex = offset, endIndex = offset + length)
                outPos += length
            }
        }
    }

    actual fun flush() {
        if (isClosed) return
        writeLock.withLock {
            flushLocked()
        }
    }

    private fun flushLocked() {
        if (outPos > 0) {
            writeRawAll(outBuf, 0, outPos)
            outPos = 0
        }
    }

    private fun writeRawAll(buf: ByteArray, offset: Int, length: Int) {
        var sent = 0
        while (sent < length) {
            val n = buf.usePinned { pinned ->
                write(fd, pinned.addressOf(offset + sent), (length - sent).convert()).toInt()
            }
            if (n > 0) {
                sent += n
            } else {
                val err = errno
                if (err == EINTR) continue
                throw PlatformIoException("Socket write failed (errno=$err)")
            }
        }
    }

    actual fun close() {
        val shouldClose = closeLock.withLock {
            if (closed) false else {
                closed = true
                true
            }
        }
        if (shouldClose) {
            shutdown(fd, SHUT_RDWR)
            close(fd)
        }
    }

    actual companion object {
        actual fun connect(host: String, port: Int, timeoutMs: Int): PlatformSocket {
            val fd = socket(AF_INET, SOCK_STREAM, 0)
            if (fd < 0) throw PlatformIoException("socket() failed (errno=$errno)")

            try {
                memScoped {
                    val addr = alloc<sockaddr_in>()
                    memset(addr.ptr, 0, sizeOf<sockaddr_in>().convert())
                    addr.sin_len = sizeOf<sockaddr_in>().toUByte()
                    addr.sin_family = AF_INET.convert()
                    addr.sin_port = hostToNet16(port)
                    val ipBytes = parseIpv4Bytes(host)
                        ?: throw PlatformIoException("Invalid IPv4 address: $host")
                    ipBytes.usePinned { pinned ->
                        memcpy(addr.sin_addr.ptr, pinned.addressOf(0), 4.convert())
                    }

                    val origFlags = fcntl(fd, F_GETFL, 0)
                    fcntl(fd, F_SETFL, origFlags or O_NONBLOCK)

                    val rc = connect(fd, addr.ptr.reinterpret<sockaddr>(), sizeOf<sockaddr_in>().convert())
                    if (rc < 0) {
                        val err = errno
                        if (err != EINPROGRESS) {
                            throw PlatformIoException("connect($host:$port) failed (errno=$err)")
                        }
                        val pfd = alloc<pollfd>()
                        pfd.fd = fd
                        pfd.events = POLLOUT.convert()
                        val pr = poll(pfd.ptr, 1u, timeoutMs)
                        if (pr == 0) {
                            throw PlatformSocketTimeoutException("connect($host:$port) timed out")
                        }
                        if (pr < 0) {
                            throw PlatformIoException("poll() failed during connect (errno=$errno)")
                        }
                        val soErr = alloc<IntVar>()
                        val len = alloc<socklen_tVar>()
                        len.value = sizeOf<IntVar>().convert()
                        getsockopt(fd, SOL_SOCKET, SO_ERROR, soErr.ptr, len.ptr)
                        if (soErr.value != 0) {
                            throw PlatformIoException("connect($host:$port) error=${soErr.value}")
                        }
                    }

                    fcntl(fd, F_SETFL, origFlags)
                }
                return PlatformSocket(fd)
            } catch (e: Throwable) {
                close(fd)
                if (e is PlatformIoException) throw e
                throw PlatformIoException(e.message ?: "Connect failed", e)
            }
        }
    }
}

actual class PlatformServerSocket internal constructor(private val fd: Int) {
    private val closeLock = PlatformLock()

    @Volatile
    private var closed: Boolean = false

    actual fun accept(): PlatformSocket {
        if (closed) throw PlatformIoException("ServerSocket closed")
        while (true) {
            val clientFd = accept(fd, null, null)
            if (clientFd >= 0) {
                return PlatformSocket(clientFd)
            }
            val err = errno
            if (err == EINTR && !closed) continue
            throw PlatformIoException("accept() failed (errno=$err)")
        }
    }

    actual fun close() {
        val shouldClose = closeLock.withLock {
            if (closed) false else {
                closed = true
                true
            }
        }
        if (shouldClose) {
            shutdown(fd, SHUT_RDWR)
            close(fd)
        }
    }

    actual companion object {
        actual fun bindLoopback(port: Int, backlog: Int): PlatformServerSocket {
            val fd = socket(AF_INET, SOCK_STREAM, 0)
            if (fd < 0) throw PlatformIoException("socket() failed (errno=$errno)")

            try {
                memScoped {
                    val one = alloc<IntVar>()
                    one.value = 1
                    setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, one.ptr, sizeOf<IntVar>().convert())

                    val addr = alloc<sockaddr_in>()
                    memset(addr.ptr, 0, sizeOf<sockaddr_in>().convert())
                    addr.sin_len = sizeOf<sockaddr_in>().toUByte()
                    addr.sin_family = AF_INET.convert()
                    addr.sin_port = hostToNet16(port)
                    val loopbackBytes = byteArrayOf(127, 0, 0, 1)
                    loopbackBytes.usePinned { pinned ->
                        memcpy(addr.sin_addr.ptr, pinned.addressOf(0), 4.convert())
                    }

                    if (bind(fd, addr.ptr.reinterpret<sockaddr>(), sizeOf<sockaddr_in>().convert()) != 0) {
                        throw PlatformIoException("bind(127.0.0.1:$port) failed (errno=$errno)")
                    }
                    if (listen(fd, backlog) != 0) {
                        throw PlatformIoException("listen($port) failed (errno=$errno)")
                    }
                }
                return PlatformServerSocket(fd)
            } catch (e: Throwable) {
                close(fd)
                if (e is PlatformIoException) throw e
                throw PlatformIoException(e.message ?: "Bind failed", e)
            }
        }
    }
}

actual fun writeSparseFile(path: String, totalBytes: Long, chunks: List<Pair<Long, ByteArray>>) {
    val slash = path.lastIndexOf('/')
    if (slash > 0) {
        val parent = path.substring(0, slash)
        NSFileManager.defaultManager.createDirectoryAtPath(
            path = parent,
            withIntermediateDirectories = true,
            attributes = null,
            error = null
        )
    }
    val tmpPath = "$path.tmp"
    unlink(tmpPath)
    val fd = open(tmpPath, O_RDWR or O_CREAT or O_TRUNC, 0x1A4)
    if (fd < 0) throw PlatformIoException("open($tmpPath) failed (errno=$errno)")
    try {
        if (ftruncate(fd, totalBytes) != 0) {
            throw PlatformIoException("ftruncate($tmpPath, $totalBytes) failed (errno=$errno)")
        }
        for ((offset, data) in chunks) {
            if (data.isEmpty()) continue
            var written = 0
            data.usePinned { pinned ->
                while (written < data.size) {
                    val n = pwrite(fd, pinned.addressOf(written), (data.size - written).convert(), offset + written).toInt()
                    if (n < 0) {
                        if (errno == EINTR) continue
                        throw PlatformIoException("pwrite($tmpPath) failed (errno=$errno)")
                    }
                    written += n
                }
            }
        }
        fsync(fd)
    } finally {
        close(fd)
    }
    if (rename(tmpPath, path) != 0) {
        val err = errno
        unlink(tmpPath)
        throw PlatformIoException("rename($tmpPath -> $path) failed (errno=$err)")
    }
}
