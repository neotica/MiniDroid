package id.neotica.minidroid.core

import id.neotica.minidroid.core.platform.writeSparseFile

/**
 * Pure-Kotlin sparse FAT32 disk image formatter for Goldfish MMC (/sdcard).
 * Shared across Android and macOS Desktop to create valid 256 MB – 2048 MB FAT32 SD card images
 * in milliseconds without external tools.
 */
object Fat32FormatterCore {

    val SUPPORTED_SIZES_MB = intArrayOf(256, 512, 1024, 2048)
    const val DEFAULT_SIZE_MB = 512

    data class Fat32ImagePlan(
        val totalBytes: Long,
        val chunks: List<Pair<Long, ByteArray>>
    )

    fun buildFat32Plan(sizeMb: Int, volumeLabel: String = "SDCARD"): Fat32ImagePlan {
        val clampedMb = sizeMb.coerceIn(256, 2048)
        val totalBytes = clampedMb.toLong() * 1024L * 1024L
        val bytesPerSector = 512
        val totalSectors = (totalBytes / bytesPerSector).toInt()
        val reservedSectors = 32
        val numFats = 2
        // FAT32 requires >= 65525 data clusters: use 4 sec/cluster for <= 260 MB, 8 sec/cluster for >= 512 MB
        val sectorsPerCluster = if (clampedMb <= 260) 4 else 8

        val tmp1 = totalSectors - reservedSectors
        val tmp2 = (256 * sectorsPerCluster + numFats) / 2
        val fatSizeSectors = (tmp1 + tmp2 - 1) / tmp2
        val dataStartSector = reservedSectors + numFats * fatSizeSectors
        val clusterCount = (totalSectors - dataStartSector) / sectorsPerCluster

        val labelBytes = ByteUtils.asciiToBytes(
            volumeLabel.uppercase().take(11).padEnd(11, ' ')
        )

        // 1. Boot sector (sector 0 & backup sector 6)
        val boot = ByteArray(bytesPerSector)
        boot[0] = 0xEB.toByte()
        boot[1] = 0x58.toByte()
        boot[2] = 0x90.toByte()
        ByteUtils.asciiToBytes("MSDOS5.0").copyInto(boot, destinationOffset = 3)
        ByteUtils.putLeShort(boot, 0x0B, bytesPerSector)
        boot[0x0D] = sectorsPerCluster.toByte()
        ByteUtils.putLeShort(boot, 0x0E, reservedSectors)
        boot[0x10] = numFats.toByte()
        ByteUtils.putLeShort(boot, 0x11, 0) // rootEntryCount = 0 for FAT32
        ByteUtils.putLeShort(boot, 0x13, 0) // totalSectors16 = 0 for FAT32
        boot[0x15] = 0xF8.toByte() // fixed/removable media descriptor
        ByteUtils.putLeShort(boot, 0x16, 0) // fatSize16 = 0 for FAT32
        ByteUtils.putLeShort(boot, 0x18, 63) // sectorsPerTrack
        ByteUtils.putLeShort(boot, 0x1A, 255) // numHeads
        ByteUtils.putLeInt(boot, 0x1C, 0) // hiddenSectors
        ByteUtils.putLeInt(boot, 0x20, totalSectors)
        ByteUtils.putLeInt(boot, 0x24, fatSizeSectors)
        ByteUtils.putLeShort(boot, 0x28, 0) // extFlags
        ByteUtils.putLeShort(boot, 0x2A, 0) // fsVersion
        ByteUtils.putLeInt(boot, 0x2C, 2) // rootCluster = 2
        ByteUtils.putLeShort(boot, 0x30, 1) // fsInfoSector = 1
        ByteUtils.putLeShort(boot, 0x32, 6) // backupBootSector = 6
        boot[0x40] = 0x80.toByte() // driveNumber
        boot[0x42] = 0x29.toByte() // extended boot signature
        ByteUtils.putLeInt(boot, 0x43, 0x4D494E49) // volumeId ("MINI")
        labelBytes.copyInto(boot, destinationOffset = 0x47)
        ByteUtils.asciiToBytes("FAT32   ").copyInto(boot, destinationOffset = 0x52)
        boot[0x1FE] = 0x55.toByte()
        boot[0x1FF] = 0xAA.toByte()

        // 2. FSInfo sector (sector 1 & backup sector 7)
        val fsInfo = ByteArray(bytesPerSector)
        ByteUtils.putLeInt(fsInfo, 0x000, 0x41615252) // LeadSig "RRaA"
        ByteUtils.putLeInt(fsInfo, 0x1E4, 0x61417272) // StrucSig "rrAa"
        ByteUtils.putLeInt(fsInfo, 0x1E8, (clusterCount - 1).coerceAtLeast(0)) // Free_Count
        ByteUtils.putLeInt(fsInfo, 0x1EC, 3) // Nxt_Free
        fsInfo[0x1FE] = 0x55.toByte()
        fsInfo[0x1FF] = 0xAA.toByte()

        // 3. Initial FAT sector (entries 0, 1, and cluster 2 = EOC for root dir)
        val fatSector = ByteArray(bytesPerSector)
        ByteUtils.putLeInt(fatSector, 0, 0x0FFFFFF8)
        ByteUtils.putLeInt(fatSector, 4, 0x0FFFFFFF)
        ByteUtils.putLeInt(fatSector, 8, 0x0FFFFFFF)

        // 4. Root directory volume label entry
        val rootDir = ByteArray(bytesPerSector)
        labelBytes.copyInto(rootDir, destinationOffset = 0, startIndex = 0, endIndex = 11)
        rootDir[11] = 0x08 // ATTR_VOLUME_ID

        val chunks = listOf(
            0L to boot,
            1L * bytesPerSector to fsInfo,
            6L * bytesPerSector to boot,
            7L * bytesPerSector to fsInfo,
            reservedSectors.toLong() * bytesPerSector to fatSector,
            (reservedSectors + fatSizeSectors).toLong() * bytesPerSector to fatSector,
            dataStartSector.toLong() * bytesPerSector to rootDir
        )
        return Fat32ImagePlan(totalBytes = totalBytes, chunks = chunks)
    }

    fun createFat32Image(targetPath: String, sizeMb: Int, volumeLabel: String = "SDCARD") {
        val plan = buildFat32Plan(sizeMb, volumeLabel)
        writeSparseFile(targetPath, plan.totalBytes, plan.chunks)
    }
}
