package id.neotica.minidroid

import id.neotica.minidroid.core.Fat32FormatterCore
import java.io.File

/**
 * Android File wrapper delegating sparse FAT32 disk formatting to shared KMP Fat32FormatterCore.
 */
object Fat32Formatter {
    val SUPPORTED_SIZES_MB: IntArray get() = Fat32FormatterCore.SUPPORTED_SIZES_MB
    const val DEFAULT_SIZE_MB = Fat32FormatterCore.DEFAULT_SIZE_MB

    fun createFat32Image(target: File, sizeMb: Int, volumeLabel: String = "SDCARD") {
        Fat32FormatterCore.createFat32Image(target.absolutePath, sizeMb, volumeLabel)
    }
}
