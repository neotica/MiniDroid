package id.neotica.minidroid.core

import id.neotica.minidroid.core.platform.PlatformServerSocket
import id.neotica.minidroid.core.platform.PlatformSocket
import id.neotica.minidroid.core.platform.currentNitzTimestamp
import id.neotica.minidroid.core.platform.startBackgroundThread
import kotlin.concurrent.Volatile
import kotlin.math.abs

/**
 * Pure-Kotlin virtual GSM/3G AT modem state machine shared by QEMUD ("gsm") and standalone
 * serial AT listeners across Android and macOS Desktop.
 */
class VirtualModemState {
    private var radioOn = false
    private var voiceMode = 2
    private var dataMode = 1
    private var pdpActive = false
    private var pdpApn = "internet"
    private var operFmt = 2

    fun handle(line: String): String? {
        if (!line.startsWith("AT")) return null
        val cmd = line.substring(2)
        if (cmd.isEmpty()) return "OK"

        return when {
            cmd == "+CFUN=0" -> {
                radioOn = false
                "OK"
            }
            cmd == "+CFUN=1" -> {
                radioOn = true
                "OK"
            }
            cmd == "+CFUN?" -> "+CFUN: ${if (radioOn) 1 else 0}\rOK"
            cmd == "+CPIN?" -> "+CPIN: READY\rOK"
            cmd == "+CSQ" -> "+CSQ: 24,99\rOK"
            cmd == "+CSMS=1" -> "+CSMS: 1, 1, 1\rOK"
            cmd == "+CNMI?" -> "+CNMI: 1,2,2,1,1\rOK"
            cmd == "+CIMI" -> "310260000000000\rOK"
            cmd == "+CGSN" -> "000000000000000\rOK"
            cmd == "+CLCC" -> "OK"
            cmd == "+COPS=3,0;+COPS?;+COPS=3,1;+COPS?;+COPS=3,2;+COPS?" -> {
                operFmt = 2
                "+COPS: 0,0,\"Android\"\r+COPS: 0,1,\"Android\"\r+COPS: 0,2,\"310260\"\rOK"
            }
            cmd == "+COPS?" -> {
                if (!radioOn) "+CME ERROR: 30"
                else if (operFmt == 2) "+COPS: 0,2,310260\rOK"
                else "+COPS: 0,0,\"Android\"\rOK"
            }
            cmd == "+COPS=?" -> "+COPS: (2,\"Android\",\"Android\",\"310260\")\rOK"
            cmd.startsWith("+COPS=3,") -> {
                operFmt = cmd.substring(8).take(1).toIntOrNull() ?: operFmt
                "OK"
            }
            cmd.startsWith("+COPS=") -> "OK"
            cmd == "+CREG?" -> "+CREG: $voiceMode,1, \"0000\", \"0000\"\rOK"
            cmd.startsWith("+CREG=") -> {
                if (cmd == "+CREG=?") "+CREG: (0-2)\rOK"
                else {
                    voiceMode = cmd.substring(6).take(1).toIntOrNull() ?: voiceMode
                    "OK"
                }
            }
            cmd == "+CGREG?" -> "+CGREG: $dataMode,1,\"0000\",\"0000\",\"0003\"\rOK"
            cmd.startsWith("+CGREG=") -> {
                if (cmd == "+CGREG=?") "+CGREG: (0-2)\rOK"
                else {
                    dataMode = cmd.substring(7).take(1).toIntOrNull() ?: dataMode
                    "OK"
                }
            }
            cmd == "+CGACT?" -> if (pdpActive) "+CGACT: 1,1\rOK" else "OK"
            cmd == "+CGDCONT?" -> {
                if (pdpActive) "+CGDCONT: 1,\"IP\",\"$pdpApn\",\"10.0.2.15\",0,0\rOK"
                else "OK"
            }
            cmd.startsWith("+CGDCONT=") -> {
                val parts = cmd.substring(9).split(",")
                if (parts.size >= 3) {
                    pdpApn = parts[2].trim('"').ifEmpty { "internet" }
                }
                pdpActive = true
                "OK"
            }
            cmd == "D*99***1#" -> {
                pdpActive = true
                "OK"
            }
            cmd.startsWith("+CRSM=") -> {
                val ans = SIM_ANSWERS[cmd] ?: "+CRSM: 148,4"
                "$ans\rOK"
            }
            cmd == "+CMGF=0" -> formatNitzResponse() + "\rOK"
            else -> "OK"
        }
    }

