package id.neotica.minidroid.core

import id.neotica.minidroid.core.platform.PlatformIoException
import id.neotica.minidroid.core.platform.PlatformSocket
import id.neotica.minidroid.core.platform.currentTimeMillis

/**
 * Pure-Kotlin ADB client speaking directly to guest unauthenticated root adbd forwarded over
 * QEMU user networking (127.0.0.1:<adbPort> -> guest 5555). Shared across Android and macOS.
 */
class AdbClientCore(
    private val host: String = "127.0.0.1",
    private val port: Int
) {
    companion object {
        private const val A_CNXN = 0x4e584e43
        private const val A_OPEN = 0x4e45504f
        private const val A_OKAY = 0x59414b4f
        private const val A_CLSE = 0x45534c43
        private const val A_WRTE = 0x45545257
        private const val A_VERSION = 0x01000000
        private const val MAX_PAYLOAD_DEFAULT = 4096
    }

    data class RemoteFile(
        val name: String,
        val size: Long,
        val isDir: Boolean,
        val mtimeSec: Long
    )

    private data class Packet(
        val command: Int,
        val arg0: Int,
        val arg1: Int,
        val data: ByteArray
    )

    fun isReady(): Boolean {
        return try {
            withConnection(timeoutMs = 1500) { _, _ -> true }
        } catch (_: Exception) {
            false
        }
    }

    fun shell(command: String, timeoutMs: Int = 30_000): String {
        return withConnection(timeoutMs = timeoutMs) { sock, _ ->
            val localId = 1
            val remoteId = openStream(sock, localId, "shell:$command")
            val result = ResizableByteBuffer()
            while (true) {
                val pkt = readPacket(sock)
                when (pkt.command) {
                    A_WRTE -> {
                        result.write(pkt.data)
                        sendPacket(sock, A_OKAY, localId, remoteId, ByteArray(0))
                    }
                    A_CLSE -> {
                        sendPacket(sock, A_CLSE, localId, remoteId, ByteArray(0))
                        break
                    }
                }
            }
            result.toByteArray().decodeToString()
        }
    }

    /**
     * Streams lines from `logcat` until [isCancelled] returns true or the guest closes the stream.
     */
    fun streamLogcat(
        logcatArgs: String = "-v time",
        isCancelled: () -> Boolean,
        onLine: (String) -> Unit
    ) {
        withConnection(timeoutMs = 10_000) { sock, _ ->
            val localId = 1
            val remoteId = openStream(sock, localId, "shell:logcat $logcatArgs")
            sock.setReadTimeoutMs(500)
            val lineBuf = StringBuilder(256)
            while (!isCancelled()) {
                val pkt = try {
                    readPacket(sock)
                } catch (_: id.neotica.minidroid.core.platform.PlatformSocketTimeoutException) {
                    continue
                }
                when (pkt.command) {
                    A_WRTE -> {
                        sendPacket(sock, A_OKAY, localId, remoteId, ByteArray(0))
                        val text = pkt.data.decodeToString()
                        for (ch in text) {
                            if (ch == '\n') {
                                onLine(lineBuf.toString().trimEnd('\r'))
                                lineBuf.setLength(0)
                            } else {
                                lineBuf.append(ch)
                            }
                        }
                    }
                    A_CLSE -> {
                        sendPacket(sock, A_CLSE, localId, remoteId, ByteArray(0))
                        break
                    }
                }
            }
            if (lineBuf.isNotEmpty()) {
                onLine(lineBuf.toString().trimEnd('\r'))
            }
        }
    }

    /**
     * Pushes a file over ADB SYNC using a chunk producer callback returning bytes read (<= 0 on EOF).
     */
    fun pushFromProducer(
        remotePath: String,
        modeOctal: Int = 0b110_100_100, /* 0644 */
        readChunk: (ByteArray) -> Int
    ) {
        withConnection(timeoutMs = 120_000) { sock, maxPayload ->
            val localId = 1
            val remoteId = openStream(sock, localId, "sync:")
            val stream = SyncStream(sock, localId, remoteId, maxPayload)

            val spec = "$remotePath,${0x8000 or modeOctal}".encodeToByteArray()
            val sendHdr = ByteArray(8 + spec.size)
            ByteUtils.asciiToBytes("SEND").copyInto(sendHdr, 0)
            ByteUtils.putLeInt(sendHdr, 4, spec.size)
            spec.copyInto(sendHdr, 8)
            stream.write(sendHdr)

            val chunkMax = minOf(maxPayload - 16, 3800)
            val buf = ByteArray(chunkMax)
            while (true) {
                val n = readChunk(buf)
                if (n <= 0) break
                val dataPkt = ByteArray(8 + n)
                ByteUtils.asciiToBytes("DATA").copyInto(dataPkt, 0)
                ByteUtils.putLeInt(dataPkt, 4, n)
                buf.copyInto(dataPkt, destinationOffset = 8, startIndex = 0, endIndex = n)
                stream.write(dataPkt)
            }

            val donePkt = ByteArray(8)
            ByteUtils.asciiToBytes("DONE").copyInto(donePkt, 0)
            ByteUtils.putLeInt(donePkt, 4, (currentTimeMillis() / 1000L).toInt())
            stream.write(donePkt)

            val status = ByteUtils.bytesToLatin1(stream.readExact(4))
            val msgLen = ByteUtils.getLeInt(stream.readExact(4))
            val msg = if (msgLen > 0) stream.readExact(msgLen).decodeToString() else ""
            stream.close()
            if (status != "OKAY") {
                throw PlatformIoException("ADB push failed ($status): $msg")
            }
        }
    }

    fun pushBytes(data: ByteArray, remotePath: String, modeOctal: Int = 0b110_100_100) {
        var offset = 0
        pushFromProducer(remotePath, modeOctal) { buf ->
            val rem = data.size - offset
            if (rem <= 0) return@pushFromProducer -1
            val take = minOf(rem, buf.size)
            data.copyInto(buf, destinationOffset = 0, startIndex = offset, endIndex = offset + take)
            offset += take
            take
        }
    }

    fun pullToConsumer(remotePath: String, onChunk: (ByteArray) -> Unit) {
        withConnection(timeoutMs = 60_000) { sock, maxPayload ->
            val localId = 1
            val remoteId = openStream(sock, localId, "sync:")
            val stream = SyncStream(sock, localId, remoteId, maxPayload)

            val pathBytes = remotePath.encodeToByteArray()
            val req = ByteArray(8 + pathBytes.size)
            ByteUtils.asciiToBytes("RECV").copyInto(req, 0)
            ByteUtils.putLeInt(req, 4, pathBytes.size)
            pathBytes.copyInto(req, 8)
            stream.write(req)

            while (true) {
                val id = ByteUtils.bytesToLatin1(stream.readExact(4))
                val len = ByteUtils.getLeInt(stream.readExact(4))
                when (id) {
                    "DATA" -> onChunk(stream.readExact(len))
                    "DONE" -> break
                    "FAIL" -> {
                        val err = if (len > 0) stream.readExact(len).decodeToString() else "unknown"
                        throw PlatformIoException("ADB pull failed: $err")
                    }
                    else -> throw PlatformIoException("Unexpected sync response: $id")
                }
            }
            stream.close()
        }
    }

    fun listDir(remotePath: String): List<RemoteFile> {
        return withConnection(timeoutMs = 15_000) { sock, maxPayload ->
            val localId = 1
            val remoteId = openStream(sock, localId, "sync:")
            val stream = SyncStream(sock, localId, remoteId, maxPayload)

            val pathBytes = remotePath.encodeToByteArray()
            val req = ByteArray(8 + pathBytes.size)
            ByteUtils.asciiToBytes("LIST").copyInto(req, 0)
            ByteUtils.putLeInt(req, 4, pathBytes.size)
            pathBytes.copyInto(req, 8)
            stream.write(req)

            val entries = mutableListOf<RemoteFile>()
            while (true) {
                val id = ByteUtils.bytesToLatin1(stream.readExact(4))
                val meta = stream.readExact(16)
                val mode = ByteUtils.getLeInt(meta, 0)
                val size = ByteUtils.getLeInt(meta, 4).toLong() and 0xFFFFFFFFL
                val mtime = ByteUtils.getLeInt(meta, 8).toLong() and 0xFFFFFFFFL
                val nameLen = ByteUtils.getLeInt(meta, 12)
                when (id) {
                    "DENT" -> {
                        val name = stream.readExact(nameLen).decodeToString()
                        if (name != "." && name != "..") {
                            val isDir = (mode and 0xF000) == 0x4000
                            entries.add(RemoteFile(name, size, isDir, mtime))
                        }
                    }
                    "DONE" -> break
                    else -> break
                }
            }
            stream.close()
            entries.sortedWith(compareBy<RemoteFile> { !it.isDir }.thenBy { it.name.lowercase() })
        }
    }

    /**
     * Stages an APK into /data/local/tmp and runs `pm install -r`.
     */
    fun installApkBytes(apkBytes: ByteArray, fileName: String = "minidroid_install.apk"): String {
        val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val remoteTmp = "/data/local/tmp/$safeName"
        pushBytes(apkBytes, remoteTmp, modeOctal = 0b110_100_100)
        return try {
            shell("chmod 644 $remoteTmp && pm install -r $remoteTmp", timeoutMs = 120_000)
        } finally {
            try {
                shell("rm -f $remoteTmp", timeoutMs = 5_000)
            } catch (_: Exception) {
            }
        }
    }

    private fun <T> withConnection(
        timeoutMs: Int,
        block: (PlatformSocket, Int) -> T
    ): T {
        val sock = PlatformSocket.connect(host, port, timeoutMs)
        try {
            sock.setReadTimeoutMs(timeoutMs)
            sock.setTcpNoDelay(true)

            sendPacket(sock, A_CNXN, A_VERSION, MAX_PAYLOAD_DEFAULT, "host::\u0000".encodeToByteArray())
            val reply = readPacket(sock)
            if (reply.command != A_CNXN) {
                throw PlatformIoException("Expected ADB CNXN, got 0x${reply.command.toUInt().toString(16)}")
            }
            val maxPayload = minOf(MAX_PAYLOAD_DEFAULT, reply.arg1.coerceAtLeast(1024))
            return block(sock, maxPayload)
        } finally {
            sock.close()
        }
    }

    private fun openStream(sock: PlatformSocket, localId: Int, destination: String): Int {
        val destBytes = (destination + "\u0000").encodeToByteArray()
        sendPacket(sock, A_OPEN, localId, 0, destBytes)
        while (true) {
            val pkt = readPacket(sock)
            if (pkt.command == A_OKAY && pkt.arg1 == localId) {
                return pkt.arg0
            } else if (pkt.command == A_CLSE) {
                throw PlatformIoException("ADB rejected stream: $destination")
            }
        }
    }

    private fun sendPacket(sock: PlatformSocket, cmd: Int, arg0: Int, arg1: Int, data: ByteArray) {
        var sum = 0
        for (b in data) {
            sum += (b.toInt() and 0xFF)
        }
        val hdr = ByteArray(24)
        ByteUtils.putLeInt(hdr, 0, cmd)
        ByteUtils.putLeInt(hdr, 4, arg0)
        ByteUtils.putLeInt(hdr, 8, arg1)
        ByteUtils.putLeInt(hdr, 12, data.size)
        ByteUtils.putLeInt(hdr, 16, sum)
        ByteUtils.putLeInt(hdr, 20, cmd xor -1)
        sock.write(hdr)
        if (data.isNotEmpty()) {
            sock.write(data)
        }
        sock.flush()
    }

    private fun readPacket(sock: PlatformSocket): Packet {
        val hdr = ByteArray(24)
        sock.readFully(hdr, 0, 24)
        val cmd = ByteUtils.getLeInt(hdr, 0)
        val arg0 = ByteUtils.getLeInt(hdr, 4)
        val arg1 = ByteUtils.getLeInt(hdr, 8)
        val len = ByteUtils.getLeInt(hdr, 12)
        val data = if (len > 0) ByteArray(len).also { sock.readFully(it, 0, len) } else ByteArray(0)
        return Packet(cmd, arg0, arg1, data)
    }

    private inner class SyncStream(
        private val sock: PlatformSocket,
        private val localId: Int,
        private val remoteId: Int,
        private val maxPayload: Int
    ) {
        private val rxBuf = ResizableByteBuffer()
        private var rxArray = ByteArray(0)
        private var rxOffset = 0

        fun write(data: ByteArray) {
            var off = 0
            while (off < data.size) {
                val n = minOf(maxPayload, data.size - off)
                val slice = data.copyOfRange(off, off + n)
                sendPacket(sock, A_WRTE, localId, remoteId, slice)
                while (true) {
                    val pkt = readPacket(sock)
                    when (pkt.command) {
                        A_OKAY -> break
                        A_WRTE -> {
                            rxBuf.write(pkt.data)
                            sendPacket(sock, A_OKAY, localId, remoteId, ByteArray(0))
                        }
                        A_CLSE -> throw PlatformIoException("ADB sync closed during write")
                    }
                }
                off += n
            }
        }

        fun readExact(count: Int): ByteArray {
            val out = ByteArray(count)
            var done = 0
            while (done < count) {
                if (rxOffset >= rxArray.size) {
                    if (rxBuf.size > 0) {
                        rxArray = rxBuf.toByteArray()
                        rxBuf.reset()
                        rxOffset = 0
                    } else {
                        val pkt = readPacket(sock)
                        when (pkt.command) {
                            A_WRTE -> {
                                rxArray = pkt.data
                                rxOffset = 0
                                sendPacket(sock, A_OKAY, localId, remoteId, ByteArray(0))
                            }
                            A_CLSE -> throw PlatformIoException("ADB sync EOF")
                            else -> continue
                        }
                    }
                }
                val take = minOf(count - done, rxArray.size - rxOffset)
                rxArray.copyInto(out, destinationOffset = done, startIndex = rxOffset, endIndex = rxOffset + take)
                rxOffset += take
                done += take
            }
            return out
        }

        fun close() {
            try {
                sendPacket(sock, A_CLSE, localId, remoteId, ByteArray(0))
            } catch (_: Exception) {
            }
        }
    }
}
