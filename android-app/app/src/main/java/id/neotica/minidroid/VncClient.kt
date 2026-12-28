package id.neotica.minidroid

import id.neotica.minidroid.core.VncClientCore

/**
 * Android wrapper delegating RFB 3.8 (VNC) streaming & input to shared KMP VncClientCore.
 */
class VncClient(
    host: String = "127.0.0.1",
    port: Int = EmulatorService.VNC_PORT,
    onConnected: (width: Int, height: Int) -> Unit,
    onFrame: (rgb565Bytes: ByteArray, width: Int, height: Int) -> Unit,
    onDisconnected: (String) -> Unit
) {
    private val core = VncClientCore(
        host = host,
        port = port,
        onConnected = onConnected,
        onFrame = onFrame,
        onDisconnected = onDisconnected
    )

    val fbWidth: Int get() = core.fbWidth
    val fbHeight: Int get() = core.fbHeight

    fun start() = core.start()
    fun stop() = core.stop()
    fun sendPointer(x: Int, y: Int, pressed: Boolean) = core.sendPointer(x, y, pressed)
    fun sendKey(keysym: Int, down: Boolean) = core.sendKey(keysym, down)
    fun tapKey(keysym: Int) = core.tapKey(keysym)
    fun holdKey(keysym: Int, holdMs: Long = 750L) = core.holdKey(keysym, holdMs)
}
