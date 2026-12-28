package id.neotica.minidroid.core

import id.neotica.minidroid.core.platform.PlatformLock
import id.neotica.minidroid.core.platform.PlatformScheduler
import id.neotica.minidroid.core.platform.PlatformServerSocket
import id.neotica.minidroid.core.platform.PlatformSocket
import id.neotica.minidroid.core.platform.PlatformTaskHandle
import id.neotica.minidroid.core.platform.elapsedRealtimeMs
import id.neotica.minidroid.core.platform.sleepMs
import id.neotica.minidroid.core.platform.startBackgroundThread
import id.neotica.minidroid.core.platform.withLock
import kotlin.concurrent.Volatile

/**
 * Pure-Kotlin Android QEMUD serial multiplexer shared across Android and macOS Desktop.
 *
 * Multiplexes:
 *  - "gsm"             -> Virtual 3G AT modem (Mobile Data + NITZ time sync)
 *  - "sensors"         -> Accelerometer, Magnetic Field, and Orientation readings
 *  - "boot-properties" -> Cleanly completes /system/bin/qemu-props at boot
 *  - "hw-control"      -> Tracks guest LCD screen_state / lcd_backlight on/off
 *  - "gps"             -> Passive channel so Cupcake/Donut system_server never deadlocks
 */
