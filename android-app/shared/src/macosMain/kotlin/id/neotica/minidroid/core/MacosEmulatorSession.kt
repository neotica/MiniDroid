package id.neotica.minidroid.core

import id.neotica.minidroid.core.platform.startBackgroundThread
import platform.Foundation.NSData
import kotlin.concurrent.Volatile

/**
 * Native Swift/Objective-C friendly callback interface (uses unboxed Int32, Bool, String, Data).
 */
interface MacosEmulatorListener {
    fun onVncConnected(width: Int, height: Int)
    fun onVncFrame(rgbaData: NSData, width: Int, height: Int)
    fun onVncDisconnected(reason: String)
    fun onScreenStateChanged(screenOn: Boolean)
    fun onAudioPcm(pcmData: NSData)
    fun onAudioIdle()
}

interface MacosLogcatListener {
    fun onLogLine(line: String)
    fun onLogEnded(error: String?)
}

/**
 * High-level macOS facade in :shared (macosMain) wrapping QemudServerCore, AudioStreamServerCore,
 * VncClientCore, and AdbClientCore behind clean Swift-idiomatic methods (zero KotlinInt/KotlinByteArray boxing).
 */
class MacosEmulatorSession(
    private val flavor: GuestFlavorSpec,
    private val listener: MacosEmulatorListener
) {
    private var qemud: QemudServerCore? = null
    private var audio: AudioStreamServerCore? = null
    private var vnc: VncClientCore? = null
    private val adb = AdbClientCore(host = "127.0.0.1", port = flavor.adbPort)

    @Volatile
    private var logcatCancelled: Boolean = false

    val fbWidth: Int get() = vnc?.fbWidth ?: flavor.width
    val fbHeight: Int get() = vnc?.fbHeight ?: flavor.height

    fun buildQemuArgs(
        qemuBinaryPath: String,
        systemPath: String,
        userdataPath: String,
        cachePath: String,
        sdcardPath: String?,
        kernelPath: String,
        initrdPath: String,
        bootLogPath: String,
        keymapsDirPath: String?
    ): List<String> {
        return QemuCommandBuilder.buildArgs(
            QemuLaunchConfig(
                qemuBinaryPath = qemuBinaryPath,
                systemPath = systemPath,
                userdataPath = userdataPath,
                cachePath = cachePath,
                sdcardPath = sdcardPath,
                kernelPath = kernelPath,
                initrdPath = initrdPath,
                cpu = flavor.cpu,
                ramMb = flavor.ramMb,
                width = flavor.width,
                height = flavor.height,
                kernelAppend = flavor.kernelAppend,
                vncDisplay = flavor.vncDisplay,
                adbPort = flavor.adbPort,
                qemudPort = flavor.qemudPort,
                audioPort = flavor.audioPort,
                bootLogPath = bootLogPath,
                keymapsDirPath = keymapsDirPath
            )
        )
    }

    /**
     * Starts local QEMUD and Audio loopback servers (call before launching qemu-system-arm).
     */
    fun startHostBridges() {
        if (qemud == null) {
            qemud = QemudServerCore(
                port = flavor.qemudPort,
                apiLevel = flavor.apiLevel,
                ramMb = flavor.ramMb,
                lcdDensity = flavor.lcdDensity,
                isCircular = flavor.isCircular,
                initialLockPortrait = true,
                onScreenStateChanged = { on -> listener.onScreenStateChanged(on) }
            ).apply { start() }
        }
        if (audio == null) {
            audio = AudioStreamServerCore(
                port = flavor.audioPort,
                onPcm = { buf, len ->
                    listener.onAudioPcm(MacosBridge.byteArrayToNSData(buf, len))
                },
                onIdle = { listener.onAudioIdle() },
                onSessionEnded = { listener.onAudioIdle() }
            ).apply { start() }
        }
    }

    /**
     * Starts the VNC client loop (automatically reconnects until stopAll() is called).
     */
    fun connectVnc() {
        vnc?.stop()
        vnc = VncClientCore(
            host = "127.0.0.1",
            port = flavor.vncPort,
            onConnected = { w, h -> listener.onVncConnected(w, h) },
            onFrame = { rgb565, w, h ->
                val rgba = MacosBridge.rgb565ToRgbaNSData(rgb565, w, h)
                listener.onVncFrame(rgba, w, h)
            },
            onDisconnected = { msg -> listener.onVncDisconnected(msg) }
        ).apply { start() }
    }

    fun stopAll() {
        stopLogcat()
        vnc?.stop()
        vnc = null
        audio?.stop()
        audio = null
        qemud?.stop()
        qemud = null
    }

    fun sendPointer(x: Int, y: Int, pressed: Boolean) {
        vnc?.sendPointer(x, y, pressed)
    }

    fun sendKey(keysym: Int, down: Boolean) {
        vnc?.sendKey(keysym, down)
    }

    fun tapKey(keysym: Int) {
        vnc?.tapKey(keysym)
    }

    fun holdKey(keysym: Int, holdMs: Long) {
        vnc?.holdKey(keysym, holdMs)
    }

    fun tapLockPower() {
        tapKey(GuestKeyMap.lockPowerKeysym(flavor.apiLevel))
    }

    fun holdLockPower() {
        holdKey(GuestKeyMap.lockPowerKeysym(flavor.apiLevel), 1000L)
    }

    fun setLandscape(landscape: Boolean) {
        qemud?.setSimulatedLandscape(landscape)
    }

    fun adbIsReady(): Boolean = adb.isReady()

    fun adbShell(command: String): String {
        return try {
            adb.shell(command)
        } catch (e: Exception) {
            "Error: ${e.message}"
        }
    }

    fun installApkData(apkData: NSData, fileName: String): String {
        return try {
            val bytes = MacosBridge.nsDataToByteArray(apkData)
            adb.installApkBytes(bytes, fileName)
        } catch (e: Exception) {
            "Error: ${e.message}"
        }
    }

    fun startLogcat(logcatListener: MacosLogcatListener) {
        stopLogcat()
        logcatCancelled = false
        startBackgroundThread("MiniDroidLogcat") {
            try {
                adb.streamLogcat(
                    logcatArgs = "-v time",
                    isCancelled = { logcatCancelled },
                    onLine = { line -> logcatListener.onLogLine(line) }
                )
                logcatListener.onLogEnded(null)
            } catch (e: Exception) {
                logcatListener.onLogEnded(if (logcatCancelled) null else (e.message ?: "Logcat ended"))
            }
        }
    }

    fun stopLogcat() {
        logcatCancelled = true
    }
}

