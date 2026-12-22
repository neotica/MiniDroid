package id.neotica.minidroid

import org.junit.Assert.assertEquals
import org.junit.Test

class QemudSensorThrottleTest {

    @Test
    fun portraitLockedStaticAccelThrottlesTo500Ms() {
        val period = QemudServer.effectiveSensorPeriodMs(
            requestedDelayMs = 20L,
            enabledMask = QemudServer.BIT_ACCEL,
            lockPortrait = true
        )
        assertEquals(QemudServer.LOCKED_STATIC_PERIOD_MS, period)
    }

    @Test
    fun portraitLockedWithMagnetometerKeepsResponsiveRate() {
        val period = QemudServer.effectiveSensorPeriodMs(
            requestedDelayMs = 20L,
            enabledMask = QemudServer.BIT_ACCEL or QemudServer.BIT_MAG,
            lockPortrait = true
        )
        assertEquals(QemudServer.MIN_SENSOR_PERIOD_MS, period)
    }

    @Test
    fun unlockedClampsFastRequestsToMinPeriodAndPreservesSlowerRates() {
        assertEquals(
            QemudServer.MIN_SENSOR_PERIOD_MS,
            QemudServer.effectiveSensorPeriodMs(10L, QemudServer.BIT_ACCEL, lockPortrait = false)
        )
        assertEquals(
            200L,
            QemudServer.effectiveSensorPeriodMs(200L, QemudServer.BIT_ACCEL, lockPortrait = false)
        )
        assertEquals(
            QemudServer.MAX_SENSOR_PERIOD_MS,
            QemudServer.effectiveSensorPeriodMs(5000L, QemudServer.BIT_ACCEL, lockPortrait = false)
        )
    }

    @Test
    fun parseHwControlScreenStateHandlesLegacyAndBacklightMessages() {
        assertEquals(false, QemudServer.parseHwControlScreenState("power:screen_state:standby"))
        assertEquals(false, QemudServer.parseHwControlScreenState("power:screen_state:off"))
        assertEquals(true, QemudServer.parseHwControlScreenState("power:screen_state:wake"))
        assertEquals(true, QemudServer.parseHwControlScreenState("power:screen_state:on"))
        assertEquals(false, QemudServer.parseHwControlScreenState("power:light:brightness:lcd_backlight:0"))
        assertEquals(true, QemudServer.parseHwControlScreenState("power:light:brightness:lcd_backlight:180"))
        assertEquals(null, QemudServer.parseHwControlScreenState("vibrator:50"))
        assertEquals(null, QemudServer.parseHwControlScreenState("power:light:brightness:button_backlight:0"))
    }
}