class QemudServerCore(
    private val port: Int,
    private val apiLevel: Int,
    private val ramMb: Int,
    private val lcdDensity: Int,
    private val isCircular: Boolean,
    initialLockPortrait: Boolean,
    private val onScreenStateChanged: (Boolean) -> Unit = {},
    private val onSensorDemandChanged: (needAccel: Boolean, needMag: Boolean) -> Unit = { _, _ -> }
) {
    companion object {
        const val BIT_ACCEL = 1 shl 0
        const val BIT_MAG = 1 shl 1
        const val BIT_ORIENT = 1 shl 2
        const val BIT_TEMP = 1 shl 3
        private const val SENSOR_LIST_MASK = BIT_ACCEL or BIT_MAG or BIT_ORIENT // 7

        const val MIN_SENSOR_PERIOD_MS = 50L
        const val LOCKED_STATIC_PERIOD_MS = 500L
        const val MAX_SENSOR_PERIOD_MS = 1000L

        fun effectiveSensorPeriodMs(
            requestedDelayMs: Long,
            enabledMask: Int,
            lockPortrait: Boolean
        ): Long {
            val needsLiveHostSensors = !lockPortrait || (enabledMask and BIT_MAG) != 0
            val minPeriod = if (needsLiveHostSensors) MIN_SENSOR_PERIOD_MS else LOCKED_STATIC_PERIOD_MS
            return requestedDelayMs.coerceIn(minPeriod, MAX_SENSOR_PERIOD_MS)
        }

        /**
         * Parses a QEMUD "hw-control" message and returns the new guest LCD display state
         * (true = screen on, false = screen off), or null if unrelated (e.g. vibrator/LEDs).
         */
        fun parseHwControlScreenState(msg: String): Boolean? {
            if (msg.startsWith("power:screen_state:")) {
                val state = msg.substring("power:screen_state:".length).trim().lowercase()
                return when (state) {
                    "wake", "on" -> true
                    "standby", "off", "mem", "sleep" -> false
                    else -> null
                }
            }
            if (msg.startsWith("power:light:brightness:lcd_backlight:")) {
                val value = msg.substring("power:light:brightness:lcd_backlight:".length).trim().toIntOrNull()
                    ?: return null
                return value > 0
            }
            return null
        }
    }

    @Volatile
    private var running = false

    @Volatile
    var lockPortrait: Boolean = initialLockPortrait
        private set

    @Volatile
    private var onPortraitLockChanged: (() -> Unit)? = null

    private var serverSocket: PlatformServerSocket? = null

    @Volatile
    private var clientSocket: PlatformSocket? = null
    private var scheduler: PlatformScheduler? = null

    private val sensorLock = PlatformLock()
    private val accel = floatArrayOf(0f, 8.495f, 4.905f)
    private val mag = floatArrayOf(0f, 25f, -40f)
    private val orient = floatArrayOf(0f, -30f, 0f)

    fun updatePortraitLock(locked: Boolean) {
        if (lockPortrait == locked) return
        lockPortrait = locked
        onPortraitLockChanged?.invoke()
    }

    fun updateHostSensors(
        ax: Float,
        ay: Float,
        az: Float,
        mx: Float,
        my: Float,
        mz: Float,
        oa: Float,
        op: Float,
        or: Float
    ) {
        sensorLock.withLock {
            accel[0] = ax; accel[1] = ay; accel[2] = az
            mag[0] = mx; mag[1] = my; mag[2] = mz
            orient[0] = oa; orient[1] = op; orient[2] = or
        }
    }

    /**
     * Convenience helper for desktop hosts to simulate portrait or landscape orientation.
     */
    fun setSimulatedLandscape(landscape: Boolean) {
        if (landscape) {
            updateHostSensors(
                ax = 8.495f, ay = 0f, az = 4.905f,
                mx = 25f, my = 0f, mz = -40f,
                oa = 90f, op = 0f, or = -30f
            )
            updatePortraitLock(false)
        } else {
            updateHostSensors(
                ax = 0f, ay = 8.495f, az = 4.905f,
                mx = 0f, my = 25f, mz = -40f,
                oa = 0f, op = -30f, or = 0f
            )
            updatePortraitLock(true)
        }
    }

    fun start() {
        if (running) return
        val ss = PlatformServerSocket.bindLoopback(port, backlog = 4)
        serverSocket = ss
        running = true
        scheduler = PlatformScheduler("MiniDroidQemudSensors")

        startBackgroundThread("MiniDroidQemud") {
            try {
                while (running) {
                    val sock = try {
                        ss.accept()
                    } catch (_: Exception) {
                        break
                    }
                    clientSocket = sock
                    handleSession(sock)
                }
            } finally {
                onSensorDemandChanged(false, false)
                ss.close()
            }
        }
    }

    fun stop() {
        running = false
        onSensorDemandChanged(false, false)
        scheduler?.shutdown()
        scheduler = null
        clientSocket?.close()
        clientSocket = null
        serverSocket?.close()
        serverSocket = null
    }

    private class ChannelState(
        val id: Int,
        val service: String
    ) {
        val rxBuf = ResizableByteBuffer()
        @Volatile var enabledMask: Int = 0
        @Volatile var delayMs: Long = 200L
        var timerTask: PlatformTaskHandle? = null
    }

    private fun handleSession(sock: PlatformSocket) {
        val writeLock = PlatformLock()
        val channelsLock = PlatformLock()
        val channels = HashMap<Int, ChannelState>()
        val modem = VirtualModemState()
        // Android 1.0 / 1.1 qemud uses reversed 6-byte headers (%04x%02x = len then channel)
        // and host-initiated `connect:<service>` -> `ok:connect:<service>:<id>` handshakes.
        val legacyV1 = apiLevel in 1..2

        try {
            sock.setTcpNoDelay(true)

            fun sendPacket(ch: Int, payload: ByteArray, framed: Boolean = false) {
                val data = if (framed) {
                    val frameHdr = ByteUtils.asciiToBytes(ByteUtils.hex4(payload.size))
                    frameHdr + payload
                } else {
                    payload
                }
                if (data.isEmpty()) return
                var off = 0
                while (off < data.size) {
                    val chunkLen = minOf(4000, data.size - off)
                    val hdrStr = if (legacyV1) {
                        ByteUtils.hex4(chunkLen) + ByteUtils.hex2(ch)
                    } else {
                        ByteUtils.hex2(ch) + ByteUtils.hex4(chunkLen)
                    }
                    val hdr = ByteUtils.asciiToBytes(hdrStr)
                    writeLock.withLock {
                        try {
                            sock.write(hdr)
                            sock.write(data, off, chunkLen)
                            sock.flush()
                        } catch (_: Exception) {
                            return
                        }
                    }
                    off += chunkLen
                }
            }

            fun sendControl(msg: String) {
                sendPacket(0, ByteUtils.latin1ToBytes(msg), framed = false)
            }

            if (legacyV1) {
                startBackgroundThread("MiniDroidQemudV1Init") {
                    for (attempt in 0 until 20) {
                        sleepMs(1500L)
                        if (!running || sock.isClosed) return@startBackgroundThread
                        val hasGsm = channelsLock.withLock { channels.values.any { it.service == "gsm" } }
                        if (hasGsm) return@startBackgroundThread
                        sendControl("connect:gsm")
                        sendControl("connect:gps")
                    }
                }
            }

            val sensorTimerLock = PlatformLock()

            fun refreshHostSensors() {
                val locked = lockPortrait
                var needAccel = false
                var needMag = false
                val snapshot = channelsLock.withLock { channels.values.toList() }
                for (ch in snapshot) {
                    if (ch.service != "sensors") continue
                    val mask = ch.enabledMask
                    if (mask == 0) continue
                    if (!locked && (mask and (BIT_ACCEL or BIT_ORIENT)) != 0) {
                        needAccel = true
                    }
                    if ((mask and BIT_MAG) != 0 || (!locked && (mask and BIT_ORIENT) != 0)) {
                        needMag = true
                    }
                }
                onSensorDemandChanged(needAccel, needMag)
            }

            fun sendSensorReport(ch: ChannelState) {
                val mask = ch.enabledMask
                if (mask == 0) return
                var ax: Float
                var ay: Float
                var az: Float
                var mx = 0f
                var my = 0f
                var mz = 0f
                var oa: Float
                var op: Float
                var or: Float
                if (lockPortrait) {
                    ax = 0f; ay = 8.495f; az = 4.905f
                    oa = 0f; op = -30f; or = 0f
                    sensorLock.withLock {
                        mx = mag[0]; my = mag[1]; mz = mag[2]
                    }
                } else {
                    ax = 0f; ay = 0f; az = 0f
                    oa = 0f; op = 0f; or = 0f
                    sensorLock.withLock {
                        ax = accel[0]; ay = accel[1]; az = accel[2]
                        mx = mag[0]; my = mag[1]; mz = mag[2]
                        oa = orient[0]; op = orient[1]; or = orient[2]
                    }
                }
                if ((mask and BIT_ACCEL) != 0) {
                    val line = "acceleration:${ByteUtils.formatFixed(ax, 4)}:${ByteUtils.formatFixed(ay, 4)}:${ByteUtils.formatFixed(az, 4)}"
                    sendPacket(ch.id, ByteUtils.asciiToBytes(line), framed = true)
                }
                if ((mask and BIT_MAG) != 0) {
                    val line = "magnetic:${ByteUtils.formatFixed(mx, 4)}:${ByteUtils.formatFixed(my, 4)}:${ByteUtils.formatFixed(mz, 4)}"
                    sendPacket(ch.id, ByteUtils.asciiToBytes(line), framed = true)
                }
                if ((mask and BIT_ORIENT) != 0) {
                    val line = "orientation:${ByteUtils.formatFixed(oa, 3)}:${ByteUtils.formatFixed(op, 3)}:${ByteUtils.formatFixed(or, 3)}"
                    sendPacket(ch.id, ByteUtils.asciiToBytes(line), framed = true)
                }
                if ((mask and BIT_TEMP) != 0) {
                    sendPacket(ch.id, ByteUtils.asciiToBytes("temperature:25.0"), framed = true)
                }
                val us = elapsedRealtimeMs() * 1000L
                sendPacket(ch.id, ByteUtils.asciiToBytes("sync:$us"), framed = true)
            }

            fun rescheduleSensorTimer(ch: ChannelState) {
                sensorTimerLock.withLock {
                    ch.timerTask?.cancel()
                    ch.timerTask = null
                    if (ch.enabledMask != 0 && running) {
                        val period = effectiveSensorPeriodMs(ch.delayMs, ch.enabledMask, lockPortrait)
                        ch.timerTask = scheduler?.scheduleFixedDelay(0L, period) {
                            val active = channelsLock.withLock { channels.containsKey(ch.id) }
                            if (running && active && ch.enabledMask != 0) {
                                sendSensorReport(ch)
                            }
                        }
                    }
                    refreshHostSensors()
                }
            }

            onPortraitLockChanged = {
                val snapshot = channelsLock.withLock { channels.values.toList() }
                for (ch in snapshot) {
                    if (ch.service == "sensors" && ch.enabledMask != 0) {
                        rescheduleSensorTimer(ch)
                    }
                }
                refreshHostSensors()
            }

            fun handleFramedMessages(ch: ChannelState, incoming: ByteArray, onMessage: (String) -> Unit) {
                ch.rxBuf.write(incoming)
                val bytes = ch.rxBuf.toByteArray()
                var pos = 0
                while (bytes.size - pos >= 4) {
                    val lenStr = ByteUtils.bytesToLatin1(bytes, pos, 4)
                    val frameLen = lenStr.toIntOrNull(16) ?: -1
                    if (frameLen < 0) {
                        pos = bytes.size
                        break
                    }
                    if (bytes.size - pos < 4 + frameLen) break
                    val msg = ByteUtils.bytesToLatin1(bytes, pos + 4, frameLen)
                    pos += 4 + frameLen
                    onMessage(msg)
                }
                ch.rxBuf.reset()
                if (pos < bytes.size) {
                    ch.rxBuf.write(bytes, pos, bytes.size - pos)
                }
            }

            val hdrBuf = ByteArray(6)
            try {
                while (running) {
                    sock.readFully(hdrBuf, 0, 6)
                    val hdrStr = ByteUtils.bytesToLatin1(hdrBuf, 0, 6)
                    val chId: Int
                    val size: Int
                    if (legacyV1) {
                        size = hdrStr.substring(0, 4).toIntOrNull(16) ?: continue
                        chId = hdrStr.substring(4, 6).toIntOrNull(16) ?: continue
                    } else {
                        chId = hdrStr.substring(0, 2).toIntOrNull(16) ?: continue
                        size = hdrStr.substring(2, 6).toIntOrNull(16) ?: continue
                    }
                    if (size <= 0 || size > 65535) continue
                    val payload = ByteArray(size)
                    sock.readFully(payload, 0, size)

                    if (chId == 0) {
                        val ctrl = ByteUtils.bytesToLatin1(payload)
                        when {
                            legacyV1 && ctrl.startsWith("ok:connect:") -> {
                                val parts = ctrl.split(':')
                                if (parts.size >= 4) {
                                    val service = parts[2]
                                    val cid = parts[3].toIntOrNull(16) ?: -1
                                    if (cid > 0 && service in setOf("gsm", "gps")) {
                                        channelsLock.withLock { channels[cid] = ChannelState(cid, service) }
                                    }
                                }
                            }
                            legacyV1 && ctrl.startsWith("ko:") -> {
                                // Ignore unsupported optional legacy services
                            }
                            ctrl.startsWith("connect:") -> {
                                val rest = ctrl.substring(8)
                                val sep = rest.lastIndexOf(':')
                                if (sep > 0) {
                                    val service = rest.substring(0, sep)
                                    val cid = rest.substring(sep + 1).toIntOrNull(16) ?: -1
                                    if (cid > 0 && service in setOf("gsm", "sensors", "boot-properties", "hw-control", "gps")) {
                                        channelsLock.withLock { channels[cid] = ChannelState(cid, service) }
                                        sendControl("ok:connect:${ByteUtils.hex2(cid)}")
                                    } else if (cid > 0) {
                                        val ko = if (apiLevel <= 3) {
                                            "ko:connect:${ByteUtils.hex2(cid)}"
                                        } else {
                                            "ko:connect:${ByteUtils.hex2(cid)}:unknown service"
                                        }
                                        sendControl(ko)
                                    }
                                }
                            }
                            ctrl.startsWith("disconnect:") -> {
                                val cid = ctrl.substring(11).take(2).toIntOrNull(16) ?: -1
                                val removed = channelsLock.withLock { channels.remove(cid) }
                                if (removed != null) {
                                    removed.timerTask?.cancel()
                                    removed.timerTask = null
                                    refreshHostSensors()
                                }
                            }
                            else -> sendControl("ko:unknown command")
                        }
                    } else {
                        val ch = channelsLock.withLock { channels[chId] } ?: continue
                        when (ch.service) {
                            "boot-properties" -> {
                                handleFramedMessages(ch, payload) { msg ->
                                    if (msg == "list") {
                                        val heapSize = when {
                                            ramMb >= 512 -> "48m"
                                            ramMb >= 256 -> "24m"
                                            else -> "16m"
                                        }
                                        val props = mutableListOf(
                                            "qemu.sf.lcd_density=$lcdDensity",
                                            "dalvik.vm.heapsize=$heapSize"
                                        )
                                        if (isCircular) {
                                            props.add("ro.emulator.circular=true")
                                        }
                                        for (prop in props) {
                                            sendPacket(ch.id, ByteUtils.asciiToBytes(prop), framed = true)
                                        }
                                        channelsLock.withLock { channels.remove(ch.id) }
                                        sendControl("disconnect:${ByteUtils.hex2(ch.id)}")
                                    }
                                }
                            }
                            "hw-control" -> {
                                handleFramedMessages(ch, payload) { msg ->
                                    parseHwControlScreenState(msg)?.let { screenOn ->
                                        onScreenStateChanged(screenOn)
                                    }
                                }
                            }
                            "gps" -> {
                                // Passive NMEA stream
                            }
                            "gsm" -> {
                                ch.rxBuf.write(payload)
                                val bytes = ch.rxBuf.toByteArray()
                                var start = 0
                                for (i in bytes.indices) {
                                    val b = bytes[i].toInt() and 0xFF
                                    if (b == '\r'.code || b == '\n'.code) {
                                        if (i > start) {
                                            val line = ByteUtils.bytesToLatin1(bytes, start, i - start).trim()
                                            if (line.isNotEmpty()) {
                                                val resp = modem.handle(line)
                                                if (resp != null) {
                                                    sendPacket(ch.id, ByteUtils.latin1ToBytes(resp + "\r"))
                                                }
                                            }
                                        }
                                        start = i + 1
                                    }
                                }
                                ch.rxBuf.reset()
                                if (start < bytes.size) {
                                    ch.rxBuf.write(bytes, start, bytes.size - start)
                                }
                            }
                            "sensors" -> {
                                handleFramedMessages(ch, payload) { msg ->
                                    when {
                                        msg == "list-sensors" -> {
                                            sendPacket(ch.id, ByteUtils.asciiToBytes(SENSOR_LIST_MASK.toString()), framed = true)
                                        }
                                        msg == "wake" -> {
                                            sendPacket(ch.id, ByteUtils.asciiToBytes("wake"), framed = true)
                                        }
                                        msg.startsWith("set-delay:") -> {
                                            val ms = msg.substring(10).trim().toLongOrNull()
                                            if (ms != null) {
                                                ch.delayMs = ms.coerceIn(MIN_SENSOR_PERIOD_MS, MAX_SENSOR_PERIOD_MS)
                                                rescheduleSensorTimer(ch)
                                            }
                                        }
                                        msg.startsWith("set:") -> {
                                            val rest = msg.substring(4)
                                            val sep = rest.indexOf(':')
                                            if (sep > 0) {
                                                val name = rest.substring(0, sep)
                                                val enabled = rest.substring(sep + 1).startsWith("1")
                                                val bit = when (name) {
                                                    "acceleration" -> BIT_ACCEL
                                                    "magnetic-field" -> BIT_MAG
                                                    "orientation" -> BIT_ORIENT
                                                    "temperature" -> BIT_TEMP
                                                    else -> 0
                                                }
                                                if (bit != 0) {
                                                    ch.enabledMask = if (enabled) {
                                                        ch.enabledMask or bit
                                                    } else {
                                                        ch.enabledMask and bit.inv()
                                                    }
                                                    rescheduleSensorTimer(ch)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                onPortraitLockChanged = null
                sensorTimerLock.withLock {
                    channelsLock.withLock {
                        channels.values.forEach { it.timerTask?.cancel() }
                        channels.clear()
                    }
                }
                onSensorDemandChanged(false, false)
            }
        } finally {
            sock.close()
        }
    }
}