/**
 * Simple Swift-friendly helper for inspecting a GuestFlavorSpec's ROM download metadata
 * without fighting sealed-class type casts across Objective-C interop.
 */
object MacosRomMetadata {
    fun isNeoticaRelease(spec: GuestFlavorSpec): Boolean = spec.romSource is RomSource.NeoticaRelease

    fun neoticaRepo(spec: GuestFlavorSpec): String? =
        (spec.romSource as? RomSource.NeoticaRelease)?.repo

    fun neoticaAssetFilter(spec: GuestFlavorSpec): String? =
        (spec.romSource as? RomSource.NeoticaRelease)?.assetFilter

    fun sdkZipUrls(spec: GuestFlavorSpec): List<String> =
        (spec.romSource as? RomSource.AndroidSdkZip)?.urls ?: emptyList()

    fun ensureSdCardImage(path: String, sizeMb: Int) {
        Fat32FormatterCore.createFat32Image(path, sizeMb, "SDCARD")
    }

    fun isNewerNeoticaTag(candidateTag: String, currentFingerprint: String?): Boolean =
        NeoticaReleaseUtils.isNewerNeoticaTag(candidateTag, currentFingerprint)

    fun displayNeoticaVersion(tagOrFingerprint: String?): String =
        NeoticaReleaseUtils.displayVersion(tagOrFingerprint)
}
