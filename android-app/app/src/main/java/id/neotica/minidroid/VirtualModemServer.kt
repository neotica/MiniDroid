package id.neotica.minidroid

import id.neotica.minidroid.core.VirtualModemServerCore
import id.neotica.minidroid.core.VirtualModemState

/**
 * Android wrapper delegating the virtual GSM/3G AT modem to shared KMP VirtualModemCore.
 */
class VirtualModemServer(
    port: Int = EmulatorService.MODEM_PORT
) {
    private val core = VirtualModemServerCore(port)

    fun start() = core.start()
    fun stop() = core.stop()

    internal class ModemState {
        private val delegate = VirtualModemState()
        fun handle(line: String): String? = delegate.handle(line)
    }
}
