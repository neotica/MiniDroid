package id.neotica.minidroid

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import id.neotica.minidroid.core.NeoticaReleaseUtils
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    companion object {
        private const val PREFS = "minidroid_prefs"
        private const val KEY_FULLSCREEN = "fullscreen_mode"
        private const val REQ_POST_NOTIFICATIONS = 2001
        const val EXTRA_CHECK_NEOTICA_UPDATE = "check_neotica_update"
    }

    private lateinit var rootLayout: LinearLayout
    private lateinit var topBar: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var recBadgeButton: Button
    private var otaBadgeButton: Button? = null
    private lateinit var emulatorFrame: FrameLayout
    private lateinit var emulatorView: EmulatorView
    private lateinit var dpadDock: FrameLayout
    private lateinit var dpadOverlay: LinearLayout
    private lateinit var bottomContainer: LinearLayout
    private lateinit var primaryNavBar: LinearLayout
    private lateinit var secondaryNavBar: LinearLayout
    private lateinit var keysButton: Button
    private lateinit var shotButton: Button
    private val primaryButtons = mutableListOf<Button>()
    private val heldDpadKeys = mutableSetOf<Int>()
    private var sysLeft = 0
    private var sysTop = 0
    private var sysRight = 0
    private var sysBottom = 0
    private var cutoutLeft = 0
    private var cutoutTop = 0
    private var cutoutRight = 0
    private var cutoutBottom = 0
    private var imeBottom = 0
    private var isFullscreen = false
    private var isDpadVisible = false
    private var selectedSkin: DeviceSkinSpec = DeviceSkins.NONE
    private var vncClient: VncClient? = null
    private var screenRecorder: ScreenRecorder? = null
    private var adbPollerRunning = false
    @Volatile
    private var availableOtaRelease: NeoticaReleaseInfo? = null
    @Volatile
    private var isOtaUpdating = false

    private val stateListener: (String, Boolean) -> Unit = { state, running ->
        runOnUiThread {
            statusText.text = state
            if (running && vncClient == null) {
                connectVnc()
            } else if (!running) {
                stopScreenRecording()
                disconnectVnc()
            }
        }
    }

    private val screenStateListener: (Boolean) -> Unit = { screenOn ->
        runOnUiThread {
            emulatorView.isScreenOff = !screenOn
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyPortraitLock(QemudServer.isPortraitLocked(this))
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#121417"))
        }
        rootLayout = root

        // Top toolbar
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#1A1E24"))
            setPadding(dp(10), dp(8), dp(8), dp(8))
        }

        val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(TextView(this).apply {
            text = GuestProfile.appTitle
            textSize = 14.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#9CCC65"))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        statusText = TextView(this).apply {
            text = "Starting..."
            textSize = 10.5f
            setTextColor(Color.parseColor("#9AA4B2"))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        titleCol.addView(statusText)

        topBar.addView(
            titleCol,
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            }
        )
        recBadgeButton = makeTopButton("● REC 00:00", "#B71C1C") {
            stopScreenRecording()
        }.apply {
            visibility = View.GONE
            setTypeface(null, Typeface.BOLD)
        }
        topBar.addView(
            recBadgeButton,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(6)
            }
        )
        if (NeoticaOtaUpdater.isSupported()) {
            otaBadgeButton = makeTopButton("⬆ OTA", "#5A65B8") {
                openNeoticaOtaUpdater(preferCached = true)
            }.apply {
                visibility = View.GONE
                setTypeface(null, Typeface.BOLD)
            }
            topBar.addView(
                otaBadgeButton,
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(6)
                }
            )
        }
        topBar.addView(
            makeTopButton("Logcat", "#334155") {
                showLogcatDialog()
            },
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(6)
            }
        )
        topBar.addView(
            makeTopButton("APKs / Files", "#4E7A28") {
                startActivity(Intent(this, SharedStorageActivity::class.java))
            },
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(6)
            }
        )
        topBar.addView(
            makeTopButton("⋮", "#2B313B") { showPowerMenu() }.apply {
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
                minWidth = dp(44)
                minimumWidth = dp(44)
                setPadding(dp(12), dp(6), dp(12), dp(6))
            }
        )
        root.addView(topBar)

        // Center guest live screen + optional emulated D-Pad overlay
        emulatorFrame = FrameLayout(this)
        emulatorView = EmulatorView(this)
        emulatorFrame.addView(
            emulatorView,
            FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )
        dpadOverlay = buildDpadOverlay()
        emulatorFrame.addView(
            dpadOverlay,
            FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(12)
                marginStart = dp(12)
                marginEnd = dp(12)
            }
        )
        root.addView(
            emulatorFrame,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = 8
                bottomMargin = 8
            }
        )

        // Dedicated D-Pad dock between the guest screen and bottom bar (used by Sooner in portrait)
        dpadDock = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#121417"))
            visibility = View.GONE
        }
        root.addView(
            dpadDock,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
        )

        // Bottom controls container:
        // Row 1 (right under the emulator screen): Back, Home, Menu, Recent
        // Row 2 (below Row 1): Search, Keys (long-press for Keyboard / D-Pad), Shot (long-press to Record), Fullscreen
        bottomContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#1A1E24"))
        }

        primaryNavBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(8), dp(8), dp(6))
        }
        primaryButtons.clear()
        listOf(
            makePrimaryNavButton("← Back") { vncClient?.tapKey(0xFF1B) },           // Esc -> KEY_BACK
            makePrimaryNavButton("⌂ Home") { vncClient?.tapKey(0xFF50) },           // Home -> KEY_HOME
            makePrimaryNavButton("☰ Menu") { vncClient?.tapKey(0xFFBE) },           // F1 -> MENU (also unlocks!)
            makePrimaryNavButton("▢ Recent") { vncClient?.holdKey(0xFF50, 750L) }   // Long-press Home -> Recent Apps
        ).forEach { btn ->
            primaryButtons.add(btn)
            primaryNavBar.addView(btn, primaryNavParams())
        }
        bottomContainer.addView(primaryNavBar)

        secondaryNavBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(12, 4, 12, 16)
        }
        secondaryNavBar.addView(makeNavButton("⌕ Search", "#20262E") { vncClient?.tapKey(0xFFC2) }, navParams()) // F5 -> KEY_SEARCH
        keysButton = makeNavButton("⌨ Keys", "#20262E") {
            if (isDpadVisible) {
                setDpadVisible(false)
            } else {
                toggleSoftKeyboard()
            }
        }.apply {
            setOnLongClickListener {
                showInputModeDialog()
                true
            }
        }
        secondaryNavBar.addView(keysButton, navParams())
        shotButton = makeNavButton("📷 Shot", "#20262E") {
            if (screenRecorder?.isRecording == true) {
                stopScreenRecording()
            } else {
                takeScreenshot()
            }
        }.apply {
            setOnLongClickListener {
                toggleScreenRecording()
                true
            }
        }
        secondaryNavBar.addView(shotButton, navParams())
        val lockKeysym = if (GuestProfile.apiLevel <= 7) 0xFF57 else 0xFFC4
        secondaryNavBar.addView(
            makeNavButton("🔒 Lock", "#20262E") {
                vncClient?.tapKey(lockKeysym) // ENDCALL (API <= 7) or POWER (API >= 8)
            }.apply {
                setOnLongClickListener {
                    vncClient?.holdKey(lockKeysym, 1000L) // Long-press -> Power Off dialog
                    true
                }
            },
            navParams()
        )
        secondaryNavBar.addView(makeNavButton("⛶ Full", "#20262E") { setFullscreen(true) }, navParams())
        bottomContainer.addView(secondaryNavBar)

        root.addView(bottomContainer)

        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(rootLayout) { _, insets ->
            val sys = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            sysLeft = sys.left
            sysTop = sys.top
            sysRight = sys.right
            sysBottom = sys.bottom
            cutoutLeft = cutout.left
            cutoutTop = cutout.top
            cutoutRight = cutout.right
            cutoutBottom = cutout.bottom
            imeBottom = ime.bottom
            applyInsetsPadding()
            insets
        }
        selectedSkin = DeviceSkins.getSelected(this)
        applyOrientationChrome(resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
        if (GuestProfile.flavorName == "sooner") {
            setDpadVisible(true)
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isFullscreen) {
                    setFullscreen(false)
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        })

        val savedFullscreen = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_FULLSCREEN, false)
        setFullscreen(savedFullscreen, persist = false, showHint = savedFullscreen)

        ensureNotificationPermission()

        EmulatorService.addStateListener(stateListener)
        EmulatorService.addScreenStateListener(screenStateListener)
        if (!EmulatorService.isRunning) {
            EmulatorService.startVm(this)
        } else {
            connectVnc()
        }
        startAdbStatusPoller()

        if (NeoticaOtaUpdater.isSupported()) {
            if (intent?.getBooleanExtra(EXTRA_CHECK_NEOTICA_UPDATE, false) == true) {
                intent.removeExtra(EXTRA_CHECK_NEOTICA_UPDATE)
                openNeoticaOtaUpdater(preferCached = false)
            } else {
                checkNeoticaOtaSilently()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (NeoticaOtaUpdater.isSupported() && intent.getBooleanExtra(EXTRA_CHECK_NEOTICA_UPDATE, false)) {
            intent.removeExtra(EXTRA_CHECK_NEOTICA_UPDATE)
            openNeoticaOtaUpdater(preferCached = false)
        }
    }

    private fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_POST_NOTIFICATIONS)
            }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_POST_NOTIFICATIONS &&
            grantResults.isNotEmpty() &&
            grantResults[0] == PackageManager.PERMISSION_GRANTED
        ) {
            EmulatorService.refreshNotification()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyOrientationChrome(newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE)
    }

    override fun onPause() {
        releaseHeldDpadKeys()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && isFullscreen) {
            applySystemBars(true)
        }
    }

    override fun onDestroy() {
        stopScreenRecording()
        releaseHeldDpadKeys()
        adbPollerRunning = false
        EmulatorService.removeStateListener(stateListener)
        EmulatorService.removeScreenStateListener(screenStateListener)
        disconnectVnc()
        super.onDestroy()
    }

    private fun connectVnc() {
        disconnectVnc()
        val client = VncClient(
            onConnected = { w, h ->
                EmulatorService.updateRunningNotification("${GuestProfile.osName} (${w}×${h}) • Tap to return")
                runOnUiThread {
                    val hint = when {
                        GuestProfile.isCircular -> "Swipe or tap to interact"
                        GuestProfile.flavorName == "sooner" -> "Use D-Pad or tap to interact"
                        else -> "Tap Menu to unlock"
                    }
                    statusText.text = "${GuestProfile.osName} (${w}×${h}) • $hint"
                }
            },
            onFrame = { rgb565Bytes, w, h ->
                emulatorView.updateFrame(rgb565Bytes, w, h)
            },
            onDisconnected = { reason ->
                runOnUiThread {
                    if (EmulatorService.isRunning) {
                        statusText.text = "Waiting for display ($reason)"
                    }
                }
            }
        )
        vncClient = client
        emulatorView.vncClient = client
        client.start()
    }

    private fun disconnectVnc() {
        releaseHeldDpadKeys()
        vncClient?.stop()
        vncClient = null
        emulatorView.vncClient = null
    }

    private fun startAdbStatusPoller() {
        adbPollerRunning = true
        val adb = AdbClient()
        thread(name = "AdbStatusPoll", isDaemon = true) {
            while (adbPollerRunning) {
                try {
                    Thread.sleep(3000)
                } catch (_: InterruptedException) {
                    break
                }
                if (EmulatorService.isRunning && adb.isReady()) {
                    runOnUiThread {
                        if (statusText.text.contains("Waiting") || statusText.text.contains("Booting")) {
                            statusText.text = "${GuestProfile.osName} • ADB Ready"
                        }
                    }
                }
            }
        }
    }

    private fun toggleSoftKeyboard() {
        val imeVisible = imeBottom > 0 ||
            ViewCompat.getRootWindowInsets(rootLayout)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        if (imeVisible) {
            hideSoftKeyboard()
        } else {
            showSoftKeyboard()
        }
    }

    private fun showSoftKeyboard() {
        emulatorView.requestFocus()
        val imm = getSystemService(InputMethodManager::class.java)
        imm?.showSoftInput(emulatorView, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideSoftKeyboard() {
        val imm = getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(emulatorView.windowToken, 0)
    }

    private fun showInputModeDialog() {
        val items = arrayOf(
            "⌨ Default Keyboard",
            if (isDpadVisible) "✚ Hide Emulated D-Pad" else "✚ Emulated D-Pad"
        )
        AlertDialog.Builder(this)
            .setTitle("Input Mode")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        setDpadVisible(false)
                        showSoftKeyboard()
                    }
                    1 -> {
                        val next = !isDpadVisible
                        if (next) hideSoftKeyboard()
                        setDpadVisible(next)
                    }
                }
            }
            .show()
    }

    private fun setDpadVisible(visible: Boolean) {
        isDpadVisible = visible
        if (!visible) {
            releaseHeldDpadKeys()
        }
        dpadOverlay.visibility = if (visible) View.VISIBLE else View.GONE
        keysButton.text = if (visible) "✚ D-Pad" else "⌨ Keys"
        keysButton.setBackgroundColor(Color.parseColor(if (visible) "#365314" else "#20262E"))
    }

    private fun releaseHeldDpadKeys() {
        val client = vncClient
        val copy = heldDpadKeys.toList()
        heldDpadKeys.clear()
        if (client != null) {
            for (sym in copy) {
                client.sendKey(sym, false)
            }
        }
    }

    private fun buildDpadOverlay(): LinearLayout {
        val bg = GradientDrawable().apply {
            setColor(Color.parseColor("#CC181D24"))
            cornerRadius = dp(16).toFloat()
            setStroke(dp(1), Color.parseColor("#449CCC65"))
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = bg
            setPadding(dp(8), dp(8), dp(8), dp(8))
            visibility = View.GONE
            elevation = dp(8).toFloat()
        }

        val cellSize = dp(52)
        val cellMargin = dp(3)
        fun cellParams() = LinearLayout.LayoutParams(cellSize, cellSize).apply {
            setMargins(cellMargin, cellMargin, cellMargin, cellMargin)
        }
        fun spacer() = View(this)

        val closeBtn = TextView(this).apply {
            text = "✕"
            gravity = Gravity.CENTER
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#9AA4B2"))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#88262D38"))
                cornerRadius = dp(12).toFloat()
            }
            setOnClickListener { setDpadVisible(false) }
        }

        val rowTop = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        rowTop.addView(spacer(), cellParams())
        rowTop.addView(makeDpadButton("▲", 0xFF52, isCenter = false), cellParams())
        rowTop.addView(closeBtn, cellParams())

        val rowMid = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        rowMid.addView(makeDpadButton("◀", 0xFF51, isCenter = false), cellParams())
        rowMid.addView(makeDpadButton("OK", 0xFF8D, isCenter = true), cellParams())
        rowMid.addView(makeDpadButton("▶", 0xFF53, isCenter = false), cellParams())

        val rowBot = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        rowBot.addView(spacer(), cellParams())
        rowBot.addView(makeDpadButton("▼", 0xFF54, isCenter = false), cellParams())
        rowBot.addView(spacer(), cellParams())

        panel.addView(rowTop)
        panel.addView(rowMid)
        panel.addView(rowBot)
        return panel
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun makeDpadButton(label: String, keysym: Int, isCenter: Boolean): TextView {
        val idleColor = Color.parseColor(if (isCenter) "#E6364A22" else "#E6262D38")
        val pressedColor = Color.parseColor("#FF558B2F")
        val idleStroke = Color.parseColor(if (isCenter) "#999CCC65" else "#55FFFFFF")
        val pressedStroke = Color.parseColor("#FF9CCC65")

        val bg = GradientDrawable().apply {
            setColor(idleColor)
            cornerRadius = dp(if (isCenter) 26 else 12).toFloat()
            setStroke(dp(1), idleStroke)
        }

        return TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            textSize = if (isCenter) 13f else 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = bg
            setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        bg.setColor(pressedColor)
                        bg.setStroke(dp(1), pressedStroke)
                        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        if (heldDpadKeys.add(keysym)) {
                            vncClient?.sendKey(keysym, true)
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        bg.setColor(idleColor)
                        bg.setStroke(dp(1), idleStroke)
                        if (heldDpadKeys.remove(keysym)) {
                            vncClient?.sendKey(keysym, false)
                        }
                        true
                    }
                    else -> true
                }
            }
        }
    }

    private fun applyInsetsPadding() {
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val topPadL = dp(if (landscape) 8 else 10)
        val topPadR = dp(8)
        val topPadV = dp(if (landscape) 4 else 8)
        if (isFullscreen) {
            topBar.setPadding(topPadL, topPadV, topPadR, topPadV)
            emulatorFrame.setPadding(cutoutLeft, cutoutTop, cutoutRight, 0)
            dpadDock.setPadding(cutoutLeft, 0, cutoutRight, 0)
            bottomContainer.setPadding(cutoutLeft, 0, cutoutRight, maxOf(cutoutBottom, imeBottom))
        } else {
            topBar.setPadding(topPadL + sysLeft, topPadV + sysTop, topPadR + sysRight, topPadV)
            emulatorFrame.setPadding(sysLeft, 0, sysRight, 0)
            dpadDock.setPadding(sysLeft, 0, sysRight, 0)
            bottomContainer.setPadding(sysLeft, 0, sysRight, maxOf(sysBottom, imeBottom))
        }
    }

    private fun applyOrientationChrome(landscape: Boolean) {
        if (landscape) {
            primaryNavBar.setPadding(dp(6), dp(4), dp(6), dp(4))
            secondaryNavBar.setPadding(dp(8), dp(2), dp(8), dp(6))
            primaryButtons.forEach { btn ->
                btn.minHeight = dp(38)
                btn.minimumHeight = dp(38)
                btn.setPadding(dp(4), dp(6), dp(4), dp(6))
            }
        } else {
            primaryNavBar.setPadding(dp(8), dp(8), dp(8), dp(6))
            secondaryNavBar.setPadding(12, 4, 12, 16)
            primaryButtons.forEach { btn ->
                btn.minHeight = dp(56)
                btn.minimumHeight = dp(56)
                btn.setPadding(dp(4), dp(14), dp(4), dp(14))
            }
        }
        applyInsetsPadding()
        val activeSkin = if (!landscape &&
            DeviceSkins.isCompatibleWithGuest(
                selectedSkin,
                GuestProfile.width,
                GuestProfile.height,
                GuestProfile.isCircular
            )
        ) {
            selectedSkin
        } else {
            DeviceSkins.NONE
        }
        emulatorView.deviceSkin = activeSkin
        primaryNavBar.visibility = if (activeSkin.hasBuiltInNavKeys) View.GONE else View.VISIBLE

        val dockSoonerPortrait = GuestProfile.flavorName == "sooner" && !landscape
        emulatorView.wrapAspectHeight = dockSoonerPortrait
        emulatorView.alignTop = dockSoonerPortrait

        val viewLp = emulatorView.layoutParams as? FrameLayout.LayoutParams
        if (viewLp != null) {
            val desiredH = if (dockSoonerPortrait) LayoutParams.WRAP_CONTENT else LayoutParams.MATCH_PARENT
            if (viewLp.height != desiredH) {
                viewLp.height = desiredH
                emulatorView.layoutParams = viewLp
            }
        }

        val frameLp = emulatorFrame.layoutParams as? LinearLayout.LayoutParams
        if (frameLp != null) {
            if (dockSoonerPortrait) {
                frameLp.height = LayoutParams.WRAP_CONTENT
                frameLp.weight = 0f
                frameLp.topMargin = 0
                frameLp.bottomMargin = 0
            } else {
                val vMargin = if (isFullscreen || landscape) 0 else 8
                frameLp.height = 0
                frameLp.weight = 1f
                frameLp.topMargin = vMargin
                frameLp.bottomMargin = vMargin
            }
            emulatorFrame.layoutParams = frameLp
        }

        if (dockSoonerPortrait) {
            dpadDock.visibility = View.VISIBLE
            if (dpadOverlay.parent !== dpadDock) {
                (dpadOverlay.parent as? android.view.ViewGroup)?.removeView(dpadOverlay)
                dpadDock.addView(
                    dpadOverlay,
                    FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        gravity = Gravity.CENTER
                    }
                )
            }
        } else {
            dpadDock.visibility = View.GONE
            if (dpadOverlay.parent !== emulatorFrame) {
                (dpadOverlay.parent as? android.view.ViewGroup)?.removeView(dpadOverlay)
                emulatorFrame.addView(
                    dpadOverlay,
                    FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        gravity = if (landscape) {
                            Gravity.BOTTOM or Gravity.START
                        } else {
                            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                        }
                        bottomMargin = dp(12)
                        marginStart = dp(12)
                        marginEnd = dp(12)
                    }
                )
            } else {
                val dpadLp = dpadOverlay.layoutParams as? FrameLayout.LayoutParams
                if (dpadLp != null) {
                    dpadLp.gravity = if (landscape) {
                        Gravity.BOTTOM or Gravity.START
                    } else {
                        Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    }
                    dpadOverlay.layoutParams = dpadLp
                }
            }
        }
    }

    private fun setFullscreen(enabled: Boolean, persist: Boolean = true, showHint: Boolean = true) {
        isFullscreen = enabled
        if (persist) {
            getSharedPreferences(PREFS, MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_FULLSCREEN, enabled)
                .apply()
        }
        topBar.visibility = if (enabled) View.GONE else View.VISIBLE
        secondaryNavBar.visibility = if (enabled) View.GONE else View.VISIBLE

        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        applyOrientationChrome(landscape)
        if (enabled) {
            primaryNavBar.setPadding(dp(6), dp(4), dp(6), dp(6))
            if (showHint) {
                Toast.makeText(
                    this,
                    "Fullscreen ON — navigate back (Back button or swipe from edge) to exit",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
        applySystemBars(enabled)
        applyInsetsPadding()
        ViewCompat.requestApplyInsets(rootLayout)
    }

    private fun applySystemBars(hide: Boolean) {
        val attrs = window.attributes
        attrs.layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else if (hide) {
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        } else {
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
        }
        window.attributes = attrs

        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
        if (hide) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private val isLandscapeGuest: Boolean
        get() = GuestProfile.width > GuestProfile.height && GuestProfile.flavorName != "sooner"

    private fun applyPortraitLock(locked: Boolean) {
        requestedOrientation = if (locked) {
            if (isLandscapeGuest) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    private fun takeScreenshot() {
        val bmp = emulatorView.captureFramebuffer()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = when (GuestProfile.flavorName) {
            "wear" -> "MiniWear_$stamp.png"
            "wear71" -> "MiniWear71_$stamp.png"
            "neoticaDonut" -> "NeoticaOS_1.6_$stamp.png"
            "neoticaFroyo" -> "NeoticaOS_2.2_$stamp.png"
            else -> "MiniDroid_${GuestProfile.flavorName}_$stamp.png"
        }

        thread(name = "TakeScreenshot", isDaemon = true) {
            try {
                val savedLocation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                        put(
                            MediaStore.Images.Media.RELATIVE_PATH,
                            "${Environment.DIRECTORY_PICTURES}/MiniDroid"
                        )
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                    val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                        ?: throw IllegalStateException("MediaStore insert failed")
                    try {
                        contentResolver.openOutputStream(uri)?.use { out ->
                            if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                                throw IllegalStateException("PNG encode failed")
                            }
                        } ?: throw IllegalStateException("Cannot open screenshot output stream")
                        val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                        contentResolver.update(uri, done, null, null)
                    } catch (e: Exception) {
                        contentResolver.delete(uri, null, null)
                        throw e
                    }
                    "Pictures/MiniDroid/$fileName"
                } else {
                    val dir = File(
                        getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: ImageInstaller.defaultSharedDir(this),
                        "MiniDroid"
                    ).apply { mkdirs() }
                    val outFile = File(dir, fileName)
                    FileOutputStream(outFile).use { out ->
                        if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                            throw IllegalStateException("PNG encode failed")
                        }
                    }
                    MediaScannerConnection.scanFile(this, arrayOf(outFile.absolutePath), arrayOf("image/png"), null)
                    outFile.absolutePath
                }

                runOnUiThread {
                    Toast.makeText(this, "Screenshot saved: $savedLocation", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Screenshot failed: ${e.message}", Toast.LENGTH_LONG).show()
                }
            } finally {
                bmp.recycle()
            }
        }
    }

    private fun toggleScreenRecording() {
        if (screenRecorder?.isRecording == true) {
            stopScreenRecording()
        } else {
            startScreenRecording()
        }
    }

    private fun startScreenRecording() {
        if (screenRecorder?.isRecording == true) return
        if (!EmulatorService.isRunning) {
            Toast.makeText(this, "Start the emulator before recording", Toast.LENGTH_SHORT).show()
            return
        }
        val recorder = ScreenRecorder(
            context = applicationContext,
            sizeProvider = { emulatorView.framebufferSize() },
            frameDrawer = { canvas, outW, outH ->
                emulatorView.drawFramebufferForRecording(canvas, outW, outH)
            },
            flavorName = GuestProfile.flavorName,
            onStateChanged = { active, elapsedMs ->
                runOnUiThread {
                    if (!isDestroyed) {
                        updateRecordingUi(active, elapsedMs)
                    }
                }
            },
            onFinished = { result ->
                runOnUiThread {
                    screenRecorder = null
                    if (!isDestroyed) {
                        updateRecordingUi(false, 0L)
                        result.onSuccess { savedPath ->
                            Toast.makeText(this, "Recording saved: $savedPath", Toast.LENGTH_LONG).show()
                        }.onFailure { err ->
                            Toast.makeText(this, "Recording failed: ${err.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        )
        screenRecorder = recorder
        if (recorder.start()) {
            Toast.makeText(this, "Recording guest screen & audio — tap ⏹ to stop", Toast.LENGTH_SHORT).show()
        } else {
            screenRecorder = null
        }
    }

    private fun stopScreenRecording() {
        val recorder = screenRecorder ?: return
        if (recorder.isRecording) {
            recorder.stop()
        }
    }

    private fun updateRecordingUi(active: Boolean, elapsedMs: Long) {
        if (active) {
            val formatted = ScreenRecorder.formatElapsed(elapsedMs)
            recBadgeButton.text = "● REC $formatted"
            recBadgeButton.visibility = View.VISIBLE
            shotButton.text = "⏹ $formatted"
            shotButton.setBackgroundColor(Color.parseColor("#B71C1C"))
        } else {
            recBadgeButton.visibility = View.GONE
            shotButton.text = "📷 Shot"
            shotButton.setBackgroundColor(Color.parseColor("#20262E"))
        }
    }

    private fun showPowerMenu() {
        val portraitLocked = QemudServer.isPortraitLocked(this)
        val sdMb = ImageInstaller.getCurrentSdCardSizeMb(this)
        val lockOrientationName = if (isLandscapeGuest) "Landscape" else "Portrait"
        val recActive = screenRecorder?.isRecording == true
        val recLabel = if (recActive) {
            "Stop Screen Recording (${ScreenRecorder.formatElapsed(screenRecorder?.elapsedMs ?: 0L)})"
        } else {
            "Start Screen Recording (MP4)"
        }
        val availableSkins = DeviceSkins.availableForGuest(
            GuestProfile.width,
            GuestProfile.height,
            GuestProfile.isCircular
        )

        val entries = mutableListOf<Pair<String, () -> Unit>>()
        if (NeoticaOtaUpdater.isSupported()) {
            val installedFp = ImageInstaller.getInstalledFingerprint(this)
            val installedVer = NeoticaReleaseUtils.displayVersion(installedFp)
            val otaLabel = availableOtaRelease?.let {
                "⬆ NeoticaOS Firmware Update (New: ${it.displayVersion})"
            } ?: "Check NeoticaOS Firmware Update ($installedVer)"
            entries += otaLabel to { openNeoticaOtaUpdater(preferCached = false) }
        }
        entries += "Take Screenshot" to { takeScreenshot() }
        entries += recLabel to { toggleScreenRecording() }
        if (availableSkins.size > 1) {
            entries += "Device Skin: ${selectedSkin.displayName}" to { showDeviceSkinDialog(availableSkins) }
        }
        entries += (if (isDpadVisible) "Emulated D-Pad: ON (Hide)" else "Emulated D-Pad: OFF (Show)") to {
            val next = !isDpadVisible
            if (next) hideSoftKeyboard()
            setDpadVisible(next)
        }
        entries += (if (isFullscreen) "Fullscreen: ON (Exit Fullscreen)" else "Fullscreen: OFF (Enter Fullscreen)") to {
            setFullscreen(!isFullscreen)
        }
        entries += (if (portraitLocked) "Auto-Rotation: OFF ($lockOrientationName Locked)" else "Auto-Rotation: ON (Lock $lockOrientationName)") to {
            val nextLocked = !portraitLocked
            QemudServer.setPortraitLocked(this, nextLocked)
            applyPortraitLock(nextLocked)
            Toast.makeText(
                this,
                if (nextLocked) "$lockOrientationName locked (auto-rotation OFF)" else "Auto-rotation ON",
                Toast.LENGTH_SHORT
            ).show()
        }
        entries += "Storage / SD Card Size ($sdMb MB)" to { showStorageDialog() }
        entries += "Logcat (AndroidRuntime)" to { showLogcatDialog() }
        entries += "Power Button (Wake / Sleep)" to {
            vncClient?.tapKey(if (GuestProfile.apiLevel <= 7) 0xFF57 else 0xFFC4) // ENDCALL / KEY_POWER
        }
        entries += "Guest Volume Up" to { vncClient?.tapKey(0xFFC6) } // F9 -> KEY_VOLUMEUP
        entries += "Guest Volume Down" to { vncClient?.tapKey(0xFFC5) } // F8 -> KEY_VOLUMEDOWN
        entries += "Camera Shutter Button" to { vncClient?.tapKey(0xFFC3) } // F6 -> KEY_CAMERA
        entries += "Reboot ${GuestProfile.osName}" to {
            stopScreenRecording()
            disconnectVnc()
            EmulatorService.restartVm(this)
        }
        entries += "View Boot / QEMU Logs" to { showLogsDialog() }
        entries += "Factory Reset Userdata" to { confirmFactoryReset() }
        entries += "Shut Down Emulator" to {
            stopScreenRecording()
            disconnectVnc()
            EmulatorService.stopVm(this)
            finish()
        }

        val items = entries.map { it.first }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("${GuestProfile.appTitle} Controls")
            .setItems(items) { _, which ->
                entries.getOrNull(which)?.second?.invoke()
            }
            .show()
    }

    private fun checkNeoticaOtaSilently() {
        thread(name = "NeoticaOtaCheck", isDaemon = true) {
            val latest = NeoticaOtaUpdater.fetchLatestRelease() ?: return@thread
            val installedFp = ImageInstaller.getInstalledFingerprint(applicationContext)
            val hasUpdate = NeoticaReleaseUtils.isNewerNeoticaTag(latest.tagName, installedFp)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (hasUpdate) {
                    availableOtaRelease = latest
                    otaBadgeButton?.apply {
                        text = "⬆ ${latest.displayVersion}"
                        visibility = View.VISIBLE
                    }
                } else {
                    availableOtaRelease = null
                    otaBadgeButton?.visibility = View.GONE
                }
            }
        }
    }

    private fun openNeoticaOtaUpdater(preferCached: Boolean) {
        if (isOtaUpdating) {
            Toast.makeText(this, "A NeoticaOS firmware update is already in progress", Toast.LENGTH_SHORT).show()
            return
        }
        val installedFp = ImageInstaller.getInstalledFingerprint(this)
        val cached = availableOtaRelease
        if (preferCached && cached != null && NeoticaReleaseUtils.isNewerNeoticaTag(cached.tagName, installedFp)) {
            showNeoticaOtaDialog(cached, installedFp, hasUpdate = true)
            return
        }

        val checkingMsg = TextView(this).apply {
            text = "Checking GitHub Releases for the latest ${GuestProfile.osName} firmware..."
            setPadding(dp(20), dp(16), dp(20), dp(16))
        }
        val checkingDialog = AlertDialog.Builder(this)
            .setTitle("NeoticaOS OTA Update")
            .setView(checkingMsg)
            .setCancelable(true)
            .show()

        thread(name = "NeoticaOtaManualCheck", isDaemon = true) {
            val result = runCatching { NeoticaOtaUpdater.fetchLatestReleaseOrThrow() }
            val currentFp = ImageInstaller.getInstalledFingerprint(applicationContext)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (checkingDialog.isShowing) checkingDialog.dismiss()
                result.onSuccess { latest ->
                    val hasUpdate = NeoticaReleaseUtils.isNewerNeoticaTag(latest.tagName, currentFp)
                    if (hasUpdate) {
                        availableOtaRelease = latest
                        otaBadgeButton?.apply {
                            text = "⬆ ${latest.displayVersion}"
                            visibility = View.VISIBLE
                        }
                    } else {
                        availableOtaRelease = null
                        otaBadgeButton?.visibility = View.GONE
                    }
                    showNeoticaOtaDialog(latest, currentFp, hasUpdate)
                }.onFailure { err ->
                    AlertDialog.Builder(this)
                        .setTitle("Could Not Check for Updates")
                        .setMessage("Failed to reach NeoticaOS releases:\n${err.message ?: "Unknown network error"}")
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
        }
    }

    private fun showNeoticaOtaDialog(
        release: NeoticaReleaseInfo,
        installedFp: String?,
        hasUpdate: Boolean
    ) {
        val currentVer = NeoticaReleaseUtils.displayVersion(installedFp)
        val otaSuffix = if (NeoticaReleaseUtils.isOtaFingerprint(installedFp)) " (OTA)" else " (Bundled)"
        val sizeStr = if (release.assetSizeBytes > 0L) {
            String.format(Locale.US, " (%.1f MB)", release.assetSizeBytes / (1024.0 * 1024.0))
        } else {
            ""
        }
        val notesSnippet = release.releaseNotes
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .take(8)
            .joinToString("\n")
            .take(500)

        val message = buildString {
            append("Installed: $currentVer$otaSuffix\n")
            append("Latest: ${release.displayVersion}$sizeStr (${release.tagName})\n\n")
            if (hasUpdate) {
                append("A newer ${GuestProfile.osName} firmware is available directly from NeoticaOS releases — no MiniDroid app update needed!\n\n")
            } else {
                append("Your ${GuestProfile.osName} firmware is already up to date.\n\n")
            }
            if (notesSnippet.isNotEmpty()) {
                append("Release notes:\n$notesSnippet\n\n")
            }
            append("Your installed apps, /data, and virtual SD card are preserved. ${GuestProfile.osName} will reboot automatically after SHA-256 verification.")
        }

        AlertDialog.Builder(this)
            .setTitle(if (hasUpdate) "Update ${GuestProfile.osName} to ${release.displayVersion}?" else "${GuestProfile.osName} Is Up to Date")
            .setMessage(message)
            .setPositiveButton(if (hasUpdate) "Download & Update" else "Reinstall ${release.displayVersion}") { _, _ ->
                startNeoticaOtaInstall(release)
            }
            .setNegativeButton(if (hasUpdate) "Later" else "Close", null)
            .show()
    }

    private fun startNeoticaOtaInstall(release: NeoticaReleaseInfo) {
        if (isOtaUpdating) return
        isOtaUpdating = true
        val cancelled = AtomicBoolean(false)

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(16), dp(22), dp(12))
        }
        val stageText = TextView(this).apply {
            text = "Preparing download for ${release.displayVersion}..."
            textSize = 13.5f
        }
        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            isIndeterminate = true
        }
        container.addView(stageText)
        container.addView(
            progressBar,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12)
            }
        )

        val dialog = AlertDialog.Builder(this)
            .setTitle("Updating ${GuestProfile.osName} (${release.displayVersion})")
            .setView(container)
            .setCancelable(false)
            .setNegativeButton("Cancel", null)
            .show()

        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setOnClickListener {
            cancelled.set(true)
            stageText.text = "Cancelling update..."
            it.isEnabled = false
        }

        thread(name = "NeoticaOtaInstall", isDaemon = true) {
            try {
                val staged = NeoticaOtaUpdater.downloadAndStage(
                    context = applicationContext,
                    release = release,
                    isCancelled = { cancelled.get() },
                    onProgress = { stage, percent ->
                        runOnUiThread {
                            if (!isDestroyed) {
                                stageText.text = stage
                                if (percent != null) {
                                    progressBar.isIndeterminate = false
                                    progressBar.progress = percent
                                } else {
                                    progressBar.isIndeterminate = true
                                }
                            }
                        }
                    }
                )

                // Point of no return: firmware is downloaded, checksum-verified, and extracted.
                runOnUiThread {
                    if (!isDestroyed) {
                        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.isEnabled = false
                        stageText.text = "Stopping emulator to apply firmware..."
                        progressBar.isIndeterminate = true
                        stopScreenRecording()
                        disconnectVnc()
                    }
                }
                EmulatorService.stopVm(applicationContext)
                var waited = 0
                while (EmulatorService.isRunning && waited < 4000) {
                    Thread.sleep(100)
                    waited += 100
                }
                Thread.sleep(300)

                runOnUiThread {
                    if (!isDestroyed) {
                        stageText.text = "Installing ${release.displayVersion} images..."
                    }
                }
                NeoticaOtaUpdater.applyStagedUpdate(applicationContext, staged)

                runOnUiThread {
                    isOtaUpdating = false
                    availableOtaRelease = null
                    otaBadgeButton?.visibility = View.GONE
                    if (!isDestroyed) {
                        if (dialog.isShowing) dialog.dismiss()
                        Toast.makeText(
                            this,
                            "Updated to ${GuestProfile.osName} ${release.displayVersion}! Rebooting...",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                EmulatorService.startVm(applicationContext)
            } catch (_: OtaCancelledException) {
                runOnUiThread {
                    isOtaUpdating = false
                    if (!isDestroyed) {
                        if (dialog.isShowing) dialog.dismiss()
                        Toast.makeText(this, "Firmware update cancelled", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    isOtaUpdating = false
                    if (!isDestroyed) {
                        if (dialog.isShowing) dialog.dismiss()
                        AlertDialog.Builder(this)
                            .setTitle("Firmware Update Failed")
                            .setMessage("Your existing firmware and data were not modified.\n\nError: ${e.message ?: "Unknown error"}")
                            .setPositiveButton("OK", null)
                            .show()
                    }
                }
            }
        }
    }

    private fun showDeviceSkinDialog(availableSkins: List<DeviceSkinSpec>) {
        val labels = availableSkins.map { skin ->
            "${skin.displayName}\n${skin.subtitle}"
        }.toTypedArray()
        val checkedIndex = availableSkins.indexOfFirst { it.id == selectedSkin.id }.coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("Device Skin")
            .setSingleChoiceItems(labels, checkedIndex) { dialog, which ->
                val chosen = availableSkins[which]
                selectedSkin = chosen
                DeviceSkins.setSelected(this, chosen)
                val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                applyOrientationChrome(landscape)
                dialog.dismiss()
                val hint = if (chosen.isFrame) {
                    "${chosen.displayName} enabled — tap keys or drag the trackball!"
                } else {
                    "Device frame hidden (Clean mode)"
                }
                Toast.makeText(this, hint, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showStorageDialog() {
        val currentSdMb = ImageInstaller.getCurrentSdCardSizeMb(this)
        val sizes = Fat32Formatter.SUPPORTED_SIZES_MB
        val labels = sizes.map { mb ->
            val nice = if (mb >= 1024) "${mb / 1024} GB ($mb MB)" else "$mb MB"
            if (mb == currentSdMb) "$nice  (current)" else nice
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Virtual SD Card Size (Internal /data: 512 MB)")
            .setItems(labels) { _, which ->
                val chosenMb = sizes[which]
                val chosenLabel = if (chosenMb >= 1024) "${chosenMb / 1024} GB" else "$chosenMb MB"
                AlertDialog.Builder(this)
                    .setTitle("Resize SD Card to $chosenLabel?")
                    .setMessage(
                        "Creates a fresh $chosenLabel FAT32 virtual SD card and reboots ${GuestProfile.osName}.\n\n" +
                            "Internal storage (/data, 512 MB), installed apps, and your Host Shared Folder are kept. " +
                            "Existing files stored inside /sdcard will be wiped."
                    )
                    .setPositiveButton("Resize & Reboot") { _, _ ->
                        disconnectVnc()
                        EmulatorService.stopVm(this)
                        statusText.text = "Creating $chosenLabel SD card..."
                        thread(name = "ResizeSdCard") {
                            var waited = 0
                            while (EmulatorService.isRunning && waited < 2500) {
                                Thread.sleep(100)
                                waited += 100
                            }
                            Thread.sleep(300)
                            ImageInstaller.recreateSdCard(this, chosenMb)
                            runOnUiThread {
                                Toast.makeText(this, "SD card resized to $chosenLabel", Toast.LENGTH_SHORT).show()
                            }
                            EmulatorService.startVm(this)
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun confirmFactoryReset() {
        AlertDialog.Builder(this)
            .setTitle("Factory Reset ${GuestProfile.osName}?")
            .setMessage("This wipes installed apps and data inside ${GuestProfile.osName} (your Host Shared Folder and SD card are kept).")
            .setPositiveButton("Reset") { _, _ ->
                disconnectVnc()
                EmulatorService.stopVm(this)
                thread {
                    Thread.sleep(800)
                    ImageInstaller.resetUserdata(this)
                    EmulatorService.startVm(this)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showLogcatDialog() {
        val adb = AdbClient()
        var currentCmd = "logcat -d -s AndroidRuntime"
        var currentLabel = "AndroidRuntime"
        var lastOutput = ""

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 16, 20, 8)
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, 12)
        }

        val tv = TextView(this).apply {
            text = "Running adb $currentCmd..."
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(12, 12, 12, 12)
            setBackgroundColor(Color.parseColor("#121417"))
            setTextColor(Color.parseColor("#E6EDF3"))
        }
        val scroll = ScrollView(this).apply {
            addView(tv)
        }

        fun fetchLog(cmd: String, label: String) {
            currentCmd = cmd
            currentLabel = label
            tv.text = "Running $cmd..."
            thread(name = "AdbLogcat", isDaemon = true) {
                val output = try {
                    val raw = adb.shell(cmd, timeoutMs = 15_000).trim()
                    if (raw.isEmpty()) "(no $label entries yet)" else raw.takeLast(20_000)
                } catch (e: Exception) {
                    "ADB not ready or failed: ${e.message}"
                }
                lastOutput = output
                runOnUiThread {
                    tv.text = output
                    scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
                }
            }
        }

        fun smallBtn(label: String, bg: String, onClick: () -> Unit) = Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 11f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor(bg))
            setPadding(12, 8, 12, 8)
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setOnClickListener { onClick() }
        }

        val lp = {
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = 6
            }
        }
        btnRow.addView(smallBtn("Runtime", "#4E7A28") {
            fetchLog("logcat -d -s AndroidRuntime", "AndroidRuntime")
        }, lp())
        btnRow.addView(smallBtn("Errors", "#8D3B2F") {
            fetchLog("logcat -d *:E", "Errors (*:E)")
        }, lp())
        btnRow.addView(smallBtn("All", "#2B313B") {
            fetchLog("logcat -d", "All")
        }, lp())
        btnRow.addView(smallBtn("Clear", "#2B313B") {
            thread(name = "AdbLogcatClear", isDaemon = true) {
                try {
                    adb.shell("logcat -c", timeoutMs = 10_000)
                } catch (_: Exception) {
                }
                runOnUiThread { fetchLog(currentCmd, currentLabel) }
            }
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        container.addView(btnRow)
        container.addView(
            scroll,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (resources.displayMetrics.heightPixels * 0.55f).toInt())
        )

        AlertDialog.Builder(this)
            .setTitle("Logcat — ${GuestProfile.osName}")
            .setView(container)
            .setNeutralButton("Copy") { _, _ ->
                copyToClipboard("MiniDroid Logcat", lastOutput.ifEmpty { tv.text.toString() })
            }
            .setNegativeButton("Refresh", null)
            .setPositiveButton("Close", null)
            .show()
            .also { dialog ->
                // Keep dialog open when tapping Refresh
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setOnClickListener {
                    fetchLog(currentCmd, currentLabel)
                }
            }

        fetchLog(currentCmd, currentLabel)
    }

    private fun copyToClipboard(label: String, text: String) {
        val cm = getSystemService(ClipboardManager::class.java)
        cm?.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(this, "Copied to clipboard", Toast.LENGTH_SHORT).show()
    }

    private fun showLogsDialog() {
        val bootLog = ImageInstaller.bootLogFile(this).takeIf { it.exists() }?.readText()?.takeLast(4000)
            ?: "(no kernel log yet)"
        val qemuLog = java.io.File(filesDir, "qemu.log").takeIf { it.exists() }?.readText()?.takeLast(1500)
            ?: ""
        val combined = "=== QEMU ===\n$qemuLog\n\n=== KERNEL / SERIAL ===\n$bootLog"
        val tv = TextView(this).apply {
            text = combined
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(24, 20, 24, 20)
        }
        val scroll = ScrollView(this).apply { addView(tv) }
        AlertDialog.Builder(this)
            .setTitle("MiniDroid Logs")
            .setView(scroll)
            .setNeutralButton("Copy") { _, _ ->
                copyToClipboard("MiniDroid Boot Logs", combined)
            }
            .setPositiveButton("Close", null)
            .show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun primaryNavParams() = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
        marginStart = dp(4)
        marginEnd = dp(4)
    }

    private fun navParams() = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
        marginStart = 4
        marginEnd = 4
    }

    private fun makePrimaryNavButton(
        label: String,
        bgHex: String = "#2A313C",
        onClick: () -> Unit
    ) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 14f
        maxLines = 1
        setTypeface(null, Typeface.BOLD)
        setTextColor(Color.parseColor("#F3F6FA"))
        setBackgroundColor(Color.parseColor(bgHex))
        setPadding(dp(4), dp(14), dp(4), dp(14))
        minWidth = 0
        minimumWidth = 0
        minHeight = dp(56)
        minimumHeight = dp(56)
        setOnClickListener { onClick() }
    }

    private fun makeTopButton(label: String, bgHex: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 13f
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.parseColor(bgHex))
        setPadding(dp(10), dp(8), dp(10), dp(8))
        minWidth = 0
        minimumWidth = 0
        minHeight = dp(40)
        minimumHeight = dp(40)
        setOnClickListener { onClick() }
    }

    private fun makeNavButton(
        label: String,
        bgHex: String = "#252B34",
        onClick: () -> Unit
    ) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 12f
        setTextColor(Color.parseColor("#E6EDF3"))
        setBackgroundColor(Color.parseColor(bgHex))
        setPadding(8, 16, 8, 16)
        minWidth = 0
        minimumWidth = 0
        minHeight = 0
        minimumHeight = 0
        setOnClickListener { onClick() }
    }
}
