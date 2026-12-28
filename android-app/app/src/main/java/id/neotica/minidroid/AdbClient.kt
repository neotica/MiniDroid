package id.neotica.minidroid

import id.neotica.minidroid.core.AdbClientCore
import java.io.InputStream
import java.io.OutputStream

/**
 * Android wrapper delegating ADB smart-socket & SYNC operations to shared KMP AdbClientCore.
 */
class AdbClient(
    host: String = "127.0.0.1",
    port: Int = EmulatorService.ADB_PORT
) {
    private val core = AdbClientCore(host = host, port = port)

    data class RemoteFile(
        val name: String,
        val size: Long,
        val isDir: Boolean,
        val mtimeSec: Long
    )

    fun isReady(): Boolean = core.isReady()

    fun shell(command: String, timeoutMs: Int = 30_000): String = core.shell(command, timeoutMs)

    fun pushStream(src: InputStream, remotePath: String, modeOctal: Int = 0b110_100_100 /* 0644 */) {
        core.pushFromProducer(remotePath, modeOctal) { buf -> src.read(buf) }
    }

    fun pullToStream(remotePath: String, dst: OutputStream) {
        core.pullToConsumer(remotePath) { chunk -> dst.write(chunk) }
        dst.flush()
    }

    fun listDir(remotePath: String): List<RemoteFile> {
        return core.listDir(remotePath).map { f ->
            RemoteFile(name = f.name, size = f.size, isDir = f.isDir, mtimeSec = f.mtimeSec)
        }
    }
}