    private fun formatNitzResponse(): String {
        val t = currentNitzTimestamp()
        val sign = if (t.offsetQuarters >= 0) "+" else "-"
        val absQuarters = abs(t.offsetQuarters)
        val tzName = t.tzId.replace('/', '!')
        return "%CTZV: ${ByteUtils.dec2(t.yearTwoDigits)}/${ByteUtils.dec2(t.month)}/${ByteUtils.dec2(t.day)}:" +
            "${ByteUtils.dec2(t.hour)}:${ByteUtils.dec2(t.minute)}:${ByteUtils.dec2(t.second)}" +
            "$sign$absQuarters:${t.dst}:$tzName"
    }

    companion object {
        private val SIM_ANSWERS = mapOf(
            "+CRSM=192,28436,0,0,15" to "+CRSM: 144,0,000000146f1404001aa0aa01020000",
            "+CRSM=176,28436,0,0,20" to "+CRSM: 144,0,416e64726f6964ffffffffffffffffffffffffff",
            "+CRSM=192,28433,0,0,15" to "+CRSM: 144,0,000000016f11040011a0aa01020000",
            "+CRSM=176,28433,0,0,1" to "+CRSM: 144,0,55",
            "+CRSM=192,12258,0,0,15" to "+CRSM: 144,0,0000000a2fe204000fa0aa01020000",
            "+CRSM=176,12258,0,0,10" to "+CRSM: 144,0,98101430121181157002",
            "+CRSM=192,28435,0,0,15" to "+CRSM: 144,0,000000016f13040011a0aa01020000",
            "+CRSM=176,28435,0,0,1" to "+CRSM: 144,0,55",
            "+CRSM=192,28472,0,0,15" to "+CRSM: 144,0,0000000f6f3804001aa0aa01020000",
            "+CRSM=176,28472,0,0,15" to "+CRSM: 144,0,ff30ffff3c003c03000c0000f03f00",
            "+CRSM=192,28617,0,0,15" to "+CRSM: 144,0,000000086fc9040011a0aa01020104",
            "+CRSM=178,28617,1,4,4" to "+CRSM: 144,0,01000000",
            "+CRSM=192,28618,0,0,15" to "+CRSM: 144,0,0000000a6fca040011a0aa01020105",
            "+CRSM=178,28618,1,4,5" to "+CRSM: 144,0,0000000000",
            "+CRSM=192,28589,0,0,15" to "+CRSM: 144,0,000000046fad04000aa0aa01020000",
            "+CRSM=176,28589,0,0,4" to "+CRSM: 144,0,00000003",
            "+CRSM=192,28438,0,0,15" to "+CRSM: 144,0,000000026f1604001aa0aa01020000",
            "+CRSM=176,28438,0,0,2" to "+CRSM: 144,0,0233",
            "+CRSM=192,28486,0,0,15" to "+CRSM: 148,4",
            "+CRSM=192,28621,0,0,15" to "+CRSM: 148,4",
            "+CRSM=192,28613,0,0,15" to "+CRSM: 144,0,000000f06fc504000aa0aa01020118",
            "+CRSM=178,28613,1,4,24" to "+CRSM: 144,0,43058441aa890affffffffffffffffffffffffffffffffff",
            "+CRSM=192,28480,0,0,15" to "+CRSM: 144,0,000000806f40040011a0aa01020120",
            "+CRSM=178,28480,1,4,32" to "+CRSM: 144,0,ffffffffffffffffffffffffffffffffffff07815155258131f5ffffffffffff",
            "+CRSM=192,28615,0,0,15" to "+CRSM: 144,0,000000406fc7040011a0aa01020120",
            "+CRSM=178,28615,1,4,32" to "+CRSM: 144,0,566f6963656d61696cffffffffffffffffff07915155125740f9ffffffffffff"
        )
    }
}

class VirtualModemServerCore(
    private val port: Int
) {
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

        startBackgroundThread("MiniDroidModem") {
            try {
                while (running) {
                    val sock = try {
                        ss.accept()
                    } catch (_: Exception) {
                        break
                    }
                    clientSocket = sock
                    handleConnection(sock)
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

    private fun handleConnection(sock: PlatformSocket) {
        val state = VirtualModemState()
        try {
            sock.setTcpNoDelay(true)
            val lineBuf = StringBuilder(256)
            val rx = ByteArray(512)
            while (running) {
                val n = sock.read(rx)
                if (n <= 0) break
                for (i in 0 until n) {
                    val c = rx[i].toInt() and 0xFF
                    if (c == '\r'.code || c == '\n'.code) {
                        if (lineBuf.isNotEmpty()) {
                            val line = lineBuf.toString().trim()
                            lineBuf.setLength(0)
                            if (line.isNotEmpty()) {
                                val resp = state.handle(line)
                                if (resp != null) {
                                    val bytes = ByteUtils.latin1ToBytes(resp + "\r")
                                    sock.write(bytes)
                                    sock.flush()
                                }
                            }
                        }
                    } else if (lineBuf.length < 512) {
                        lineBuf.append(c.toChar())
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            sock.close()
        }
    }
}
