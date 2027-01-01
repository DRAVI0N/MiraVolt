package com.miravolt.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class MainActivity : Activity() {

    private enum class Screen { HOME, HISTORY, SESSIONS, USAGE, SMART, SETTINGS, DIAGNOSTICS, ABOUT, SHIZUKU, PERMISSIONS, SETUP, DATA, PASSPORT }

    private var screen = Screen.HOME
    private lateinit var pal: Palette
    private var scrollView: ScrollView? = null
    private var healthRangeDays = 0 // 0 = all
    private var usageShowAll = false // Screen Time: expand past 20 apps
    // Diagnostics log (v0.4.36): search text (spaces kept),
    // manual I/W/E filter, entries loaded off the main thread.
    private var diagLogQuery = ""
    private var diagLogLevels = setOf("I", "W", "E")
    private var diagLogEntries: List<Logic.LogEntry>? = null
    private var diagLogLoading = false
    // Settings subpage (v0.4.1): null = category list, else category name.
    private var settingsCategory: String? = null
    // Save animation (v0.4.39): SAF/share work finishes after a
    // system sheet; keep the morph button + skip the onResume
    // rebuild once so the tick/X is actually seen. The pending
    // request survives rotation (savedInstanceState); the real
    // result then drives the pill toast on the new screen.
    private var pendingSafButton: MorphSaveButton? = null
    private var pendingSafRequest = 0
    private var pendingReturnButton: MorphSaveButton? = null
    private var pendingReturnMsg: String? = null
    private var skipResumeRebuild = false
    // Liquid glass animated background (Glass trial only);
    // stopped in onPause so background/screen-off costs 0.
    private var glassBg: AnimatedGlassBackground? = null
    // Real backdrop blur engine (v0.4.40, Glass trial only):
    // captures + blurs background/content behind glass
    // surfaces. Rebuilt per screen, detached on rebuild.
    private var glassEngine: GlassBackdropEngine? = null
    private var heatMonthOffset = 0 // 0 = this month, -1 = last month
    private var compareChargerA: String? = null
    private var compareChargerB: String? = null
    // Live refresh is light: every 3s only registered live-number views
    // update from a fresh snapshot. No full-screen rebuild (which used to
    // re-run UsageStats + Shizuku extras on Smart every 3s), except when
    // charging state flips and the layout itself must change.
    private val liveUpdaters = mutableListOf<(Snapshot) -> Unit>()
    private var lastLiveCharging: Boolean? = null
    private val liveHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val liveTick = object : Runnable {
        override fun run() {
            if (screen == Screen.HOME || screen == Screen.SMART ||
                screen == Screen.SESSIONS
            ) {
                val snap = Battery.snapshot(this@MainActivity)
                val prev = lastLiveCharging
                lastLiveCharging = snap.charging
                if (prev != null && prev != snap.charging) {
                    show(screen, keepScroll = true)
                } else {
                    for (update in liveUpdaters.toList()) update(snap)
                    // Live numbers changed behind header/dock.
                    glassEngine?.requestCapture(urgent = true)
                }
            }
            liveHandler.postDelayed(this, 3000)
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // Live numbers refresh via liveTick; a plug/unplug flip is
            // detected there within 3s. No full rebuild per broadcast.
        }
    }

    /** Label/value row whose value updates live every 3s. */
    private fun liveLabelValue(
        parent: LinearLayout, label: String, initial: String,
        update: (Snapshot) -> String
    ) {
        val row = Ui.labelValue(this, pal, label, initial)
        parent.addView(row)
        val valueView = row.getChildAt(1) as TextView
        liveUpdaters.add { snap -> valueView.text = update(snap) }
    }

    /** Big text whose content updates live every 3s. */
    private fun liveBigText(
        parent: LinearLayout, initial: String, sizeSp: Float,
        update: (Snapshot) -> String
    ) {
        val view = Ui.text(this, initial, sizeSp, Ui.accentText(pal, pal.card), bold = true)
        parent.addView(view)
        liveUpdaters.add { snap -> view.text = update(snap) }
    }

    /** "~" when watts derive from coarse whole-volts voltage reporting. */
    private fun wattsText(snap: Snapshot, decimals: Int = 1): String =
        if (snap.watts > 0) {
            val approx = if (snap.voltageApprox) "~" else ""
            "$approx${"%.${decimals}f".format(snap.watts)} W"
        } else "— W"

    private fun bigWattsText(snap: Snapshot): String {
        val est = if (snap.currentSource.contains("estimated")) " (estimated)" else ""
        return if (snap.watts > 0) "${wattsText(snap)}$est"
        else "— W (waiting for current reading)"
    }

    // UsageStats is a binder query over a day of records: cache 60s so
    // re-entering Smart/Usage does not repeat it.
    private var usageCacheAt = 0L
    private var usageCacheBegin = -1L
    private var usageCacheStats: List<android.app.usage.UsageStats> = emptyList()

    private fun queryUsageCached(begin: Long): List<android.app.usage.UsageStats> {
        val now = System.currentTimeMillis()
        if (begin == usageCacheBegin && now - usageCacheAt < 60000) {
            return usageCacheStats
        }
        val usm = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val stats = try {
            usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, begin, now)
        } catch (_: Exception) {
            emptyList()
        }
        usageCacheBegin = begin; usageCacheAt = now; usageCacheStats = stats
        return stats
    }

    // Screen time from usage events (v0.4.36): interval union,
    // no bucket double-count. Cached 60s like the stats query.
    private var usageTotalsCacheAt = 0L
    private var usageTotalsCacheBegin = -1L
    private var usageTotalsCache: Logic.UsageTotals? = null

    private fun usageTotals(begin: Long): Logic.UsageTotals {
        val now = System.currentTimeMillis()
        val cached = usageTotalsCache
        if (cached != null && begin == usageTotalsCacheBegin &&
            now - usageTotalsCacheAt < 60000
        ) return cached
        val events = mutableListOf<Logic.UsageEvent>()
        try {
            val usm = getSystemService(Context.USAGE_STATS_SERVICE)
                as UsageStatsManager
            // 12h before begin so an app already foreground at
            // midnight still counts from midnight.
            val q = usm.queryEvents(begin - 12 * 3600_000L, now)
            val e = android.app.usage.UsageEvents.Event()
            var guard = 0
            while (q.hasNextEvent() && guard++ < 200_000) {
                q.getNextEvent(e)
                if (e.eventType == 1 || e.eventType == 2 ||
                    e.eventType == 23 || e.eventType == 15 ||
                    e.eventType == 16
                ) events.add(
                    Logic.UsageEvent(
                        e.packageName ?: "", e.timeStamp, e.eventType,
                        e.className ?: "")
                )
            }
        } catch (_: Exception) {
        }
        val totals = Logic.usageTotalsFromEvents(events, begin, now, packageName)
        usageTotalsCacheBegin = begin
        usageTotalsCacheAt = now
        usageTotalsCache = totals
        return totals
    }

    // Close after 5 minutes inactivity (v0.3.5, default off): UI only,
    // the monitor service keeps measuring.
    private val inactivityHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val inactivityClose = Runnable { if (!isFinishing) finish() }
    private fun armInactivityTimer() {
        inactivityHandler.removeCallbacks(inactivityClose)
        if (Store.closeInactivity(this))
            inactivityHandler.postDelayed(inactivityClose, 5 * 60 * 1000L)
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        armInactivityTimer()
    }

    private fun applyExcludeFromRecents() {
        try {
            val am = getSystemService(Context.ACTIVITY_SERVICE)
                as android.app.ActivityManager
            for (task in am.appTasks)
                task.setExcludeFromRecents(Store.excludeRecents(this))
        } catch (_: Exception) {
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pal = Theme.palette(this)
        settingsCategory = savedInstanceState?.getString("settings_category")
        pendingSafRequest =
            savedInstanceState?.getInt("pending_saf_request") ?: 0
        // History/sessions/chargers load on the IO thread (v0.3.7);
        // first frame may show empty numbers, then this rebuilds with
        // the real ones. No 20k-row JSON parse on the main thread.
        Store.preloadAsync(this) {
            if (!isFinishing && !isDestroyed) show(screen, keepScroll = true)
        }
        // Opening the app ends any boot-blocked state
        // (start-after-boot OFF) before lanes/service resume.
        Store.clearBootBlocked(this)
        Engine.ensureService(this)
        // Service OFF: opening the app must not log a sample or post
        // alert notifications either.
        if (Logic.serviceShouldRun(
                Store.monitoring(this), Store.startAfterBoot(this),
                isBootEvent = false
            )
        ) Engine.processAsync(this, Battery.snapshot(this))
        requestNotificationPermission()
        applyExcludeFromRecents()
        show(Screen.HOME)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("settings_category", settingsCategory)
        outState.putInt("pending_saf_request", pendingSafRequest)
    }

    override fun onResume() {
        super.onResume()
        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        Store.clearBootBlocked(this)
        Engine.ensureService(this)
        glassBg?.start()
        if (skipResumeRebuild) {
            // Returning from SAF/share sheet: the morph button
            // must stay on screen to show its tick/X; the
            // finish callback rebuilds after the hold.
            skipResumeRebuild = false
            val btn = pendingReturnButton
            val msg = pendingReturnMsg
            pendingReturnButton = null; pendingReturnMsg = null
            if (btn != null && msg != null) {
                btn.finish(true) {
                    if (!isFinishing) {
                        toast(msg, PillKind.SUCCESS, "View") {
                            show(screen, keepScroll = true)
                        }
                        show(screen, keepScroll = true)
                    }
                }
            }
        } else show(screen, keepScroll = true)
        liveHandler.removeCallbacks(liveTick)
        liveHandler.postDelayed(liveTick, 3000)
        armInactivityTimer()
    }

    override fun onPause() {
        glassBg?.stop()
        liveHandler.removeCallbacks(liveTick)
        inactivityHandler.removeCallbacks(inactivityClose)
        try {
            unregisterReceiver(batteryReceiver)
        } catch (_: Exception) {
        }
        super.onPause()
    }

    override fun onBackPressed() {
        if (screen == Screen.USAGE) { show(Screen.SMART) } else if (screen == Screen.SETTINGS && settingsCategory != null) {
            settingsCategory = null
            show(Screen.SETTINGS)
        } else if (screen == Screen.DIAGNOSTICS || screen == Screen.ABOUT || screen == Screen.SHIZUKU || screen == Screen.PERMISSIONS || screen == Screen.SETUP || screen == Screen.DATA || screen == Screen.PASSPORT) {
            show(Screen.SETTINGS)
        } else if (screen != Screen.HOME) {
            show(Screen.HOME)
        } else {
            super.onBackPressed()
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
        }
    }

    // ---------- shell: floating header + floating dock ----------
    private fun show(target: Screen, keepScroll: Boolean = false) {
        screen = target
        liveUpdaters.clear()
        pal = Theme.palette(this)
        val scrollY = if (keepScroll) scrollView?.scrollY ?: 0 else 0
        // Window bars are styled AFTER setContentView below
        // (v0.4.12): touching decorView before content exists can
        // throw inside the framework on some phones and crash
        // launch, where a Kotlin safe call cannot guard it.

        val root = FrameLayout(this)
        root.clipChildren = false
        root.clipToPadding = false
        root.setBackgroundColor(pal.bg)
        glassBg?.stop(); glassBg = null
        glassEngine?.detach(); glassEngine = null
        if (pal.glass) {
            // Premium animated blobs behind everything; glass
            // cards/dock float over them. Default OFF = plain.
            val bg = AnimatedGlassBackground(this, pal)
            bg.importantForAccessibility =
                View.IMPORTANT_FOR_ACCESSIBILITY_NO
            // Blob drift re-blurs lazily (~4fps capture).
            bg.onFrame = {
                glassEngine?.requestCapture(urgent = false)
            }
            root.addView(bg, FrameLayout.LayoutParams(-1, -1))
            glassBg = bg
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(104), dp(20), dp(104))
        }
        when (target) {
            Screen.HOME -> buildHome(content)
            Screen.HISTORY -> buildHistory(content)
            Screen.SESSIONS -> buildSessions(content)
            Screen.USAGE -> buildUsage(content)
            Screen.SMART -> buildSmart(content)
            Screen.SETTINGS -> buildSettings(content)
            Screen.DIAGNOSTICS -> buildDiagnostics(content)
            Screen.ABOUT -> buildAbout(content)
            Screen.SHIZUKU -> buildShizuku(content)
            Screen.PERMISSIONS -> buildPermissions(content)
            Screen.SETUP -> buildSetup(content)
            Screen.DATA -> buildData(content)
            Screen.PASSPORT -> buildPassport(content)
        }
        content.clipChildren = false
        content.clipToPadding = false
        val sv = ScrollView(this)
        sv.clipToPadding = false
        sv.clipChildren = false
        sv.addView(content)
        scrollView = sv
        root.addView(sv, FrameLayout.LayoutParams(-1, -1))
        if (scrollY > 0) sv.post { sv.scrollTo(0, scrollY) }
        if (pal.glass) {
            // Real backdrop blur (v0.4.40): capture sources are
            // the blob background + scrolling content only —
            // header/dock are added after and never captured,
            // so they blur the content passing behind them.
            val sources = listOfNotNull<View>(glassBg, sv)
            val engine = GlassBackdropEngine(
                root, sources, pal.bg, bgSource = glassBg)
            glassEngine = engine
            GlassBackdrop.activeEngine = engine
        }

        // Floating rounded header.
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.surface(
                this@MainActivity, pal, 36f, baseColor = pal.dock
            )
            elevation = dp(2).toFloat()
            translationZ = dp(10).toFloat()
            setPadding(dp(16), dp(10), dp(16), dp(16))
        }
        // 38dp accent circle + 36dp logo centred, 1dp rim (MiraHz).
        val logoCircle = FrameLayout(this).apply {
            background = Ui.rounded(pal.accent, 999f, this@MainActivity)
                .apply { setStroke(dp(1), pal.outline) }
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
        }
        logoCircle.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_launcher_foreground)
            // On-accent tint so the mark reads on light accents too.
            setColorFilter(pal.onAccent)
            layoutParams = FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER)
        })
        header.addView(logoCircle)
        // Titles column takes ALL remaining header width (weight
        // 1), never wrap_content: with wrap width the column was
        // measured to the subtitle's width on the phone and the
        // title clipped to it ("MiraV" over SETTINGS, "MiraVol"
        // over APPEARANCE, "Mira" over ALERTS, 2026-12-28
        // screenshots). Full "MiraVolt" on every screen, one
        // string, independent of subtitle length.
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                leftMargin = dp(10)
            }
        }
        titles.addView(
            Ui.text(this, "MiraVolt", 20f, pal.text, bold = true).apply {
                isSingleLine = true
                layoutParams = LinearLayout.LayoutParams(-1, -2)
            }
        )
        titles.addView(
            Ui.text(
                this, when (target) {
                    Screen.HOME -> "Battery companion"
                    Screen.HISTORY -> "History & health"
                    Screen.SESSIONS -> "Charging sessions"
                    Screen.USAGE -> "App usage today"
                    Screen.SMART -> "Smart battery"
                    Screen.SETTINGS -> settingsCategory ?: "Settings"
                    Screen.DIAGNOSTICS -> "Diagnostics"
                    Screen.ABOUT -> "About"
                    Screen.SHIZUKU -> "Shizuku extras"
                    Screen.PERMISSIONS -> "Permission manager"
                    Screen.SETUP -> "Set up MiraVolt"
                    Screen.DATA -> "Data management"
                    Screen.PASSPORT -> "Battery passport"
                }.uppercase(), 11f, pal.muted, mono = true
            ).apply {
                letterSpacing = 0.08f
                isSingleLine = true
                height = dp(18)
                layoutParams = LinearLayout.LayoutParams(-1, dp(18)).apply {
                    topMargin = dp(2)
                }
            }
        )
        header.addView(titles)
        val headerParams = FrameLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(20), dp(6), dp(20), 0)
            gravity = Gravity.TOP
        }
        root.addView(header, headerParams)

        // Header collapse on scroll (v0.4.32, user order):
        // scrolling down slides/fades/scales the header away,
        // scrolling up (or back near the top) brings it back.
        // Animated transition, never a snap: reversing scroll
        // mid-animation cancels and re-aims from the CURRENT
        // position with duration scaled to the remaining travel,
        // so it turns around smoothly where it is. Respects the
        // Motion setting / intensity and animator scale 0.
        var headerHidden = false
        var scrollAccumPx = 0
        var lastScrollYPx = scrollY
        fun setHeaderVisible(showIt: Boolean) {
            if (showIt == !headerHidden) return
            headerHidden = !showIt
            val fullTravel = (header.height +
                headerParams.topMargin + dp(12)).toFloat()
                .coerceAtLeast(dp(112).toFloat())
            val targetTy = if (showIt) 0f else -fullTravel
            val targetAlpha = if (showIt) 1f else 0f
            val targetScale = if (showIt) 1f else 0.96f
            if (showIt) header.visibility = View.VISIBLE
            header.animate().cancel()
            val animScaleNow = try {
                android.provider.Settings.Global.getFloat(
                    contentResolver,
                    android.provider.Settings.Global
                        .ANIMATOR_DURATION_SCALE, 1f
                )
            } catch (_: Exception) { 1f }
            val baseDur = Logic.dockDurationMs(pal.intensity, pal.motion)
            val distanceFraction =
                kotlin.math.abs(targetTy - header.translationY) /
                    fullTravel
            // Motion off (baseDur 0) = instant, like every other
            // animation in the app — the +60 must not resurrect
            // a 60ms animation for Motion-off users (Chowkidar
            // round 1 FAIL).
            val dur = if (animScaleNow == 0f || baseDur <= 0L) 0L
                else Logic.headerAnimDurationMs(
                    baseDur + 60L, distanceFraction)
            if (dur <= 0L) {
                header.translationY = targetTy
                header.alpha = targetAlpha
                header.scaleX = targetScale
                header.scaleY = targetScale
                header.visibility =
                    if (showIt) View.VISIBLE else View.INVISIBLE
                return
            }
            header.animate()
                .translationY(targetTy)
                .alpha(targetAlpha)
                .scaleX(targetScale)
                .scaleY(targetScale)
                .setDuration(dur)
                .setInterpolator(
                    android.view.animation.DecelerateInterpolator(1.4f))
                .withEndAction {
                    if (headerHidden) header.visibility = View.INVISIBLE
                }
                .start()
        }
        sv.setOnScrollChangeListener { _, _, y, _, _ ->
            // Backdrop under header/dock changed: re-blur
            // (adaptive throttle inside the engine).
            glassEngine?.requestCapture(urgent = true)
            val dy = y - lastScrollYPx
            lastScrollYPx = y
            if (dy != 0) {
                scrollAccumPx =
                    if ((dy > 0) == (scrollAccumPx > 0) ||
                        scrollAccumPx == 0) scrollAccumPx + dy
                    else dy
                when (Logic.headerScrollDecision(
                    scrollAccumPx, y, dp(28))) {
                    1 -> { setHeaderVisible(false); scrollAccumPx = 0 }
                    -1 -> { setHeaderVisible(true); scrollAccumPx = 0 }
                }
            }
        }

        // Floating bottom dock, NEW MiraHz reference (MainScreen
        // MiraDock): 88dp container = 72dp dock (radius 36dp) at
        // the bottom + 16dp above it holding a 26x5dp accent dash
        // centred over the selected tab. NO filled pill. Tilted
        // elliptical glow (alpha 0.34 light / 0.42 dark, stops
        // 0/0.55/1, radiusX 74dp, tilt -8, scaleY 0.58) centred on
        // the selected icon spills outside the dock and fades —
        // no hard clip. Dash + glow slide together (previous tab
        // remembered in companion so the rebuilt dock animates
        // from the old tab).
        val tabs = listOf(
            Screen.HOME to (R.drawable.ic_tab_home to "Home"),
            Screen.HISTORY to (R.drawable.ic_tab_history to "History"),
            Screen.SESSIONS to (R.drawable.ic_tab_bolt to "Charge"),
            Screen.SMART to (R.drawable.ic_tab_smart to "Smart"),
            Screen.SETTINGS to (R.drawable.ic_tab_settings to "Settings")
        )
        val selectedIndex = when (target) {
            Screen.DIAGNOSTICS, Screen.ABOUT, Screen.SHIZUKU,
            Screen.PERMISSIONS, Screen.SETUP, Screen.DATA, Screen.PASSPORT -> 4
            Screen.USAGE -> 3
            else -> tabs.indexOfFirst { it.first == target }.coerceAtLeast(0)
        }
        // 88dp wrap: dock surface 72dp at the bottom, dash space
        // above it. clipChildren=false everywhere on this path so
        // the glow spill and the dock shadow are never hard-cut.
        val dockFrame = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
        }
        val dockSurface = View(this).apply {
            background = Ui.dockSurface(this@MainActivity, pal)
            // Reference shadow: 5dp, text-colour ambient/spot at
            // alpha 0.30 dark / 0.10 light, unclipped.
            elevation = dp(5).toFloat()
            if (Build.VERSION.SDK_INT >= 28) {
                val shadow = Logic.withAlpha(
                    pal.text, if (pal.dark) 77 else 26)
                outlineAmbientShadowColor = shadow
                outlineSpotShadowColor = shadow
            }
        }
        dockFrame.addView(dockSurface, FrameLayout.LayoutParams(
            -1, dp(72), Gravity.BOTTOM))
        val glow = DockGlowView(this, pal, tabs.size).apply {
            // Z-order: the dock surface carries elevation for its
            // shadow, which lifts it above plain siblings — without
            // a higher translationZ here and on the tab row, the
            // opaque surface draws OVER the glow, dash and tabs
            // (nav bar looked gone, 0.4.9). translationZ only, no
            // elevation, so no extra shadow is cast.
            translationZ = dp(6).toFloat()
        }
        // Negative margins give the spill real canvas beyond the
        // 88dp container on every side (see DockGlowView).
        dockFrame.addView(glow, FrameLayout.LayoutParams(-1, -1).apply {
            setMargins(
                -dp(DockGlowView.INSET_X_DP), -dp(DockGlowView.INSET_Y_DP),
                -dp(DockGlowView.INSET_X_DP), -dp(DockGlowView.INSET_Y_DP)
            )
        })
        val dock = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            // Above surface (elevation 5) and glow (translationZ 6);
            // see glow comment — tabs must never hide under surface.
            translationZ = dp(7).toFloat()
            clipChildren = false
            clipToPadding = false
            setPadding(dp(7), dp(7), dp(7), dp(7))
        }
        for ((index, pair) in tabs.withIndex()) {
            val (scr, label) = pair
            val selected = index == selectedIndex
            val tab = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                minimumHeight = dp(52)
                background = Ui.rippleCard(
                    this@MainActivity,
                    android.graphics.Color.TRANSPARENT, 24f
                )
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                isClickable = true
                contentDescription = label.second
                setOnClickListener {
                    if (pal.vibration) {
                        try {
                            performHapticFeedback(
                                android.view.HapticFeedbackConstants.KEYBOARD_TAP
                            )
                        } catch (_: Exception) { }
                    }
                    if (scr == Screen.SETTINGS) settingsCategory = null
                    show(scr)
                }
            }
            tab.addView(ImageView(this).apply {
                setImageResource(label.first)
                setColorFilter(
                    if (selected) Ui.dockSelected(pal)
                    else pal.muted
                )
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
                contentDescription = label.second
            })
            tab.addView(
                Ui.text(
                    this, label.second, 10f,
                    if (selected) Ui.dockSelected(pal)
                    else pal.muted,
                    bold = selected, gravity = Gravity.CENTER
                ).apply {
                    layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                        topMargin = dp(2)
                    }
                }
            )
            dock.addView(tab)
        }
        dockFrame.addView(dock, FrameLayout.LayoutParams(
            -1, dp(72), Gravity.BOTTOM))
        val dockParams = FrameLayout.LayoutParams(-1, dp(88)).apply {
            setMargins(dp(20), 0, dp(20), dp(16))
            gravity = Gravity.BOTTOM
        }
        root.addView(dockFrame, dockParams)
        // Indicator/glow slide from the previous tab (first frame:
        // wait for layout so tab centres are real, never 0).
        val fromIndex = prevTabIndex
        prevTabIndex = selectedIndex
        glow.post {
            val toX = glow.tabCentre(selectedIndex)
            val fromX = glow.tabCentre(fromIndex)
            if (toX < 0f) return@post
            val animScale = try {
                android.provider.Settings.Global.getFloat(
                    contentResolver,
                    android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f
                )
            } catch (_: Exception) { 1f }
            val dockDur = Logic.dockDurationMs(pal.intensity, pal.motion)
            if (fromIndex == selectedIndex || keepScroll ||
                animScale == 0f || dockDur == 0L) {
                glow.centreX = toX
                glow.slideStretch = 0f
            } else {
                glow.centreX = fromX
                android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = dockDur
                    interpolator =
                        android.view.animation.OvershootInterpolator(1.4f)
                    addUpdateListener {
                        val f = it.animatedValue as Float
                        glow.centreX = fromX + (toX - fromX) * f
                        glow.slideStretch = f.coerceIn(0f, 1f)
                    }
                    addListener(object :
                        android.animation.AnimatorListenerAdapter() {
                        override fun onAnimationEnd(
                            animation: android.animation.Animator
                        ) {
                            glow.centreX = toX
                            glow.slideStretch = 0f
                        }
                    })
                    start()
                }
            }
        }
        // Edge-to-edge (targetSdk 35): keep the floating header below
        // the status bar and the dock above the navigation bar on
        // every screen; content padding follows the same insets.
        root.setOnApplyWindowInsetsListener { _, insets ->
            // Status/nav bars + display cutout on every side, so the
            // header/dock/content also clear a landscape cutout or a
            // side navigation bar. Absolute values: never accumulates.
            val bars = if (Build.VERSION.SDK_INT >= 30) {
                insets.getInsets(
                    android.view.WindowInsets.Type.statusBars() or
                        android.view.WindowInsets.Type.navigationBars() or
                        android.view.WindowInsets.Type.displayCutout()
                )
            } else null
            @Suppress("DEPRECATION")
            val top = bars?.top ?: insets.systemWindowInsetTop
            @Suppress("DEPRECATION")
            val bottom = bars?.bottom ?: insets.systemWindowInsetBottom
            @Suppress("DEPRECATION")
            val left = bars?.left ?: insets.systemWindowInsetLeft
            @Suppress("DEPRECATION")
            val right = bars?.right ?: insets.systemWindowInsetRight
            headerParams.topMargin = Logic.headerTopMargin(top, dp(6))
            headerParams.leftMargin = left + dp(20)
            headerParams.rightMargin = right + dp(20)
            header.layoutParams = headerParams
            dockParams.bottomMargin = bottom + dp(16)
            dockParams.leftMargin = left + dp(20)
            dockParams.rightMargin = right + dp(20)
            dockFrame.layoutParams = dockParams
            // Header ~64dp + top 6 + gap; dock 72 + bottom 16 + gap.
            content.setPadding(left + dp(20), top + dp(104), right + dp(20),
                Logic.contentBottomPadding(bottom, dp(104)))
            insets
        }
        setContentView(root)
        // Cosmetic window-bar styling, guarded: a colour failure
        // must never take the whole app down.
        try {
            window.statusBarColor = pal.bg
            window.navigationBarColor = pal.bg
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                if (!pal.dark) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else 0
        } catch (_: Exception) {
        }
        root.requestApplyInsets()
        // Heavy-but-smooth screen transition (MiraHz): new content only
        // fades/rises, never two screens at once (no ghosting). Skipped
        // when the system animator scale is 0.
        val animScale = try {
            android.provider.Settings.Global.getFloat(
                contentResolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f
            )
        } catch (_: Exception) { 1f }
        val pageDur = Logic.dockDurationMs(pal.intensity, pal.motion)
        if (animScale != 0f && !keepScroll && pageDur > 0L) {
            content.alpha = 0f
            // Settings subpage opens from below (MiraHz sheet-style page).
            content.translationY =
                if (target == Screen.SETTINGS && settingsCategory != null)
                    dp(64).toFloat() else dp(18).toFloat()
            content.animate().alpha(1f).translationY(0f)
                .setDuration(pageDur + 30)
                .setInterpolator(android.view.animation.DecelerateInterpolator(1.4f))
                .withEndAction {
                    glassEngine?.requestCapture(urgent = true)
                }
                .start()
        }
    }

    private fun sectionTitle(content: LinearLayout, title: String) {
        content.addView(
            Ui.text(this, title, 18f, pal.text, bold = true).apply {
                setPadding(dp(4), dp(6), 0, dp(10))
            }
        )
    }

    /**
     * Primary action pill (v0.4.39): the shared morph save
     * button. Save/export/share handlers run through
     * [runSave]/[runSaveAsync] so the pill shrinks to a circle
     * and the tick shows only on real success; plain
     * navigation handlers just navigate (no fake tick).
     */
    private fun actionButton(
        label: String, destructive: Boolean = false,
        onClick: (MorphSaveButton) -> Unit
    ): MorphSaveButton =
        MorphSaveButton(this, pal, label, destructive).apply {
            layoutParams = LinearLayout.LayoutParams(-1, dp(52)).apply {
                bottomMargin = dp(10)
            }
            onTap = { onClick(this) }
        }

    /** Run synchronous real work with the morph animation:
     *  shrink -> work -> green tick (real success only) or
     *  red X -> pill toast. [after] runs after the hold. */
    private fun MorphSaveButton.runSave(
        successMsg: String? = null,
        errorMsg: String? = null,
        destructive: Boolean = this.destructive,
        after: ((Boolean) -> Unit)? = null,
        work: () -> Boolean
    ) {
        if (!beginWorking()) return
        val ok = try { work() } catch (_: Exception) { false }
        finish(ok, destructive) {
            if (isFinishing) return@finish
            after?.invoke(ok)
            if (ok && successMsg != null) toast(
                successMsg,
                if (destructive) PillKind.DESTRUCTIVE
                else PillKind.SUCCESS,
                if (destructive) null else "View"
            ) { show(screen, keepScroll = true) }
            if (!ok && errorMsg != null)
                toast(errorMsg, PillKind.ERROR)
        }
    }

    /** Async variant: [start] launches work; its callback
     *  reports the real result to [done]. */
    private fun MorphSaveButton.runSaveAsync(
        successMsg: String? = null,
        errorMsg: String? = null,
        destructive: Boolean = this.destructive,
        after: ((Boolean) -> Unit)? = null,
        start: (done: (Boolean) -> Unit) -> Unit
    ) {
        if (!beginWorking()) return
        var settled = false
        start { ok ->
            if (settled) return@start
            settled = true
            runOnUiThread {
                finish(ok, destructive) {
                    if (isFinishing) return@finish
                    after?.invoke(ok)
                    if (ok && successMsg != null) toast(
                        successMsg,
                        if (destructive) PillKind.DESTRUCTIVE
                        else PillKind.SUCCESS,
                        if (destructive) null else "View"
                    ) { show(screen, keepScroll = true) }
                    if (!ok && errorMsg != null)
                        toast(errorMsg, PillKind.ERROR)
                }
            }
        }
    }

    /** Share a plain-text battery report via the Android share sheet. */
    private fun reportTextNow(): String {
        val snap = Battery.snapshot(this)
        val history = Store.loadHistory(this)
        val sessions = Store.loadSessions(this)
        val design = Battery.designCapacityMah(this)
        val healthEst = Logic.healthEstimate(sessions, design, history)
        val estimated = healthEst.estimatedMah
        val drain = Logic.drainStats(
            history.filter { it.t >= Notify.startOfToday() },
            capacityForEstimates()
        )
        val sleep = Logic.deepSleep(history, System.currentTimeMillis())
        val totalCharged = Store.prefs(this).getFloat("total_charged_mah", 0f)
        val base = Logic.reportText(
            level = snap.level, stateLabel = snap.stateLabel, tempC = snap.tempC,
            watts = snap.watts,
            healthPercent = if (estimated != null && design > 0)
                Logic.healthPercent(estimated, design) else null,
            designMah = design, estimatedMah = estimated,
            cycles = if (design > 0 && totalCharged > 0f)
                Logic.cycleCount(totalCharged, design) else null,
            activePerHour = drain.activePerHour, idlePerHour = drain.idlePerHour,
            deepSleepPercent = if (sleep.observedMs >= 3600000L)
                sleep.screenOffPercent else null,
            versionName = appVersionLabel().removePrefix("MiraVolt ")
        )
        val day = Logic.last24hSummary(history, System.currentTimeMillis())
        val extra = if (day.hasData)
            "\nLast 24 hours: used -${day.usedPercent}%, " +
                "charged +${day.chargedPercent}% (estimated)"
        else ""
        return base + extra
    }

    /** Launch the share chooser; true only if it really
     *  opened. Never claims the report was "saved". */
    private fun shareReport(btn: MorphSaveButton? = null): Boolean {
        return try {
            val text = reportTextNow()
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "MiraVolt battery report")
                putExtra(Intent.EXTRA_TEXT, text)
            }
            if (btn != null && btn.beginWorking()) {
                pendingReturnButton = btn
                pendingReturnMsg = "Report ready to share"
                skipResumeRebuild = true
            }
            startActivity(
                Intent.createChooser(intent, "Share battery report"))
            true
        } catch (_: Exception) {
            pendingReturnButton = null; pendingReturnMsg = null
            skipResumeRebuild = false
            btn?.finish(false) {
                toast("No app available to share the report",
                    PillKind.ERROR)
            } ?: toast("No app available to share the report",
                PillKind.ERROR)
            false
        }
    }

    /** Pill toast (v0.4.39) replacing every system Toast. */
    private fun toast(
        msg: String, kind: PillKind = PillKind.INFO,
        actionLabel: String? = null, onAction: (() -> Unit)? = null
    ) {
        if (isFinishing) return
        PillToast.show(this, Theme.palette(this), msg, kind,
            actionLabel, onAction)
    }

    /**
     * Shared confirm sheet (v0.4.39): title + message + morph
     * save button + Cancel, sheet slides up (Ui.styleDialog).
     * [work] returns the REAL result; tick only on success,
     * destructive work is red and never green.
     */
    private fun confirmSheet(
        title: String, message: String, positiveLabel: String,
        destructive: Boolean = false,
        successMsg: String? = null, errorMsg: String? = null,
        after: (() -> Unit)? = null,
        work: () -> Boolean
    ) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), dp(14))
        }
        box.addView(Ui.text(this, title, 20f, pal.text, bold = true))
        if (message.isNotEmpty()) box.addView(
            Ui.text(this, message, 15f, pal.muted).apply {
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                    topMargin = dp(8)
                }
            })
        box.addView(Ui.spacer(this, 18))
        lateinit var dialog: AlertDialog
        val btn = MorphSaveButton(this, pal, positiveLabel, destructive)
        btn.layoutParams = LinearLayout.LayoutParams(-1, dp(52))
        btn.onTap = {
            btn.runSave(successMsg, errorMsg, destructive,
                after = { ok ->
                    if (ok) dialog.dismiss()
                    after?.invoke()
                }) { work() }
        }
        box.addView(btn)
        box.addView(cancelText { dialog.dismiss() })
        dialog = AlertDialog.Builder(this).setView(box).create()
        dialog.setOnShowListener { Ui.styleDialog(dialog, pal) }
        dialog.show()
    }

    /** Info sheet: OK morphs to a tick, then closes. No
     *  "saved" claim — nothing was saved. */
    private fun infoSheet(title: String, message: String) {
        confirmSheet(title, message, "OK") { true }
    }

    private fun cancelText(onCancel: () -> Unit): TextView =
        morphCancelText(this, pal, onCancel)

    /** Sheet with custom content + morph save button + Cancel.
     *  [onTap] receives the button and dialog; validation
     *  failures shake the button and keep the sheet open. */
    private fun sheetWithMorph(
        title: String, message: String, extra: View?,
        positiveLabel: String, destructive: Boolean = false,
        onTap: (MorphSaveButton, AlertDialog) -> Unit
    ) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), dp(14))
        }
        if (title.isNotEmpty())
            box.addView(Ui.text(this, title, 20f, pal.text, bold = true))
        if (message.isNotEmpty()) box.addView(
            Ui.text(this, message, 15f, pal.muted).apply {
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                    topMargin = dp(8)
                }
            })
        if (extra != null) box.addView(extra)
        box.addView(Ui.spacer(this, 14))
        lateinit var dialog: AlertDialog
        val btn = MorphSaveButton(this, pal, positiveLabel, destructive)
        btn.layoutParams = LinearLayout.LayoutParams(-1, dp(52))
        btn.onTap = { onTap(btn, dialog) }
        box.addView(btn)
        box.addView(cancelText { dialog.dismiss() })
        dialog = AlertDialog.Builder(this).setView(box).create()
        dialog.setOnShowListener { Ui.styleDialog(dialog, pal) }
        dialog.show()
    }

    /** Real installed version, never a stale hardcoded string. */
    private fun appVersionLabel(): String = try {
        val info = packageManager.getPackageInfo(packageName, 0)
        val code = if (Build.VERSION.SDK_INT >= 28)
            info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
        "MiraVolt ${info.versionName} ($code)"
    } catch (_: Exception) { "MiraVolt" }

    /**
     * Two-column masonry (v0.4.33): left/right columns are
     * independent, every card keeps its content height
     * (wrap, never stretched), 12dp gaps only — no empty
     * space under a shorter card like the old paired rows.
     */
    private fun masonryColumns(
        leftCards: List<LinearLayout>, rightCards: List<LinearLayout>
    ): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(-1, -2)
        }
        fun column(cards: List<LinearLayout>, endMargin: Int): LinearLayout {
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false
                clipToPadding = false
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                    rightMargin = dp(endMargin)
                }
            }
            for (card in cards) col.addView(card)
            return col
        }
        row.addView(column(leftCards, 12))
        row.addView(column(rightCards, 0))
        return row
    }

    // ---------- HOME (reorganized v0.4.33, tweaked v0.4.34) ----------
    // Importance order, no empty space: hero (with time left),
    // Electric current graph full width right under the hero
    // (user order v0.4.34), masonry session/health/overnight/
    // app-usage | drain/die-by/last24/live (App usage moved to
    // the left column v0.4.34 so no big empty space is left
    // under Overnight), then temperature graph and Live
    // details full width. No card/info/tap destination
    // removed; Remaining merged into hero, health compact taps
    // to full detail in History, cycles card lives there too.
    /** Open system Alarms and reminders settings for MiraVolt. */
    private fun openExactAlarmSettings() {
        try {
            startActivity(Intent(
                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                Uri.parse("package:$packageName")
            ))
        } catch (_: Exception) {
            try {
                startActivity(Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$packageName")
                ))
            } catch (_: Exception) {
                toast("Could not open settings", PillKind.ERROR)
            }
        }
    }

    private fun exactAlarmValueText(): String =
        when (Watchdog.exactAlarmGranted(this)) {
            true -> "Allowed"
            false -> "Not allowed"
            null -> "Not needed on this Android version"
        }

    /**
     * Exact-alarm banner (v0.4.38): top of Home on every open
     * while Alarms and reminders is not allowed, because the
     * inexact fallback lane can be deferred far past the
     * 15-minute bound (40-minute stale screenshot) and the
     * guidance used to hide inside Diagnostics. "Remind me
     * tomorrow" is the nag limit; the Settings/Permissions
     * rows stay visible even while snoozed.
     */
    private fun exactAlarmBanner(content: LinearLayout) {
        if (!Logic.exactAlarmBannerVisible(
                Watchdog.exactAlarmGranted(this),
                Store.monitoring(this),
                Store.exactAlarmSnoozeUntil(this),
                System.currentTimeMillis()
            )
        ) return
        val card = Ui.card(this, pal)
        card.addView(Ui.cardTitle(
            this, pal, "Exact alarm not allowed"))
        card.addView(Ui.spacer(this, 4))
        card.addView(Ui.text(this,
            "Without Alarms and reminders, Android and ColorOS " +
                "can delay MiraVolt's background update far " +
                "past 15 minutes while the screen is off, so " +
                "the notification can look stale. Allow it " +
                "for on-time updates.",
            14f, pal.muted))
        card.addView(Ui.spacer(this, 8))
        card.addView(actionButton("Allow exact alarm") {
            openExactAlarmSettings()
        })
        card.addView(actionButton("Remind me tomorrow") { btn ->
            btn.runSave("Reminder set for tomorrow",
                after = { show(Screen.HOME, keepScroll = true) }) {
                Store.snoozeExactAlarmBanner(this,
                    System.currentTimeMillis() +
                        Logic.EXACT_ALARM_SNOOZE_MS)
                true
            }
        })
        content.addView(card)
    }

    private fun buildHome(content: LinearLayout) {
        exactAlarmBanner(content)
        val snap = Battery.snapshot(this)
        lastLiveCharging = snap.charging
        val history = Store.loadHistory(this)
        val now = System.currentTimeMillis()

        // Hero: level ring + chips + time left (was Remaining card).
        val ringCard = Ui.card(this, pal, clickable = true)
        ringCard.gravity = Gravity.CENTER_HORIZONTAL
        ringCard.minimumHeight = dp(48)
        ringCard.setOnClickListener { show(Screen.HISTORY) }
        Ui.pressPop(ringCard)
        ringCard.contentDescription =
            if (snap.charging) "Time to full, tap for details"
            else "Remaining, tap for details"
        val ring = RingView(this, pal).apply {
            level = snap.level
            centerTop = snap.stateLabel
            centerBottom = if (snap.charging) "bolt" else ""
        }
        ringCard.addView(ring)
        liveUpdaters.add { s2 ->
            ring.level = s2.level
            ring.centerTop = s2.stateLabel
            ring.centerBottom = if (s2.charging) "bolt" else ""
            ring.invalidate()
        }
        val estimate = estimateText(snap, history, now)
        ringCard.addView(
            Ui.text(this, estimate, 15f, pal.muted, gravity = Gravity.CENTER).apply {
                setPadding(0, dp(4), 0, dp(2))
            }
        )
        // Hero stat chips (state / temperature / plug), live-updated.
        val heroChips = Ui.row(this).apply { gravity = Gravity.CENTER }
        val chipState = Ui.chip(this, pal, snap.stateLabel, pal.accent)
        val chipTemp = Ui.chip(this, pal,
            "%.1f °C".format(snap.tempC), pal.warn).apply {
            (layoutParams as LinearLayout.LayoutParams).leftMargin = dp(8)
        }
        val chipPlug = Ui.chip(this, pal, snap.pluggedLabel, pal.success).apply {
            (layoutParams as LinearLayout.LayoutParams).leftMargin = dp(8)
        }
        heroChips.addView(chipState); heroChips.addView(chipTemp)
        heroChips.addView(chipPlug)
        ringCard.addView(heroChips)
        liveUpdaters.add { s2 ->
            chipState.text = s2.stateLabel
            chipTemp.text = "%.1f °C".format(s2.tempC)
            chipPlug.text = s2.pluggedLabel
        }
        ringCard.addView(heroTimeLeft(snap, history, now))
        content.addView(ringCard)

        val liveDetails = liveDetailsCard(snap)
        // Electric current on top (v0.4.34 user order): full
        // width graph directly under the hero.
        content.addView(electricCurrentCard(snap, history, now))
        content.addView(Ui.groupTitle(this, pal, "Overview"))
        content.addView(masonryColumns(
            leftCards = listOf(
                currentSessionCard(snap, history, now),
                healthCompactCard(snap),
                predictionCard(snap, history, clickable = true),
                // App usage in the left column (v0.4.34): fills
                // the space under Overnight, balances columns.
                appUsageTeaserCard()
            ),
            rightCards = listOf(
                drainCard(snap, history, now),
                dieByCard(snap, history, now),
                last24Card(snap, history, now),
                liveCompactCard(snap) {
                    liveDetails.requestRectangleOnScreen(
                        android.graphics.Rect(
                            0, 0, liveDetails.width, liveDetails.height
                        ), false
                    )
                }
            )
        ))
        content.addView(temperatureCard(snap, history, now))
        content.addView(liveDetails)
    }

    /**
     * Time left inside the hero (v0.4.33, was the Remaining
     * card): screen-on vs screen-off halves when discharging,
     * time to full when charging. Same estimates as before.
     */
    private fun heroTimeLeft(
        snap: Snapshot, history: List<Logic.Sample>, now: Long
    ): LinearLayout {
        val row = Ui.row(this).apply {
            gravity = Gravity.TOP
            setPadding(0, dp(10), 0, 0)
        }
        fun half(label: String, value: String): LinearLayout {
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            }
            col.addView(Ui.text(this, label, 13f, pal.muted,
                gravity = Gravity.CENTER))
            col.addView(Ui.text(this, value, 17f, pal.text, bold = true,
                gravity = Gravity.CENTER))
            return col
        }
        if (snap.charging) {
            val rate = Logic.recentRatePerHour(history, now)
            val mins = snap.timeToFullMs?.div(60000)
                ?: Logic.minutesToTarget(snap.level, 100, rate)
            val big = when {
                snap.level >= 100 -> "Fully charged"
                mins != null -> Logic.formatMinutes(mins)
                else -> "Measuring"
            }
            row.addView(half("Time to full", big))
            return row
        }
        val capacity = capacityForEstimates()
        val drain = Logic.drainStats(
            history.filter { it.t >= Notify.startOfToday() }, capacity
        )
        val instant = Logic.instantDrainPerHour(snap.currentMa, capacity)
        fun left(ratePerHour: Float?, active: Boolean): String {
            val r = ratePerHour
                ?: instant?.takeIf { active == snap.screenOn }
            return if (r != null && r > 0.05f)
                Logic.formatMinutes((snap.level / r * 60f).toLong()) + " (est.)"
            else "Measuring"
        }
        // Screen-off: today's idle, else last-24h idle estimate
        // (labelled), Measuring only when neither exists.
        val idle24 = Logic.idleDrainEstimate24h(history, now, capacity)
            ?: instant?.takeIf { !snap.screenOn }
        row.addView(half("Time left, screen on", left(drain.activePerHour, true)))
        row.addView(half("Time left, screen off",
            Logic.timeLeftText(snap.level, drain.idlePerHour, idle24)))
        return row
    }

    /**
     * Current-period stats, single source (v0.4.35): Current
     * session card and Drain card's screen-on row both read
     * this exact value, so Screen on and Screen-on since
     * unplug can never disagree again.
     */
    private fun currentPeriodStats(
        snap: Snapshot, history: List<Logic.Sample>, now: Long
    ): Logic.PeriodStats {
        val start = Notify.periodStartMs(this, snap, history, now)
        val current = Logic.Sample(
            now, snap.level, snap.charging, snap.tempC, snap.screenOn,
            snap.chargeCounterMah, snap.watts, snap.voltageMv,
            snap.voltageApprox, plugged = snap.plugged
        )
        return Logic.currentPeriodStats(
            history, current, start, capacityForEstimates()
        )
    }

    /** Active / idle drain card (all previous rows kept). */
    private fun drainCard(
        snap: Snapshot, history: List<Logic.Sample>, now: Long
    ): LinearLayout {
        val today = history.filter { it.t >= Notify.startOfToday() }
        val capacity = capacityForEstimates()
        val drainToday = Logic.drainStats(today, capacity)
        // Since-unplug drain from the resolved period (v0.4.37):
        // one flicker charging sample used to empty this window.
        val resolution = Notify.periodResolution(this, snap, history, now)
        val periodSide = snap.plugged != 0
        val window = resolution.windowLabel(periodSide)
        val sinceUnplug = history.filter { it.t >= resolution.startMs } +
            Logic.Sample(now, snap.level, snap.charging, snap.tempC,
                snap.screenOn, snap.chargeCounterMah, snap.watts,
                snap.voltageMv, snap.voltageApprox, plugged = snap.plugged)
        val drainUnplug = Logic.drainStats(sinceUnplug, capacity)
        val card = dashboardCard("Drain", Screen.HISTORY)
        // Instant estimate from live current when history is too short,
        // labelled est.; only for the state the phone is in right now.
        val instant = if (!snap.charging)
            Logic.instantDrainPerHour(snap.currentMa, capacity) else null
        // Idle fallback: estimate from last-24h screen-off history when
        // today / since-unplug has no screen-off data yet (v0.3.5).
        val idleEst24h = Logic.idleDrainEstimate24h(history, now, capacity)
        fun rate(v: Float?, active: Boolean): String = when {
            v != null -> "%.1f %%/h".format(v)
            !active && idleEst24h != null ->
                "%.1f %%/h (est. from last 24h)".format(idleEst24h)
            instant != null && active == snap.screenOn ->
                "%.1f %%/h (est. from current)".format(instant)
            else -> "Measuring"
        }
        card.addView(Ui.stackedLabelValue(this, pal, "Active drain (today)", rate(drainToday.activePerHour, true)))
        card.addView(Ui.stackedLabelValue(this, pal, "Idle drain (today)", rate(drainToday.idlePerHour, false)))
        card.addView(Ui.stackedLabelValue(this, pal, "Active drain ($window)", rate(drainUnplug.activePerHour, true)))
        card.addView(Ui.stackedLabelValue(this, pal, "Idle drain ($window)", rate(drainUnplug.idlePerHour, false)))
        // Single source (v0.4.35): same period screen-on as
        // the Current session card, not drainStats (which
        // skips >2h segments and missed the live sample:
        // 34m beside 4m in the 2026-12-29 screenshot). While
        // charging the period is this charge, so the label
        // says so; the row itself is always kept.
        val period = currentPeriodStats(snap, history, now)
        card.addView(
            Ui.stackedLabelValue(
                this, pal,
                if (periodSide) "Screen-on this charge"
                else "Screen-on $window",
                Logic.formatDuration(period.screenOnMs)
            )
        )
        val estSot = drainUnplug.estimatedTotalSotMs
            ?: Logic.estimatedSotMs(drainToday.activePerHour ?: instant)
        card.addView(
            Ui.stackedLabelValue(
                this, pal, "Est. total screen-on / charge",
                estSot?.let { Logic.formatDuration(it) } ?: "Measuring"
            )
        )
        return card
    }

    /**
     * Compact Live (v0.4.33): current / power / temperature,
     * live-updated; tap scrolls to Live details below.
     */
    private fun liveCompactCard(
        snap: Snapshot, onTap: () -> Unit
    ): LinearLayout {
        val card = dashboardCard("Live", Screen.HISTORY)
        card.setOnClickListener { onTap() }
        card.contentDescription = "Live, tap for details below"
        fun stackedLive(label: String, initial: String, update: (Snapshot) -> String) {
            val col = Ui.stackedLabelValue(this, pal, label, initial)
            card.addView(col)
            val valueView = col.getChildAt(1) as TextView
            liveUpdaters.add { s2 -> valueView.text = update(s2) }
        }
        fun maText(s2: Snapshot) = s2.currentMa?.let { "${abs(it)} mA" }
            ?: "Measuring"
        stackedLive("Current", maText(snap)) { maText(it) }
        stackedLive("Power", wattsText(snap)) { wattsText(it) }
        stackedLive("Temperature", "%.1f °C".format(snap.tempC)) {
            "%.1f °C".format(it.tempC)
        }
        return card
    }

    /** Full Live detail card (every previous Live row kept). */
    private fun liveDetailsCard(snap: Snapshot): LinearLayout {
        val live = Ui.card(this, pal)
        live.addView(Ui.cardTitle(this, pal, "Live details"))
        live.addView(Ui.spacer(this, 8))
        fun heatColor(level: Int) = when (level) {
            3, 2 -> pal.danger
            1 -> pal.warn
            else -> pal.success
        }
        val heat0 = Logic.heatStatus(snap.tempC)
        val heatChip = Ui.chip(
            this, pal,
            "${"%.1f".format(snap.tempC)} °C • ${heat0.label}", heatColor(heat0.level)
        )
        live.addView(heatChip)
        val heatAdvice = Ui.text(this, heat0.advice, 13f, pal.muted).apply {
            setPadding(0, dp(6), 0, 0)
        }
        live.addView(heatAdvice)
        liveUpdaters.add { s2 ->
            val h = Logic.heatStatus(s2.tempC)
            heatChip.text = "${"%.1f".format(s2.tempC)} °C • ${h.label}"
            heatChip.setTextColor(heatColor(h.level))
            heatAdvice.text = h.advice
        }
        live.addView(Ui.spacer(this, 8))
        if (snap.charging) {
            liveBigText(live, bigWattsText(snap), 34f) { bigWattsText(it) }
            val maLine = Ui.text(
                this,
                snap.currentMa?.let {
                    "${abs(it)} mA now • ${Logic.chargingSpeedLabel(snap.watts)} charging"
                } ?: "Current not reported yet — estimate builds from charge counter",
                14f, pal.muted
            )
            live.addView(maLine)
            liveUpdaters.add { s2 ->
                maLine.text = s2.currentMa?.let {
                    "${abs(it)} mA now • ${Logic.chargingSpeedLabel(s2.watts)} charging"
                } ?: "Current not reported yet — estimate builds from charge counter"
            }
            live.addView(Ui.spacer(this, 8))
        }
        fun currentText(s2: Snapshot) =
            s2.currentMa?.let { "${abs(it)} mA (${s2.currentSource})" }
                ?: "Not reported by device yet"
        fun powerText(s2: Snapshot) =
            if (s2.watts > 0) "${wattsText(s2, 2)} (${Logic.chargingSpeedLabel(s2.watts)})"
            else if (s2.currentMa == null) "Waiting for current reading"
            else "Waiting for voltage reading"
        fun voltageText(s2: Snapshot) =
            if (s2.voltageMv > 0 && s2.voltageApprox)
                "~%.1f V (device reports whole volts)".format(s2.voltageMv / 1000f)
            else if (s2.voltageMv > 0)
                "%.3f V (%d mV)".format(s2.voltageMv / 1000f, s2.voltageMv)
            else "Not reported by device yet"
        liveLabelValue(live, "Current", currentText(snap)) { currentText(it) }
        liveLabelValue(live, "Power", powerText(snap)) { powerText(it) }
        liveLabelValue(live, "Voltage", voltageText(snap)) { voltageText(it) }
        liveLabelValue(live, "Temperature", "%.1f °C".format(snap.tempC)) {
            "%.1f °C".format(it.tempC)
        }
        liveLabelValue(live, "Plugged in", snap.pluggedLabel) { it.pluggedLabel }
        live.addView(Ui.labelValue(this, pal, "Health (system)", snap.healthLabel))
        live.addView(Ui.labelValue(this, pal, "Technology", snap.technology))
        liveLabelValue(
            live, "Charge remaining",
            snap.chargeCounterMah?.let { "$it mAh" } ?: "— (not reported)"
        ) { it.chargeCounterMah?.let { mah -> "$mah mAh" } ?: "— (not reported)" }
        val designMah = Battery.designCapacityMah(this)
        val estMah = Logic.healthEstimate(
            Store.loadSessions(this), designMah, Store.loadHistory(this))
            .estimatedMah?.toInt()?.takeIf { it in 500..20000 } ?: designMah
        fun preciseText(s2: Snapshot) =
            Logic.precisePercent(s2.chargeCounterMah, estMah, s2.level, designMah)
                ?.let { "%.1f%% (charge counter / capacity, est.)".format(it) }
                ?: "Not available on this device"
        liveLabelValue(live, "Counter level", preciseText(snap)) { preciseText(it) }
        return live
    }

    /**
     * Compact Battery health (v0.4.33): % + quality, mAh of
     * design, cycles + source. Tap -> History full detail
     * (healthCard compact=false + cycles card there).
     */
    private fun healthCompactCard(snap: Snapshot): LinearLayout {
        val card = dashboardCard("Battery health", Screen.HISTORY)
        val design = Battery.designCapacityMah(this)
        val sessions = Store.loadSessions(this)
        val history = Store.loadHistory(this)
        val healthEst = Logic.healthEstimate(sessions, design, history)
        val totalCharged = Store.prefs(this).getFloat("total_charged_mah", 0f)
        val estimated = healthEst.estimatedMah
        if (design <= 0) {
            card.addView(Ui.text(this,
                "Design capacity unknown on this device. Tap for " +
                    "full detail and to set it.",
                14f, pal.muted))
        } else if (estimated == null) {
            card.addView(Ui.text(this, "Learning…", 30f, pal.text, bold = true))
            card.addView(Ui.text(this,
                "Health needs more charge/discharge sessions. " +
                    "Tap for full detail.",
                13f, pal.muted))
            card.addView(Ui.stackedLabelValue(this, pal, "Design capacity",
                "$design mAh (${Battery.designCapacitySource(this)})"))
        } else {
            val health = Logic.healthPercent(estimated, design)
            card.addView(Ui.text(this, "%.0f%%".format(health),
                34f, Ui.accentText(pal, pal.card),
                bold = true))
            Logic.healthQuality(health)?.let { quality ->
                card.addView(Ui.chip(this, pal, quality, pal.accent))
                card.addView(Ui.spacer(this, 6))
            }
            card.addView(RangeBarView(this, pal, 0, health.toInt(), pal.accent))
            card.addView(Ui.spacer(this, 6))
            card.addView(Ui.stackedLabelValue(this, pal, "Estimated capacity",
                "${estimated.toInt()} mAh of $design mAh design"))
        }
        val cyc = Logic.resolveCycles(snap.cycleCount,
            snap.shizukuCycleCount,
            if (design > 0 && totalCharged > 0f)
                Logic.cycleCount(totalCharged, design) else null)
        card.addView(Ui.stackedLabelValue(this, pal, "Charge cycles",
            "${cyc.text} (${cyc.source})"))
        return card
    }

    /** Capacity used for estimates: trusted health estimate, else design. */
    private fun capacityForEstimates(): Int {
        val design = Battery.designCapacityMah(this)
        val est = Logic.healthEstimate(
            Store.loadSessions(this), design, Store.loadHistory(this))
            .estimatedMah?.toInt()
        return if (est != null && est in 500..20000 &&
            (design <= 0 || est >= design * 0.6f)
        ) est else design
    }

    /** Clickable dashboard card in the existing MiraVolt style. */
    private fun dashboardCard(title: String, target: Screen): LinearLayout {
        val card = Ui.card(this, pal, clickable = true)
        card.minimumHeight = dp(48)
        val head = Ui.row(this)
        head.addView(Ui.cardTitle(this, pal, title).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        head.addView(Ui.chevron(this, pal))
        card.addView(head)
        card.addView(Ui.spacer(this, 8))
        card.setOnClickListener { show(target) }
        Ui.pressPop(card)
        card.contentDescription = "$title, tap for details"
        return card
    }

    private fun last24Card(
        snap: Snapshot, history: List<Logic.Sample>, now: Long
    ): LinearLayout {
        val card = dashboardCard("Last 24 hours", Screen.HISTORY)
        val d = Logic.last24hSummary(history, now)
        if (!d.hasData) {
            card.addView(Ui.text(this,
                "Measuring — not enough samples in the last 24 hours yet.",
                14f, pal.muted))
            return card
        }
        // Half-width card (v0.4.33): Used/Charged stacked so the
        // big percents never crowd or cut.
        fun stacked(label: String, value: String, color: Int) {
            card.addView(Ui.text(this, label, 13f, pal.muted))
            card.addView(Ui.text(this, value, 28f, color, bold = true).apply {
                setPadding(0, 0, 0, dp(6))
            })
        }
        stacked("Used", "-${d.usedPercent}%", pal.danger)
        stacked("Charged", "+${d.chargedPercent}%", pal.success)
        card.addView(Ui.spacer(this, 8))
        card.addView(RangeBarView(this, pal, 0, snap.level, pal.accent))
        val times = Ui.row(this)
        times.addView(Ui.text(this, fmtTime(d.windowStartMs), 12f, pal.muted).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        times.addView(Ui.text(this, fmtTime(now), 12f, pal.muted, gravity = Gravity.END)
            .apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        card.addView(times)
        card.addView(Ui.spacer(this, 6))
        card.addView(Ui.text(this,
            "● ${snap.stateLabel}   ○ Estimated from recorded samples",
            12f, pal.muted))
        return card
    }

    private fun currentSessionCard(
        snap: Snapshot, history: List<Logic.Sample>, now: Long
    ): LinearLayout {
        val card = dashboardCard("Current session", Screen.SESSIONS)
        // Single source (v0.4.35), shared with the Drain card.
        val period = currentPeriodStats(snap, history, now)
        val periodSide = snap.plugged != 0
        val resolution = Notify.periodResolution(this, snap, history, now)
        val label = if (periodSide) "Charged" else "Used"
        val sign = if (periodSide) "+" else "-"
        val big = period.totalPercent?.let {
            "$sign${"%.1f".format(it)}%" +
                (period.totalMah?.let { mah -> "  ${"%.0f".format(mah)} mAh" } ?: "")
        } ?: "Measuring"
        card.addView(Ui.text(this, label, 13f, pal.muted))
        card.addView(Ui.text(this, big, 30f, pal.text, bold = true))
        card.addView(Ui.stackedLabelValue(this, pal, "Total time",
            Logic.formatDurationShort(period.durationMs) +
                " " + resolution.windowLabel(periodSide)))
        card.addView(Ui.stackedLabelValue(this, pal, "Period start",
            fmtDateTime(resolution.startMs) + " • " +
                resolution.sourceLabel(periodSide)))
        if (snap.charging) {
            card.addView(Ui.stackedLabelValue(this, pal, "Charging speed",
                "${Logic.chargingSpeedLabel(snap.watts)} • ${wattsText(snap)}"))
            card.addView(Ui.stackedLabelValue(this, pal, "Charger type", snap.pluggedLabel))
        }
        val total = period.screenOnMs + period.screenOffMs + period.unknownMs
        if (total > 0) {
            card.addView(SplitBarView(this, pal,
                period.screenOnMs.toFloat() / total, pal.accent))
            card.addView(Ui.spacer(this, 4))
        }
        card.addView(Ui.stackedLabelValue(this, pal, "Screen on",
            Logic.screenSplitValue(period.screenOnMs,
                period.screenOnPercent, period.screenOnMah)))
        card.addView(Ui.stackedLabelValue(this, pal, "Screen off",
            Logic.screenSplitValue(period.screenOffMs,
                period.screenOffPercent, period.screenOffMah)))
        if (period.unknownMs >= 60000L) {
            val pct = period.unknownPercent?.let {
                "%.1f%%".format(it) } ?: "—%"
            val mah = period.unknownMah?.let {
                " (${"%.0f".format(it)} mAh)" } ?: ""
            card.addView(Ui.stackedLabelValue(this, pal, "Not observed",
                "${Logic.formatDurationShort(period.unknownMs)} • $pct$mah (est.)"))
        }
        return card
    }

    private fun electricCurrentCard(
        snap: Snapshot, history: List<Logic.Sample>, now: Long
    ): LinearLayout {
        val card = dashboardCard("Electric current", Screen.SESSIONS)
        fun maText(s2: Snapshot) = s2.currentMa?.let { "${abs(it)} mA" }
            ?: "Measuring"
        val big = Ui.text(this, maText(snap), 30f, pal.text, bold = true)
        card.addView(big)
        fun subText(s2: Snapshot): String {
            val mv = if (s2.voltageMv > 0) "${s2.voltageMv} mV" else "— mV"
            return "${wattsText(s2)} • $mv • ${s2.currentSource}"
        }
        val sub = Ui.text(this, subText(snap), 13f, pal.muted)
        card.addView(sub)
        liveUpdaters.add { s2 -> big.text = maText(s2); sub.text = subText(s2) }
        val values = Logic.recentValues(history, now, 24 * 3600 * 1000L) {
            it.watts.takeIf { w -> w > 0f }
        }
        if (values.size >= 2) {
            card.addView(Ui.spacer(this, 6))
            card.addView(SparklineView(this, pal, values, pal.accent))
            card.addView(Ui.text(this, "Power trend, last 24 hours", 12f, pal.muted))
        } else {
            card.addView(Ui.text(this,
                "Power graph appears after some charging or use.", 12f, pal.muted))
        }
        return card
    }

    private fun temperatureCard(
        snap: Snapshot, history: List<Logic.Sample>, now: Long
    ): LinearLayout {
        val card = dashboardCard("Battery temperature", Screen.HISTORY)
        val big = Ui.text(this, "%.1f °C".format(snap.tempC), 30f, pal.text, bold = true)
        card.addView(big)
        val heat = Logic.heatStatus(snap.tempC)
        val heatLine = Ui.text(this, heat.label + " — " + heat.advice, 13f, pal.muted)
        card.addView(heatLine)
        liveUpdaters.add { s2 ->
            big.text = "%.1f °C".format(s2.tempC)
            val h = Logic.heatStatus(s2.tempC)
            heatLine.text = h.label + " — " + h.advice
        }
        val range = Logic.tempRange(history, now)
        if (range != null) {
            card.addView(Ui.labelValue(this, pal, "Last 24h range",
                "%.1f °C – %.1f °C".format(range.first, range.second)))
        }
        val values = Logic.recentValues(history, now, 24 * 3600 * 1000L) { it.tempC }
        if (values.size >= 2) {
            card.addView(SparklineView(this, pal, values, pal.warn))
            card.addView(Ui.text(this, "Temperature trend, last 24 hours", 12f, pal.muted))
        } else {
            card.addView(Ui.text(this,
                "Temperature graph appears after some recorded samples.", 12f, pal.muted))
        }
        return card
    }

    private fun appUsageTeaserCard(): LinearLayout {
        val card = dashboardCard("App usage", Screen.USAGE)
        if (!hasUsageAccess()) {
            card.addView(Ui.text(this,
                "Today • Usage Access needed to show app screen time. Tap to set up.",
                14f, pal.muted))
            return card
        }
        val totals = usageTotals(Notify.startOfToday())
        val byPackage = totals.perAppMs
            .filter { it.value > 60000 }
            .entries.sortedByDescending { it.value }
        if (byPackage.isEmpty()) {
            card.addView(Ui.text(this,
                "Today • No app usage recorded yet.", 14f, pal.muted))
            return card
        }
        val top = byPackage.first()
        val topLabel = appLabel(top.key)
        card.addView(Ui.text(this,
            "${byPackage.size} apps today", 22f, pal.text, bold = true))
        val topRow = Ui.row(this)
        topRow.minimumHeight = dp(56)
        topRow.setPadding(0, dp(6), 0, dp(6))
        topRow.addView(appIconView(top.key))
        val topTexts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        topTexts.addView(Ui.text(this, topLabel, 15f, pal.text, bold = true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        topTexts.addView(Ui.text(
            this, "Top app • ${Logic.formatDuration(top.value)}", 13f, pal.muted
        ))
        topRow.addView(topTexts)
        card.addView(topRow)
        card.addView(Ui.stackedLabelValue(this, pal, "Screen time today",
            Logic.formatDuration(totals.totalMs)))
        return card
    }

    private fun estimateText(snap: Snapshot, history: List<Logic.Sample>, now: Long): String {
        val rate = Logic.recentRatePerHour(history, now)
        return if (snap.charging) {
            val mins = snap.timeToFullMs?.div(60000)
                ?: Logic.minutesToTarget(snap.level, 100, rate)
            if (snap.level >= 100) "Fully charged"
            else "Full in about ${Logic.formatMinutes(mins)} (estimate)"
        } else {
            val mins = Logic.minutesToTarget(snap.level, 0, rate)
            if (mins != null) "About ${Logic.formatMinutes(mins)} left (estimate)"
            else "Estimating time left…"
        }
    }

    /** Big charge-cycles card (Batt-style number, MiraHz card). */
    private fun cyclesCard(snap: Snapshot): LinearLayout {
        val design = Battery.designCapacityMah(this)
        val totalCharged = Store.prefs(this).getFloat("total_charged_mah", 0f)
        val cyc = Logic.resolveCycles(snap.cycleCount, snap.shizukuCycleCount,
            if (design > 0 && totalCharged > 0f)
                Logic.cycleCount(totalCharged, design) else null)
        val card = Ui.card(this, pal)
        card.gravity = Gravity.CENTER_HORIZONTAL
        card.addView(Ui.text(this, cyc.text, 44f,
            Ui.accentText(pal, pal.card),
            bold = true, gravity = Gravity.CENTER))
        card.addView(Ui.text(this, "charge cycles", 14f, pal.muted,
            gravity = Gravity.CENTER))
        card.addView(Ui.spacer(this, 6))
        card.addView(Ui.chip(this, pal, "Source: ${cyc.source}", pal.text))
        val partial = Logic.partialCycles(Store.loadSessions(this))
        if (partial > 0f) card.addView(Ui.text(this,
            "Partial charges tracked: %.2f full-cycle equivalent (est.)"
                .format(partial), 12f, pal.muted, gravity = Gravity.CENTER))
        if (!cyc.real) card.addView(Ui.text(this,
            "Real count not exposed on this device yet; tracked from " +
                "charging recorded by MiraVolt.", 12f, pal.muted,
            gravity = Gravity.CENTER))
        return card
    }

    private fun healthCard(compact: Boolean): LinearLayout {
        val card = Ui.card(this, pal)
        card.addView(Ui.cardTitle(this, pal, "Battery health"))
        card.addView(Ui.spacer(this, 6))
        val design = Battery.designCapacityMah(this)
        val sessions = Store.loadSessions(this)
        val history = Store.loadHistory(this)
        val healthEst = Logic.healthEstimate(sessions, design, history)
        val totalCharged = Store.prefs(this).getFloat("total_charged_mah", 0f)

        // Last full charge.
        val lastFull = Logic.lastFullChargeMs(sessions, history)
        if (lastFull != null) {
            val days = (System.currentTimeMillis() - lastFull) / 86400000L
            card.addView(Ui.labelValue(this, pal, "Last full charge",
                when {
                    days <= 0L -> "Today • ${fmtDateTime(lastFull)}"
                    days == 1L -> "1 day ago • ${fmtDateTime(lastFull)}"
                    else -> "$days days ago • ${fmtDateTime(lastFull)}"
                }))
        } else {
            card.addView(Ui.labelValue(this, pal, "Last full charge", "Not recorded yet"))
        }
        val replacedOn = Store.batteryReplacedOn(this)
        if (replacedOn > 0) {
            card.addView(Ui.labelValue(this, pal, "Battery age",
                "${Logic.batteryAgeLabel(replacedOn, System.currentTimeMillis())} " +
                    "(replaced ${SimpleDateFormat("d MMM yyyy", Locale.US).format(Date(replacedOn))})"))
        }
        card.addView(Ui.text(this,
            "For a full capacity measurement, discharge below 15% then charge to 100%.",
            13f, pal.muted))
        card.addView(Ui.spacer(this, 8))

        if (design <= 0) {
            card.addView(Ui.text(this,
                "Design capacity unknown on this device. Set it below or in Settings " +
                    "(check your phone's spec sheet) to unlock health estimates.",
                14f, pal.muted))
        } else {
            card.addView(Ui.labelValue(this, pal, "Design capacity",
                "$design mAh (${Battery.designCapacitySource(this)})"))
            val estimated = healthEst.estimatedMah
            val confidence = healthEst.confidenceLabel
            if (estimated == null) {
                card.addView(Ui.labelValue(this, pal, "Estimated capacity", "Learning…"))
                card.addView(Ui.labelValue(this, pal, "Confidence", confidence))
                card.addView(Ui.labelValue(this, pal, "Sources",
                    healthEst.sourcesText))
                card.addView(Ui.labelValue(this, pal, "Voltage check",
                    healthEst.voltageCheckLabel
                        .removePrefix("Voltage check ")))
                card.addView(Ui.text(this,
                    "Health needs at least 2 sources before a number is shown " +
                        "(one session alone never sets it). Sources: a 20%+ " +
                        "charging session, a 20%+ discharge run, or the " +
                        "charge counter at 100%. Results far from design " +
                        "(under 60% or over 110%) need 3 agreeing sources. " +
                        "No Shizuku needed; estimate only.",
                    13f, pal.muted))
            } else {
                val health = Logic.healthPercent(estimated, design)
                val quality = Logic.healthQuality(health)
                val badgeRow = Ui.row(this)
                badgeRow.addView(Ui.text(this, "%.0f%%".format(health),
                    34f, Ui.accentText(pal, pal.card), bold = true))
                if (quality != null) {
                    badgeRow.addView(Ui.chip(this, pal, quality, pal.accent).apply {
                        (layoutParams as LinearLayout.LayoutParams).leftMargin = dp(10)
                    })
                }
                card.addView(badgeRow)
                card.addView(RangeBarView(this, pal, 0, health.toInt(), pal.accent))
                card.addView(Ui.spacer(this, 6))
                card.addView(Ui.chip(this, pal,
                    "${estimated.toInt()} of $design mAh", pal.text))
                card.addView(Ui.spacer(this, 4))
                card.addView(Ui.labelValue(this, pal, "Estimated capacity",
                    "${estimated.toInt()} mAh of $design mAh design"))
                card.addView(Ui.labelValue(this, pal, "Confidence",
                    "$confidence (estimated)"))
                card.addView(Ui.labelValue(this, pal, "Sources",
                    healthEst.sourcesText))
                card.addView(Ui.labelValue(this, pal, "Voltage check",
                    healthEst.voltageCheckLabel
                        .removePrefix("Voltage check ")))
                (Logic.healthRangeText(healthEst, design)
                    ?: Logic.healthRangeText(healthEst.points, design))?.let {
                    card.addView(Ui.labelValue(this, pal, "Health range", it))
                }
                Logic.healthTrendText(healthEst.points, design)?.let {
                    card.addView(Ui.labelValue(this, pal, "Health trend", it))
                }
                card.addView(Ui.text(this,
                    "Weighted estimate from ${healthEst.sourcesText}: bigger " +
                        "charge/discharge spans weigh more, the 100% counter " +
                        "weighs most. Capacity must sit within 30–130% of " +
                        "design; under 60% or over 110% needs 3 agreeing " +
                        "sources. Estimate, not a lab measurement.",
                    13f, pal.muted))
            }
        }
        val cycSnap = Battery.snapshot(this)
        val cyc = Logic.resolveCycles(cycSnap.cycleCount,
            cycSnap.shizukuCycleCount,
            if (design > 0 && totalCharged > 0f)
                Logic.cycleCount(totalCharged, design) else null)
        card.addView(Ui.labelValue(this, pal, "Charge cycles",
            "${cyc.text} (${cyc.source})"))
        // v0.4.5 article insights (all estimates labelled).
        val partialCyc = Logic.partialCycles(sessions)
        if (partialCyc > 0f) card.addView(Ui.labelValue(this, pal,
            "Partial cycles tracked",
            "%.2f full-cycle equivalent (est.)".format(partialCyc)))
        val healthPctNow = healthEst.estimatedMah?.let {
            if (design > 0) Logic.healthPercent(it, design) else null
        }
        val cyclesFloat = cyc.text.toFloatOrNull()
        Logic.batteryAgeEstimateText(cyclesFloat, healthPctNow)?.let {
            card.addView(Ui.labelValue(this, pal, "Battery age", it))
        }
        val months80 = Logic.monthsTo80Health(
            healthPctNow, healthEst.points, design, cyclesFloat)
        card.addView(Ui.labelValue(this, pal, "80% health",
            when {
                healthPctNow == null -> "Learning — need health sessions first"
                healthPctNow <= 80f -> "Already at/under 80% (est.)"
                months80 != null -> "In about %.0f months (est.)".format(months80)
                else -> "Not enough trend data yet"
            }))
        val capacityNow = healthEst.estimatedMah?.toInt() ?: design
        Logic.selfDischargePerNight(
            history, System.currentTimeMillis(), capacityNow)?.let {
            card.addView(Ui.labelValue(this, pal, "Self-discharge",
                "About %.1f%% per night (est. from idle drain)".format(it)))
        }
        val shutdownEntries = (Store.prefs(this)
            .getString("shutdown_log", "") ?: "")
            .split(";").filter { it.isNotBlank() }
        val maxTempRecent = history.filter {
            it.t >= System.currentTimeMillis() - 7L * 86400000L
        }.maxOfOrNull { it.tempC }
        val idleNow = Logic.drainStats(history, capacityNow).idlePerHour
        val warnings = Logic.warningSigns(
            healthPctNow, maxTempRecent, idleNow,
            shutdownEntries.size, cyclesFloat)
        card.addView(Ui.labelValue(this, pal, "Warning signs",
            if (warnings.isEmpty()) "None detected" else "${warnings.size} — see below"))
        for (w in warnings) card.addView(Ui.text(this, "• $w", 13f, pal.muted))
        if (shutdownEntries.isNotEmpty()) {
            val last = shutdownEntries.last().split(",")
            if (last.size == 3) card.addView(Ui.text(this,
                "Last possible sudden shutdown/restart: " +
                    "${fmtDateTime(last[0].toLongOrNull() ?: 0L)} " +
                    "(${last[1]}% before, ${last[2]}% after). " +
                    "A normal restart can look the same.",
                12f, pal.muted))
        }
        card.addView(Ui.text(this,
            "Sessions at extreme temperature (under 15°C or over 40°C peak) " +
                "are adjusted slightly in the health estimate.",
            12f, pal.muted))
        if (!compact) {
            card.addView(Ui.spacer(this, 8))
            card.addView(Ui.text(this, "Calibration guide", 15f, pal.text, bold = true))
            val calibLast = Store.calibrationLastMs(this)
            card.addView(Ui.labelValue(this, pal, "Calibration",
                if (Logic.calibrationDue(calibLast, System.currentTimeMillis()))
                    "Due (about every 3 months)" else "Done recently"))
            card.addView(Ui.text(this,
                Logic.calibrationGuide(cycSnap.level, cycSnap.charging,
                    calibLast, System.currentTimeMillis()),
                13f, pal.muted))
            card.addView(actionButton("Mark calibration done") { btn ->
                btn.runSave("Calibration recorded",
                    after = { show(Screen.HISTORY, keepScroll = true) }) {
                    Store.put(this, "calibration_last_ms",
                        System.currentTimeMillis())
                    true
                }
            })
            card.addView(Ui.spacer(this, 8))
            card.addView(Ui.text(this, "Voltage sag test", 15f, pal.text, bold = true))
            val p = Store.prefs(this)
            val restMv = p.getInt("last_sag_rest_mv", 0)
            val loadMv = p.getInt("last_sag_load_mv", 0)
            val loadMa = p.getInt("last_sag_load_ma", 0)
            val sag = Logic.voltageSag(restMv, loadMv, loadMa)
            card.addView(Ui.text(this,
                if (sag != null)
                    "Sag ${sag.sagMv} mV" +
                        (sag.resistanceMohm?.let {
                            " • resistance about %.0f mΩ (est.)".format(it)
                        } ?: "") + " • ${sag.label}"
                else "Record resting voltage while idle, then again under " +
                    "heavy load (game/benchmark) at a similar level. " +
                    "Bigger sag = higher internal resistance (ageing).",
                13f, pal.muted))
            card.addView(Ui.labelValue(this, pal, "Resting voltage",
                if (restMv > 0) "$restMv mV" else "Not recorded"))
            card.addView(Ui.labelValue(this, pal, "Load voltage",
                if (loadMv > 0) "$loadMv mV at ${kotlin.math.abs(loadMa)} mA"
                else "Not recorded"))
            card.addView(actionButton("Record resting voltage now") { btn ->
                val s = Battery.snapshot(this)
                btn.runSave(
                    "Resting voltage recorded: ${s.voltageMv} mV",
                    "Voltage not reported precisely on this device yet",
                    after = { ok ->
                        if (ok) show(Screen.HISTORY, keepScroll = true)
                    }) {
                    if (s.voltageMv > 0 && !s.voltageApprox) {
                        Store.put(this, "last_sag_rest_mv", s.voltageMv)
                        true
                    } else false
                }
            })
            card.addView(actionButton("Record load voltage now") { btn ->
                val s = Battery.snapshot(this)
                btn.runSave(
                    "Load voltage recorded: ${s.voltageMv} mV",
                    "Need precise voltage + current; try under load",
                    after = { ok ->
                        if (ok) show(Screen.HISTORY, keepScroll = true)
                    }) {
                    if (s.voltageMv > 0 && !s.voltageApprox &&
                        s.currentMa != null) {
                        Store.put(this, "last_sag_load_mv", s.voltageMv)
                        Store.put(this, "last_sag_load_ma", s.currentMa)
                        true
                    } else false
                }
            })
        }

        if (!compact) {
            // Capacity over time chart + range selector.
            card.addView(Ui.spacer(this, 8))
            card.addView(Ui.text(this, "Capacity over time", 15f, pal.text, bold = true))
            val ranges = listOf("Last month" to 30, "Last year" to 365, "All" to 0)
            val row = Ui.row(this).apply {
                // Segmented (MiraHz): window track + 1dp rim.
                background = Ui.segmentedTrack(this@MainActivity, pal)
                val p = dp(4); setPadding(p, p, p, p)
            }
            for ((label, days) in ranges) {
                val b = Button(this).apply {
                    text = label; minHeight = dp(48); isAllCaps = false
                    stateListAnimator = null; textSize = 14f
                    setPadding(dp(4), 0, dp(4), 0)
                    typeface = Fonts.body(this@MainActivity, true)
                    background = Ui.segmentedItem(
                        this@MainActivity, pal, healthRangeDays == days)
                    setTextColor(if (healthRangeDays == days) pal.onAccent else pal.text)
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                    setOnClickListener { healthRangeDays = days; show(Screen.HISTORY, keepScroll = true) }
                }
                row.addView(b)
            }
            card.addView(row)
            val cutoff = if (healthRangeDays == 0) 0L
                else System.currentTimeMillis() - healthRangeDays * 86400000L
            val pts = healthEst.points.filter { it.first >= cutoff }
            if (pts.isEmpty()) {
                card.addView(Ui.text(this,
                    "No valid sessions in this range yet (need 20%+ charge sessions).",
                    13f, pal.muted))
            } else {
                card.addView(CapacityChartView(this, pal, pts, design) { tMs, mah ->
                    toast("${fmtDateTime(tMs)} • ${mah.toInt()} mAh estimated")
                })
                card.addView(Ui.text(this, "Tap a point for details. Dashed line = trend.",
                    12f, pal.muted))
            }
            card.addView(Ui.spacer(this, 8))
            card.addView(actionButton("Set design capacity") { showDesignCapacityDialog() })
            card.addView(actionButton("Battery passport") { show(Screen.PASSPORT) })
        }
        return card
    }

    private fun showDesignCapacityDialog() {
        val input = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            hint = "e.g. 7500"
            setTextColor(pal.text); setHintTextColor(pal.muted)
            background = Ui.inputBg(this@MainActivity, pal)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            if (Store.designCapacityUser(this@MainActivity) > 0) {
                setText(Store.designCapacityUser(this@MainActivity).toString())
                setSelection(text.length)
            }
        }
        sheetWithMorph(
            "Design capacity (mAh)",
            "From your phone's spec sheet. Your value overrides " +
                "the device-reported one and is used for health estimates. " +
                "Clear the field to use the device-reported value again.",
            dialogInput(input), "Save design capacity"
        ) { btn, dialog ->
            // Invalid/huge input: shake + error pill inside the
            // sheet, saved value untouched, sheet stays open.
            // Only empty clears to the device value.
            val v = Logic.parseDesignCapacityInput(input.text.toString())
            if (v == null) {
                input.error = "Enter 500\u201320000 mAh, or clear for device value"
                btn.shakeError()
                PillToast.showIn(
                    dialog.window?.decorView as android.view.ViewGroup,
                    pal, "Enter a value between 500 and 20000 mAh",
                    PillKind.ERROR)
            } else {
                btn.runSave(
                    if (v > 0)
                        "Design capacity saved: $v mAh (entered by you)"
                    else "Using device-reported design capacity",
                    after = { ok ->
                        if (ok) {
                            dialog.dismiss()
                            show(screen, keepScroll = true)
                        }
                    }) {
                    Store.put(this, "design_capacity", v)
                    true
                }
            }
        }
    }

    // ---------- HISTORY TIMELINE ----------
    private fun timelineSection(content: LinearLayout) {
        sectionTitle(content, "Timeline")
        val sessions = Store.loadSessions(this)
        val history = Store.loadHistory(this)
        val design = Battery.designCapacityMah(this)
        data class Entry(val end: Long, val view: LinearLayout)
        val entries = mutableListOf<Entry>()
        val green = 0xFF2E7D32.toInt(); val orange = 0xFFEF6C00.toInt()
        for (s in sessions) {
            val card = Ui.card(this, pal, clickable = true)
            val head = Ui.row(this)
            val title = Ui.text(this, "Charged for ${Logic.formatDuration(s.durationMs)}",
                15f, pal.text, bold = true)
            title.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            head.addView(title)
            head.addView(Ui.text(this, fmtDateTime(s.end), 13f, pal.muted))
            card.addView(head)
            val mid = Ui.row(this)
            val big = Ui.text(this, "${s.startLevel}% to ${s.endLevel}%", 22f, pal.text, bold = true)
            big.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            mid.addView(big)
            mid.addView(Ui.text(this, "+${s.gained}%", 20f, green, bold = true))
            card.addView(mid)
            val wear = if (design > 0 && s.chargeMah > 0) s.chargeMah / design
                else s.gained / 100f
            val eff = Logic.efficiencyPercent(s.chargeMah, s.gained, design)
            val effText = eff?.let { " • efficiency ${"%.0f".format(it)}% (estimate)" }
                ?: if (s.gained in 1..4 && design > 0 && s.chargeMah > 0)
                    " • efficiency not reliable yet (short session)" else ""
            card.addView(Ui.text(this,
                "${"%.0f".format(s.chargeMah)} mAh gained • wear ${"%.3f".format(wear)} cycles" +
                    effText,
                13f, pal.muted))
            card.addView(Ui.spacer(this, 6))
            card.addView(RangeBarView(this, pal, s.startLevel, s.endLevel, green))
            card.setOnClickListener {
                infoSheet("Charging session",
                        "${fmtDateTime(s.start)} to ${fmtDateTime(s.end)}\n" +
                        "${s.startLevel}% to ${s.endLevel}% (+${s.gained}%)\n" +
                        "speed ${"%.1f".format(s.speedPerHour)} %/h • ${"%.0f".format(s.chargeMah)} mAh\n" +
                        "Peak ${"%.1f".format(s.peakWatts)} W • peak ${"%.1f".format(s.peakTempC)}°C\n" +
                        "Score ${Logic.chargeScore(s)}/100 • wear ${"%.3f".format(wear)} cycles")
            }
            entries.add(Entry(s.end, card))
        }
        for (d in Logic.dischargePeriods(history, design)) {
            val card = Ui.card(this, pal, clickable = true)
            val head = Ui.row(this)
            val title = Ui.text(this, "Used for ${Logic.formatDuration(d.durationMs)}",
                15f, pal.text, bold = true)
            title.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            head.addView(title)
            head.addView(Ui.text(this, fmtDateTime(d.end), 13f, pal.muted))
            card.addView(head)
            val mid = Ui.row(this)
            val big = Ui.text(this, "${d.startLevel}% to ${d.endLevel}%", 22f, pal.text, bold = true)
            big.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            mid.addView(big)
            mid.addView(Ui.text(this, "-${d.dropped}%", 20f, orange, bold = true))
            card.addView(mid)
            card.addView(Ui.text(this,
                (d.lostMah?.let { "${"%.0f".format(it)} mAh used • " } ?: "") +
                    "screen on ${Logic.formatDuration(d.screenOnMs)} " +
                    "(${"%.0f".format(d.screenOnPercent)}% of period)",
                13f, pal.muted))
            card.addView(Ui.spacer(this, 6))
            card.addView(RangeBarView(this, pal, d.endLevel, d.startLevel, orange))
            card.setOnClickListener {
                infoSheet("Discharge period",
                        "${fmtDateTime(d.start)} to ${fmtDateTime(d.end)}\n" +
                        "${d.startLevel}% to ${d.endLevel}% (-${d.dropped}%)\n" +
                        (d.lostMah?.let { "${"%.0f".format(it)} mAh used\n" } ?: "") +
                        "Screen on ${Logic.formatDuration(d.screenOnMs)} " +
                        "(${"%.0f".format(d.screenOnPercent)}% of period)")
            }
            entries.add(Entry(d.end, card))
        }
        if (entries.isEmpty()) {
            val card = Ui.card(this, pal)
            card.addView(Ui.text(this,
                "No charging or discharge periods recorded yet. Use and charge " +
                    "your phone with monitoring on and periods will appear here.",
                14f, pal.muted))
            content.addView(card)
            return
        }
        for (e in entries.sortedByDescending { it.end }.take(50)) content.addView(e.view)
    }

    // ---------- HISTORY ----------
    private fun buildHistory(content: LinearLayout) {
        val history = Store.loadHistory(this)
        val now = System.currentTimeMillis()

        sectionTitle(content, "Last 24 hours")
        val levelCard = Ui.card(this, pal)
        levelCard.addView(Ui.text(this, "Battery level %  (shaded = charging)", 15f, pal.text, bold = true))
        levelCard.addView(ChartView(this, pal, history, temperature = false))
        content.addView(levelCard)

        val tempCard = Ui.card(this, pal)
        tempCard.addView(Ui.text(this, "Temperature °C", 15f, pal.text, bold = true))
        tempCard.addView(ChartView(this, pal, history, temperature = true))
        val last24 = history.filter { it.t >= now - 24 * 3600 * 1000L }
        Logic.minMaxTemp(last24)?.let { (minT, maxT) ->
            tempCard.addView(
                Ui.labelValue(
                    this, pal, "Min / max (24h)",
                    "%.1f° / %.1f°".format(minT, maxT)
                )
            )
        }
        content.addView(tempCard)

        // Power graph (v0.3): watts recorded with each sample.
        val powerCard = Ui.card(this, pal)
        powerCard.addView(Ui.text(this, "Power W  (shaded = charging)", 15f, pal.text, bold = true))
        powerCard.addView(ChartView(this, pal, history, temperature = false, power = true))
        val pStats = Logic.powerStats(last24)
        fun w(v: Float?) = v?.let { "%.1f W".format(it) } ?: "—"
        powerCard.addView(Ui.labelValue(this, pal, "Peak / avg charging (24h)",
            "${w(pStats.peakChargingW)} / ${w(pStats.avgChargingW)}"))
        powerCard.addView(Ui.labelValue(this, pal, "Peak / avg in use (24h)",
            "${w(pStats.peakDischargingW)} / ${w(pStats.avgDischargingW)}"))
        content.addView(powerCard)

        // Deep sleep (v0.3).
        val sleep = Logic.deepSleep(history, now)
        val sleepCard = Ui.card(this, pal)
        sleepCard.addView(Ui.cardTitle(this, pal, "Deep sleep (24h)"))
        sleepCard.addView(Ui.spacer(this, 6))
        if (sleep.observedMs < 3600000L) {
            sleepCard.addView(Ui.text(this, sleep.verdict, 14f, pal.muted))
        } else {
            sleepCard.addView(Ui.labelValue(this, pal, "Screen-off share",
                "${sleep.screenOffPercent}% of ${Logic.formatDuration(sleep.observedMs)} off charger"))
            sleepCard.addView(Ui.labelValue(this, pal, "Longest sleep stretch",
                Logic.formatDuration(sleep.longestStretchMs)))
            sleepCard.addView(Ui.text(this, sleep.verdict, 14f, pal.muted))
        }
        content.addView(sleepCard)

        // Today stats.
        val today = history.filter { it.t >= Notify.startOfToday() }
        val drain = Logic.drainStats(today)
        val sessions = Store.loadSessions(this)
        val stats = Ui.card(this, pal)
        stats.addView(Ui.cardTitle(this, pal, "Today"))
        stats.addView(Ui.spacer(this, 6))
        fun rate(v: Float?) = v?.let { "%.1f %%/h".format(it) } ?: "learning…"
        val idleEst = if (drain.idlePerHour == null)
            Logic.idleDrainEstimate24h(history, now, capacityForEstimates())
        else null
        stats.addView(Ui.labelValue(this, pal, "Active drain", rate(drain.activePerHour)))
        stats.addView(Ui.labelValue(this, pal, "Idle drain",
            idleEst?.let { "%.1f %%/h (est. from last 24h)".format(it) }
                ?: rate(drain.idlePerHour)))
        stats.addView(
            Ui.labelValue(
                this, pal, "Screen-on time",
                Logic.formatDuration(drain.screenOnMs)
            )
        )
        stats.addView(
            Ui.labelValue(
                this, pal, "Avg charge speed",
                Logic.avgChargeSpeed(sessions)?.let { "%.1f %%/h".format(it) } ?: "no sessions yet"
            )
        )
        content.addView(stats)

        content.addView(heatmapCard(history))
        content.addView(weeklyCard(history, sessions))
        // v0.4.33: big cycles card moved here with the full
        // health detail (Home health is compact, tap lands here).
        content.addView(cyclesCard(Battery.snapshot(this)))
        content.addView(healthCard(compact = false))
        timelineSection(content)
    }

    private fun weeklyCard(
        history: List<Logic.Sample>,
        sessions: List<Logic.Session>
    ): LinearLayout {
        val card = Ui.card(this, pal)
        card.addView(Ui.cardTitle(this, pal, "Last 7 days"))
        card.addView(Ui.spacer(this, 6))
        val weekAgo = System.currentTimeMillis() - 7L * 24 * 3600 * 1000
        val weekSamples = history.filter { it.t >= weekAgo }
        val weekSessions = sessions.filter { it.end >= weekAgo }
        if (weekSamples.size < 10) {
            card.addView(
                Ui.text(
                    this,
                    "Not enough data yet — weekly summary appears after " +
                        "MiraVolt has watched a few days of use.",
                    14f, pal.muted
                )
            )
            return card
        }
        // Per-day drain totals.
        val byDay = weekSamples.groupBy {
            val c = Calendar.getInstance().apply { timeInMillis = it.t }
            "${c.get(Calendar.YEAR)}-${c.get(Calendar.DAY_OF_YEAR)}"
        }
        val dayDrains = byDay.mapValues { (_, samples) ->
            Logic.drainStats(samples).totalDrop
        }.filterValues { it > 0 }
        val avgDaily = if (dayDrains.isNotEmpty())
            dayDrains.values.average() else 0.0
        card.addView(
            Ui.labelValue(
                this, pal, "Avg daily drain",
                if (dayDrains.isNotEmpty()) "%.0f%%".format(avgDaily) else "—"
            )
        )
        card.addView(Ui.labelValue(this, pal, "Charging sessions", "${weekSessions.size}"))
        card.addView(
            Ui.labelValue(
                this, pal, "Avg charge speed",
                Logic.avgChargeSpeed(weekSessions)?.let { "%.1f %%/h".format(it) } ?: "—"
            )
        )
        if (dayDrains.size >= 2) {
            val best = dayDrains.minByOrNull { it.value }
            val worst = dayDrains.maxByOrNull { it.value }
            card.addView(
                Ui.labelValue(
                    this, pal, "Lightest / heaviest day",
                    "${best?.value}% / ${worst?.value}% drain"
                )
            )
        }
        return card
    }


    private fun chargingDetailCard(snap: Snapshot, start: Long): LinearLayout {
        val p = Store.prefs(this)
        val startLevel = p.getInt("active_session_sl", snap.level)
        val startCounter = p.getInt("active_session_start_counter", -1)
        val counterGained = if (startCounter >= 0 && snap.chargeCounterMah != null)
            (snap.chargeCounterMah - startCounter).toFloat().takeIf { it > 0 }
            else p.getFloat("active_session_mah", 0f).takeIf { it > 0 }
        val d = Logic.chargingDetail(
            Store.loadHistory(this), start, System.currentTimeMillis(),
            startLevel, snap.level, Battery.designCapacityMah(this), counterGained
        )
        val card = Ui.card(this, pal)
        card.addView(Ui.cardTitle(this, pal, "Charging detail"))
        card.addView(Ui.spacer(this, 6))
        liveBigText(card, bigWattsText(snap), 30f) { bigWattsText(it) }
        card.addView(Ui.spacer(this, 6))
        fun mah(v: Float?) = v?.let { "%.0f mAh".format(it) } ?: "— mAh"
        fun rate(v: Float?) = v?.let { "%.1f %%/h".format(it) } ?: "— %/h"
        fun ma(v: Float?) = v?.let { "%.0f mA avg".format(it) } ?: "— mA avg"
        liveLabelValue(
            card, "Charging since",
            "${fmtTime(start)} • ${Logic.formatDuration(d.durationMs)}"
        ) {
            "${fmtTime(start)} • " +
                Logic.formatDuration(System.currentTimeMillis() - start)
        }
        card.addView(Ui.labelValue(this, pal, "Charged this session",
            "+${d.gainedPercent}% • ${mah(d.gainedMah)}"))
        fun rightNow(s2: Snapshot) =
            s2.currentMa?.let { "${abs(it)} mA • ${wattsText(s2)} (${s2.currentSource})" }
                ?: "Not reported yet"
        liveLabelValue(card, "Right now", rightNow(snap)) { rightNow(it) }
        card.addView(Ui.labelValue(this, pal, "Charge speed",
            "${rate(d.speedPerHour)} • ${ma(d.avgMa)}"))
        card.addView(Ui.labelValue(this, pal, "Screen on",
            "+${d.screenOnPercent}% • ${mah(d.screenOnMah)} • " +
                "${Logic.formatDuration(d.screenOnMs)} • ${rate(d.screenOnSpeedPerHour)} • ${ma(d.screenOnAvgMa)}"))
        card.addView(Ui.labelValue(this, pal, "Screen off",
            "+${d.screenOffPercent}% • ${mah(d.screenOffMah)} • " +
                "${Logic.formatDuration(d.screenOffMs)} • ${rate(d.screenOffSpeedPerHour)} • ${ma(d.screenOffAvgMa)}"))
        if (d.unknownMs >= 60000L) card.addView(
            Ui.labelValue(this, pal, "Not observed",
                "+${d.unknownPercent}% • ${mah(d.unknownMah)} • " +
                    "${Logic.formatDuration(d.unknownMs)} (est.)"))
        card.addView(Ui.labelValue(this, pal, "Battery wear",
            d.wearCycles?.let { Logic.wearText(it, startLevel, snap.level) }
                ?: "—"))
        card.addView(Ui.labelValue(this, pal, "Efficiency (estimate)",
            d.efficiencyPercent?.let { "%.0f%%".format(it) }
                ?: if (d.gainedPercent in 1..4) "not reliable yet" else "—"))
        card.addView(Ui.text(this, d.efficiencyNote, 13f, pal.muted))
        return card
    }

    // ---------- SESSIONS ----------
    private fun buildSessions(content: LinearLayout) {
        val sessions = Store.loadSessions(this)
        val snap = Battery.snapshot(this)
        lastLiveCharging = snap.charging
        if (snap.charging) {
            val p = Store.prefs(this)
            val start = p.getLong("active_session_start", 0)
            val card = Ui.card(this, pal)
            card.addView(Ui.cardTitle(this, pal, "Charging now"))
            card.addView(Ui.spacer(this, 6))
            if (start > 0) {
                card.addView(
                    Ui.labelValue(
                        this, pal, "Started",
                        "${fmtTime(start)} at ${p.getInt("active_session_sl", snap.level)}%"
                    )
                )
                liveLabelValue(
                    card, "Duration so far",
                    Logic.formatDuration(System.currentTimeMillis() - start)
                ) { Logic.formatDuration(System.currentTimeMillis() - start) }
            }
            fun powerNow(s2: Snapshot) =
                if (s2.watts > 0) "${wattsText(s2)} (${Logic.chargingSpeedLabel(s2.watts)})"
                else "—"
            liveLabelValue(card, "Power now", powerNow(snap)) { powerNow(it) }
            card.addView(
                Ui.labelValue(
                    this, pal, "Peak this session",
                    "%.1f W • %.1f°C".format(
                        p.getFloat("active_session_pw", snap.watts),
                        p.getFloat("active_session_pt", snap.tempC)
                    )
                )
            )
            content.addView(card)
            if (start > 0) content.addView(chargingDetailCard(snap, start))
        }
        sectionTitle(content, "Past sessions")
        if (sessions.isEmpty()) {
            val card = Ui.card(this, pal)
            card.addView(
                Ui.text(
                    this,
                    "No charging sessions recorded yet. Plug in your charger — " +
                        "MiraVolt logs the session when you unplug. Sessions are " +
                        "recorded from plug/unplug events, so keep background " +
                        "monitoring on for the most complete log.",
                    14f, pal.muted
                )
            )
            content.addView(card)
            return
        }
        for (s in sessions.take(50)) {
            val card = Ui.card(this, pal)
            val head = Ui.row(this)
            val title = Ui.text(
                this, "${s.startLevel}% → ${s.endLevel}%  (+${s.gained}%)",
                16f, pal.text, bold = true
            )
            title.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            head.addView(title)
            head.addView(
                Ui.text(
                    this, "Score ${Logic.chargeScore(s)}", 14f,
                    Ui.accentText(pal, pal.card), bold = true
                )
            )
            card.addView(head)
            card.addView(Ui.spacer(this, 4))
            card.addView(
                Ui.labelValue(
                    this, pal, "When",
                    "${fmtDateTime(s.start)} • ${Logic.formatDuration(s.durationMs)}"
                )
            )
            val chargerName = Store.loadChargers(this)
                .firstOrNull { it.id == s.chargerId }?.name
            if (chargerName != null) {
                card.addView(Ui.labelValue(this, pal, "Charger", chargerName))
            }
            card.addView(
                Ui.labelValue(
                    this, pal, "Speed",
                    if (s.gained > 0) "%.1f %%/h".format(s.speedPerHour) else "—"
                )
            )
            card.addView(
                Ui.labelValue(
                    this, pal, "Peak power / temp",
                    "%.1f W • %.1f°C".format(s.peakWatts, s.peakTempC)
                )
            )
            if (s.chargeMah > 0) {
                card.addView(
                    Ui.labelValue(
                        this, pal, "Charge added",
                        "%.0f mAh".format(s.chargeMah)
                    )
                )
            }
            content.addView(card)
        }
    }

    private fun fmtTime(t: Long): String =
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(t))

    private fun fmtDateTime(t: Long): String =
        SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(t))

    /** Real app name via PackageManager; package name only as fallback. */
    private fun appLabel(pkg: String): String {
        val label = try {
            packageManager.getApplicationLabel(
                packageManager.getApplicationInfo(pkg, 0)
            ).toString()
        } catch (_: Exception) {
            null
        }
        return Logic.displayAppName(label, pkg)
    }

    /** 46dp rounded app icon (MiraHz app row); accent initial tile fallback. */
    private fun appIconView(pkg: String): android.view.View {
        val size = dp(46)
        return try {
            ImageView(this).apply {
                setImageDrawable(packageManager.getApplicationIcon(pkg))
                layoutParams = LinearLayout.LayoutParams(size, size)
                contentDescription = appLabel(pkg)
                // Rounded corners like the rest of the UI.
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(
                        view: android.view.View,
                        outline: android.graphics.Outline
                    ) {
                        outline.setRoundRect(
                            0, 0, view.width, view.height, dp(12).toFloat()
                        )
                    }
                }
                clipToOutline = true
            }
        } catch (_: Exception) {
            Ui.text(
                this, appLabel(pkg).take(1).uppercase(), 18f, pal.onAccent,
                bold = true, gravity = Gravity.CENTER
            ).apply {
                background = Ui.rounded(pal.accent, 12f, this@MainActivity)
                layoutParams = LinearLayout.LayoutParams(size, size)
            }
        }
    }

    // ---------- USAGE ----------
    private fun buildUsage(content: LinearLayout) {
        if (!hasUsageAccess()) {
            val card = Ui.card(this, pal)
            card.addView(Ui.cardTitle(this, pal, "Usage Access needed"))
            card.addView(Ui.spacer(this, 6))
            card.addView(
                Ui.text(
                    this,
                    "To show which apps used your screen time today, MiraVolt " +
                        "needs Usage Access — the same permission MiraHz uses. " +
                        "Nothing leaves your phone; MiraVolt has no internet permission.",
                    14f, pal.muted
                )
            )
            card.addView(Ui.spacer(this, 10))
            card.addView(actionButton("Open Usage Access settings") {
                try {
                    startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                } catch (_: Exception) {
                    toast("Could not open settings on this device", PillKind.ERROR)
                }
            })
            content.addView(card)
            return
        }
        val totals = usageTotals(Notify.startOfToday())
        // SAB apps: every app with foreground time today, no top-15 cut.
        val byPackage = totals.perAppMs
            .filter { it.value > 0 }
            .entries.sortedByDescending { it.value }
        if (byPackage.isEmpty()) {
            val card = Ui.card(this, pal)
            card.addView(
                Ui.text(
                    this,
                    "No app usage recorded yet today. Use your phone a bit and check back.",
                    14f, pal.muted
                )
            )
            content.addView(card)
            return
        }
        // Union total: overlaps counted once, matches the
        // system screen-on time instead of exceeding it.
        val total = totals.totalMs
        val launches = totals.launches
        // Per-app estimated mAh (v0.4.1): total screen mAh from
        // today's active drain rate x capacity, split by foreground
        // time share. Labelled est. — not an exact split.
        val usageHistory = Store.loadHistory(this)
        val usageDrain = Logic.drainStats(
            usageHistory.filter { it.t >= Notify.startOfToday() },
            capacityForEstimates()
        )
        val totalMahEst = Logic.screenMahEstimate(
            usageDrain.activePerHour, capacityForEstimates(), total
        )
        val mahShares = totalMahEst?.let {
            Logic.perAppMahShares(byPackage.map { e -> e.value }, it)
        }
        val mahByPkg = if (mahShares != null)
            byPackage.map { it.key }.zip(mahShares).toMap() else emptyMap()
        val card = Ui.card(this, pal)
        // Tile shadows must not be clipped by the card or scroll parent.
        card.clipChildren = false
        card.clipToPadding = false
        card.addView(Ui.cardTitle(this, pal, "Screen time today"))
        card.addView(Ui.spacer(this, 8))
        // Summary: total + how many apps.
        val summary = Ui.row(this)
        summary.addView(
            Ui.text(
                this, Logic.formatDuration(total), 28f,
                Ui.accentText(pal, pal.card), bold = true
            )
        )
        summary.addView(
            Ui.text(
                this,
                "  total today \u2022 ${byPackage.size} " +
                    if (byPackage.size == 1) "app" else "apps",
                13f, pal.muted
            )
        )
        card.addView(summary)
        card.addView(Ui.spacer(this, 12))
        // First 20 tiles, then one tap shows every remaining app.
        val visible = if (usageShowAll) byPackage else byPackage.take(20)
        for ((pkg, ms) in visible) {
            val pct = Logic.sharePercent(ms, total)
            val name = appLabel(pkg)
            // MiraHz App-List style tile in MiraVolt colours: rounded,
            // shadow, ripple clipped inside the tile, press-pop feel.
            // Glass: real backdrop-blur surface like every card.
            val tile = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = if (pal.glass) Ui.surface(
                    this@MainActivity, pal, 20f,
                    clickable = true, baseColor = pal.cardAlt
                ) else Ui.rippleCard(
                    this@MainActivity, pal.cardAlt, 20f)
                elevation = dp(3).toFloat()
                setPadding(dp(20), dp(12), dp(20), dp(12))
                minimumHeight = dp(64)
                isClickable = true
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                    bottomMargin = dp(10)
                }
                contentDescription = "$name, ${Logic.formatDurationShort(ms)}, " +
                    "$pct percent of screen time today"
                setOnClickListener { /* ripple + press feedback only */ }
            }
            Ui.pressPop(tile)
            val top = Ui.row(this)
            top.addView(appIconView(pkg))
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), 0, dp(8), 0)
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            }
            texts.addView(Ui.text(this, name, 15f, pal.text, bold = true).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            val launchCount = launches[pkg]
            if (launchCount != null && launchCount > 0) {
                texts.addView(
                    Ui.text(
                        this,
                        if (launchCount == 1) "1 launch"
                        else "$launchCount launches",
                        12f, pal.muted
                    ).apply {
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    }
                )
            }
            top.addView(texts)
            val right = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.END
            }
            right.addView(
                Ui.text(
                    this, Logic.formatDurationShort(ms), 15f, pal.text,
                    bold = true, gravity = Gravity.END
                ).apply { maxLines = 1 }
            )
            mahByPkg[pkg]?.let { mah ->
                right.addView(
                    Ui.text(
                        this, "~${"%.0f".format(mah)} mAh est.", 12f, pal.muted,
                        gravity = Gravity.END
                    ).apply { maxLines = 1 }
                )
            }
            right.addView(
                Ui.text(
                    this, "$pct%", 11f,
                    Ui.accentText(pal, pal.cardAlt),
                    bold = true, gravity = Gravity.END
                ).apply { maxLines = 1 }
            )
            top.addView(right)
            tile.addView(top)
            tile.addView(Ui.spacer(this, 10))
            tile.addView(RangeBarView(this, pal, 0, pct, pal.accent, pal.card))
            card.addView(tile)
        }
        if (byPackage.size > 20) {
            card.addView(
                actionButton(
                    if (usageShowAll) "Show fewer apps"
                    else "Show all ${byPackage.size} apps"
                ) {
                    usageShowAll = !usageShowAll
                    show(Screen.USAGE, keepScroll = true)
                }
            )
        }
        content.addView(card)
        val note = Ui.card(this, pal)
        note.addView(
            Ui.text(
                this,
                "Screen time is a guide to battery use, not an exact mAh split \u2014 " +
                    "Android does not share per-app battery use with normal apps.",
                13f, pal.muted
            )
        )
        content.addView(note)
    }

    private fun hasUsageAccess(): Boolean {
        return try {
            val appOps = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            val mode = if (Build.VERSION.SDK_INT >= 29) {
                appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), packageName
                )
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), packageName
                )
            }
            mode == AppOpsManager.MODE_ALLOWED
        } catch (_: Exception) {
            false
        }
    }

    // ---------- SETTINGS ----------
    /**
     * Decluttered settings row card (MiraHz Fix156/157 style): own large
     * rounded card, pale icon circle, bold title, grey subtitle, jelly
     * switch right. Whole row taps toggle; switch tap toggles once.
     */
    private fun switchRow(
        label: String, desc: String, checked: Boolean, onChange: (Boolean) -> Unit
    ): LinearLayout {
        val row = Ui.row(this)
        row.minimumHeight = dp(76)
        row.setPadding(dp(20), dp(16), dp(20), dp(16))
        row.background = Ui.surface(this, pal, 24f, clickable = true)
        row.elevation = if (pal.dark) 0f else dp(3).toFloat()
        row.layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(12)
        }
        row.addView(Ui.iconCircle(this, pal, label))
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                leftMargin = dp(14)
            }
        }
        texts.addView(Ui.text(this, label, 16f, pal.text, bold = true))
        if (desc.isNotEmpty()) texts.addView(
            Ui.text(this, desc, 13f, pal.muted).apply {
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                    topMargin = dp(3)
                }
            }
        )
        row.addView(texts)
        val jelly = JellySwitch(this, pal).apply {
            setCheckedSilently(checked)
            contentDescription = label
            onToggle = onChange
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                leftMargin = dp(10)
            }
        }
        row.addView(jelly)
        row.isClickable = true
        row.setOnClickListener { jelly.performClick() }
        Ui.pressPop(row)
        return row
    }

    private fun choiceRow(
        label: String, value: String, iconSizeDp: Int = 52,
        onClick: () -> Unit
    ): LinearLayout {
        val row = Ui.row(this)
        row.minimumHeight = dp(76)
        row.setPadding(dp(20), dp(16), dp(20), dp(16))
        row.background = Ui.surface(this, pal, 24f, clickable = true)
        row.elevation = if (pal.dark) 0f else dp(3).toFloat()
        row.layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(12)
        }
        row.isClickable = true
        row.setOnClickListener { onClick() }
        Ui.pressPop(row)
        row.addView(Ui.iconCircle(this, pal, label, iconSizeDp))
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                leftMargin = dp(14)
            }
        }
        texts.addView(Ui.text(this, label, 16f, pal.text, bold = true))
        if (value.isNotEmpty()) texts.addView(
            Ui.text(this, value, 13f, pal.muted).apply {
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                    topMargin = dp(3)
                }
            }
        )
        row.addView(texts)
        row.addView(Ui.chevron(this, pal))
        return row
    }

    /**
     * Option sheet (v0.4.39 save animation, reference video):
     * sheet slides up, tapping an option moves the accent
     * border + tick and changes the Save button text
     * ("Save <option>"), Save pill shrinks to a circle, green
     * tick only after the real save, sheet closes, pill toast
     * "<title> saved \u2022 View". Cancel/back saves nothing.
     */
    private fun pick(title: String, options: List<String>, current: Int, onPick: (Int) -> Unit) {
        if (options.isEmpty()) return
        var selected = current.coerceIn(0, options.lastIndex)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(20), dp(4), dp(20), dp(14))
        }
        box.addView(Ui.text(this, title, 20f, pal.text, bold = true))
        box.addView(Ui.text(
            this, "Choose one, then Save", 13f, pal.muted).apply {
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(4); bottomMargin = dp(12)
            }
        })
        val optionsBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        val scroll = ScrollView(this).apply {
            clipChildren = false
            clipToPadding = false
            isVerticalScrollBarEnabled = false
            addView(optionsBox)
            layoutParams = LinearLayout.LayoutParams(-1, -2)
        }
        box.addView(scroll)
        lateinit var dialog: AlertDialog
        val saveBtn = MorphSaveButton(
            this, pal, "Save ${options[selected]}")
        saveBtn.layoutParams = LinearLayout.LayoutParams(-1, dp(52))
            .apply { topMargin = dp(6) }
        val rows = mutableListOf<LinearLayout>()
        val ticks = mutableListOf<TextView>()
        fun styleRows() {
            rows.forEachIndexed { i, row ->
                val sel = i == selected
                row.background = Ui.rippleCard(
                    this, pal.cardAlt, 20f).also {
                    (it.getDrawable(0) as?
                        android.graphics.drawable.GradientDrawable)
                        ?.setStroke(dp(if (sel) 2 else 1),
                            if (sel) pal.accent else pal.outline)
                }
                row.contentDescription = options[i] +
                    if (sel) ", selected" else ""
                ticks[i].text = if (sel) "\u2713" else ""
            }
            saveBtn.label = "Save ${options[selected]}"
        }
        options.forEachIndexed { i, option ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(56)
                setPadding(dp(16), 0, dp(16), 0)
                layoutParams = LinearLayout.LayoutParams(-1, dp(56)).apply {
                    bottomMargin = dp(10)
                }
                isClickable = true
                setOnClickListener {
                    if (saveBtn.phase != Logic.SaveAnimPhase.IDLE)
                        return@setOnClickListener
                    selected = i
                    styleRows()
                }
            }
            row.addView(Ui.text(this, option, 16f, pal.text,
                bold = i == selected).apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
            val tick = Ui.text(
                this, "", 20f,
                Ui.accentText(pal, pal.cardAlt),
                bold = true, gravity = Gravity.CENTER
            ).apply {
                layoutParams = LinearLayout.LayoutParams(dp(40), -2)
            }
            ticks.add(tick)
            row.addView(tick)
            rows.add(row)
            optionsBox.addView(row)
        }
        styleRows()
        saveBtn.onTap = {
            val chosen = selected
            saveBtn.runSave(
                successMsg = "$title saved: ${options[chosen]}",
                errorMsg = "Could not save $title",
                after = { ok ->
                    if (ok) {
                        dialog.dismiss()
                        show(screen, keepScroll = true)
                    }
                }
            ) {
                onPick(chosen)
                true
            }
        }
        box.addView(saveBtn)
        box.addView(cancelText { dialog.dismiss() })
        dialog = AlertDialog.Builder(this).setView(box).create()
        dialog.setOnShowListener { Ui.styleDialog(dialog, pal) }
        dialog.show()
    }

    /** Service master switch: persist + start/stop monitoring now. */
    private fun setService(on: Boolean) {
        Store.clearBootBlocked(this)
        Store.put(this, "monitoring", on)
        if (on) {
            Engine.ensureService(this)
            Engine.processAsync(this, Battery.snapshot(this))
        } else {
            Engine.stopService(this)
        }
    }

    /** Dialog custom view with side margins (input never touches edges). */
    private fun dialogInput(input: EditText): FrameLayout =
        FrameLayout(this).apply {
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(input)
        }

    /**
     * Custom colour picker, MiraHz parity: wheel 252dp (shrinks to
     * fit small screens) with vertical Sat + Bright 52dp side
     * columns, preview pill (tap = copy), Recent row (max 8,
     * 44x44 radius 14), HEX/RGB/HSB pill tabs + value input
     * (radius 24, minHeight 48) + Copy. Bad input is rejected,
     * never crashes; Apply is the only save path.
     */
    private fun showColorWheelDialog() {
        val wheel = ColorWheelView(this, pal).apply {
            setFromColor(Store.accentCustom(this@MainActivity))
        }
        val density = resources.displayMetrics.density
        val screenDp = (resources.displayMetrics.widthPixels / density).toInt()
        val wheelDp = minOf(252, (screenDp - 40 - 104 - 16).coerceAtLeast(160))
        wheel.layoutParams = LinearLayout.LayoutParams(dp(wheelDp), dp(wheelDp))

        val satSlider = VerticalColorSlider(this, pal, "Saturation slider")
        val brightSlider = VerticalColorSlider(this, pal, "Brightness slider")
        fun sideColumn(label: String, slider: VerticalColorSlider): LinearLayout =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(dp(52), -2)
                addView(Ui.text(this@MainActivity, label, 11f, pal.muted,
                    gravity = Gravity.CENTER))
                addView(Ui.spacer(this@MainActivity, 4))
                slider.layoutParams =
                    LinearLayout.LayoutParams(dp(52), dp(wheelDp - 20))
                addView(slider)
            }

        val previewPill = Ui.text(this, "", 15f, pal.onAccent, bold = true,
            gravity = Gravity.CENTER, mono = true).apply {
            minimumHeight = dp(48)
            isClickable = true
            contentDescription = "Selected colour, tap to copy hex"
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(14)
            }
        }
        var formatTab = 0 // 0 HEX, 1 RGB, 2 HSB
        val input = EditText(this).apply {
            isSingleLine = true
            textSize = 15f
            typeface = Fonts.mono(this@MainActivity, false)
            setTextColor(pal.text)
            setHintTextColor(pal.muted)
            minimumHeight = dp(48)
            setPadding(dp(16), 0, dp(16), 0)
            background = Ui.rounded(pal.cardAlt, 24f, this@MainActivity)
                .apply { setStroke(dp(1), pal.outline) }
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            contentDescription = "Colour value input"
        }
        var updatingInput = false
        fun valueText(): String = when (formatTab) {
            1 -> Logic.formatRgbColour(wheel.pickedColor())
            2 -> Logic.formatHsbColour(wheel.pickedColor())
            else -> Logic.formatHexColour(wheel.pickedColor())
        }
        fun refresh(fromInput: Boolean = false) {
            val colour = wheel.pickedColor()
            satSlider.value = wheel.saturation
            satSlider.bottomColor =
                Logic.hsvToArgb(wheel.hue, 0f, wheel.brightness)
            satSlider.topColor =
                Logic.hsvToArgb(wheel.hue, 1f, wheel.brightness)
            brightSlider.value = wheel.brightness
            brightSlider.bottomColor = android.graphics.Color.BLACK
            brightSlider.topColor =
                Logic.hsvToArgb(wheel.hue, wheel.saturation, 1f)
            wheel.invalidate()
            previewPill.text = Logic.formatHexColour(colour)
            previewPill.setTextColor(Logic.onAccentFor(colour))
            previewPill.background = Ui.rippleCard(this, colour, 999f)
            if (!fromInput) {
                updatingInput = true
                input.setText(valueText())
                input.setTextColor(pal.text)
                updatingInput = false
            }
        }
        fun copyValue(text: String) {
            try {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE)
                    as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("MiraVolt colour", text))
                toast("Copied $text", PillKind.SUCCESS)
            } catch (_: Exception) {
                toast("Could not copy", PillKind.ERROR)
            }
        }
        previewPill.setOnClickListener {
            copyValue(Logic.formatHexColour(wheel.pickedColor()))
        }
        wheel.onPick = { refresh() }
        satSlider.onChange = { v -> wheel.saturation = v; refresh() }
        brightSlider.onChange = { v -> wheel.brightness = v; refresh() }
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                if (updatingInput) return
                val text = s?.toString() ?: return
                val parsed = when (formatTab) {
                    1 -> Logic.parseRgbColour(text)
                    2 -> Logic.parseHsbColour(text)
                    else -> Logic.parseHexColour(text)
                }
                if (parsed == null) {
                    // Bad input: mark it, keep picker colour, no crash.
                    input.setTextColor(pal.danger)
                } else {
                    input.setTextColor(pal.text)
                    if (parsed != wheel.pickedColor()) {
                        wheel.setFromColor(parsed)
                        refresh(fromInput = true)
                    }
                }
            }
        })

        val tabsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(14)
            }
        }
        val tabViews = mutableListOf<TextView>()
        fun styleTabs() {
            tabViews.forEachIndexed { i, tab ->
                val selected = i == formatTab
                tab.setTextColor(if (selected) pal.onAccent else pal.text)
                tab.background = Ui.rippleCard(
                    this, if (selected) pal.accent else pal.cardAlt, 999f
                )
            }
        }
        listOf("HEX", "RGB", "HSB").forEachIndexed { i, name ->
            val tab = Ui.text(this, name, 15f, pal.text, bold = true,
                gravity = Gravity.CENTER).apply {
                minimumHeight = dp(48)
                gravity = Gravity.CENTER
                isClickable = true
                contentDescription = "$name colour format"
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (i < 2) rightMargin = dp(8)
                }
                setOnClickListener {
                    formatTab = i
                    styleTabs()
                    refresh()
                }
            }
            tabViews.add(tab)
            tabsRow.addView(tab)
        }
        styleTabs()

        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(10)
            }
            addView(input)
            val copyBtn = MorphSaveButton(
                this@MainActivity, pal, "Copy colour")
            copyBtn.layoutParams =
                LinearLayout.LayoutParams(-2, dp(52)).apply {
                    leftMargin = dp(8)
                }
            copyBtn.onTap = {
                copyBtn.runSave("Colour copied",
                    "Could not copy colour") {
                    val cm = getSystemService(
                        Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText(
                        "MiraVolt colour", valueText()))
                    true
                }
            }
            addView(copyBtn)
        }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // Root padding 20 sides / 16 top-bottom, sheet radius 28
            // comes from Ui.sheetBg.
            setPadding(0, dp(8), 0, dp(4))
            val wheelRow = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_HORIZONTAL or Gravity.CENTER_VERTICAL
                addView(sideColumn("Sat", satSlider))
                addView(wheel)
                addView(sideColumn("Bright", brightSlider))
            }
            addView(wheelRow)
            addView(previewPill)
        }
        // Recent row: last 8 custom colours, tap applies to picker.
        val recent = Store.recentColours(this)
        if (recent.isNotEmpty()) {
            box.addView(Ui.text(this, "Recent", 13f, pal.muted, bold = true)
                .apply {
                    layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                        topMargin = dp(14); bottomMargin = dp(8)
                    }
                })
            val recentRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            for (colour in recent) {
                recentRow.addView(View(this).apply {
                    background = Ui.rounded(colour, 14f, this@MainActivity)
                        .apply { setStroke(dp(1), pal.outline) }
                    layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
                        .apply { rightMargin = dp(8) }
                    isClickable = true
                    contentDescription =
                        "Recent colour ${Logic.formatHexColour(colour)}"
                    setOnClickListener {
                        wheel.setFromColor(colour)
                        refresh()
                    }
                })
            }
            box.addView(android.widget.HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                addView(recentRow)
            })
        }
        box.addView(tabsRow)
        box.addView(inputRow)
        refresh()
        val scroll = ScrollView(this).apply {
            clipChildren = false
            clipToPadding = false
            addView(box)
        }
        sheetWithMorph(
            "Custom accent colour", "", scroll, "Apply colour"
        ) { btn, dialog ->
            val colour = wheel.pickedColor()
            btn.runSave(
                "Accent colour saved ${Logic.formatHexColour(colour)}",
                after = { ok ->
                    if (ok) {
                        dialog.dismiss()
                        show(Screen.SETTINGS, keepScroll = true)
                    }
                }) {
                Store.put(this, "accent_custom", colour)
                Store.put(this, "accent", Theme.accents.size) // 9 = custom
                // Picking an accent turns Dynamic colours off.
                Store.put(this, "dynamic_colours", false)
                Store.addRecentColour(this, colour)
                true
            }
        }
    }

    private fun buildSettings(content: LinearLayout) {
        // Sorted subpages (v0.4.1): main page = Service + category
        // rows only; each category opens its own page from below.
        when (settingsCategory) {
            "Permissions" -> { buildPermissions(content); return }
            "Data" -> { buildData(content); return }
            "Diagnostics" -> { buildDiagnostics(content); return }
            "About" -> buildAbout(content)
        }
        if (settingsCategory == null) {
        // Service master SWITCH first, front and centre (user request):
        // a big, clearly visible switch so ON and OFF both read at a
        // glance. State always shows the real monitoring state; tapping
        // the row or the switch toggles it.
        val serviceOn = Store.monitoring(this)
        // Service section (MiraHz): strong accent-blend background in
        // both ON and OFF states (never white), no rim, soft shadow,
        // big jelly switch inside.
        val serviceBlend = Logic.blendArgb(
            pal.card, pal.accent, if (serviceOn) 0.42 else 0.24
        )
        val service = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // Glass: real backdrop-blur surface over the
            // accent blend; opaque blend otherwise.
            background = if (pal.glass) Ui.surface(
                this@MainActivity, pal, 24f,
                clickable = true, baseColor = serviceBlend
            ) else Ui.rippleCard(
                this@MainActivity, serviceBlend, 24f
            )
            elevation = if (pal.dark) dp(2).toFloat() else dp(6).toFloat()
            clipChildren = false
            clipToPadding = false
            val p = dp(20); setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(12)
            }
            isClickable = true
            contentDescription =
                if (serviceOn) "Service Active. Tap to turn off."
                else "Service Off. Tap to turn on."
        }
        service.addView(Ui.text(this, "Service", 18f, pal.text, bold = true))
        service.addView(Ui.spacer(this, 10))
        val serviceRow = Ui.row(this).apply {
            minimumHeight = dp(56)
        }
        val serviceTexts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        serviceTexts.addView(
            Ui.text(
                this,
                if (serviceOn) "Service Active" else "Service Off",
                19f, pal.text, bold = true
            )
        )
        serviceTexts.addView(
            Ui.text(
                this,
                if (serviceOn)
                    "Monitoring, alerts and notification are running."
                else
                    "No background logging or notification. " +
                        "Data and settings are safe.",
                13f, Logic.withAlpha(pal.text, 200)
            )
        )
        serviceRow.addView(serviceTexts)
        // Bada jelly switch: same one style, bigger for the hero row.
        val serviceSwitch = JellySwitch(this, pal).apply {
            setCheckedSilently(serviceOn)
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                leftMargin = dp(16)
            }
            contentDescription =
                if (serviceOn) "Service Active switch, on"
                else "Service Off switch, off"
            onToggle = { v ->
                setService(v)
                toast(if (v) "Service on" else "Service off", PillKind.SUCCESS)
                show(Screen.SETTINGS, keepScroll = true)
            }
        }
        serviceRow.addView(serviceSwitch)
        // Section tap flips the switch (its listener toggles once).
        service.setOnClickListener { serviceSwitch.performClick() }
        Ui.pressPop(service)
        service.addView(serviceRow)
        service.addView(Ui.spacer(this, 8))
        service.addView(
            Ui.text(
                this,
                "Tap the switch to turn monitoring " +
                    if (serviceOn) "off." else "on.",
                12f, Logic.withAlpha(pal.text, 200), gravity = Gravity.CENTER
            )
        )
        content.addView(service)
        val categorySubs = listOf(
            "Appearance" to "Theme, accent colour, Glass style",
            "Notifications" to "Monitor notification and its details",
            "Alerts" to "Charge, low battery, temperature, quiet hours",
            "Battery" to "Capacity, sessions, battery type",
            "General" to "Language, setup, app behaviour",
            "Permissions" to "Permission manager",
            "Data" to "Data management: backup, export, share",
            "Diagnostics" to "Diagnostics: raw values, copy",
            "About" to "About ${appVersionLabel()}, Shizuku status"
        )
        for ((cat, sub) in categorySubs) {
            content.addView(choiceRow(cat, sub) {
                settingsCategory = cat
                show(Screen.SETTINGS)
            })
        }
        return
        }

        if (settingsCategory == "Appearance") {
        // Appearance.
        content.addView(Ui.groupTitle(this, pal, "Appearance"))
        val themes = listOf("System", "Light", "Dark", "AMOLED")
        val themeKeys = listOf("system", "light", "dark", "amoled")
        content.addView(
            choiceRow("Theme", themes[themeKeys.indexOf(Store.themeMode(this)).coerceAtLeast(0)]) {
                pick("Theme", themes, themeKeys.indexOf(Store.themeMode(this))) { i ->
                    Store.put(this, "theme", themeKeys[i])
                }
            }
        )
        val accentCard = Ui.card(this, pal)
        accentCard.addView(Ui.text(this, "Accent colour", 18f, pal.text, bold = true))
        content.addView(Ui.spacer(this, 8))
        val swatches = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        var swatchRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        swatches.addView(swatchRow)
        Theme.accents.forEachIndexed { i, (name, color) ->
            if (i == 5) {
                swatchRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, dp(8), 0, 0)
                }
                swatches.addView(swatchRow)
            }
            val swatch = View(this).apply {
                background = Ui.rounded(color, 999f, this@MainActivity).apply {
                    // Selected 3dp; unselected 2dp #33000000 (MiraHz).
                    // Never greyed out, even with Dynamic colours on.
                    if (Store.accentIndex(this@MainActivity) == i &&
                        !Store.dynamicColours(this@MainActivity))
                        setStroke(dp(3), pal.text)
                    else setStroke(dp(2), 0x33000000)
                }
                layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply {
                    marginEnd = dp(8)
                }
                contentDescription = name
                isClickable = true
                setOnClickListener {
                    Store.put(this@MainActivity, "accent", i)
                    // Picking an accent turns Dynamic colours off.
                    Store.put(this@MainActivity, "dynamic_colours", false)
                    show(Screen.SETTINGS, keepScroll = true)
                    toast("Accent colour saved: $name",
                        PillKind.SUCCESS, "View") {
                        show(Screen.SETTINGS, keepScroll = true)
                    }
                }
            }
            swatchRow.addView(swatch)
        }
        // Saved quick-picks #ABFF19 + #0042FF (MiraHz): write the
        // custom slot so stored preset indices never shift.
        val quickRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        for ((qName, qColour) in listOf(
            "Lime #ABFF19" to 0xFFABFF19.toInt(),
            "Blue #0042FF" to 0xFF0042FF.toInt()
        )) {
            val selected = Store.accentIndex(this) >= Theme.accents.size &&
                Store.accentCustom(this) == qColour &&
                !Store.dynamicColours(this)
            quickRow.addView(View(this).apply {
                background = Ui.rounded(qColour, 999f, this@MainActivity)
                    .apply {
                        if (selected) setStroke(dp(3), pal.text)
                        else setStroke(dp(2), 0x33000000)
                    }
                layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
                    .apply { marginEnd = dp(8) }
                contentDescription = "Quick-pick $qName"
                isClickable = true
                setOnClickListener {
                    Store.put(this@MainActivity, "accent_custom", qColour)
                    Store.put(this@MainActivity, "accent", Theme.accents.size)
                    Store.put(this@MainActivity, "dynamic_colours", false)
                    show(Screen.SETTINGS, keepScroll = true)
                    toast("Accent colour saved: $qName",
                        PillKind.SUCCESS, "View") {
                        show(Screen.SETTINGS, keepScroll = true)
                    }
                }
            })
        }
        swatches.addView(quickRow)
        accentCard.addView(swatches)
        accentCard.addView(Ui.spacer(this, 4))
        accentCard.addView(
            Ui.text(
                this,
                "Current: " + when {
                    Store.dynamicColours(this) -> "Dynamic (system)"
                    Store.accentIndex(this) >= Theme.accents.size ->
                        "Custom ${Logic.formatHexColour(Store.accentCustom(this))}"
                    else -> Theme.accents[Store.accentIndex(this)].first
                },
                13f, pal.muted
            )
        )
        accentCard.addView(Ui.spacer(this, 8))
        accentCard.addView(actionButton("Custom colour (wheel)") {
            showColorWheelDialog()
        })
        content.addView(accentCard)
        content.addView(
            switchRow(
                "Dynamic colours",
                "Use the system accent colour (Android 12+). " +
                    "Picking an accent colour turns this off.",
                Store.dynamicColours(this)
            ) { v ->
                Store.put(this, "dynamic_colours", v)
                show(Screen.SETTINGS, keepScroll = true)
            }
        )
        content.addView(
            switchRow(
                "Glass style",
                "Real backdrop blur on cards, header, dock and " +
                    "sheets over a slow animated accent " +
                    "background (trial, default off)",
                Store.glassOn(this)
            ) { v ->
                Store.put(this, "glass_style", v)
                show(Screen.SETTINGS, keepScroll = true)
            }
        )
        // Charging screen lives inside the Appearance group.
        // No second Background-monitoring switch here: the big Service
        // switch at the top of Settings is the one control (v0.3.7),
        // so the two can never look out of sync.
        content.addView(
            switchRow(
                "Charging screen",
                "Clock and live values while plugged in (tap to close)",
                Store.chargingScreenOn(this)
            ) { v ->
                Store.put(this, "charging_screen", v)
                if (v) {
                    try {
                        startActivity(Intent(this, ChargingActivity::class.java))
                    } catch (_: Exception) {
                    }
                }
            }
        )
        // Effects (MiraHz Motion options): Motion on/off, Animation
        // Intensity Low/Medium/High, Vibration on/off.
        content.addView(Ui.groupTitle(this, pal, "Effects"))
        content.addView(
            switchRow(
                "Motion",
                "Animations and press effects across the app",
                Store.motionOn(this)
            ) { v ->
                Store.put(this, "motion_on", v)
                show(Screen.SETTINGS, keepScroll = true)
            }
        )
        val intensities = listOf("Low", "Medium", "High")
        content.addView(choiceRow(
            "Animation intensity",
            intensities[Store.animationIntensity(this)]
        ) {
            pick("Animation intensity", intensities,
                Store.animationIntensity(this)) { i ->
                Store.put(this, "animation_intensity", i)
            }
        })
        content.addView(
            switchRow(
                "Vibration",
                "Small haptic tap on switches and dock tabs",
                Store.vibrationOn(this)
            ) { v -> Store.put(this, "vibration_on", v) }
        )
        }
        if (settingsCategory == "Notifications") {
        // Group title first, then its rows (ordering fix).
        content.addView(Ui.groupTitle(this, pal, "Notifications"))
        content.addView(
            switchRow(
                "Unplug summary",
                "Notification after each charging session",
                Store.unplugSummary(this)
            ) { v -> Store.put(this, "unplug_summary", v) }
        )

        }

        if (settingsCategory == "Notifications") {
        // Notification (v0.3.5).
        content.addView(
            switchRow(
                "Monitor notification",
                "Ongoing notification with level, drain and charging power",
                Store.monitorNotif(this)
            ) { v ->
                Store.put(this, "monitor_notif", v)
                Engine.ensureService(this)
                toast(if (v) "Monitor notification on" else "Monitor notification off", PillKind.SUCCESS)
            }
        )
        content.addView(
            switchRow(
                "Rich notification details",
                "Expanded live current, screen split and deep sleep in the monitor notification",
                Store.richNotif(this)
            ) { v ->
                Store.put(this, "rich_notif", v)
                Engine.ensureService(this)
            }
        )
        val iconTypes = listOf(
            "Percentage with circle", "Percentage only",
            "Battery icon", "App icon"
        )
        content.addView(choiceRow("Notification icon type",
            iconTypes[Store.notifIconType(this)]) {
            pick("Notification icon type", iconTypes, Store.notifIconType(this)) { i ->
                Store.put(this, "notif_icon_type", i)
                Engine.ensureService(this)
            }
        })
        val refreshOpts = listOf(5, 15, 30, 60)
        content.addView(choiceRow("Notification refresh rate",
            if (Store.notifRefreshSec(this) == 60) "1m"
            else "${Store.notifRefreshSec(this)}s") {
            pick("Notification refresh rate",
                listOf("5 seconds", "15 seconds", "30 seconds", "1 minute"),
                refreshOpts.indexOf(Store.notifRefreshSec(this)).coerceAtLeast(0)) { i ->
                Store.put(this, "notif_refresh_sec", refreshOpts[i])
                Engine.ensureService(this)
            }
        })
        val appearances = listOf("High priority", "Default", "Minimal")
        content.addView(choiceRow("Notification appearance",
            appearances[Store.notifAppearance(this)]) {
            pick("Notification appearance", appearances,
                Store.notifAppearance(this)) { i ->
                Store.put(this, "notif_appearance", i)
                Engine.ensureService(this)
            }
        })
        content.addView(
            switchRow(
                "Show on secure lockscreen",
                "Off hides battery details until you unlock",
                Store.notifLockscreen(this)
            ) { v ->
                Store.put(this, "notif_lockscreen", v)
                Engine.ensureService(this)
            }
        )
        content.addView(
            switchRow(
                "Force keep on top",
                "Re-posts the notification so it stays above others. " +
                    "Uses a little extra battery.",
                Store.notifKeepTop(this)
            ) { v ->
                Store.put(this, "notif_keep_top", v)
                Engine.ensureService(this)
            }
        )
        content.addView(
            switchRow(
                "Don't update when screen is off",
                "Saves battery; still updates at least every " +
                    "15 minutes, on level/plug change and on wake",
                Store.notifNoUpdateScreenOff(this)
            ) { v -> Store.put(this, "notif_no_update_screen_off", v) }
        )
        // Always present (v0.4.38), even while the Home banner
        // is snoozed: the exact-alarm option never disappears.
        content.addView(choiceRow(
            "Exact alarm (Alarms and reminders)",
            exactAlarmValueText()
        ) { openExactAlarmSettings() })
        content.addView(
            switchRow("Show Active/Idle stats", "",
                Store.notifShowDrain(this)) { v ->
                Store.put(this, "notif_show_drain", v)
                Engine.ensureService(this)
            }
        )
        content.addView(
            switchRow("Show screen stats", "",
                Store.notifShowScreen(this)) { v ->
                Store.put(this, "notif_show_screen", v)
                Engine.ensureService(this)
            }
        )
        content.addView(
            switchRow("Show Awake/Deep sleep stats", "",
                Store.notifShowSleep(this)) { v ->
                Store.put(this, "notif_show_sleep", v)
                Engine.ensureService(this)
            }
        )
        content.addView(choiceRow("Notification settings", "System") {
            openAppNotificationSettings()
        })

        }

        if (settingsCategory == "Alerts") {
        // Alerts.
        content.addView(Ui.groupTitle(this, pal, "Alerts"))
        content.addView(
            switchRow("Charge reached alert", "", Store.chargeAlertOn(this)) { v ->
                Store.put(this, "alert_charge_on", v)
                requestNotificationPermission()
            }
        )
        content.addView(
            choiceRow("Alert at", "${Store.chargeAlertAt(this)}%") {
                val opts = listOf(80, 85, 90, 95, 100)
                pick("Charge alert at", opts.map { "$it%" },
                    opts.indexOf(Store.chargeAlertAt(this)).coerceAtLeast(0)) { i ->
                    Store.put(this, "alert_charge_at", opts[i])
                }
            }
        )
        content.addView(
            switchRow("Low battery alert", "", Store.lowAlertOn(this)) { v ->
                Store.put(this, "alert_low_on", v)
                requestNotificationPermission()
            }
        )
        content.addView(
            choiceRow("Alert at", "${Store.lowAlertAt(this)}%") {
                val opts = listOf(10, 15, 20, 25, 30)
                pick("Low battery alert at", opts.map { "$it%" },
                    opts.indexOf(Store.lowAlertAt(this)).coerceAtLeast(0)) { i ->
                    Store.put(this, "alert_low_at", opts[i])
                }
            }
        )
        content.addView(
            switchRow("High temperature alert", "", Store.tempAlertOn(this)) { v ->
                Store.put(this, "alert_temp_on", v)
                requestNotificationPermission()
            }
        )
        content.addView(
            choiceRow("Alert at", "${Store.tempAlertAt(this)}°C") {
                val opts = listOf(40, 42, 45, 48, 50)
                pick("Temperature alert at", opts.map { "$it°C" },
                    opts.indexOf(Store.tempAlertAt(this)).coerceAtLeast(0)) { i ->
                    Store.put(this, "alert_temp_at", opts[i])
                }
            }
        )
        content.addView(
            switchRow(
                "Quiet hours",
                "Alerts stay silent ${Store.quietStart(this)}:00–${Store.quietEnd(this)}:00",
                Store.quietOn(this)
            ) { v -> Store.put(this, "quiet_on", v) }
        )
        content.addView(
            choiceRow("Quiet from", "${Store.quietStart(this)}:00") {
                val opts = (18..23).toList() + (0..6).toList()
                pick("Quiet from", opts.map { "$it:00" },
                    opts.indexOf(Store.quietStart(this)).coerceAtLeast(0)) { i ->
                    Store.put(this, "quiet_start", opts[i])
                    show(Screen.SETTINGS, keepScroll = true)
                }
            }
        )
        content.addView(
            choiceRow("Quiet until", "${Store.quietEnd(this)}:00") {
                val opts = (4..12).toList()
                pick("Quiet until", opts.map { "$it:00" },
                    opts.indexOf(Store.quietEnd(this)).coerceAtLeast(0)) { i ->
                    Store.put(this, "quiet_end", opts[i])
                    show(Screen.SETTINGS, keepScroll = true)
                }
            }
        )
        content.addView(
            choiceRow("Alert volume",
                listOf("Silent", "Low", "Default")[Store.alertVolume(this)]) {
                pick("Alert volume", listOf("Silent", "Low", "Default"),
                    Store.alertVolume(this)) { i ->
                    Store.put(this, "alert_volume", i)
                    show(Screen.SETTINGS, keepScroll = true)
                }
            }
        )
        content.addView(
            switchRow(
                "Die-by alert",
                "Warn when the predicted empty time is close (estimate)",
                Store.dieByAlertOn(this)
            ) { v ->
                Store.put(this, "alert_die_by_on", v)
                if (v) requestNotificationPermission()
                show(Screen.SETTINGS, keepScroll = true)
            }
        )
        content.addView(
            choiceRow("Die-by warning", "${Store.dieByAlertHours(this)}h before") {
                val opts = listOf(1, 2, 3, 6, 12)
                pick("Die-by warning", opts.map { "${it}h before empty (est.)" },
                    opts.indexOf(Store.dieByAlertHours(this)).coerceAtLeast(0)) { i ->
                    Store.put(this, "alert_die_by_hours", opts[i])
                }
            }
        )
        content.addView(
            switchRow(
                "80% charge-limit reminder",
                "Remind to unplug at 80% for longer battery life",
                Store.limit80AlertOn(this)
            ) { v ->
                Store.put(this, "alert_limit80_on", v)
                if (v) requestNotificationPermission()
                show(Screen.SETTINGS, keepScroll = true)
            }
        )
        content.addView(
            switchRow(
                "Calibration reminder",
                "Remind about every 3 months to re-anchor the % estimate",
                Store.calibrationReminderOn(this)
            ) { v ->
                Store.put(this, "calibration_reminder_on", v)
                if (v) requestNotificationPermission()
                show(Screen.SETTINGS, keepScroll = true)
            }
        )

        }

        if (settingsCategory == "Battery") {
        // Battery (v0.3.5).
        content.addView(Ui.groupTitle(this, pal, "Battery"))
        content.addView(choiceRow("Reset battery stats", "") {
            sheetWithMorph(
                "Reset battery stats?",
                "The current charge/discharge period and any active " +
                    "charging session restart from now. History and " +
                    "saved sessions are kept.",
                null, "Reset stats", destructive = true
            ) { btn, dialog ->
                // Reset re-processes a sample (history IO):
                // tick only after the IO work really finishes.
                val snap = Battery.snapshot(this)
                val app = applicationContext
                btn.runSaveAsync(
                    "Battery stats reset",
                    "Could not reset battery stats",
                    destructive = true,
                    after = { ok ->
                        if (ok) {
                            dialog.dismiss()
                            show(Screen.SETTINGS, keepScroll = true)
                        }
                    }) { done ->
                    Store.runIo {
                        try {
                            Engine.resetCurrentSession(
                                app, snap, System.currentTimeMillis())
                            done(true)
                        } catch (_: Exception) { done(false) }
                    }
                    Engine.ensureService(this)
                }
            }
        })
        val design = Battery.designCapacityMah(this)
        content.addView(choiceRow(
            "Design capacity",
            if (design > 0) "$design mAh" else "Not set"
        ) { showDesignCapacityDialog() })
        content.addView(Ui.text(
            this,
            if (design > 0) "Source: ${Battery.designCapacitySource(this)}"
            else "Unknown on this device — enter it from your phone's spec sheet for health estimates.",
            13f, pal.muted
        ).apply { setPadding(dp(6), 0, dp(6), dp(10)) })
        val replacedOn = Store.batteryReplacedOn(this)
        content.addView(choiceRow(
            "Battery was replaced on",
            if (replacedOn > 0)
                SimpleDateFormat("d MMM yyyy", Locale.US).format(Date(replacedOn))
            else "Not set"
        ) {
            DatePicker.show(
                this, pal, "Battery was replaced on", replacedOn,
                showClear = replacedOn > 0,
                onPick = { ms ->
                    Store.put(this, "battery_replaced_on", ms)
                    show(Screen.SETTINGS, keepScroll = true)
                    toast("Battery replaced date saved",
                        PillKind.SUCCESS, "View") {
                        show(Screen.SETTINGS, keepScroll = true)
                    }
                },
                onClear = {
                    Store.put(this, "battery_replaced_on", 0L)
                    show(Screen.SETTINGS, keepScroll = true)
                    toast("Battery replaced date cleared",
                        PillKind.DESTRUCTIVE)
                }
            )
        })
        val sessionModes = listOf(
            "After every charge", "Only full charge", "Never"
        )
        content.addView(choiceRow("New session after charging",
            sessionModes[Store.newSessionMode(this)]) {
            pick("New session after charging", sessionModes,
                Store.newSessionMode(this)) { i ->
                Store.put(this, "new_session_mode", i)
            }
        })
        content.addView(
            switchRow(
                "Dual-cell battery",
                "Warning: only for dual-cell phones. Current and capacity " +
                    "readings are doubled. Wrong on a normal phone — " +
                    "every number will be double.",
                Store.dualCell(this)
            ) { v ->
                Store.put(this, "dual_cell", v)
                show(Screen.SETTINGS, keepScroll = true)
            }
        )
        content.addView(
            switchRow(
                "Battery cells in series",
                "Warning: only for series-cell phones reporting about " +
                    "7.8V. Voltage over 7V is halved for display.",
                Store.cellsSeries(this)
            ) { v ->
                Store.put(this, "cells_series", v)
                show(Screen.SETTINGS, keepScroll = true)
            }
        )

        }

        if (settingsCategory == "General") {
        // General (v0.3.5).
        content.addView(Ui.groupTitle(this, pal, "General"))
        content.addView(choiceRow("Select language", "English") {
            infoSheet("Select language",
                "MiraVolt is in English for now. More languages " +
                    "will come in a future update.")
        })
        content.addView(choiceRow("Reconfigure the app", "") {
            confirmSheet(
                "Reconfigure the app?",
                "Run the setup again. Your history, sessions and " +
                    "settings are kept.",
                "Start setup",
                after = { show(Screen.SETUP) }
            ) { true }
        })
        content.addView(
            switchRow(
                "Close after 5 minutes inactivity",
                "Closes this screen only; measuring keeps running",
                Store.closeInactivity(this)
            ) { v ->
                Store.put(this, "close_inactivity", v)
                armInactivityTimer()
            }
        )
        content.addView(
            switchRow(
                "Exclude from recents",
                "Hide MiraVolt from the recent apps list",
                Store.excludeRecents(this)
            ) { v ->
                Store.put(this, "exclude_recents", v)
                applyExcludeFromRecents()
            }
        )
        content.addView(
            switchRow(
                "Start measuring after boot",
                "Resume monitoring automatically when the phone restarts",
                Store.startAfterBoot(this)
            ) { v -> Store.put(this, "start_after_boot", v) }
        )

        }

        if (settingsCategory == "About") {
        // Shizuku (optional).
        content.addView(Ui.groupTitle(this, pal, "Shizuku (optional)"))
        val shizuku = Ui.card(this, pal)
        val shizukuStatus = ShizukuSupport.status(this)
        shizuku.addView(
            Ui.labelValue(
                this, pal, "Status",
                ShizukuSupport.statusLabel(shizukuStatus)
            )
        )
        shizuku.addView(
            Ui.text(
                this,
                "Optional extra engine, like in MiraHz. With Shizuku, MiraVolt " +
                    "can read system battery stats (per-app power use, cycle count). " +
                    "Read-only — it never changes device settings. Everything else " +
                    "works without Shizuku.",
                13f, pal.muted
            )
        )
        shizuku.addView(Ui.spacer(this, 8))
        when (shizukuStatus) {
            ShizukuSupport.Status.NOT_INSTALLED -> shizuku.addView(
                Ui.text(this, "Install Shizuku to unlock extras.", 14f, pal.muted)
            )
            ShizukuSupport.Status.NOT_RUNNING -> shizuku.addView(
                Ui.text(
                    this,
                    "Open Shizuku and start it (wireless debugging / root), then come back.",
                    14f, pal.muted
                )
            )
            ShizukuSupport.Status.NOT_GRANTED -> shizuku.addView(
                actionButton("Grant Shizuku permission") { btn ->
                    btn.runSaveAsync(
                        "Shizuku permission granted",
                        "Shizuku permission not granted",
                        after = { show(Screen.SETTINGS, keepScroll = true) }
                    ) { done ->
                        ShizukuSupport.requestPermission { granted ->
                            done(granted)
                        }
                    }
                }
            )
            ShizukuSupport.Status.GRANTED -> shizuku.addView(
                actionButton("Open Shizuku extras") { show(Screen.SHIZUKU) }
            )
        }
        content.addView(shizuku)

        }

    }

    private fun openAppNotificationSettings() {
        try {
            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$packageName")))
            } catch (_: Exception) {
                toast("Could not open system settings", PillKind.ERROR)
            }
        }
    }

    private fun openSettingsIntent(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: Exception) {
            toast("Could not open system settings", PillKind.ERROR)
        }
    }

    // ---------- DATA MANAGEMENT ----------
    private fun buildData(content: LinearLayout) {
        val data = Ui.card(this, pal)
        data.addView(Ui.cardTitle(this, pal, "Your data"))
        data.addView(Ui.spacer(this, 4))
        data.addView(Ui.text(
            this,
            "Everything stays on your phone. MiraVolt has no internet " +
                "permission; backups are files you choose.",
            13f, pal.muted
        ))
        data.addView(Ui.spacer(this, 8))
        data.addView(actionButton("Export backup (JSON)") { btn ->
            exportFile(REQ_EXPORT_JSON, btn)
        })
        data.addView(actionButton("Import backup (JSON)") { btn ->
            importFile(btn)
        })
        data.addView(actionButton("Export history & sessions (CSV)") { btn ->
            exportFile(REQ_EXPORT_CSV, btn)
        })
        data.addView(actionButton("Share battery report") { btn ->
            shareReport(btn)
        })
        data.addView(actionButton("Export report (PDF)") { btn ->
            exportFile(REQ_EXPORT_PDF, btn)
        })
        data.addView(actionButton("Battery passport") { show(Screen.PASSPORT) })
        content.addView(data)
    }

    // ---------- SETUP ----------
    private fun buildSetup(content: LinearLayout) {
        val card = Ui.card(this, pal)
        card.addView(Ui.cardTitle(this, pal, "Set up MiraVolt"))
        card.addView(Ui.spacer(this, 4))
        card.addView(Ui.text(
            this,
            "A few optional steps so measuring never stops. Nothing here " +
                "is forced — MiraVolt works without any of them.",
            14f, pal.muted
        ))
        card.addView(Ui.spacer(this, 8))
        card.addView(choiceRow("1. Allow notifications",
            if (notificationsAllowed()) "Allowed" else "Not allowed") {
            openAppNotificationSettings()
        })
        card.addView(choiceRow("2. Battery optimization",
            if (ignoringBatteryOptimization()) "Unrestricted" else "Optimized") {
            openSettingsIntent(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        })
        card.addView(choiceRow("3. Usage access (app usage)",
            if (hasUsageAccess()) "Allowed" else "Not allowed") {
            openSettingsIntent(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        })
        card.addView(
            switchRow(
                "4. Monitor notification",
                "Ongoing notification with level, drain and charging power",
                Store.monitorNotif(this)
            ) { v ->
                Store.put(this, "monitor_notif", v)
                Engine.ensureService(this)
            }
        )
        card.addView(
            switchRow(
                "5. Background monitoring",
                "Logs history, sessions and alerts while app is closed",
                Store.monitoring(this)
            ) { v ->
                setService(v)
                show(screen, keepScroll = true)
            }
        )
        card.addView(Ui.spacer(this, 8))
        card.addView(actionButton("Done") { btn ->
            btn.runSave("Setup saved",
                after = {
                    settingsCategory = null
                    show(Screen.SETTINGS)
                }) { true }
        })
        content.addView(card)
    }

    private fun notificationsAllowed(): Boolean {
        // Channel set to None counts as not allowed
        // (v0.4.38): the monitor notification cannot show
        // even when notifications are on for the app.
        return Notify.monitorShowBlockReason(this) == null
    }

    private fun ignoringBatteryOptimization(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE)
            as android.os.PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    // ---------- PERMISSION MANAGER ----------
    private fun buildPermissions(content: LinearLayout) {
        val now = System.currentTimeMillis()
        val history = Store.loadHistory(this)

        val running = Ui.card(this, pal)
        running.addView(Ui.cardTitle(this, pal, "Time the app was running"))
        running.addView(Ui.spacer(this, 4))
        running.addView(Ui.text(
            this,
            "%.0f%% of the last 24 hours (estimated from recorded samples; "
                .format(Logic.runningPercent24h(history, now)) +
                "gaps over 30 minutes are not counted). If this is low, " +
                "battery optimization below is probably stopping MiraVolt.",
            14f, pal.muted
        ))
        content.addView(running)

        val card = Ui.card(this, pal)
        card.addView(Ui.cardTitle(this, pal, "Permissions"))
        card.addView(Ui.spacer(this, 4))

        card.addView(choiceRow("Battery optimization", iconSizeDp = 48, value =
            if (ignoringBatteryOptimization()) "Unrestricted" else "Optimized") {
            openSettingsIntent(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        })
        card.addView(Ui.text(
            this,
            "Set MiraVolt to Unrestricted / Don't optimize so measuring " +
                "and alerts keep working with the screen off.",
            13f, pal.muted
        ))
        // Always present (v0.4.38): without exact alarm the
        // background update lane can be deferred past 15m.
        card.addView(choiceRow(
            "Exact alarm (Alarms and reminders)",
            exactAlarmValueText(), iconSizeDp = 48
        ) { openExactAlarmSettings() })
        card.addView(Ui.text(
            this,
            "Allow Alarms and reminders so the notification " +
                "updates on time with the screen off. MiraVolt " +
                "works without it, just less exactly.",
            13f, pal.muted
        ))

        // Manual brand steps (original wording, MiraVolt by name).
        var brandSteps = Ui.text(this, "", 13f, pal.muted)
        val brands = listOf(
            "OPPO / realme / OnePlus", "Samsung", "Xiaomi / Redmi / POCO",
            "Google Pixel", "Other Android"
        )
        val steps = listOf(
            "Settings → Apps → MiraVolt → Battery usage → Allow background " +
                "activity. Also Settings → Battery → More settings → " +
                "Sleep standby optimization: turn it off. Lock MiraVolt " +
                "in Recents (long-press the card → Lock).",
            "Settings → Apps → MiraVolt → Battery → Unrestricted. Also " +
                "Settings → Battery and device care → Battery → " +
                "Background usage limits: make sure MiraVolt is not in " +
                "Sleeping or Deep sleeping apps.",
            "Settings → Apps → Manage apps → MiraVolt → Battery saver → " +
                "No restrictions. Also turn on Autostart for MiraVolt, " +
                "and lock it in Recents.",
            "Settings → Apps → MiraVolt → App battery usage → " +
                "Unrestricted. That is all a Pixel needs.",
            "Settings → Apps → MiraVolt → Battery → Unrestricted / " +
                "Don't optimize. If your phone has an Autostart or " +
                "background-activity switch, allow MiraVolt there too."
        )
        card.addView(choiceRow("Set manually (brand steps)", brands[0], iconSizeDp = 48) {
            pick("Your phone brand", brands, 0) { i ->
                brandSteps.text = steps[i]
            }
        })
        brandSteps.text = steps[0]
        card.addView(brandSteps)

        card.addView(choiceRow("Allow notifications",
            if (notificationsAllowed()) "Allowed" else "Not allowed", iconSizeDp = 48) {
            openAppNotificationSettings()
        })
        card.addView(choiceRow("Usage access",
            if (hasUsageAccess()) "Allowed" else "Not allowed", iconSizeDp = 48) {
            openSettingsIntent(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        })
        card.addView(Ui.text(
            this,
            "Usage access powers the per-app usage list. MiraVolt reads " +
                "it on-device only.",
            13f, pal.muted
        ))

        // Not needed yet: MiraVolt does not declare these permissions.
        val overlayAllowed = Settings.canDrawOverlays(this)
        card.addView(choiceRow("Display over other apps",
            if (overlayAllowed) "Allowed" else "Not needed yet", iconSizeDp = 48) {
            openSettingsIntent(Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")))
        })
        card.addView(Ui.text(
            this,
            "Not needed yet — no MiraVolt feature uses an overlay. " +
                "This row is only here for a possible future feature.",
            13f, pal.muted
        ))
        val notifAccess = try {
            val flat = Settings.Secure.getString(
                contentResolver, "enabled_notification_listeners") ?: ""
            flat.contains(packageName)
        } catch (_: Exception) {
            false
        }
        card.addView(choiceRow("Notification access",
            if (notifAccess) "Allowed" else "Not needed yet", iconSizeDp = 48) {
            openSettingsIntent(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        card.addView(Ui.text(
            this,
            "Not needed yet — MiraVolt never reads your notifications. " +
                "This row is only here for a possible future feature.",
            13f, pal.muted
        ))
        card.addView(choiceRow("Bluetooth", "Not needed yet", iconSizeDp = 48) {
            openSettingsIntent(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        })
        card.addView(Ui.text(
            this,
            "Not needed yet — no MiraVolt feature uses Bluetooth. " +
                "This row is only here for a possible future feature.",
            13f, pal.muted
        ))
        content.addView(card)
    }

    // ---------- DIAGNOSTICS / ABOUT ----------
    /**
     * Background health rows (v0.4.35): why the notification
     * is fresh or stale, from the recorded lane timestamps.
     * Same rows in the Diagnostics card and the copied text.
     */
    private fun backgroundHealthRowsNow():
        List<Pair<String, String>> {
        val p = Store.prefs(this)
        val exempt = try {
            val pm = getSystemService(Context.POWER_SERVICE)
                as PowerManager
            pm.isIgnoringBatteryOptimizations(packageName)
        } catch (_: Exception) {
            false
        }
        return Logic.backgroundHealthRows(
            serviceOn = Store.monitoring(this),
            lastNotifMs = p.getLong("last_notif_t", 0L),
            lastWatchdogMs = p.getLong("last_watchdog_t", 0L),
            lastJobMs = p.getLong("last_job_t", 0L),
            lastServiceMs = p.getLong("last_service_t", 0L),
            batteryExempt = exempt,
            nowMs = System.currentTimeMillis(),
            formatTime = { fmtDateTime(it) },
            lastSampleMs = p.getLong("last_sample_t", 0L),
            exactAlarmGranted = Watchdog.exactAlarmGranted(this),
            nextWatchdogMs = p.getLong("next_watchdog_t", 0L),
            gapHistory = Logic.gapHistoryText(
                p.getString("sample_gaps", "") ?: ""
            ) { fmtDateTime(it) },
            standbyBucket = Watchdog.standbyBucket(this),
            notificationsEnabled = try {
                notificationsAllowed()
            } catch (_: Exception) {
                null
            }
        )
    }

    /**
     * Event log card (v0.4.36), MiraHz Diagnostics shape:
     * newest first, grouped repeats xN, search (spaces kept),
     * manual I/W/E filter popup with Apply/Clear, Refresh /
     * Copy / Share / Delete. Read/parse off the main thread;
     * copy/share are always chronological, all entries.
     */
    private fun buildDiagLogCard(content: LinearLayout) {
        val card = Ui.card(this, pal)
        card.addView(Ui.cardTitle(this, pal, "Event log"))
        card.addView(Ui.spacer(this, 6))
        val entries = diagLogEntries
        if (entries == null) {
            card.addView(Ui.text(this, "Loading log…", 14f, pal.muted))
            if (!diagLogLoading) {
                diagLogLoading = true
                val app = applicationContext
                Store.runIo {
                    val loaded = Logic.parseLog(DiagLog.read(app))
                    runOnUiThread {
                        diagLogLoading = false
                        diagLogEntries = loaded
                        if (screen == Screen.DIAGNOSTICS && !isFinishing)
                            show(Screen.DIAGNOSTICS, keepScroll = true)
                    }
                }
            }
            content.addView(card)
            return
        }
        val filtered = Logic.filterLog(entries, diagLogLevels, diagLogQuery)
        card.addView(Ui.text(
            this, "Showing ${filtered.size} of ${entries.size}",
            13f, pal.muted
        ))
        card.addView(Ui.spacer(this, 8))
        // Search + filter row.
        val searchRow = Ui.row(this)
        val search = EditText(this).apply {
            hint = "Search log..."
            setText(diagLogQuery)
            setSelection(text.length)
            textSize = 15f
            typeface = Fonts.body(this@MainActivity, false)
            setTextColor(pal.text)
            setHintTextColor(pal.muted)
            background = Ui.inputBg(this@MainActivity, pal)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            minimumHeight = dp(52)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { _, _, _ ->
                diagLogQuery = text.toString()
                show(Screen.DIAGNOSTICS, keepScroll = true)
                true
            }
        }
        searchRow.addView(search)
        val filterLabel = when {
            diagLogLevels.size == 3 -> "All"
            diagLogLevels.size == 1 -> when (diagLogLevels.first()) {
                "I" -> "Info"; "W" -> "Warning"; else -> "Error"
            }
            else -> "${diagLogLevels.size} levels"
        }
        searchRow.addView(Ui.text(
            this, "  $filterLabel  ", 14f,
            Ui.accentText(pal, pal.cardAlt),
            bold = true
        ).apply {
            background = Ui.rippleCard(this@MainActivity, pal.cardAlt, 999f)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            minimumHeight = dp(52)
            gravity = Gravity.CENTER
            isClickable = true
            contentDescription = "Filter log: $filterLabel"
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                leftMargin = dp(10)
            }
            setOnClickListener {
                diagLogQuery = search.text.toString()
                showDiagFilterPopup()
            }
        })
        card.addView(searchRow)
        card.addView(Ui.spacer(this, 10))
        // Toolbar: Refresh / Copy / Share / Delete — shared
        // morph buttons (subtle), Delete red, never green.
        fun tool(
            label: String, destructive: Boolean = false,
            action: (MorphSaveButton) -> Unit
        ): MorphSaveButton =
            MorphSaveButton(this, pal, label, destructive,
                subtle = !destructive).apply {
                layoutParams = LinearLayout.LayoutParams(
                    0, dp(52), 1f).apply {
                    leftMargin = dp(4); rightMargin = dp(4)
                }
                onTap = { action(this) }
            }
        val tools = Ui.row(this)
        tools.addView(tool("Refresh") { btn ->
            diagLogEntries = null
            btn.runSave("Log refreshed",
                after = {
                    show(Screen.DIAGNOSTICS, keepScroll = true)
                }) { true }
        })
        tools.addView(tool("Copy") { btn ->
            val app = applicationContext
            btn.runSaveAsync("Log copied", "Could not copy log") { done ->
                Store.runIo {
                    val text = DiagLog.read(app).trimEnd('\n')
                    runOnUiThread {
                        try {
                            val cm = getSystemService(
                                Context.CLIPBOARD_SERVICE)
                                as ClipboardManager
                            cm.setPrimaryClip(
                                ClipData.newPlainText("MiraVolt log", text))
                            done(true)
                        } catch (_: Exception) { done(false) }
                    }
                }
            }
        })
        tools.addView(tool("Share") { btn ->
            val app = applicationContext
            if (!btn.beginWorking()) return@tool
            Store.runIo {
                val text = DiagLog.read(app).trimEnd('\n')
                runOnUiThread {
                    try {
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "MiraVolt log")
                            putExtra(Intent.EXTRA_TEXT, text)
                        }
                        pendingReturnButton = btn
                        pendingReturnMsg = "Log ready to share"
                        skipResumeRebuild = true
                        startActivity(Intent.createChooser(
                            intent, "Share MiraVolt log"))
                    } catch (_: Exception) {
                        pendingReturnButton = null
                        pendingReturnMsg = null
                        skipResumeRebuild = false
                        btn.finish(false) {
                            toast("No app available to share the log",
                                PillKind.ERROR)
                        }
                    }
                }
            }
        })
        tools.addView(tool("Delete", destructive = true) {
            sheetWithMorph(
                "Delete event log?",
                "All diagnostic log entries will be deleted. " +
                    "This cannot be undone.",
                null, "Delete log", destructive = true
            ) { btn, dialog ->
                val app = applicationContext
                btn.runSaveAsync(
                    "Log deleted", "Could not delete log",
                    destructive = true,
                    after = { ok ->
                        if (ok) {
                            dialog.dismiss()
                            diagLogEntries = null
                            if (screen == Screen.DIAGNOSTICS)
                                show(Screen.DIAGNOSTICS,
                                    keepScroll = true)
                        }
                    }) { done ->
                    Store.runIo { done(DiagLog.clearVerified(app)) }
                }
            }
        })
        card.addView(tools)
        card.addView(Ui.spacer(this, 10))
        // Newest first, grouped repeats, capped for smooth scroll.
        val groups = Logic.groupLogNewestFirst(filtered)
        if (groups.isEmpty()) {
            card.addView(Ui.text(
                this,
                if (entries.isEmpty()) "No log entries yet" else "No results",
                14f, pal.muted, gravity = Gravity.CENTER
            ))
        }
        for (g in groups.take(200)) {
            val e = g.first
            val levelColor = when (e.level) {
                "E" -> pal.danger
                "W" -> pal.warn
                else -> Ui.accentText(pal, pal.cardAlt)
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = Ui.rippleCard(this@MainActivity, pal.cardAlt, 20f)
                setPadding(dp(16), dp(12), dp(16), dp(12))
                minimumHeight = dp(56)
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                    bottomMargin = dp(8)
                }
            }
            row.addView(Ui.text(this, e.msg, 14f, pal.text, bold = true))
            val meta = "${e.level} ${e.tag} · " +
                (g.times.lastOrNull() ?: e.time) +
                if (g.times.size > 1) " · x${g.times.size}" else ""
            row.addView(Ui.text(this, meta, 12f, levelColor))
            card.addView(row)
        }
        if (groups.size > 200) card.addView(Ui.text(
            this,
            "Showing newest 200 groups — Copy or Share has the full log.",
            12f, pal.muted
        ))
        content.addView(card)
    }

    /** Manual multi-select level filter (MiraHz): tick, then Apply. */
    private fun showDiagFilterPopup() {
        var draft = diagLogLevels.toMutableSet()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(8))
        }
        box.addView(Ui.text(this, "Filter log", 18f, pal.text, bold = true))
        box.addView(Ui.text(
            this, "Tick the levels to show, then Apply", 13f, pal.muted))
        box.addView(Ui.spacer(this, 8))
        val rowsBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        box.addView(rowsBox)
        lateinit var dialog: AlertDialog
        fun rebuild() {
            rowsBox.removeAllViews()
            fun checkRow(label: String, checked: Boolean, onTap: () -> Unit) {
                val row = Ui.row(this)
                row.minimumHeight = dp(52)
                row.setPadding(dp(16), dp(12), dp(16), dp(12))
                row.background = Ui.rippleCard(
                    this, if (checked) pal.cardAlt else pal.card, 18f)
                    .also {
                        (it.getDrawable(0) as?
                            android.graphics.drawable.GradientDrawable)
                            ?.setStroke(dp(if (checked) 2 else 1),
                                if (checked) pal.accent
                                else pal.outline)
                    }
                row.isClickable = true
                row.contentDescription =
                    "$label, ${if (checked) "shown" else "hidden"}"
                row.layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                    bottomMargin = dp(8)
                }
                row.addView(Ui.text(
                    this, if (checked) "✓" else "", 16f,
                    Ui.accentText(pal, pal.cardAlt),
                    bold = true, gravity = Gravity.CENTER
                ).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(32), -2)
                })
                row.addView(Ui.text(this, label, 15f, pal.text, bold = true)
                    .apply {
                        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                    })
                row.setOnClickListener { onTap(); rebuild() }
                rowsBox.addView(row)
            }
            checkRow("All", draft.size == 3) {
                draft = if (draft.size == 3) mutableSetOf()
                    else mutableSetOf("I", "W", "E")
            }
            checkRow("Info", "I" in draft) {
                if ("I" in draft) draft.remove("I") else draft.add("I")
            }
            checkRow("Warning", "W" in draft) {
                if ("W" in draft) draft.remove("W") else draft.add("W")
            }
            checkRow("Error", "E" in draft) {
                if ("E" in draft) draft.remove("E") else draft.add("E")
            }
            if (draft.isEmpty()) rowsBox.addView(Ui.text(
                this, "Tick at least one level, or tap Clear to show all.",
                13f, pal.danger
            ))
            val btns = Ui.row(this)
            btns.addView(Ui.text(
                this, "Clear", 15f, pal.text, bold = true,
                gravity = Gravity.CENTER
            ).apply {
                background = Ui.rippleCard(this@MainActivity, pal.cardAlt, 999f)
                setPadding(dp(8), dp(14), dp(8), dp(14))
                minimumHeight = dp(52)
                isClickable = true
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                    rightMargin = dp(5)
                }
                setOnClickListener {
                    draft = mutableSetOf("I", "W", "E"); rebuild()
                }
            })
            val applyBtn = MorphSaveButton(
                this, pal, "Apply filter",
                subtle = draft.isEmpty()
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    0, dp(52), 1f).apply { leftMargin = dp(5) }
            }
            applyBtn.onTap = {
                    val btn = applyBtn
                    if (draft.isEmpty()) {
                        btn.shakeError()
                        PillToast.showIn(
                            dialog.window?.decorView
                                as android.view.ViewGroup,
                            pal,
                            "Tick at least one level, or tap Clear to show all.",
                            PillKind.ERROR)
                    } else {
                        btn.runSave("Log filter saved",
                            after = { ok ->
                                if (ok) {
                                    dialog.dismiss()
                                    show(Screen.DIAGNOSTICS,
                                        keepScroll = true)
                                }
                            }) {
                            diagLogLevels = draft.toSet()
                            true
                        }
                    }
            }
            btns.addView(applyBtn)
            rowsBox.addView(btns)
        }
        rebuild()
        dialog = AlertDialog.Builder(this).setView(box).create()
        dialog.setOnShowListener { Ui.styleDialog(dialog, pal) }
        dialog.show()
    }

    private fun buildDiagnostics(content: LinearLayout) {
        val snap = Battery.snapshot(this)
        val card = Ui.card(this, pal)
        card.addView(Ui.cardTitle(this, pal, "Device"))
        card.addView(Ui.spacer(this, 6))
        card.addView(Ui.labelValue(this, pal, "Model", "${Build.MANUFACTURER} ${Build.MODEL}"))
        card.addView(
            Ui.labelValue(
                this, pal, "Android",
                "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
            )
        )
        card.addView(Ui.labelValue(this, pal, "App", appVersionLabel()))
        content.addView(card)

        // Background health (v0.4.35): a stale notification
        // must show its reason here, never silently look fresh.
        val health = Ui.card(this, pal)
        health.addView(Ui.cardTitle(this, pal, "Background health"))
        health.addView(Ui.spacer(this, 6))
        val healthRows = backgroundHealthRowsNow()
        for ((label, value) in healthRows) {
            health.addView(Ui.labelValue(this, pal, label, value))
        }
        if (healthRows.any {
                it.first == "Battery optimization" &&
                    it.second == "Not exempt"
            }
        ) {
            health.addView(Ui.spacer(this, 8))
            health.addView(Ui.text(this,
                "Battery optimization can stop MiraVolt in the " +
                    "background, so the notification may go stale. " +
                    "Set MiraVolt to not be optimized for reliable " +
                    "updates.",
                13f, pal.muted))
            health.addView(Ui.spacer(this, 8))
            // Opens the system list only; no permission is
            // requested and nothing is changed for the user.
            health.addView(actionButton("Open battery settings") {
                try {
                    startActivity(Intent(
                        Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS
                    ))
                } catch (_: Exception) {
                    try {
                        startActivity(Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:$packageName")
                        ))
                    } catch (_: Exception) {
                        toast("Could not open battery settings", PillKind.ERROR)
                    }
                }
            })
        }
        if (Watchdog.exactAlarmGranted(this) == false) {
            health.addView(Ui.spacer(this, 8))
            health.addView(Ui.text(this,
                "Exact alarm is not allowed, so Android and ColorOS " +
                    "can delay MiraVolt's 10-minute watchdog update " +
                    "for hours while the screen is off. Allow " +
                    "Alarms and reminders for MiraVolt for " +
                    "on-time updates. MiraVolt works without " +
                    "it, just less exactly.",
                13f, pal.muted))
            health.addView(Ui.spacer(this, 8))
            health.addView(actionButton("Allow exact alarm") {
                openExactAlarmSettings()
            })
        }
        content.addView(health)

        buildDiagLogCard(content)

        val raw = Ui.card(this, pal)
        raw.addView(Ui.cardTitle(this, pal, "Battery raw values"))
        raw.addView(Ui.spacer(this, 6))
        raw.addView(Ui.labelValue(this, pal, "Level", "${snap.level}%"))
        raw.addView(Ui.labelValue(this, pal, "Status", snap.stateLabel))
        raw.addView(Ui.labelValue(this, pal, "Plugged", snap.pluggedLabel))
        raw.addView(Ui.labelValue(this, pal, "Voltage", "${snap.voltageMv} mV"))
        raw.addView(Ui.labelValue(this, pal, "Temperature", "%.1f °C".format(snap.tempC)))
        raw.addView(
            Ui.labelValue(
                this, pal, "Current now",
                snap.currentMa?.let { "$it mA (${snap.currentSource})" } ?: "not reported"
            )
        )
        raw.addView(Ui.labelValue(this, pal, "Raw CURRENT_NOW", "${snap.rawCurrentNow}"))
        raw.addView(Ui.labelValue(this, pal, "Raw CURRENT_AVERAGE", "${snap.rawCurrentAverage}"))
        raw.addView(Ui.labelValue(this, pal, "Raw CHARGE_COUNTER (uAh)", "${snap.rawChargeCounterUah}"))
        raw.addView(Ui.labelValue(this, pal, "Raw ENERGY_COUNTER (nWh)", "${snap.rawEnergyCounterNwh}"))
        raw.addView(Ui.labelValue(this, pal, "Raw EXTRA_VOLTAGE", "${snap.rawVoltageMv}"))
        raw.addView(
            Ui.labelValue(
                this, pal, "Charge counter",
                snap.chargeCounterMah?.let { "$it mAh" } ?: "not reported"
            )
        )
        raw.addView(
            Ui.labelValue(
                this, pal, "Design capacity",
                Battery.designCapacityMah(this).let {
                    if (it > 0) "$it mAh (${Battery.designCapacitySource(this)})" else "unknown"
                }
            )
        )
        raw.addView(Ui.labelValue(this, pal, "Health (system)", snap.healthLabel))
        raw.addView(Ui.labelValue(this, pal, "Technology", snap.technology))
        raw.addView(
            Ui.labelValue(
                this, pal, "Samples stored",
                "${Store.loadHistory(this).size}"
            )
        )
        raw.addView(
            Ui.labelValue(
                this, pal, "Sessions stored",
                "${Store.loadSessions(this).size}"
            )
        )
        content.addView(raw)

        content.addView(actionButton("Copy diagnostics") { btn ->
            val text = buildString {
                appendLine("MiraVolt diagnostics")
                appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
                appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                appendLine("Level: ${snap.level}% ${snap.stateLabel} ${snap.pluggedLabel}")
                appendLine("Voltage: ${snap.voltageMv} mV, Temp: ${snap.tempC} C")
                appendLine("Current: ${snap.currentMa} mA (${snap.currentSource}), Charge counter: ${snap.chargeCounterMah} mAh")
                appendLine("Raw CURRENT_NOW: ${snap.rawCurrentNow}")
                appendLine("Raw CURRENT_AVERAGE: ${snap.rawCurrentAverage}")
                appendLine("Raw CHARGE_COUNTER uAh: ${snap.rawChargeCounterUah}")
                appendLine("Raw ENERGY_COUNTER nWh: ${snap.rawEnergyCounterNwh}")
                appendLine("Raw EXTRA_VOLTAGE: ${snap.rawVoltageMv}")
                appendLine("Design capacity: ${Battery.designCapacityMah(this@MainActivity)} mAh")
                appendLine("Health: ${snap.healthLabel}, Technology: ${snap.technology}")
                appendLine("Background health:")
                for ((label, value) in backgroundHealthRowsNow()) {
                    appendLine("$label: $value")
                }
            }
            btn.runSave("Diagnostics copied",
                "Could not copy diagnostics") {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE)
                    as ClipboardManager
                cm.setPrimaryClip(
                    ClipData.newPlainText("MiraVolt diagnostics", text))
                true
            }
        })
    }

    private fun buildAbout(content: LinearLayout) {
        val card = Ui.card(this, pal)
        card.gravity = Gravity.CENTER_HORIZONTAL
        card.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_launcher_foreground)
            setColorFilter(pal.accent)
            layoutParams = LinearLayout.LayoutParams(dp(72), dp(72))
        })
        card.addView(Ui.text(this, "MiraVolt", 26f, pal.text, bold = true, gravity = Gravity.CENTER))
        card.addView(Ui.text(this, appVersionLabel().removePrefix("MiraVolt "), 14f, pal.muted, gravity = Gravity.CENTER))
        card.addView(Ui.spacer(this, 10))
        card.addView(
            Ui.text(
                this,
                "Your battery companion from the Mira family — sibling of MiraHz.\n\n" +
                    "Active & idle drain, charging sessions with scores, health " +
                    "estimates, alerts and a home-screen widget. Fully offline: " +
                    "no internet permission, your data stays on your phone.",
                14f, pal.muted, gravity = Gravity.CENTER
            )
        )
        content.addView(card)
    }


    // ---------- SHIZUKU EXTRAS ----------
    private fun buildShizuku(content: LinearLayout) {
        val status = ShizukuSupport.status(this)
        if (status != ShizukuSupport.Status.GRANTED) {
            val card = Ui.card(this, pal)
            card.addView(Ui.cardTitle(this, pal, "Shizuku not ready"))
            card.addView(Ui.spacer(this, 6))
            card.addView(
                Ui.text(
                    this,
                    "Status: ${ShizukuSupport.statusLabel(status)}. " +
                        "Grant permission from Settings to see system battery extras.",
                    14f, pal.muted
                )
            )
            content.addView(card)
            return
        }
        val loading = Ui.card(this, pal)
        loading.addView(Ui.text(this, "Reading system battery stats…", 15f, pal.muted))
        content.addView(loading)
        ShizukuSupport.loadExtras(this, force = true) { extras ->
            if (screen != Screen.SHIZUKU) return@loadExtras
            content.removeAllViews()
            if (extras == null) {
                val card = Ui.card(this, pal)
                card.addView(Ui.cardTitle(this, pal, "Could not read Shizuku extras"))
                card.addView(Ui.spacer(this, 6))
                card.addView(
                    Ui.text(
                        this,
                        "Shizuku binder may have died. Restart Shizuku and try again.",
                        14f, pal.muted
                    )
                )
                content.addView(card)
                return@loadExtras
            }
            // dumpsys battery fields.
            val batteryCard = Ui.card(this, pal)
            batteryCard.addView(Ui.cardTitle(this, pal, "System battery (dumpsys)"))
            batteryCard.addView(Ui.spacer(this, 6))
            if (extras.batteryFields.isEmpty()) {
                batteryCard.addView(
                    Ui.text(this, "Not available on this device.", 14f, pal.muted)
                )
            } else {
                val labels = mapOf(
                    "Max charging current" to "Max charging current (µA)",
                    "Max charging voltage" to "Max charging voltage (µV)",
                    "Charge counter" to "Charge counter (µAh)",
                    "temperature" to "Temperature (0.1°C)",
                    "voltage" to "Voltage (mV)"
                )
                for ((k, v) in extras.batteryFields) {
                    batteryCard.addView(Ui.labelValue(this, pal, labels[k] ?: k, v))
                }
                if (extras.batteryFields.keys.none { it.contains("cycle", true) }) {
                    batteryCard.addView(
                        Ui.labelValue(this, pal, "Cycle count", "not exposed on this device")
                    )
                }
            }
            content.addView(batteryCard)

            // Times.
            if (extras.times.isNotEmpty()) {
                val timesCard = Ui.card(this, pal)
                timesCard.addView(Ui.cardTitle(this, pal, "Since last charge"))
                timesCard.addView(Ui.spacer(this, 6))
                for ((k, v) in extras.times) {
                    timesCard.addView(Ui.labelValue(this, pal, k, v))
                }
                content.addView(timesCard)
            }

            // Estimated power use.
            val powerCard = Ui.card(this, pal)
            powerCard.addView(
                Ui.text(this, "Estimated power use (mAh)", 18f, pal.text, bold = true)
            )
            powerCard.addView(Ui.spacer(this, 6))
            if (extras.powerUse.isEmpty()) {
                powerCard.addView(
                    Ui.text(
                        this,
                        "Not available on this device yet — Android builds this " +
                            "estimate over a discharge cycle.",
                        14f, pal.muted
                    )
                )
            } else {
                for ((label, mah) in extras.powerUse.take(20)) {
                    val display = appLabel(label)
                    powerCard.addView(
                        Ui.labelValue(this, pal, display, "%.0f mAh".format(mah))
                    )
                }
                powerCard.addView(Ui.spacer(this, 4))
                powerCard.addView(
                    Ui.text(
                        this,
                        "System estimate since last charge, read via Shizuku. " +
                            "Read-only — MiraVolt changes nothing.",
                        12f, pal.muted
                    )
                )
            }
            content.addView(powerCard)
        }
    }

    // ---------- SMART (v0.2) ----------
    private fun predictionCard(
        snap: Snapshot, history: List<Logic.Sample>,
        clickable: Boolean = false
    ): LinearLayout {
        // Home half card taps to Smart (v0.4.33); Smart's own
        // copy stays plain. Rows stacked in both, values wrap.
        val card = if (clickable)
            dashboardCard("Overnight prediction", Screen.SMART)
        else Ui.card(this, pal).also {
            it.addView(Ui.cardTitle(this, pal, "Overnight prediction"))
            it.addView(Ui.spacer(this, 6))
        }
        val idle = SmartLogic.idleEstimate(history)
        val tzOffset = java.util.TimeZone.getDefault()
            .getOffset(System.currentTimeMillis()).toLong()
        val hours = SmartLogic.hoursUntilWake(
            System.currentTimeMillis(), Store.wakeHour(this), Store.wakeMinute(this), tzOffset
        )
        val pred = SmartLogic.predictMorning(snap.level, snap.charging, idle, hours)
        if (pred.morningLevel != null) {
            card.addView(
                Ui.stackedLabelValue(
                    this, pal, "By ${Logic.formatWakeTime(Store.wakeHour(this), Store.wakeMinute(this))} (estimate)",
                    "~${pred.morningLevel}% left"
                )
            )
            card.addView(
                Ui.stackedLabelValue(
                    this, pal, "Idle drain used",
                    "%.1f %%/h • confidence %s".format(idle.perHour ?: 0f, pred.confidence)
                )
            )
        }
        card.addView(Ui.text(this, pred.advice, 14f, pal.muted))
        return card
    }

    private fun morningReportCard(history: List<Logic.Sample>): LinearLayout {
        val card = Ui.card(this, pal)
        card.addView(Ui.cardTitle(this, pal, "Morning report"))
        card.addView(Ui.spacer(this, 6))
        val r = Logic.overnightReport(history, System.currentTimeMillis())
        if (!r.hasData) {
            card.addView(Ui.text(this,
                "No overnight data yet. Keep background monitoring on tonight " +
                    "and check tomorrow morning.", 14f, pal.muted))
            return card
        }
        card.addView(Ui.labelValue(this, pal, "Last night",
            "${fmtTime(r.startMs)} – ${fmtTime(r.endMs)}"))
        card.addView(Ui.labelValue(this, pal, "Used overnight",
            "-${r.usedPercent}%"))
        if (r.chargedPercent > 0) {
            card.addView(Ui.labelValue(this, pal, "Charged overnight",
                "+${r.chargedPercent}%"))
        }
        card.addView(Ui.labelValue(this, pal, "Recorded for",
            Logic.formatDuration(r.observedMs)))
        if (r.observedMs >= 3600000L && r.chargedPercent == 0) {
            val perHour = r.usedPercent * 3600000f / r.observedMs
            card.addView(Ui.labelValue(this, pal, "Overnight drain",
                "%.1f %%/h (est.)".format(perHour)))
        }
        return card
    }


    // ---------- v0.4.1 new features ----------

    /** Current best drain rate %/h for die-by: recent, else today active/idle. */
    private fun currentDrainRate(snap: Snapshot, history: List<Logic.Sample>, now: Long): Float? {
        val recent = Logic.recentRatePerHour(history, now)
        if (recent != null && recent < -0.05f) return -recent
        val drain = Logic.drainStats(
            history.filter { it.t >= Notify.startOfToday() },
            capacityForEstimates()
        )
        val byState = if (snap.screenOn) drain.activePerHour else
            drain.idlePerHour ?: Logic.idleDrainEstimate24h(
                history, now, capacityForEstimates())
        return byState ?: Logic.instantDrainPerHour(
            snap.currentMa, capacityForEstimates())
    }

    private fun dieByCard(
        snap: Snapshot, history: List<Logic.Sample>, now: Long
    ): LinearLayout {
        val card = dashboardCard("Die-by", Screen.HISTORY)
        if (snap.charging) {
            card.addView(Ui.text(this,
                "Charging — die-by estimate returns when you unplug.",
                14f, pal.muted))
            return card
        }
        val rate = currentDrainRate(snap, history, now)
        val dieBy = Logic.dieByMs(now, snap.level, rate, snap.charging)
        if (dieBy == null) {
            card.addView(Ui.text(this, "Measuring", 30f, pal.text, bold = true))
            card.addView(Ui.text(this,
                "Not enough drain data yet to predict the empty time.",
                13f, pal.muted))
            return card
        }
        val dayLabel = if (dieBy - now >= 24 * 3600 * 1000L)
            SimpleDateFormat("EEE ", Locale.US).format(Date(dieBy)) else ""
        card.addView(Ui.text(this,
            dayLabel + SimpleDateFormat("h:mm a", Locale.US).format(Date(dieBy)),
            30f, pal.text, bold = true))
        card.addView(Ui.text(this,
            "Predicted empty time at the current drain " +
                "(${"%.1f".format(rate)}%/h, est.). " +
                "Heavier use brings it earlier.",
            13f, pal.muted))
        return card
    }

    private fun heatmapCard(history: List<Logic.Sample>): LinearLayout {
        val card = Ui.card(this, pal)
        card.clipChildren = false
        card.clipToPadding = false
        card.addView(Ui.cardTitle(this, pal, "Calendar heatmap"))
        card.addView(Ui.spacer(this, 6))
        val cal = Calendar.getInstance().apply {
            add(Calendar.MONTH, heatMonthOffset)
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        val monthStart = cal.timeInMillis
        val daysInMonth = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
        // Monday-first offset: Calendar SUNDAY=1 .. SATURDAY=7.
        val offset = (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7
        val tz = java.util.TimeZone.getDefault().getOffset(monthStart).toLong()
        val days = Logic.heatmapDays(history, monthStart, daysInMonth, tz)
        val todayDay = if (heatMonthOffset == 0)
            Calendar.getInstance().get(Calendar.DAY_OF_MONTH) else -1
        // Month switcher, segmented style.
        val nav = Ui.row(this).apply {
            background = Ui.segmentedTrack(this@MainActivity, pal)
            val p = dp(4); setPadding(p, p, p, p)
        }
        fun navBtn(label: String, selected: Boolean, onClick: () -> Unit) =
            Button(this).apply {
                text = label; isAllCaps = false; textSize = 14f
                typeface = Fonts.body(this@MainActivity, true)
                stateListAnimator = null; minHeight = dp(48)
                background = Ui.segmentedItem(this@MainActivity, pal, selected)
                setTextColor(if (selected) pal.onAccent else pal.text)
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                setOnClickListener { onClick() }
            }
        nav.addView(navBtn("‹ Prev", false) {
            heatMonthOffset--; show(Screen.HISTORY, keepScroll = true)
        })
        nav.addView(Ui.text(this,
            SimpleDateFormat("MMMM yyyy", Locale.US).format(Date(monthStart)),
            15f, pal.text, bold = true, gravity = Gravity.CENTER).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1.6f)
        })
        nav.addView(navBtn("Next ›", false) {
            if (heatMonthOffset < 0) {
                heatMonthOffset++; show(Screen.HISTORY, keepScroll = true)
            }
        })
        card.addView(nav)
        card.addView(Ui.spacer(this, 8))
        if (days.none { it.hasData }) {
            card.addView(Ui.text(this,
                "No history this month yet — the calendar fills in as " +
                    "MiraVolt records samples.", 14f, pal.muted))
        }
        card.addView(HeatmapView(this, pal, days, offset, todayDay) { day ->
            val dateLabel = SimpleDateFormat("EEE, d MMM yyyy", Locale.US)
                .format(Date(monthStart + (day.dayOfMonth - 1) * 86400000L))
            infoSheet(dateLabel,
                if (!day.hasData) "No samples recorded this day."
                else "Used ${day.usedPercent}% • Charged ${day.chargedPercent}%\n" +
                    "Screen time ${Logic.formatDuration(day.screenOnMs)} " +
                    "(from recorded samples, est.)")
        })
        card.addView(Ui.spacer(this, 6))
        card.addView(Ui.text(this,
            "Red = drain-heavy day, green = charge-heavy, accent colour = mixed. " +
                "Darker = more movement. Tap a day for detail.",
            12f, pal.muted))
        return card
    }

    private fun chargerCompareCard(
        chargers: List<SmartLogic.ChargerProfile>,
        sessions: List<Logic.Session>
    ): LinearLayout {
        val card = Ui.card(this, pal)
        card.addView(Ui.cardTitle(this, pal, "Charger compare"))
        card.addView(Ui.spacer(this, 6))
        if (chargers.size < 2) {
            card.addView(Ui.text(this,
                "Compare unlocks with two recognised chargers. Plug in " +
                    "another charger and MiraVolt will graph both speed " +
                    "curves here.", 14f, pal.muted))
            return card
        }
        val sorted = chargers.sortedByDescending { it.lastSeen }
        if (compareChargerA == null || sorted.none { it.id == compareChargerA })
            compareChargerA = sorted[0].id
        if (compareChargerB == null || sorted.none { it.id == compareChargerB } ||
            compareChargerB == compareChargerA)
            compareChargerB = sorted.first { it.id != compareChargerA }.id
        val a = sorted.first { it.id == compareChargerA }
        val b = sorted.first { it.id == compareChargerB }
        card.addView(choiceRow("Charger A", a.name) {
            pick("Charger A", sorted.map { it.name },
                sorted.indexOf(a)) { i ->
                compareChargerA = sorted[i].id
                if (compareChargerB == compareChargerA)
                    compareChargerB = sorted.first { it.id != compareChargerA }.id
                show(Screen.SMART, keepScroll = true)
            }
        })
        card.addView(choiceRow("Charger B", b.name) {
            pick("Charger B", sorted.map { it.name },
                sorted.indexOf(b)) { i ->
                compareChargerB = sorted[i].id
                if (compareChargerA == compareChargerB)
                    compareChargerA = sorted.first { it.id != compareChargerB }.id
                show(Screen.SMART, keepScroll = true)
            }
        })
        val curveA = Logic.chargerCurve(sessions.filter { it.chargerId == a.id })
        val curveB = Logic.chargerCurve(sessions.filter { it.chargerId == b.id })
        if (curveA.sessions == 0 || curveB.sessions == 0) {
            card.addView(Ui.text(this,
                "Not enough finished sessions for both chargers yet — " +
                    "the graph appears after each has charged once.",
                14f, pal.muted))
            return card
        }
        val colorA = Ui.accentText(pal, pal.card)
        val colorB = pal.warn
        card.addView(ChargerCompareView(this, pal, curveA, curveB, colorA, colorB))
        // Legend: colour dot + name + avg speed (never colour alone).
        fun legend(name: String, color: Int, curve: Logic.ChargerCurve) {
            val row = Ui.row(this)
            row.addView(View(this).apply {
                background = Ui.rounded(color, 999f, this@MainActivity)
                layoutParams = LinearLayout.LayoutParams(dp(12), dp(12)).apply {
                    rightMargin = dp(8)
                }
            })
            row.addView(Ui.text(this,
                "$name — " + (curve.avgSpeedPerHour?.let {
                    "%.1f %%/h avg".format(it)
                } ?: "learning") +
                    ", peak ${"%.1f".format(curve.peakWatts)} W, " +
                    "${curve.sessions} sessions (est.)",
                13f, pal.text))
            card.addView(row)
        }
        legend(a.name, colorA, curveA)
        legend(b.name, colorB, curveB)
        val sa = curveA.avgSpeedPerHour; val sb = curveB.avgSpeedPerHour
        if (sa != null && sb != null && sa > 0f && sb > 0f) {
            val faster = if (sa >= sb) a.name else b.name
            val pct = (kotlin.math.abs(sa - sb) /
                minOf(sa, sb) * 100f)
            card.addView(Ui.spacer(this, 6))
            card.addView(Ui.text(this,
                if (pct < 5f) "Both chargers are about equally fast (est.)."
                else "$faster is about ${"%.0f".format(pct)}% faster " +
                    "on average (est. from recorded sessions).",
                14f, pal.text, bold = true))
        }
        return card
    }

    private fun buildPassport(content: LinearLayout) {
        val design = Battery.designCapacityMah(this)
        val sessions = Store.loadSessions(this)
        val healthEst = Logic.healthEstimate(
            sessions, design, Store.loadHistory(this))
        val estimated = healthEst.estimatedMah
        val healthPct = if (estimated != null && design > 0)
            Logic.healthPercent(estimated, design) else null
        val totalCharged = Store.prefs(this).getFloat("total_charged_mah", 0f)
        val cycles = if (design > 0 && totalCharged > 0f)
            Logic.cycleCount(totalCharged, design) else null
        val replacedOn = Store.batteryReplacedOn(this)
        val replacedLabel = if (replacedOn > 0)
            SimpleDateFormat("d MMM yyyy", Locale.US).format(Date(replacedOn))
            else ""
        val ageDays = if (replacedOn > 0)
            (System.currentTimeMillis() - replacedOn) / 86400000L else null
        val dateLabel = SimpleDateFormat("d MMM yyyy", Locale.US)
            .format(Date())
        val snapP = Battery.snapshot(this)
        val realCycles = Logic.resolveCycles(snapP.cycleCount,
            snapP.shizukuCycleCount, cycles)
        val rangeText = Logic.healthRangeText(healthEst, design)
            ?: Logic.healthRangeText(healthEst.points, design)
        val trendText = Logic.healthTrendText(healthEst.points, design)
        val ageEstText = Logic.batteryAgeEstimateText(
            realCycles.text.toFloatOrNull(), healthPct)
        val months80P = Logic.monthsTo80Health(healthPct,
            healthEst.points, design, realCycles.text.toFloatOrNull())
        val calibLastP = Store.calibrationLastMs(this)
        val passportExtra = listOfNotNull(
            "Confidence: ${healthEst.confidenceLabel} (estimated)",
            "Sources: ${healthEst.sourcesText}",
            healthEst.voltageCheckLabel,
            rangeText?.let { "Health range: $it" },
            trendText?.let { "Health trend: $it" },
            "Design capacity source: ${Battery.designCapacitySource(this)}",
            "Charge cycles: ${realCycles.text} (${realCycles.source})",
            ageEstText?.let { "Battery age: $it" },
            months80P?.let { Logic.months80Text(it) },
            "Calibration: " + if (calibLastP > 0)
                SimpleDateFormat("d MMM yyyy", Locale.US).format(Date(calibLastP))
            else "not recorded"
        )
        val passport = Logic.passportText(
            healthPct, estimated, design, cycles,
            replacedLabel, ageDays, dateLabel, passportExtra
        )

        val card = Ui.card(this, pal)
        card.gravity = Gravity.CENTER_HORIZONTAL
        card.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_launcher_foreground)
            setColorFilter(pal.accent)
            layoutParams = LinearLayout.LayoutParams(dp(64), dp(64))
        })
        card.addView(Ui.text(this, "Battery Passport", 24f, pal.text,
            bold = true, gravity = Gravity.CENTER))
        card.addView(Ui.text(this, "Issued $dateLabel • ${appVersionLabel()}",
            13f, pal.muted, gravity = Gravity.CENTER, mono = true))
        card.addView(Ui.spacer(this, 12))
        card.addView(Ui.text(this, Logic.passportGrade(healthPct), 64f,
            Ui.accentText(pal, pal.card),
            bold = true, gravity = Gravity.CENTER))
        card.addView(Ui.text(this, "GRADE", 11f, pal.muted,
            bold = true, gravity = Gravity.CENTER, mono = true).apply {
            letterSpacing = 0.08f
        })
        card.addView(Ui.spacer(this, 12))
        card.addView(Ui.labelValue(this, pal, "Health",
            healthPct?.let { "%.0f%% (estimated)".format(it) }
                ?: "Learning"))
        card.addView(Ui.labelValue(this, pal, "Capacity",
            (estimated?.let { "%.0f mAh (estimated)".format(it) }
                ?: "Unknown") +
                if (design > 0) " of $design mAh design" else ""))
        card.addView(Ui.labelValue(this, pal, "Design capacity",
            if (design > 0) "$design mAh" else "Not set"))
        card.addView(Ui.labelValue(this, pal, "Cycles",
            cycles?.let { "%.1f (tracked estimate)".format(it) }
                ?: "Unknown"))
        card.addView(Ui.labelValue(this, pal, "Battery replaced",
            replacedLabel.ifEmpty { "Not set" }))
        if (ageDays != null && ageDays >= 0) {
            card.addView(Ui.labelValue(this, pal, "Battery age",
                "$ageDays days"))
        }
        card.addView(Ui.labelValue(this, pal, "Confidence",
            "${healthEst.confidenceLabel} (estimated)"))
        card.addView(Ui.labelValue(this, pal, "Sources",
            healthEst.sourcesText))
        card.addView(Ui.labelValue(this, pal, "Voltage check",
            healthEst.voltageCheckLabel.removePrefix("Voltage check ")))
        card.addView(Ui.labelValue(this, pal, "Sessions measured",
            "${healthEst.validSessions}"))
        rangeText?.let { card.addView(Ui.labelValue(this, pal, "Health range", it)) }
        trendText?.let { card.addView(Ui.labelValue(this, pal, "Health trend", it)) }
        card.addView(Ui.labelValue(this, pal, "Design source",
            Battery.designCapacitySource(this)))
        card.addView(Ui.labelValue(this, pal, "Charge cycles",
            "${realCycles.text} (${realCycles.source})"))
        ageEstText?.let { card.addView(Ui.labelValue(this, pal, "Battery age", it)) }
        months80P?.let { card.addView(Ui.labelValue(this, pal, "80% health",
            "In about %.0f months (est.)".format(it))) }
        card.addView(Ui.labelValue(this, pal, "Calibration",
            if (calibLastP > 0)
                SimpleDateFormat("d MMM yyyy", Locale.US).format(Date(calibLastP))
            else "Not recorded"))
        card.addView(Ui.spacer(this, 8))
        card.addView(Ui.text(this,
            "Health certificate from MiraVolt on-device history. " +
                "Estimates are labelled; not a lab measurement.",
            12f, pal.muted, gravity = Gravity.CENTER))
        content.addView(card)

        content.addView(actionButton("Share passport") { btn ->
            if (!btn.beginWorking()) return@actionButton
            try {
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT,
                        "MiraVolt Battery Passport")
                    putExtra(Intent.EXTRA_TEXT, passport)
                }
                pendingReturnButton = btn
                pendingReturnMsg = "Passport ready to share"
                skipResumeRebuild = true
                startActivity(Intent.createChooser(
                    intent, "Share battery passport"))
            } catch (_: Exception) {
                pendingReturnButton = null; pendingReturnMsg = null
                skipResumeRebuild = false
                btn.finish(false) {
                    toast("No app available to share the passport",
                        PillKind.ERROR)
                }
            }
        })
        content.addView(actionButton("Export passport (PDF)") { btn ->
            exportFile(REQ_EXPORT_PDF, btn)
        })
        content.addView(actionButton("Copy passport") { btn ->
            btn.runSave("Passport copied", "Could not copy passport") {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE)
                    as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText(
                    "MiraVolt Battery Passport", passport))
                true
            }
        })
    }

    private fun buildSmart(content: LinearLayout) {
        val snap = Battery.snapshot(this)
        lastLiveCharging = snap.charging
        val history = Store.loadHistory(this)
        val sessions = Store.loadSessions(this)

        // 2. Overnight prediction + wake hour.
        content.addView(predictionCard(snap, history))
        content.addView(morningReportCard(history))
        val wakeCard = Ui.card(this, pal)
        wakeCard.addView(
            choiceRow(
                "Wake-up time",
                Logic.formatWakeTime(Store.wakeHour(this), Store.wakeMinute(this))
            ) {
                ClockPicker.show(
                    this, pal, Store.wakeHour(this), Store.wakeMinute(this)
                ) { h, m ->
                    Store.put(this, "wake_hour", h)
                    Store.put(this, "wake_minute", m)
                    show(Screen.SMART, keepScroll = true)
                    toast("Wake-up time saved: " +
                        Logic.formatWakeTime(h, m),
                        PillKind.SUCCESS, "View") {
                        show(Screen.SMART, keepScroll = true)
                    }
                }
            }
        )
        content.addView(wakeCard)

        // 1. Charger pehchan.
        sectionTitle(content, "Chargers")
        val chargers = Store.loadChargers(this)
        if (chargers.isEmpty()) {
            val card = Ui.card(this, pal)
            card.addView(
                Ui.text(
                    this,
                    "No charger recognised yet. Plug in a charger — MiraVolt " +
                        "learns its fingerprint (plug type, voltage, power) and " +
                        "tracks its speed, heat and rating. Tap a charger to name " +
                        "it, for example Home or Power bank.",
                    14f, pal.muted
                )
            )
            content.addView(card)
        } else {
            for (charger in chargers.sortedByDescending { it.lastSeen }) {
                val stats = SmartLogic.chargerStats(charger, sessions)
                val card = Ui.card(this, pal)
                val head = Ui.row(this)
                head.minimumHeight = dp(48)
                val title = Ui.text(this, charger.name, 16f, pal.text, bold = true)
                title.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                head.addView(title)
                head.addView(
                    Ui.text(
                        this,
                        stats.rating?.let { "$it/100 ${stats.ratingLabel}" } ?: stats.ratingLabel,
                        14f, Ui.accentText(pal, pal.card), bold = true
                    )
                )
                card.addView(head)
                card.addView(
                    Ui.labelValue(
                        this, pal, "Fingerprint",
                        "${pluggedName(charger.plugged)} • ~${"%.1f".format(charger.typicalVoltageMv / 1000f)} V • peak ${"%.1f".format(stats.peakWatts)} W"
                    )
                )
                card.addView(Ui.labelValue(this, pal, "Sessions", "${stats.sessions}"))
                card.addView(
                    Ui.labelValue(
                        this, pal, "Avg speed",
                        stats.avgSpeedPerHour?.let { "%.1f %%/h".format(it) } ?: "learning…"
                    )
                )
                card.addView(Ui.labelValue(this, pal, "Charge heat",
                    Logic.chargerHeatLabel(stats.avgPeakTempC)))
                card.addView(
                    Ui.labelValue(
                        this, pal, "Avg peak temp",
                        stats.avgPeakTempC?.let { "%.1f°C".format(it) } ?: "—"
                    )
                )
                if (charger.cableVerdict.isNotEmpty()) {
                    card.addView(
                        Ui.labelValue(this, pal, "Cable test", charger.cableVerdict)
                    )
                }
                if (stats.flag.isNotEmpty()) {
                    card.addView(Ui.text(this, stats.flag, 14f,
                    Ui.accentText(pal, pal.card), bold = true))
                }
                card.addView(Ui.spacer(this, 6))
                card.addView(actionButton("Rename ${charger.name}") {
                    renameCharger(charger)
                })
                content.addView(card)
            }
        }

        content.addView(chargerCompareCard(chargers, sessions))

        // 6. Cable quality test.
        sectionTitle(content, "Cable test")
        val cableCard = Ui.card(this, pal)
        if (snap.charging) {
            val verdict = SmartLogic.cableVerdict(Engine.cableSamples(this))
            cableCard.addView(
                Ui.text(this, "Testing current cable… ${verdict.label}", 16f, pal.text, bold = true)
            )
            liveBigText(cableCard, bigWattsText(snap) + " now", 24f) {
                bigWattsText(it) + " now"
            }
            cableCard.addView(Ui.spacer(this, 6))
            for (reason in verdict.reasons) {
                cableCard.addView(Ui.text(this, "• $reason", 14f, pal.muted))
            }
            cableCard.addView(Ui.spacer(this, 4))
            cableCard.addView(
                Ui.text(
                    this,
                    "Verdict sharpens over the first minutes and is saved to " +
                        "this charger's profile when you unplug.",
                    13f, pal.muted
                )
            )
        } else {
            val p = Store.prefs(this)
            val lastVerdict = p.getString("last_cable_verdict", "") ?: ""
            if (lastVerdict.isEmpty() || lastVerdict == "Unknown") {
                cableCard.addView(
                    Ui.text(
                        this,
                        "Plug in a charger and MiraVolt checks the cable: " +
                            "power, current stability and voltage sag. " +
                            "Verdict: Fast, Normal or Slow — with reasons.",
                        14f, pal.muted
                    )
                )
            } else {
                cableCard.addView(
                    Ui.text(
                        this,
                        "Last test (${p.getString("last_cable_charger", "charger")}): $lastVerdict",
                        16f, pal.text, bold = true
                    )
                )
                cableCard.addView(Ui.spacer(this, 6))
                cableCard.addView(
                    Ui.text(this, p.getString("last_cable_note", "") ?: "", 14f, pal.muted)
                )
            }
        }
        content.addView(cableCard)

        // 5. Charge habit streak.
        sectionTitle(content, "Charge streak")
        val streakCard = Ui.card(this, pal)
        val today = java.time.LocalDate.now().toEpochDay()
        val days = Store.streakDays(this)
        val current = SmartLogic.currentStreak(days, today)
        val best = SmartLogic.bestStreak(days)
        val target = Store.streakTarget(this)
        streakCard.addView(
            Ui.text(this, "$current day streak  •  best $best", 17f, pal.text, bold = true)
        )
        streakCard.addView(Ui.spacer(this, 6))
        streakCard.addView(
            Ui.text(
                this,
                "Unplug between ${target - 5}–${target + 5}% once a day to keep " +
                    "the streak. Gentler on the battery than always hitting 100%.",
                14f, pal.muted
            )
        )
        streakCard.addView(Ui.spacer(this, 4))
        streakCard.addView(
            choiceRow("Target", "$target%") {
                val opts = listOf(80, 85, 90)
                pick("Streak target", opts.map { "$it%" },
                    opts.indexOf(Store.streakTarget(this)).coerceAtLeast(0)) { i ->
                    Store.put(this, "streak_target", opts[i])
                }
            }
        )
        streakCard.addView(
            switchRow(
                "Streak notification", "Gentle note when the streak grows",
                Store.streakNotif(this)
            ) { v ->
                Store.put(this, "streak_notif", v)
                if (v) requestNotificationPermission()
            }
        )
        content.addView(streakCard)

        // 4. MiraHz Hz drain test.
        sectionTitle(content, "Refresh rate test (60 vs 120 Hz)")
        val hzCard = Ui.card(this, pal)
        val currentHz = currentRefreshHz()
        fun hzText() = currentRefreshHz()?.let { "${"%.0f".format(it)} Hz" }
            ?: "not reported"
        liveLabelValue(hzCard, "Refresh rate now", hzText()) { hzText() }
        val segments = Store.loadHzSegments(this)
        val compare = SmartLogic.compareHz(segments)
        if (compare.lowPerHour != null && compare.lowHz != null) {
            hzCard.addView(
                Ui.labelValue(
                    this, pal, "${compare.lowHz} Hz drain",
                    "%.1f %%/h".format(compare.lowPerHour)
                )
            )
        }
        if (compare.highPerHour != null && compare.highHz != null) {
            hzCard.addView(
                Ui.labelValue(
                    this, pal, "${compare.highHz} Hz drain",
                    "%.1f %%/h".format(compare.highPerHour)
                )
            )
        }
        hzCard.addView(Ui.spacer(this, 4))
        hzCard.addView(Ui.text(this, compare.verdict, 14f, pal.muted))
        hzCard.addView(Ui.spacer(this, 8))
        val p = Store.prefs(this)
        val testStart = p.getLong("hz_test_active_start", 0)
        if (testStart == 0L) {
            hzCard.addView(actionButton("Start test at current rate") { btn ->
                btn.runSave(
                    "Test started at ${currentHz?.let {
                        SmartLogic.hzBucket(it) } ?: 0} Hz — use phone normally",
                    when {
                        snap.charging ->
                            "Unplug first — test measures drain, not charging"
                        else ->
                            "Refresh rate not reported on this device"
                    },
                    after = { ok ->
                        if (ok) show(Screen.SMART, keepScroll = true)
                    }) {
                    if (snap.charging || currentHz == null) false
                    else {
                        p.edit()
                            .putLong("hz_test_active_start",
                                System.currentTimeMillis())
                            .putInt("hz_test_active_level", snap.level)
                            .putInt("hz_test_active_hz",
                                SmartLogic.hzBucket(currentHz))
                            .apply()
                        true
                    }
                }
            })
        } else {
            val mins = (System.currentTimeMillis() - testStart) / 60000
            hzCard.addView(
                Ui.text(
                    this,
                    "Test running: ${p.getInt("hz_test_active_hz", 60)} Hz, " +
                        "started at ${p.getInt("hz_test_active_level", snap.level)}%, " +
                        "$mins min so far. 30+ min gives a fair reading.",
                    14f, pal.text
                )
            )
            hzCard.addView(Ui.spacer(this, 8))
            hzCard.addView(actionButton("Stop test & save") { btn ->
                val segment = SmartLogic.HzSegment(
                    start = testStart, end = System.currentTimeMillis(),
                    startLevel = p.getInt("hz_test_active_level", snap.level),
                    endLevel = snap.level,
                    refreshHz = p.getInt("hz_test_active_hz", 60)
                )
                btn.runSave(
                    "Saved: ${segment.refreshHz} Hz at " +
                        "${"%.1f".format(segment.perHour ?: 0.0)}%/h",
                    "Too short or no drop yet — segment not saved. Try 30+ min.",
                    after = { show(Screen.SMART, keepScroll = true) }) {
                    p.edit().remove("hz_test_active_start")
                        .remove("hz_test_active_level")
                        .remove("hz_test_active_hz").apply()
                    if (segment.perHour == null) false
                    else {
                        val all = Store.loadHzSegments(this)
                        all.add(segment)
                        Store.saveHzSegments(this, all)
                        true
                    }
                }
            })
            hzCard.addView(actionButton("Cancel test",
                destructive = true) { btn ->
                btn.runSave("Test cancelled", destructive = true,
                    after = { show(Screen.SMART, keepScroll = true) }) {
                    p.edit().remove("hz_test_active_start")
                        .remove("hz_test_active_level")
                        .remove("hz_test_active_hz").apply()
                    true
                }
            })
        }
        hzCard.addView(
            Ui.text(
                this,
                "Read-only: MiraVolt only reads the rate. Change it in MiraHz.",
                12f, pal.muted
            )
        )
        content.addView(hzCard)

        // 3. Vampire app hunter.
        sectionTitle(content, "Background drain")
        buildVampire(content)

        // Usage screen link (moved from dock).
        val usageCard = Ui.card(this, pal)
        usageCard.addView(actionButton("App usage today") { show(Screen.USAGE) })
        content.addView(usageCard)
    }

    private fun pluggedName(plugged: Int): String = when (plugged) {
        android.os.BatteryManager.BATTERY_PLUGGED_AC -> "AC adapter"
        android.os.BatteryManager.BATTERY_PLUGGED_USB -> "USB"
        android.os.BatteryManager.BATTERY_PLUGGED_WIRELESS -> "Wireless"
        android.os.BatteryManager.BATTERY_PLUGGED_DOCK -> "Dock"
        else -> "Plugged in"
    }

    private fun renameCharger(charger: SmartLogic.ChargerProfile) {
        val input = EditText(this).apply {
            setText(charger.name)
            hint = "e.g. Home, Power bank, Office"
            setTextColor(pal.text); setHintTextColor(pal.muted)
            background = Ui.inputBg(this@MainActivity, pal)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setSelection(text.length)
        }
        sheetWithMorph(
            "Name this charger", "", dialogInput(input),
            "Save charger name"
        ) { btn, dialog ->
            val name = input.text.toString().trim()
            if (name.isEmpty()) {
                input.error = "Enter a name"
                btn.shakeError()
                PillToast.showIn(
                    dialog.window?.decorView as android.view.ViewGroup,
                    pal, "Enter a charger name", PillKind.ERROR)
            } else {
                btn.runSave("Charger named $name",
                    after = { ok ->
                        if (ok) {
                            dialog.dismiss()
                            show(Screen.SMART, keepScroll = true)
                        }
                    }) {
                    Store.upsertCharger(
                        this, charger.copy(name = name.take(40)))
                    true
                }
            }
        }
    }

    private fun currentRefreshHz(): Float? = try {
        val display = if (Build.VERSION.SDK_INT >= 30) display
        else @Suppress("DEPRECATION") windowManager.defaultDisplay
        display?.refreshRate?.takeIf { it > 0f }
    } catch (_: Exception) {
        null
    }

    private fun buildVampire(content: LinearLayout) {
        if (!hasUsageAccess()) {
            val card = Ui.card(this, pal)
            card.addView(
                Ui.text(
                    this,
                    "Background drain check needs Usage Access to spot apps active in " +
                        "the background. Nothing leaves your phone.",
                    14f, pal.muted
                )
            )
            card.addView(Ui.spacer(this, 8))
            card.addView(actionButton("Open Usage Access settings") {
                try {
                    startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                } catch (_: Exception) {
                    toast("Could not open settings on this device", PillKind.ERROR)
                }
            })
            content.addView(card)
            return
        }
        // Bucket the 24h window to the hour so the 60s cache can hit.
        val begin = (System.currentTimeMillis() - 24L * 3600 * 1000) /
            3600000L * 3600000L
        val stats = queryUsageCached(begin)
        val fgTotals = usageTotals(begin)
        val activities = stats
            .filter { it.packageName != packageName }
            .groupBy { it.packageName }
            .map { (pkg, list) ->
                SmartLogic.AppActivity(
                    pkg = pkg,
                    // Events union per app; bucket sums double-count.
                    foregroundMs = fgTotals.perAppMs[pkg] ?: 0L,
                    visibleMs = if (Build.VERSION.SDK_INT >= 29)
                        list.maxOf { it.totalTimeVisible } else 0L,
                    foregroundServiceMs =
                        list.maxOf { it.totalTimeForegroundServiceUsed }
                )
            }
        val vampires = SmartLogic.rankVampires(activities)
        val card = Ui.card(this, pal)
        if (vampires.isEmpty()) {
            card.addView(
                Ui.text(
                    this,
                    "No heavy background apps found in the last 24 hours. " +
                        "Either apps are behaving, or Android is not reporting " +
                        "background activity on this device yet.",
                    14f, pal.muted
                )
            )
        } else {
            card.addView(
                Ui.text(this, "Background activity, last 24h (estimate)", 15f, pal.text, bold = true)
            )
            card.addView(Ui.spacer(this, 6))
            for (v in vampires) {
                val row = Ui.row(this)
                row.minimumHeight = dp(56)
                row.setPadding(0, dp(6), 0, dp(6))
                row.addView(appIconView(v.pkg))
                val texts = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), 0, 0, 0)
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                }
                texts.addView(Ui.text(this, appLabel(v.pkg), 15f, pal.text, bold = true).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                texts.addView(Ui.text(
                    this,
                    "${Logic.formatDuration(v.backgroundMs)} background • " +
                        "score ${v.score.toInt()}",
                    13f, pal.muted
                ))
                row.addView(texts)
                card.addView(row)
            }
            card.addView(Ui.spacer(this, 4))
            card.addView(
                Ui.text(
                    this,
                    "Estimate from background service + visible time, not an " +
                        "exact mAh split. High score + you rarely open the app " +
                        "= check its battery settings.",
                    13f, pal.muted
                )
            )
        }
        content.addView(card)

        // Shizuku mAh split when granted (read-only extras).
        if (ShizukuSupport.status(this) == ShizukuSupport.Status.GRANTED) {
            val shizukuCard = Ui.card(this, pal)
            shizukuCard.addView(
                Ui.text(this, "System power use via Shizuku (mAh)…", 15f, pal.muted)
            )
            content.addView(shizukuCard)
            ShizukuSupport.loadExtras(this) { extras ->
                if (screen != Screen.SMART) return@loadExtras
                shizukuCard.removeAllViews()
                val power = extras?.powerUse?.filter { it.first.contains('.') }
                    ?.take(10) ?: emptyList()
                shizukuCard.addView(
                    Ui.text(this, "System power use via Shizuku", 15f, pal.text, bold = true)
                )
                shizukuCard.addView(Ui.spacer(this, 6))
                if (power.isEmpty()) {
                    shizukuCard.addView(
                        Ui.text(
                            this,
                            "No per-app mAh estimate from Android yet — it builds " +
                                "over a discharge cycle.",
                            14f, pal.muted
                        )
                    )
                } else {
                    for ((pkg, mah) in power) {
                        val label = appLabel(pkg)
                        shizukuCard.addView(
                            Ui.labelValue(this, pal, label, "%.0f mAh (est.)".format(mah))
                        )
                    }
                }
            }
        }
    }

    /** One-page PDF battery report (title in the chosen accent). */
    private fun writeReportPdf(out: java.io.OutputStream) {
        val doc = android.graphics.pdf.PdfDocument()
        val page = doc.startPage(
            android.graphics.pdf.PdfDocument.PageInfo.Builder(595, 842, 1).create()
        )
        val canvas = page.canvas
        val titlePaint = android.graphics.Paint().apply {
            textSize = 26f; color = Logic.accentTextOn(
                pal.accent, 0xFFFFFFFF.toInt(), 0xFF1B1B1B.toInt())
            typeface = Fonts.body(this@MainActivity, true)
        }
        val bodyPaint = android.graphics.Paint().apply {
            textSize = 13f; color = 0xFF1B1B1B.toInt()
            typeface = Fonts.body(this@MainActivity, false)
        }
        val mutedPaint = android.graphics.Paint().apply {
            textSize = 11f; color = 0xFF5A5A5A.toInt()
            typeface = Fonts.mono(this@MainActivity, false)
        }
        canvas.drawText("MiraVolt battery report", 48f, 72f, titlePaint)
        canvas.drawText(
            SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault())
                .format(Date()),
            48f, 94f, mutedPaint
        )
        var y = 132f
        val design = Battery.designCapacityMah(this)
        val healthEst = Logic.healthEstimate(
            Store.loadSessions(this), design, Store.loadHistory(this))
        val passport = Logic.passportText(
            if (healthEst.estimatedMah != null && design > 0)
                Logic.healthPercent(healthEst.estimatedMah, design) else null,
            healthEst.estimatedMah, design,
            Store.prefs(this).getFloat("total_charged_mah", 0f)
                .takeIf { it > 0f && design > 0 }
                ?.let { Logic.cycleCount(it, design) },
            Store.batteryReplacedOn(this).takeIf { it > 0 }?.let {
                SimpleDateFormat("d MMM yyyy", Locale.US).format(Date(it))
            } ?: "",
            Store.batteryReplacedOn(this).takeIf { it > 0 }?.let {
                (System.currentTimeMillis() - it) / 86400000L
            },
            SimpleDateFormat("d MMM yyyy", Locale.US).format(Date())
        )
        for (line in reportTextNow().lines() + "" + passport.lines()) {
            if (y > 790f) break
            canvas.drawText(line.take(92), 48f, y, bodyPaint)
            y += 22f
        }
        doc.finishPage(page)
        doc.writeTo(out)
        doc.close()
    }

    // ---------- SAF export/import ----------
    // Save animation (v0.4.39): the button morphs to a working
    // circle, the system picker opens, cancel returns it to
    // idle with no tick and no "saved" claim, and the tick/X
    // shows only after the real file write/restore result.
    private fun exportFile(request: Int, btn: MorphSaveButton? = null) {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = when (request) {
                REQ_EXPORT_CSV -> "text/csv"
                REQ_EXPORT_PDF -> "application/pdf"
                else -> "application/json"
            }
            putExtra(
                Intent.EXTRA_TITLE,
                when (request) {
                    REQ_EXPORT_CSV -> "miravolt-export.csv"
                    REQ_EXPORT_PDF -> "miravolt-report.pdf"
                    else -> "miravolt-backup.json"
                }
            )
        }
        launchSaf(intent, request, btn)
    }

    private fun importFile(btn: MorphSaveButton? = null) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        launchSaf(intent, REQ_IMPORT, btn)
    }

    private fun launchSaf(
        intent: Intent, request: Int, btn: MorphSaveButton?
    ) {
        if (btn != null && !btn.beginWorking()) return
        pendingSafButton = btn
        pendingSafRequest = request
        try {
            startActivityForResult(intent, request)
        } catch (_: Exception) {
            pendingSafButton = null; pendingSafRequest = 0
            if (btn != null) btn.finish(false) {
                toast("No file picker available on this device",
                    PillKind.ERROR)
            } else toast("No file picker available on this device",
                PillKind.ERROR)
        }
    }

    /** SAF/share result landing: morph tick/X on the kept
     *  button, or pill toast alone after rotation. */
    private fun safDone(ok: Boolean, msg: String, after: () -> Unit) {
        val btn = pendingSafButton
        pendingSafButton = null; pendingSafRequest = 0
        runOnUiThread {
            if (isFinishing) return@runOnUiThread
            if (btn != null) {
                btn.finish(ok) {
                    if (isFinishing) return@finish
                    after()
                    toast(msg,
                        if (ok) PillKind.SUCCESS else PillKind.ERROR,
                        if (ok) "View" else null) {
                        show(screen, keepScroll = true)
                    }
                }
            } else {
                after()
                toast(msg,
                    if (ok) PillKind.SUCCESS else PillKind.ERROR,
                    if (ok) "View" else null) {
                    show(screen, keepScroll = true)
                }
            }
        }
    }

    @Deprecated("SAF result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode !in intArrayOf(
                REQ_EXPORT_JSON, REQ_EXPORT_CSV, REQ_IMPORT,
                REQ_EXPORT_PDF)) return
        // Keep the morph button on screen through onResume so
        // its tick/X is seen; finish callbacks rebuild after.
        skipResumeRebuild = true
        val uri: Uri? = data?.data
        if (resultCode != RESULT_OK || uri == null) {
            // Picker cancelled: back to idle, no tick, no claim.
            val btn = pendingSafButton
            pendingSafButton = null; pendingSafRequest = 0
            btn?.resetToIdle()
            toast("Cancelled — nothing was saved", PillKind.INFO)
            show(screen, keepScroll = true)
            return
        }
        // File IO + history JSON on the IO thread (v0.3.7);
        // pill toast and screen rebuild hop back to main.
        val resolver = contentResolver
        val app = applicationContext
        Store.runIo {
            try {
                when (requestCode) {
                    REQ_EXPORT_JSON -> {
                        // Null stream = nothing written; never
                        // claim success for a missing file.
                        val out = resolver.openOutputStream(uri)
                            ?: throw java.io.IOException(
                                "could not open file")
                        out.use {
                            it.write(Store.exportBackup(app)
                                .toByteArray())
                        }
                        safDone(true, "Backup exported") {
                            show(screen, keepScroll = true)
                        }
                    }
                    REQ_EXPORT_CSV -> {
                        val out = resolver.openOutputStream(uri)
                            ?: throw java.io.IOException(
                                "could not open file")
                        out.use {
                            it.write(Store.exportCsv(app).toByteArray())
                        }
                        safDone(true, "CSV exported") {
                            show(screen, keepScroll = true)
                        }
                    }
                    REQ_EXPORT_PDF -> {
                        val out = resolver.openOutputStream(uri)
                            ?: throw java.io.IOException(
                                "could not open file")
                        out.use { writeReportPdf(it) }
                        safDone(true, "PDF report exported") {
                            show(screen, keepScroll = true)
                        }
                    }
                    REQ_IMPORT -> {
                        // Bounded read (v0.4.11): a huge picked
                        // file must not OOM the import. Real
                        // backups are a few MB; 16M chars is
                        // generous headroom.
                        val text = resolver.openInputStream(uri)
                            ?.bufferedReader()?.use {
                                Logic.readBoundedText(it, 16_000_000)
                            }
                        val error = if (text == null)
                            "Backup file is too large — " +
                                "nothing was restored"
                        else Store.importBackup(app, text)
                        if (error == null) {
                            safDone(true, "Backup restored") {
                                // Restored Service ON/OFF applies
                                // immediately.
                                setService(Store.monitoring(
                                    this@MainActivity))
                                show(Screen.SETTINGS)
                            }
                        } else {
                            safDone(false, error) {
                                show(screen, keepScroll = true)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                safDone(false, "File error: ${e.message}") {
                    show(screen, keepScroll = true)
                }
            }
        }
    }

    companion object {
        // Dock indicator slide: previous tab survives screen rebuilds.
        private var prevTabIndex = 0
        private const val REQ_EXPORT_JSON = 101
        private const val REQ_EXPORT_CSV = 102
        private const val REQ_IMPORT = 103
        private const val REQ_EXPORT_PDF = 104
    }
}
