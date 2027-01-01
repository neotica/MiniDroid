package id.neotica.minidroid.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SharedCoreTest {

    @Test
    fun flavorCatalogHasUniqueNonCollidingMobileAndDesktopFlavors() {
        val all = FlavorCatalog.all
        val mobile = FlavorCatalog.mobile
        val desktopOnly = FlavorCatalog.desktopExclusive

        assertEquals(13, mobile.size)
        assertEquals(3, desktopOnly.size)
        assertEquals(16, all.size)
        assertEquals(setOf("jellybean41", "jellybean42", "kitkat"), desktopOnly.map { it.id }.toSet())
        assertEquals(all.size, all.map { it.id }.toSet().size)
        assertEquals(all.size, all.map { it.packageName }.toSet().size)
        assertEquals(all.size, all.map { it.portOffset }.toSet().size)
        assertEquals(all.size, all.map { it.releaseApkPrefix }.toSet().size)

        val sortedOffsets = all.map { it.portOffset }.sorted()
        for (i in 1 until sortedOffsets.size) {
            assertTrue(sortedOffsets[i] - sortedOffsets[i - 1] >= 10)
        }
    }

    @Test
    fun qemuCommandBuilderProducesExpectedGoldfishArgs() {
        val froyo = FlavorCatalog.findById("neoticaFroyo")!!
        val args = QemuCommandBuilder.buildArgs(
            QemuLaunchConfig(
                qemuBinaryPath = "/app/qemu-system-arm",
                systemPath = "/roms/system.img",
                userdataPath = "/inst/userdata.img",
                cachePath = "/inst/cache.img",
                sdcardPath = "/inst/sdcard.img",
                kernelPath = "/roms/kernel-qemu",
                initrdPath = "/roms/ramdisk.img",
                cpu = froyo.cpu,
                ramMb = froyo.ramMb,
                width = froyo.width,
                height = froyo.height,
                kernelAppend = froyo.kernelAppend,
                vncDisplay = froyo.vncDisplay,
                adbPort = froyo.adbPort,
                qemudPort = froyo.qemudPort,
                audioPort = froyo.audioPort,
                bootLogPath = "/inst/boot.log"
            )
        )
        assertEquals("/app/qemu-system-arm", args[0])
        assertTrue(args.contains("goldfish,system=/roms/system.img,userdata=/inst/userdata.img,cache=/inst/cache.img,sdcard=/inst/sdcard.img,width=320,height=480"))
        assertTrue(args.contains("256M"))
        assertTrue(args.contains("tcg,tb-size=128"))
        assertTrue(args.contains("127.0.0.1:121"))
        assertTrue(args.contains("tcp:127.0.0.1:15676"))
    }

    @Test
    fun deviceSkinCatalogHitTestingAndLegacyMigration() {
        assertEquals(DeviceSkinCatalog.HTC_DREAM_BLACK, DeviceSkinCatalog.findById("htc_g1"))
        assertEquals(DeviceSkinCatalog.HTC_DREAM_WHITE, DeviceSkinCatalog.findById("htc_dream_white"))
        assertEquals(DeviceSkinCatalog.NONE, DeviceSkinCatalog.findById("unknown"))

        for (skin in listOf(DeviceSkinCatalog.HTC_DREAM_BLACK, DeviceSkinCatalog.HTC_DREAM_WHITE)) {
            assertEquals(320f, skin.screenRect.width)
            assertEquals(480f, skin.screenRect.height)
            assertEquals(6, skin.buttons.size)
            val frame = DeviceSkinCatalog.computeFrameRect(1080f, 1920f, skin, pad = 16f)
            val opening = DeviceSkinCatalog.mapSkinRectToView(skin, frame, skin.screenRect)
            assertNull(DeviceSkinCatalog.hitTestButton(skin, frame, opening.centerX, opening.centerY))
            for (btn in skin.buttons) {
                val mapped = DeviceSkinCatalog.mapSkinRectToView(skin, frame, btn.rect)
                assertEquals(btn.id, DeviceSkinCatalog.hitTestButton(skin, frame, mapped.centerX, mapped.centerY)?.id)
            }
        }
    }

    @Test
    fun keyMapSelectsEndForApi7AndPowerForApi8() {
        assertEquals(GuestKeyMap.KEYSYM_END, GuestKeyMap.lockPowerKeysym(4))
        assertEquals(GuestKeyMap.KEYSYM_END, GuestKeyMap.lockPowerKeysym(7))
        assertEquals(GuestKeyMap.KEYSYM_POWER, GuestKeyMap.lockPowerKeysym(8))
        assertEquals(GuestKeyMap.KEYSYM_POWER, GuestKeyMap.lockPowerKeysym(15))
    }

    @Test
    fun rgb565ConverterConvertsPrimaryColors() {
        // Little-endian RGB565: pure red = 0xF800, pure green = 0x07E0, pure blue = 0x001F
        val rgb565 = byteArrayOf(
            0x00, 0xF8.toByte(),
            0xE0.toByte(), 0x07,
            0x1F, 0x00
        )
        val rgba = ByteArray(12)
        Rgb565Converter.convertToRgba8888(rgb565, rgba, 3)

        assertEquals(255, rgba[0].toInt() and 0xFF)
        assertEquals(0, rgba[1].toInt() and 0xFF)
        assertEquals(0, rgba[2].toInt() and 0xFF)
        assertEquals(255, rgba[3].toInt() and 0xFF)

        assertEquals(0, rgba[4].toInt() and 0xFF)
        assertEquals(255, rgba[5].toInt() and 0xFF)
        assertEquals(0, rgba[6].toInt() and 0xFF)
        assertEquals(255, rgba[7].toInt() and 0xFF)

        assertEquals(0, rgba[8].toInt() and 0xFF)
        assertEquals(0, rgba[9].toInt() and 0xFF)
        assertEquals(255, rgba[10].toInt() and 0xFF)
        assertEquals(255, rgba[11].toInt() and 0xFF)
    }

    @Test
    fun virtualModemAndQemudParsersWorkInCommonMain() {
        val modem = VirtualModemState()
        assertEquals("OK", modem.handle("AT"))
        assertEquals("+CPIN: READY\rOK", modem.handle("AT+CPIN?"))
        assertEquals("OK", modem.handle("AT+CFUN=1"))
        assertEquals("+COPS: 0,2,310260\rOK", modem.handle("AT+COPS?"))
        assertTrue(modem.handle("AT+CMGF=0")!!.startsWith("%CTZV: "))

        assertEquals(false, QemudServerCore.parseHwControlScreenState("power:screen_state:standby"))
        assertEquals(true, QemudServerCore.parseHwControlScreenState("power:screen_state:wake"))
        assertEquals(false, QemudServerCore.parseHwControlScreenState("power:light:brightness:lcd_backlight:0"))
        assertEquals(true, QemudServerCore.parseHwControlScreenState("power:light:brightness:lcd_backlight:200"))
        assertNull(QemudServerCore.parseHwControlScreenState("vibrator:30"))

        assertEquals(
            QemudServerCore.LOCKED_STATIC_PERIOD_MS,
            QemudServerCore.effectiveSensorPeriodMs(20L, QemudServerCore.BIT_ACCEL, lockPortrait = true)
        )
        assertFalse(DeviceSkinCatalog.isCompatibleWithGuest(DeviceSkinCatalog.HTC_DREAM_BLACK, 320, 320, isCircular = true))
    }

    @Test
    fun fat32PlanGeneratesValidBootAndFsInfoSectors() {
        val plan = Fat32FormatterCore.buildFat32Plan(512, "minidroid")
        assertEquals(512L * 1024L * 1024L, plan.totalBytes)
        assertEquals(7, plan.chunks.size)
        val boot = plan.chunks[0].second
        assertEquals(0xEB.toByte(), boot[0])
        assertEquals(0x55.toByte(), boot[0x1FE])
        assertEquals(0xAA.toByte(), boot[0x1FF])
        assertEquals("FAT32   ", ByteUtils.bytesToLatin1(boot, 0x52, 8))
    }

    @Test
    fun neoticaReleaseUtilsHandlesOtaVersioningAndPreservation() {
        assertEquals("donut-v0.6.0", NeoticaReleaseUtils.extractTagFromFingerprint("donut-v0.6.0:82af213a99aeb5e5"))
        assertEquals("donut-v0.6.0", NeoticaReleaseUtils.extractTagFromFingerprint("ota:donut-v0.6.0:0123456789abcdef"))
        assertEquals("v0.5.2", NeoticaReleaseUtils.extractTagFromFingerprint("v0.5.2:deadbeef"))
        assertNull(NeoticaReleaseUtils.extractTagFromFingerprint("local:custom.tar.gz"))

        assertEquals("0.6.0", NeoticaReleaseUtils.extractSemverFromTag("donut-v0.6.0"))
        assertEquals("0.3.0", NeoticaReleaseUtils.extractSemverFromTag("froyo-v0.3.0:225987f9d078be31"))
        assertEquals("0.5.2", NeoticaReleaseUtils.extractSemverFromTag("ota:v0.5.2:abcd1234"))
        assertNull(NeoticaReleaseUtils.extractSemverFromTag("android-1.6_r03-linux.zip"))
        assertNull(NeoticaReleaseUtils.extractSemverFromTag("installed"))

        assertTrue(NeoticaReleaseUtils.isNewerNeoticaTag("donut-v0.6.0", "donut-v0.5.4:82af213a99aeb5e5"))
        assertTrue(NeoticaReleaseUtils.isNewerNeoticaTag("froyo-v0.3.0", "froyo-v0.2.1"))
        assertFalse(NeoticaReleaseUtils.isNewerNeoticaTag("donut-v0.6.0", "ota:donut-v0.6.0:1234567890abcdef"))
        assertFalse(NeoticaReleaseUtils.isNewerNeoticaTag("donut-v0.6.0", "ota:donut-v0.7.0:1234567890abcdef"))
        assertFalse(NeoticaReleaseUtils.isNewerNeoticaTag("donut-v0.6.0", "local:test-build.tar.gz"))
        assertTrue(NeoticaReleaseUtils.isNewerNeoticaTag("donut-v0.6.0", null))

        // OTA-installed 0.7.0 MUST NOT be overwritten by older bundled 0.6.0 even if romVersion bumped
        assertFalse(
            NeoticaReleaseUtils.shouldRefreshRomFromBundledAssets(
                storedRomVersion = 10,
                bundledRomVersion = 11,
                storedFingerprint = "ota:donut-v0.7.0:1111222233334444",
                bundledFingerprint = "donut-v0.6.0:82af213a99aeb5e5"
            )
        )
        // OTA-installed 0.6.0 MUST NOT be overwritten by same bundled 0.6.0
        assertFalse(
            NeoticaReleaseUtils.shouldRefreshRomFromBundledAssets(
                storedRomVersion = 10,
                bundledRomVersion = 10,
                storedFingerprint = "ota:donut-v0.6.0:1111222233334444",
                bundledFingerprint = "donut-v0.6.0:82af213a99aeb5e5"
            )
        )
        // OTA-installed 0.5.4 SHOULD upgrade when APK bundles newer 0.6.0
        assertTrue(
            NeoticaReleaseUtils.shouldRefreshRomFromBundledAssets(
                storedRomVersion = 9,
                bundledRomVersion = 10,
                storedFingerprint = "ota:donut-v0.5.4:1111222233334444",
                bundledFingerprint = "donut-v0.6.0:82af213a99aeb5e5"
            )
        )
        // Non-OTA bundled fingerprint change still refreshes
        assertTrue(
            NeoticaReleaseUtils.shouldRefreshRomFromBundledAssets(
                storedRomVersion = 9,
                bundledRomVersion = 10,
                storedFingerprint = "donut-v0.5.4:aaaa",
                bundledFingerprint = "donut-v0.6.0:bbbb"
            )
        )
        // Non-OTA matching version & fingerprint skips refresh
        assertFalse(
            NeoticaReleaseUtils.shouldRefreshRomFromBundledAssets(
                storedRomVersion = 10,
                bundledRomVersion = 10,
                storedFingerprint = "donut-v0.6.0:bbbb",
                bundledFingerprint = "donut-v0.6.0:bbbb"
            )
        )

        assertEquals("v0.6.0", NeoticaReleaseUtils.displayVersion("ota:donut-v0.6.0:abcdef0123456789"))
        assertEquals("v0.3.0", NeoticaReleaseUtils.displayVersion("froyo-v0.3.0"))
        assertEquals("custom.tar.gz", NeoticaReleaseUtils.displayVersion("local:custom.tar.gz"))
    }
}
