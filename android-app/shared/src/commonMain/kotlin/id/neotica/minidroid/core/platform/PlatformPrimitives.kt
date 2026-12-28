package id.neotica.minidroid.core.platform

/**
 * Zero-dependency platform primitives shared across Android, Desktop JVM, and macOS (Kotlin/Native).
 */
open class PlatformIoException(message: String, cause: Throwable? = null) : Exception(message, cause)

class PlatformSocketTimeoutException(message: String = "Socket timed out") : PlatformIoException(message)

expect class PlatformLock() {
    fun lock()
    fun unlock()
}

inline fun <T> PlatformLock.withLock(block: () -> T): T {
    lock()
    return try {
        block()
    } finally {
        unlock()
    }
}

data class NitzTime(
    val yearTwoDigits: Int,
    val month: Int,
    val day: Int,
    val hour: Int,
    val minute: Int,
    val second: Int,
    val offsetQuarters: Int,
    val dst: Int,
    val tzId: String
)

expect fun currentTimeMillis(): Long
expect fun elapsedRealtimeMs(): Long
expect fun currentNitzTimestamp(): NitzTime

expect fun startBackgroundThread(name: String, block: () -> Unit)
expect fun sleepMs(ms: Long)

expect class PlatformTaskHandle {
    fun cancel()
}

expect class PlatformScheduler(name: String) {
    fun execute(block: () -> Unit)
    fun scheduleOnce(delayMs: Long, block: () -> Unit): PlatformTaskHandle
    fun scheduleFixedDelay(initialDelayMs: Long, periodMs: Long, block: () -> Unit): PlatformTaskHandle
    fun shutdown()
}

expect class PlatformSocket {
    val isClosed: Boolean
    fun setTcpNoDelay(enabled: Boolean)
    fun setReadTimeoutMs(timeoutMs: Int)
    fun read(buf: ByteArray, offset: Int = 0, length: Int = buf.size - offset): Int
    fun readFully(buf: ByteArray, offset: Int = 0, length: Int = buf.size - offset)
    fun write(buf: ByteArray, offset: Int = 0, length: Int = buf.size - offset)
    fun flush()
    fun close()

    companion object {
        fun connect(host: String, port: Int, timeoutMs: Int): PlatformSocket
    }
}

expect class PlatformServerSocket {
    fun accept(): PlatformSocket
    fun close()

    companion object {
        fun bindLoopback(port: Int, backlog: Int = 4): PlatformServerSocket
    }
}

/**
 * Atomically writes a sparse binary file of [totalBytes] with [chunks] written at specific byte offsets.
 */
expect fun writeSparseFile(path: String, totalBytes: Long, chunks: List<Pair<Long, ByteArray>>)
