package id.neotica.minidroid

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import id.neotica.minidroid.core.QemudServerCore

/**
 * Android wrapper around shared KMP QemudServerCore connecting live Android SensorManager readings,
 * portrait-lock SharedPreferences, and EmulatorService screen-on notifications.
 */
class QemudServer(
    private val context: Context,
    port: Int = EmulatorService.QEMUD_PORT
) : SensorEventListener {

    companion object {
        private const val PREFS = "minidroid_prefs"
        private const val KEY_LOCK_PORTRAIT = "lock_portrait"

        internal const val BIT_ACCEL = QemudServerCore.BIT_ACCEL
        internal const val BIT_MAG = QemudServerCore.BIT_MAG
        internal const val BIT_ORIENT = QemudServerCore.BIT_ORIENT
        internal const val BIT_TEMP = QemudServerCore.BIT_TEMP

        internal const val MIN_SENSOR_PERIOD_MS = QemudServerCore.MIN_SENSOR_PERIOD_MS
        internal const val LOCKED_STATIC_PERIOD_MS = QemudServerCore.LOCKED_STATIC_PERIOD_MS
        internal const val MAX_SENSOR_PERIOD_MS = QemudServerCore.MAX_SENSOR_PERIOD_MS

        internal fun effectiveSensorPeriodMs(
            requestedDelayMs: Long,
            enabledMask: Int,
            lockPortrait: Boolean
        ): Long = QemudServerCore.effectiveSensorPeriodMs(requestedDelayMs, enabledMask, lockPortrait)

        internal fun parseHwControlScreenState(msg: String): Boolean? =
            QemudServerCore.parseHwControlScreenState(msg)

        @Volatile
        private var activeInstance: QemudServer? = null

        fun isPortraitLocked(context: Context): Boolean {
            val defaultLocked = GuestProfile.width > GuestProfile.height || GuestProfile.isCircular
            return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_LOCK_PORTRAIT, defaultLocked)
        }

        fun setPortraitLocked(context: Context, locked: Boolean) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_LOCK_PORTRAIT, locked)
                .apply()
            activeInstance?.core?.updatePortraitLock(locked)
        }
    }

    private val sensorManager: SensorManager? by lazy {
        context.getSystemService(SensorManager::class.java)
    }

    private val sensorLock = Any()
    private val accel = floatArrayOf(0f, 8.495f, 4.905f)
    private val mag = floatArrayOf(0f, 25f, -40f)
    private val orient = floatArrayOf(0f, -30f, 0f)
    private val rotMatrix = FloatArray(9)
    private val orientRad = FloatArray(3)
    private var hasMag = false

    @Volatile
    private var hostAccelRegistered = false

    @Volatile
    private var hostMagRegistered = false

    private val core = QemudServerCore(
        port = port,
        apiLevel = GuestProfile.apiLevel,
        ramMb = GuestProfile.ramMb,
        lcdDensity = GuestProfile.lcdDensity,
        isCircular = GuestProfile.isCircular,
        initialLockPortrait = isPortraitLocked(context),
        onScreenStateChanged = { screenOn -> EmulatorService.updateScreenOn(screenOn) },
        onSensorDemandChanged = { needAccel, needMag -> updateHostSensorRegistration(needAccel, needMag) }
    )

    fun start() {
        core.updatePortraitLock(isPortraitLocked(context))
        activeInstance = this
        core.start()
    }

    fun stop() {
        if (activeInstance === this) {
            activeInstance = null
        }
        core.stop()
        unregisterHostSensors()
    }

    override fun onSensorChanged(event: SensorEvent) {
        synchronized(sensorLock) {
            when (event.sensor.type) {
                Sensor.TYPE_ACCELEROMETER -> {
                    accel[0] = event.values[0]
                    accel[1] = event.values[1]
                    accel[2] = event.values[2]
                }
                Sensor.TYPE_MAGNETIC_FIELD -> {
                    mag[0] = event.values[0]
                    mag[1] = event.values[1]
                    mag[2] = event.values[2]
                    hasMag = true
                }
                else -> return
            }
            if (hasMag && SensorManager.getRotationMatrix(rotMatrix, null, accel, mag)) {
                SensorManager.getOrientation(rotMatrix, orientRad)
                var az = Math.toDegrees(orientRad[0].toDouble()).toFloat()
                if (az < 0f) az += 360f
                val pitch = Math.toDegrees(orientRad[1].toDouble()).toFloat()
                val roll = -Math.toDegrees(orientRad[2].toDouble()).toFloat()
                orient[0] = az
                orient[1] = pitch
                orient[2] = roll
            } else {
                val ax = accel[0].toDouble()
                val ay = accel[1].toDouble()
                val az = accel[2].toDouble()
                orient[1] = Math.toDegrees(kotlin.math.atan2(-ay, kotlin.math.sqrt(ax * ax + az * az))).toFloat()
                orient[2] = Math.toDegrees(kotlin.math.atan2(ax, az)).toFloat()
            }
            core.updateHostSensors(
                accel[0], accel[1], accel[2],
                mag[0], mag[1], mag[2],
                orient[0], orient[1], orient[2]
            )
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
    }

    private fun updateHostSensorRegistration(needAccel: Boolean, needMag: Boolean) {
        val sm = sensorManager ?: return
        synchronized(sensorLock) {
            if (!needAccel && !needMag) {
                unregisterHostSensorsLocked()
                return
            }
            if (hostAccelRegistered != needAccel || hostMagRegistered != needMag) {
                unregisterHostSensorsLocked()
                try {
                    if (needAccel) {
                        sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
                            sm.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
                            hostAccelRegistered = true
                        }
                    }
                    if (needMag) {
                        sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)?.let {
                            sm.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
                            hostMagRegistered = true
                        }
                    }
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun unregisterHostSensors() {
        synchronized(sensorLock) {
            unregisterHostSensorsLocked()
        }
    }

    private fun unregisterHostSensorsLocked() {
        if (!hostAccelRegistered && !hostMagRegistered) return
        hostAccelRegistered = false
        hostMagRegistered = false
        try {
            sensorManager?.unregisterListener(this)
        } catch (_: Exception) {
        }
    }
}
