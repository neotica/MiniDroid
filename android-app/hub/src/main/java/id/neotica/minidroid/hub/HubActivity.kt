package id.neotica.minidroid.hub

import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import id.neotica.minidroid.core.NeoticaReleaseUtils
import kotlin.concurrent.thread

class HubActivity : AppCompatActivity() {

    private lateinit var summaryText: TextView
    private lateinit var listContainer: LinearLayout
    private lateinit var refreshButton: Button

    @Volatile
    private var latestRelease: ReleaseInfo? = null
    @Volatile
    private var latestNeoticaTags: Map<String, String> = emptyMap()
    @Volatile
    private var isFetchingRelease = false
    @Volatile
    private var runningFlavorIds: Set<String> = emptySet()
    @Volatile
    private var isPollingRunning = false
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val runningPollRunnable = object : Runnable {
        override fun run() {
            if (!isPollingRunning) return
            probeRunningFlavors()
            mainHandler.postDelayed(this, 2_500L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#121417"))
        }

        // Top app bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#1A1E24"))
            setPadding(dp(16), dp(14), dp(12), dp(14))
        }

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        titleCol.addView(TextView(this).apply {
            text = "MiniDroid Hub"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#9CCC65"))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        summaryText = TextView(this).apply {
            text = "Scanning installed versions..."
            textSize = 11.5f
            setTextColor(Color.parseColor("#9AA4B2"))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        titleCol.addView(summaryText)

        topBar.addView(
            titleCol,
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        )

        refreshButton = makeHeaderButton("Refresh") {
            refreshAll(fetchRemote = true)
        }
        topBar.addView(refreshButton, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(34)).apply {
            marginEnd = dp(6)
        })

        val releasesButton = makeHeaderButton("Releases") {
            openUrl(latestRelease?.htmlUrl ?: MiniDroidCatalog.RELEASES_URL)
        }
        topBar.addView(releasesButton, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(34)))

        root.addView(topBar, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // Scrollable catalog list
        val scroll = ScrollView(this).apply {
            isFillViewport = true
        }
        listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(24))
        }
        scroll.addView(listContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            topBar.setPadding(
                dp(16) + bars.left,
                dp(14) + bars.top,
                dp(12) + bars.right,
                dp(14)
            )
            listContainer.setPadding(
                dp(12) + bars.left,
                dp(10),
                dp(12) + bars.right,
                dp(24) + bars.bottom
            )
            insets
        }
        refreshAll(fetchRemote = true)
    }

    override fun onResume() {
        super.onResume()
        // Re-scan installed apps and live running VMs when returning to Hub
        renderList()
        isPollingRunning = true
        mainHandler.removeCallbacks(runningPollRunnable)
        mainHandler.post(runningPollRunnable)
    }

    override fun onPause() {
        isPollingRunning = false
        mainHandler.removeCallbacks(runningPollRunnable)
        super.onPause()
    }

    private fun probeRunningFlavors() {
        thread(name = "HubRunningProbe", isDaemon = true) {
            val active = LinkedHashSet<String>()
            for (spec in MiniDroidCatalog.all) {
                if (MiniDroidCatalog.isFlavorRunning(spec)) {
                    active.add(spec.id)
                }
            }
            if (active != runningFlavorIds) {
                runningFlavorIds = active
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        renderList()
                    }
                }
            }
        }
    }

    private fun refreshAll(fetchRemote: Boolean) {
        renderList()
        probeRunningFlavors()
        if (!fetchRemote || isFetchingRelease) return
        isFetchingRelease = true
        refreshButton.isEnabled = false
        refreshButton.alpha = 0.6f
        thread(name = "HubReleaseCheck", isDaemon = true) {
            val info = MiniDroidCatalog.fetchLatestRelease()
            val neoticaTags = MiniDroidCatalog.fetchLatestNeoticaFirmware()
            runOnUiThread {
                if (info != null) {
                    latestRelease = info
                }
                if (neoticaTags.isNotEmpty()) {
                    latestNeoticaTags = neoticaTags
                }
                isFetchingRelease = false
                refreshButton.isEnabled = true
                refreshButton.alpha = 1f
                renderList()
            }
        }
    }

    private fun renderList() {
        listContainer.removeAllViews()

        val targetVersion = latestRelease?.cleanVersion ?: BuildConfig.VERSION_NAME
        var installedCount = 0
        var outdatedCount = 0
        val activeIds = runningFlavorIds

        val installedInfos = MiniDroidCatalog.all.associate { spec ->
            spec.id to getInstalledPackageInfo(spec.packageName)
        }

        for (spec in MiniDroidCatalog.all) {
            val pkgInfo = installedInfos[spec.id]
            if (pkgInfo != null) {
                installedCount++
                val ver = pkgInfo.versionName ?: "0.0.0"
                if (MiniDroidCatalog.compareVersions(ver, targetVersion) < 0) {
                    outdatedCount++
                }
            }
        }

        val runningCount = MiniDroidCatalog.all.count { installedInfos[it.id] != null && activeIds.contains(it.id) }
        val latestLabel = if (latestRelease != null) "Latest: v$targetVersion" else "Hub: v$targetVersion"
        val updatePart = when {
            installedCount == 0 -> "Tap any version to download"
            outdatedCount > 0 -> "$outdatedCount update${if (outdatedCount == 1) "" else "s"} available"
            else -> "All up to date"
        }
        val runningPart = if (runningCount > 0) " \u2022 $runningCount running" else ""
        summaryText.text = "$installedCount/${MiniDroidCatalog.all.size} installed$runningPart \u2022 $updatePart \u2022 $latestLabel"

        for (category in DeviceCategory.entries) {
            val specs = MiniDroidCatalog.all.filter { it.category == category }
            if (specs.isEmpty()) continue

            listContainer.addView(TextView(this).apply {
                text = category.label.uppercase()
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#7D8896"))
                letterSpacing = 0.08f
                setPadding(dp(4), dp(10), dp(4), dp(6))
            })

            for (spec in specs) {
                listContainer.addView(
                    buildFlavorCard(
                        spec = spec,
                        pkgInfo = installedInfos[spec.id],
                        isRunning = activeIds.contains(spec.id),
                        targetVersion = targetVersion
                    )
                )
            }
        }

        listContainer.addView(TextView(this).apply {
            text = "Tip: Tap an installed flavor to launch it. Long-press an installed flavor for App Info."
            textSize = 11f
            setTextColor(Color.parseColor("#6E7887"))
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(12), dp(8), dp(4))
        })
    }

    private fun buildFlavorCard(
        spec: FlavorSpec,
        pkgInfo: PackageInfo?,
        isRunning: Boolean,
        targetVersion: String
    ): View {
        val isInstalled = pkgInfo != null
        val isOpen = isInstalled && isRunning
        val installedVer = pkgInfo?.versionName?.trim().orEmpty()
        val isOutdated = isInstalled && MiniDroidCatalog.compareVersions(installedVer, targetVersion) < 0
        val accent = parseColorSafe(spec.accentColorHex, Color.parseColor("#8BC34A"))

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(if (isInstalled) Color.parseColor("#1D232B") else Color.parseColor("#161A20"))
                cornerRadius = dp(12).toFloat()
                setStroke(
                    dp(1),
                    when {
                        isOpen -> Color.parseColor("#66BB6A")
                        isOutdated -> Color.parseColor("#FFB300")
                        isInstalled -> Color.parseColor("#2B3440")
                        else -> Color.parseColor("#222831")
                    }
                )
            }
            setPadding(dp(12), dp(12), dp(12), dp(12))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (isInstalled) {
                    launchFlavor(spec)
                } else {
                    openDownloadForFlavor(spec)
                }
            }
            if (isInstalled) {
                setOnLongClickListener {
                    openAppInfo(spec.packageName)
                    true
                }
            }
        }

        // Left app icon (actual installed launcher icon if installed, otherwise bundled emblem or colored emoji badge)
        val fallbackDrawableRes = if (spec.category == DeviceCategory.NEOTICA_OS) R.drawable.ic_neoticaos_emblem else 0
        val appDrawable = if (isInstalled) {
            try {
                packageManager.getApplicationIcon(spec.packageName)
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
        val iconContainer = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(if (appDrawable != null || fallbackDrawableRes != 0) Color.TRANSPARENT else withAlpha(accent, 42))
                cornerRadius = dp(10).toFloat()
            }
        }
        if (appDrawable != null) {
            iconContainer.addView(ImageView(this).apply {
                setImageDrawable(appDrawable)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }, LinearLayout.LayoutParams(dp(44), dp(44)))
        } else if (fallbackDrawableRes != 0) {
            iconContainer.addView(ImageView(this).apply {
                setImageResource(fallbackDrawableRes)
                scaleType = ImageView.ScaleType.FIT_CENTER
                alpha = 0.78f
            }, LinearLayout.LayoutParams(dp(44), dp(44)))
        } else {
            iconContainer.addView(TextView(this).apply {
                text = spec.emoji
                textSize = 22f
                gravity = Gravity.CENTER
                alpha = 0.65f
            })
        }
        card.addView(iconContainer, LinearLayout.LayoutParams(dp(46), dp(46)).apply {
            marginEnd = dp(12)
        })

        // Middle details column
        val infoCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(TextView(this).apply {
            text = spec.title
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(if (isInstalled) Color.parseColor("#F1F5F9") else Color.parseColor("#9AA4B2"))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        titleRow.addView(TextView(this).apply {
            text = if (spec.apiLevel > 0) "API ${spec.apiLevel}" else "M3"
            textSize = 10f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(withAlpha(accent, if (isInstalled) 210 else 110))
                cornerRadius = dp(6).toFloat()
            }
            setPadding(dp(6), dp(2), dp(6), dp(2))
        }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(8)
        })
        infoCol.addView(titleRow)

        infoCol.addView(TextView(this).apply {
            text = "${spec.osName} (${spec.codename})"
            textSize = 12f
            setTextColor(if (isInstalled) Color.parseColor("#C2CCD8") else Color.parseColor("#7D8896"))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(2)
        })

        infoCol.addView(TextView(this).apply {
            text = spec.displaySummary
            textSize = 10.5f
            setTextColor(Color.parseColor("#778394"))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(1)
        })

        // Version & update status line
        val versionLine = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val statusBadge = TextView(this).apply {
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(7), dp(2), dp(7), dp(2))
            when {
                !isInstalled -> {
                    text = "Not installed"
                    setTextColor(Color.parseColor("#8A95A5"))
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#232A33"))
                        cornerRadius = dp(6).toFloat()
                    }
                }
                isOutdated -> {
                    text = "v$installedVer \u2192 v$targetVersion"
                    setTextColor(Color.parseColor("#1A1400"))
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#FFB300"))
                        cornerRadius = dp(6).toFloat()
                    }
                    setOnClickListener { openDownloadForFlavor(spec) }
                }
                else -> {
                    text = "v$installedVer \u2022 Up to date"
                    setTextColor(Color.parseColor("#C5E1A5"))
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#24361C"))
                        cornerRadius = dp(6).toFloat()
                    }
                }
            }
        }
        versionLine.addView(statusBadge)
        if (isOpen) {
            versionLine.addView(TextView(this).apply {
                text = "\u25CF Running"
                textSize = 10.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#A5D6A7"))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#1B3B22"))
                    cornerRadius = dp(6).toFloat()
                    setStroke(dp(1), Color.parseColor("#43A047"))
                }
                setPadding(dp(7), dp(2), dp(7), dp(2))
            }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(6)
            })
        }
        val latestOtaTag = if (spec.category == DeviceCategory.NEOTICA_OS) latestNeoticaTags[spec.id] else null
        if (latestOtaTag != null) {
            val otaVer = NeoticaReleaseUtils.displayVersion(latestOtaTag)
            versionLine.addView(TextView(this).apply {
                text = if (isInstalled) "\u2B06 OTA $otaVer" else "ROM $otaVer"
                textSize = 10.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#E0E4FF"))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#39428A"))
                    cornerRadius = dp(6).toFloat()
                    setStroke(dp(1), Color.parseColor("#6D7AE0"))
                }
                setPadding(dp(7), dp(2), dp(7), dp(2))
                setOnClickListener {
                    if (isInstalled) {
                        launchFlavor(spec, checkNeoticaOta = true)
                    } else {
                        openDownloadForFlavor(spec)
                    }
                }
            }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(6)
            })
        }
        infoCol.addView(versionLine, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6)
        })

        card.addView(infoCol, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(8)
        })

        // Right action button
        val actionBtn = TextView(this).apply {
            text = when {
                isOpen -> "Open"
                isInstalled -> "Launch"
                else -> "Get"
            }
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(if (isInstalled) Color.parseColor("#101610") else Color.parseColor("#D5DCE6"))
            background = GradientDrawable().apply {
                setColor(
                    when {
                        isOpen -> Color.parseColor("#66BB6A")
                        isInstalled -> Color.parseColor("#9CCC65")
                        else -> Color.parseColor("#27303C")
                    }
                )
                cornerRadius = dp(8).toFloat()
            }
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener {
                if (isInstalled) {
                    launchFlavor(spec)
                } else {
                    openDownloadForFlavor(spec)
                }
            }
        }
        card.addView(actionBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        return card.apply {
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
        }
    }

    private fun getInstalledPackageInfo(packageName: String): PackageInfo? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(packageName, 0)
            }
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    private fun launchFlavor(spec: FlavorSpec, checkNeoticaOta: Boolean = false) {
        val launchIntent = packageManager.getLaunchIntentForPackage(spec.packageName)
        if (launchIntent == null) {
            Toast.makeText(this, "${spec.title} has no launcher activity", Toast.LENGTH_SHORT).show()
            return
        }
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (checkNeoticaOta) {
            launchIntent.putExtra("check_neotica_update", true)
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        try {
            startActivity(launchIntent)
        } catch (e: Exception) {
            Toast.makeText(this, "Failed to launch ${spec.title}: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openDownloadForFlavor(spec: FlavorSpec) {
        val directUrl = latestRelease?.assetUrlsByFlavor?.get(spec.id)
        val url = directUrl ?: latestRelease?.htmlUrl ?: MiniDroidCatalog.RELEASES_URL
        openUrl(url)
    }

    private fun openAppInfo(packageName: String) {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
        }
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            Toast.makeText(this, "Could not open browser: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun makeHeaderButton(label: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 11.5f
            setTextColor(Color.parseColor("#D9E1EC"))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#27303C"))
                cornerRadius = dp(8).toFloat()
            }
            setPadding(dp(10), 0, dp(10), 0)
            minWidth = 0
            minimumWidth = 0
            setOnClickListener { onClick() }
        }
    }

    private fun parseColorSafe(hex: String, fallback: Int): Int {
        return try {
            Color.parseColor(hex)
        } catch (_: Exception) {
            fallback
        }
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }
}
