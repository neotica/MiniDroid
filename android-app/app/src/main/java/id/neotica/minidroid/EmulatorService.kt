package id.neotica.minidroid

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import java.io.File
import java.net.Inet4Address
import kotlin.concurrent.thread

class EmulatorService : Service() {

    companion object {
        val VNC_DISPLAY: Int get() = 1 + GuestProfile.portOffset
        val VNC_PORT: Int get() = 5900 + VNC_DISPLAY
        val ADB_PORT: Int get() = 15555 + GuestProfile.portOffset
        val QEMUD_PORT: Int get() = 15556 + GuestProfile.portOffset
        val MODEM_PORT: Int get() = QEMUD_PORT
        val AUDIO_PORT: Int get() = 15558 + GuestProfile.portOffset

        const val ACTION_START = "${BuildConfig.APPLICATION_ID}.START"
        const val ACTION_STOP = "${BuildConfig.APPLICATION_ID}.STOP"
        const val ACTION_RESTART = "${BuildConfig.APPLICATION_ID}.RESTART"

        private const val LEGACY_CHANNEL_ID = "minidroid_vm"
        private val CHANNEL_ID: String get() = "minidroid_vm_${GuestProfile.flavorName}"
        private val NOTIF_ID: Int get() = 1001 + GuestProfile.portOffset

        @Volatile
        private var activeService: EmulatorService? = null

        @Volatile
        private var vmStartTimeMs: Long = 0L

        @Volatile
        var currentState: String = "Stopped"
            private set

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var lastError: String? = null
            private set

        @Volatile
        var isScreenOn: Boolean = true
            private set

        private val listeners = mutableSetOf<(String, Boolean) -> Unit>()
        private val screenStateListeners = mutableSetOf<(Boolean) -> Unit>()

        fun addStateListener(listener: (String, Boolean) -> Unit) {
            synchronized(listeners) {
                listeners.add(listener)
            }
            listener(currentState, isRunning)
        }

        fun removeStateListener(listener: (String, Boolean) -> Unit) {
            synchronized(listeners) {
                listeners.remove(listener)
            }
        }

        fun addScreenStateListener(listener: (Boolean) -> Unit) {
            synchronized(screenStateListeners) {
                screenStateListeners.add(listener)
            }
            listener(isScreenOn)
        }

        fun removeScreenStateListener(listener: (Boolean) -> Unit) {
            synchronized(screenStateListeners) {
                screenStateListeners.remove(listener)
            }
        }

        fun updateScreenOn(on: Boolean) {
            if (isScreenOn == on) return
            isScreenOn = on
            val copy = synchronized(screenStateListeners) { screenStateListeners.toList() }
            copy.forEach { it(on) }
        }

        private fun updateState(state: String, running: Boolean, error: String? = null) {
            val wasRunning = isRunning
            currentState = state
            isRunning = running
            if (running && !wasRunning) {
                vmStartTimeMs = System.currentTimeMillis()
                updateScreenOn(true)
            } else if (!running) {
                vmStartTimeMs = 0L
                updateScreenOn(true)
            }
            if (error != null) lastError = error
            val copy = synchronized(listeners) { listeners.toList() }
            copy.forEach { it(state, running) }
            activeService?.onStateUpdated(state, running)
        }

        fun updateRunningNotification(detail: String) {
            if (isRunning) {
                activeService?.postNotification(detail, running = true)
            }
        }

        @Volatile
        private var audioTap: ((ByteArray, Int) -> Unit)? = null

        fun setAudioTap(tap: ((ByteArray, Int) -> Unit)?) {
            audioTap = tap
            activeService?.audioServer?.pcmTap = tap
        }

        fun refreshNotification() {
            val svc = activeService ?: return
            if (svc.inForeground) {
                svc.postNotification(currentState, isRunning)
            }
        }

        fun startVm(context: Context) {
            val intent = Intent(context, EmulatorService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun restartVm(context: Context) {
            val intent = Intent(context, EmulatorService::class.java).setAction(ACTION_RESTART)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopVm(context: Context) {
            val intent = Intent(context, EmulatorService::class.java).setAction(ACTION_STOP)
            context.startService(intent)
        }
    }

    private var qemuProcess: Process? = null
    private var httpServer: SharedHttpServer? = null
    private var qemudServer: QemudServer? = null
    private var audioServer: AudioPlaybackServer? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val procLock = Any()
    @Volatile
    private var inForeground = false
    private var cachedLargeIcon: Bitmap? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        activeService = this
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                inForeground = false
                stopQemuProcess()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RESTART -> {
                beginForeground("Restarting ${GuestProfile.osName}...", running = false)
                thread(name = "MiniDroidRestart") {
                    stopQemuProcess()
                    launchQemu()
                }
            }
            else -> {
                beginForeground("Starting ${GuestProfile.osName}...", running = isRunning)
                synchronized(procLock) {
                    if (qemuProcess?.isAlive == true) {
                        return START_STICKY
                    }
                }
                thread(name = "MiniDroidLaunch") {
                    launchQemu()
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        inForeground = false
        if (activeService === this) {
            activeService = null
        }
        stopQemuProcess()
        cachedLargeIcon?.recycle()
        cachedLargeIcon = null
        super.onDestroy()
    }

    private fun launchQemu() {
        try {
            lastError = null
            updateState("Preparing ${GuestProfile.osName} images...", false)
            ImageInstaller.ensureImagesExtracted(this) { msg ->
                updateState(msg, false)
            }

            val qemuBin = File(applicationInfo.nativeLibraryDir, "libqemu.so")
            if (!qemuBin.exists()) {
                val err = "Missing libqemu.so in ${applicationInfo.nativeLibraryDir}"
                inForeground = false
                updateState("Error: $err", false, err)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return
            }

            val bootLog = ImageInstaller.bootLogFile(this)
            bootLog.delete()

            val machineArg = buildString {
                append("goldfish")
                append(",system=").append(ImageInstaller.systemFile(this@EmulatorService).absolutePath)
                append(",userdata=").append(ImageInstaller.userdataFile(this@EmulatorService).absolutePath)
                append(",cache=").append(ImageInstaller.cacheFile(this@EmulatorService).absolutePath)
                append(",sdcard=").append(ImageInstaller.sdcardFile(this@EmulatorService).absolutePath)
                append(",width=").append(GuestProfile.width)
                append(",height=").append(GuestProfile.height)
            }

            val resolvFile = File(filesDir, "resolv.conf")
            writeHostResolvConf(resolvFile, null)
            registerHostDnsSync(resolvFile)

            if (qemudServer == null) {
                qemudServer = QemudServer(applicationContext, QEMUD_PORT).apply { start() }
            }
            if (audioServer == null) {
                audioServer = AudioPlaybackServer(AUDIO_PORT).apply {
                    pcmTap = audioTap
                    start()
                }
            }

            val tbSizeMb = if (GuestProfile.ramMb >= 256) 128 else 64
            val cmd = listOf(
                qemuBin.absolutePath,
                "-L", filesDir.absolutePath,
                "-accel", "tcg,tb-size=$tbSizeMb",
                "-M", machineArg,
                "-cpu", GuestProfile.cpu,
                "-m", "${GuestProfile.ramMb}M",
                "-kernel", ImageInstaller.kernelFile(this).absolutePath,
                "-initrd", ImageInstaller.ramdiskFile(this).absolutePath,
                "-append", GuestProfile.kernelAppend,
                "-nic", "user,model=smc91c111,hostfwd=tcp:127.0.0.1:$ADB_PORT-:5555",
                "-chardev", "socket,id=audio0,host=127.0.0.1,port=$AUDIO_PORT",
                "-serial", "file:${bootLog.absolutePath}",
                "-serial", "tcp:127.0.0.1:$QEMUD_PORT",
                "-vnc", "127.0.0.1:$VNC_DISPLAY",
                "-display", "none"
            )

            val pb = ProcessBuilder(cmd)
            pb.directory(filesDir)
            pb.environment()["TMPDIR"] = cacheDir.absolutePath
            pb.environment()["SLIRP_RESOLV_CONF"] = resolvFile.absolutePath
            pb.redirectErrorStream(true)

            if (httpServer == null) {
                httpServer = SharedHttpServer(applicationContext).apply { start() }
            }

            updateState("Booting ${GuestProfile.osName}...", true)
            val proc = pb.start()
            synchronized(procLock) {
                qemuProcess = proc
            }

            // Capture QEMU stderr/stdout into a log file for easy debugging
            val qemuLog = File(filesDir, "qemu.log")
            val logThread = thread(name = "QemuLogReader", isDaemon = true) {
                try {
                    proc.inputStream.use { input ->
                        qemuLog.outputStream().use { out ->
                            input.copyTo(out)
                        }
                    }
                } catch (_: Exception) {
                }
            }

            if (GuestProfile.flavorName == "wear" || GuestProfile.flavorName == "wear71") {
                startWearFirstBootSetup(proc)
            }

            val exitCode = proc.waitFor()
            try {
                logThread.join(1000)
            } catch (_: InterruptedException) {
            }
            val exitedOnOwn = synchronized(procLock) {
                if (qemuProcess === proc) {
                    qemuProcess = null
                    true
                } else {
                    false
                }
            }
            if (exitedOnOwn) {
                val errTail = try {
                    qemuLog.takeIf { it.exists() }?.readText()?.takeLast(300) ?: ""
                } catch (_: Exception) {
                    ""
                }
                val msg = if (exitCode == 0) "Stopped" else "QEMU exited ($exitCode): $errTail"
                inForeground = false
                updateState(msg, false, if (exitCode != 0) msg else null)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        } catch (e: Exception) {
            val msg = "Launch failed: ${e.message}"
            inForeground = false
            updateState(msg, false, msg)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    /**
     * Android Wear / Wear OS guests boot into a companion-pairing SetupWizard on a fresh
     * userdata image, and Android 7.1's netd restricts the static eth0 route to UID 0.
     * Wait for sys.boot_completed over local ADB, install the eth0 routing rule (API 25+),
     * and on first boot bypass SetupWizard and launch the watch face directly.
     */
    private fun startWearFirstBootSetup(proc: Process) {
        thread(name = "MiniWearFirstBootSetup", isDaemon = true) {
            val adb = AdbClient()
            val deadlineMs = System.currentTimeMillis() + 6L * 60L * 1000L
            while (proc.isAlive && System.currentTimeMillis() < deadlineMs) {
                try {
                    Thread.sleep(3000)
                } catch (_: InterruptedException) {
                    return@thread
                }
                if (!proc.isAlive) return@thread
                val bootCompleted = try {
                    adb.shell("getprop sys.boot_completed", timeoutMs = 5_000).trim()
                } catch (_: Exception) {
                    ""
                }
                if (bootCompleted != "1") continue

                // On Android 7.1 (API 25), netd installs `32000: from all unreachable` after
                // `23000: uidrange 0-0 lookup main`, blocking non-root apps from using eth0.
                if (GuestProfile.apiLevel >= 25) {
                    try {
                        adb.shell(
                            "ip rule | grep -q '^22000:' || ip rule add pref 22000 lookup main",
                            timeoutMs = 10_000
                        )
                    } catch (_: Exception) {
                    }
                }

                val marker = try {
                    adb.shell("ls /data/misc/.miniwear_setup_done 2>/dev/null || echo MISSING", timeoutMs = 5_000)
                } catch (_: Exception) {
                    continue
                }
                if (!marker.contains("MISSING")) {
                    return@thread
                }

                try {
                    if (GuestProfile.apiLevel >= 25) {
                        adb.shell(
                            "pm disable com.google.android.wearable.setupwizard; " +
                                "am force-stop com.google.android.wearable.setupwizard; " +
                                "settings put global device_provisioned 1; " +
                                "settings put secure user_setup_complete 1; " +
                                "settings put global setup_skipped 1; " +
                                "am start -a android.intent.action.MAIN -c android.intent.category.HOME " +
                                "-n com.google.android.wearable.app/com.google.android.clockwork.home2.activity.HomeActivity2; " +
                                "echo 1 > /data/misc/.miniwear_setup_done",
                            timeoutMs = 180_000
                        )
                    } else {
                        adb.shell(
                            "settings put global device_provisioned 1; " +
                                "settings put secure user_setup_complete 1; " +
                                "pm disable com.google.android.wearable.app/com.google.android.clockwork.home.setup.SyncSettingsActivity; " +
                                "am broadcast -a com.google.android.clockwork.action.SKIP_SETUP; " +
                                "am start -a android.intent.action.MAIN -c android.intent.category.HOME " +
                                "-n com.google.android.wearable.app/com.google.android.clockwork.home.HomeActivity; " +
                                "echo 1 > /data/misc/.miniwear_setup_done",
                            timeoutMs = 90_000
                        )
                    }
                    return@thread
                } catch (_: Exception) {
                    // Retry if package/activity manager is still warming up on first boot
                }
            }
        }
    }

    private fun stopQemuProcess() {
        unregisterHostDnsSync()
        audioServer?.stop()
        audioServer = null
        qemudServer?.stop()
        qemudServer = null
        httpServer?.stop()
        httpServer = null
        synchronized(procLock) {
            val p = qemuProcess
            qemuProcess = null
            if (p != null) {
                try {
                    p.destroy()
                    if (!p.waitFor(1500, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                        p.destroyForcibly()
                    }
                } catch (_: Exception) {
                }
            }
        }
        updateState("Stopped", false)
    }

    private fun writeHostResolvConf(resolvFile: File, linkProps: LinkProperties?) {
        try {
            val cm = getSystemService(ConnectivityManager::class.java)
            val props = linkProps ?: cm?.activeNetwork?.let { cm.getLinkProperties(it) }
            val ipv4Dns = props?.dnsServers
                ?.filterIsInstance<Inet4Address>()
                ?.mapNotNull { it.hostAddress }
                ?.filter { it.isNotBlank() && !it.startsWith("127.") }
                ?: emptyList()

            val servers = LinkedHashSet<String>()
            servers.addAll(ipv4Dns)
            // Always keep public fallbacks in case the host network is IPv6-only or offline at boot
            servers.add("8.8.8.8")
            servers.add("1.1.1.1")

            val content = servers.joinToString(separator = "\n", postfix = "\n") { "nameserver $it" }
            val tmp = File(resolvFile.parentFile, "${resolvFile.name}.tmp")
            tmp.writeText(content)
            if (!tmp.renameTo(resolvFile)) {
                resolvFile.writeText(content)
                tmp.delete()
            }
        } catch (_: Exception) {
        }
    }

    private fun registerHostDnsSync(resolvFile: File) {
        unregisterHostDnsSync()
        try {
            val cm = getSystemService(ConnectivityManager::class.java) ?: return
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    writeHostResolvConf(resolvFile, cm.getLinkProperties(network))
                }

                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                    writeHostResolvConf(resolvFile, linkProperties)
                }
            }
            cm.registerDefaultNetworkCallback(cb)
            networkCallback = cb
        } catch (_: Exception) {
        }
    }

    private fun unregisterHostDnsSync() {
        val cb = networkCallback ?: return
        networkCallback = null
        try {
            val cm = getSystemService(ConnectivityManager::class.java)
            cm?.unregisterNetworkCallback(cb)
        } catch (_: Exception) {
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            // Remove legacy generic channel from earlier builds if present
            if (LEGACY_CHANNEL_ID != CHANNEL_ID) {
                try {
                    nm.deleteNotificationChannel(LEGACY_CHANNEL_ID)
                } catch (_: Exception) {
                }
            }
            val ch = NotificationChannel(
                CHANNEL_ID,
                "${GuestProfile.appTitle} (${GuestProfile.codename}) Status",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Shows when ${GuestProfile.appTitle} (${GuestProfile.osName} ${GuestProfile.codename}) emulator is running"
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun beginForeground(text: String, running: Boolean) {
        inForeground = true
        val notif = buildNotification(text, running)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun onStateUpdated(state: String, running: Boolean) {
        if (inForeground) {
            postNotification(state, running)
        }
    }

    private fun postNotification(text: String, running: Boolean) {
        try {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            nm.notify(NOTIF_ID, buildNotification(text, running))
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS not yet granted on Android 13+; will refresh once granted
        } catch (_: Exception) {
        }
    }

    private fun getLauncherLargeIcon(): Bitmap? {
        cachedLargeIcon?.let { if (!it.isRecycled) return it }
        val drawable = ContextCompat.getDrawable(this, R.drawable.ic_launcher) ?: return null
        val sizePx = (48 * resources.displayMetrics.density).toInt().coerceIn(96, 192)
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, sizePx, sizePx)
        drawable.draw(canvas)
        cachedLargeIcon = bmp
        return bmp
    }

    private fun buildNotification(text: String, running: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            GuestProfile.portOffset,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            100 + GuestProfile.portOffset,
            Intent(this, EmulatorService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val accentColor = try {
            Color.parseColor(GuestProfile.accentColorHex)
        } catch (_: Exception) {
            Color.parseColor("#8BC34A")
        }
        val statusLabel = if (running) "Running" else "Starting"
        val title = "${GuestProfile.emoji} ${GuestProfile.appTitle} • $statusLabel"
        val startedAt = vmStartTimeMs

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val apiLabel = if (GuestProfile.apiLevel > 0) "API ${GuestProfile.apiLevel}" else "M3-rc37"
        builder
            .setContentTitle(title)
            .setContentText(text)
            .setSubText("${GuestProfile.codename} • $apiLabel")
            .setSmallIcon(R.drawable.ic_stat_minidroid)
            .setColor(accentColor)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(Notification.Action.Builder(null, "Stop", stopIntent).build())

        getLauncherLargeIcon()?.let { builder.setLargeIcon(it) }

        if (running && startedAt > 0L) {
            builder.setShowWhen(true)
            builder.setWhen(startedAt)
            builder.setUsesChronometer(true)
        } else {
            builder.setShowWhen(false)
            builder.setUsesChronometer(false)
        }

        return builder.build()
    }
}
