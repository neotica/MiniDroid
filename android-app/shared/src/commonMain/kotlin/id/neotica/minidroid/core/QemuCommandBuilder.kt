package id.neotica.minidroid.core

/**
 * Shared QEMU 11.1.3 Goldfish command-line builder for both Android (libqemu.so) and macOS (qemu-system-arm).
 */
data class QemuLaunchConfig(
    val qemuBinaryPath: String,
    val systemPath: String,
    val userdataPath: String,
    val cachePath: String,
    val sdcardPath: String?,
    val kernelPath: String,
    val initrdPath: String,
    val cpu: String,
    val ramMb: Int,
    val width: Int,
    val height: Int,
    val kernelAppend: String,
    val vncDisplay: Int,
    val adbPort: Int,
    val qemudPort: Int,
    val audioPort: Int,
    val bootLogPath: String,
    val keymapsDirPath: String? = null
)

object QemuCommandBuilder {
    fun buildArgs(config: QemuLaunchConfig): List<String> {
        val tbSizeMb = if (config.ramMb <= 128) 64 else 128
        val machineArg = buildString {
            append("goldfish")
            append(",system=").append(config.systemPath)
            append(",userdata=").append(config.userdataPath)
            append(",cache=").append(config.cachePath)
            if (!config.sdcardPath.isNullOrEmpty()) {
                append(",sdcard=").append(config.sdcardPath)
            }
            append(",width=").append(config.width)
            append(",height=").append(config.height)
        }

        val args = mutableListOf(
            config.qemuBinaryPath,
            "-M", machineArg,
            "-cpu", config.cpu,
            "-m", "${config.ramMb}M",
            "-accel", "tcg,tb-size=$tbSizeMb",
            "-kernel", config.kernelPath,
            "-initrd", config.initrdPath,
            "-append", config.kernelAppend,
            "-nic", "user,model=smc91c111,hostfwd=tcp:127.0.0.1:${config.adbPort}-:5555",
            "-chardev", "socket,id=audio0,host=127.0.0.1,port=${config.audioPort}",
            "-serial", "file:${config.bootLogPath}",
            "-serial", "tcp:127.0.0.1:${config.qemudPort}",
            "-vnc", "127.0.0.1:${config.vncDisplay}",
            "-display", "none"
        )
        if (!config.keymapsDirPath.isNullOrEmpty()) {
            args.add("-L")
            args.add(config.keymapsDirPath)
        }
        return args
    }
}
