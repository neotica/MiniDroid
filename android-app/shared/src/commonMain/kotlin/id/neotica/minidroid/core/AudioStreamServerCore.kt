package id.neotica.minidroid.core

import id.neotica.minidroid.core.platform.PlatformServerSocket
import id.neotica.minidroid.core.platform.PlatformSocket
import id.neotica.minidroid.core.platform.PlatformSocketTimeoutException
import id.neotica.minidroid.core.platform.startBackgroundThread
import kotlin.concurrent.Volatile

/**
 * Pure-Kotlin loopback TCP server receiving 44.1 kHz 16-bit LE stereo PCM from Goldfish audio
 * (/dev/eac via QEMU chardev "audio0"). Delivers chunks to a platform sink (Android AudioTrack
 * or macOS AVAudioEngine).
 */
class AudioStreamServerCore(
    private val port: Int,
    private val onPcm: (ByteArray, Int) -> Unit,
    private val onIdle: () -> Unit = {},
    private val onSessionEnded: () -> Unit = {}
) {
    companion object {
        const val SAMPLE_RATE = 44100
        const val CHANNELS = 2
        const val BITS_PER_SAMPLE = 16
    }

    @Volatile
    private var running = false
    private var serverSocket: PlatformServerSocket? = null

    @Volatile
    private var clientSocket: PlatformSocket? = null

    fun start() {
        if (running) return
        val ss = PlatformServerSocket.bindLoopback(port, backlog = 4)
        serverSocket = ss
        running = true

        startBackgroundThread("MiniDroidAudio") {
            try {
                while (running) {
                    val sock = try {
                        ss.accept()
                    } catch (_: Exception) {
                        break
                    }
                    clientSocket = sock
                    streamSession(sock)
                }
            } finally {
                ss.close()
            }
        }
    }

    fun stop() {
        running = false
        clientSocket?.close()
        clientSocket = null
        serverSocket?.close()
        serverSocket = null
    }

    private fun streamSession(sock: PlatformSocket) {
        val rx = ByteArray(4096)
        try {
            sock.setTcpNoDelay(true)
            sock.setReadTimeoutMs(1500)
            while (running) {
                val n = try {
                    sock.read(rx)
                } catch (_: PlatformSocketTimeoutException) {
                    onIdle()
                    continue
                }
                if (n <= 0) break
                onPcm(rx, n)
            }
        } catch (_: Exception) {
        } finally {
            sock.close()
            onSessionEnded()
        }
    }
}
