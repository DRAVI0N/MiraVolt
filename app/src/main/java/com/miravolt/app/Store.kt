package com.miravolt.app

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * Settings (SharedPreferences) + history/sessions/chargers (JSON files
 * in app-private storage).
 *
 * v0.3.7 threading: history can hold 20k samples, so file reads,
 * JSON parsing and full-file rewrites never run on the main thread.
 * Data lives in an in-memory cache; loads return copies of it, saves
 * update it immediately and enqueue a coalesced write on a
 * single-thread IO executor (queue order = call order, latest
 * snapshot wins). Writes are atomic (temp file + rename), so process
 * death mid-write cannot truncate the real file; a write still queued
 * at kill time is lost, the same loss class as a sample that had not
 * been saved yet before — never corruption. First load happens on the
 * IO thread via [preloadAsync]; a main-thread load with a cold cache
 * returns empty and triggers preload, and the preload callback (main
 * thread) lets the UI rebuild with the real numbers.
 */
object Store {
    private const val PREFS = "miravolt"
    private const val HISTORY_FILE = "history.json"
    private const val SESSIONS_FILE = "sessions.json"
    private const val CHARGERS_FILE = "chargers.json"
    private const val TAG = "MiraVoltStore"

    fun prefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---- IO executor + cache (v0.3.7) ----
    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "miravolt-store-io").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var appCtx: Context? = null

    // All cache/pending fields below are guarded by synchronized(this).
    private var historyCache: MutableList<Logic.Sample>? = null
    private var sessionsCache: MutableList<Logic.Session>? = null
    private var chargersCache: MutableList<SmartLogic.ChargerProfile>? = null
    private var historyPending: List<Logic.Sample>? = null
    private var sessionsPending: List<Logic.Session>? = null
    private var chargersPending: List<SmartLogic.ChargerProfile>? = null
    private var historyWriteQueued = false
    private var sessionsWriteQueued = false
    private var chargersWriteQueued = false
    private var preloadQueued = false
    private val preloadCallbacks = mutableListOf<() -> Unit>()
    private val corruptBackedUp = mutableSetOf<String>()
    private val corruptBackupPending = mutableSetOf<String>()

    private fun remember(ctx: Context): Context {
        val app = ctx.applicationContext
        appCtx = app
        return app
    }

    private fun onMainThread(): Boolean =
        Looper.myLooper() == Looper.getMainLooper()

    /** Run [task] on the single IO thread, in queue order. */
    fun runIo(task: () -> Unit) {
        io.execute {
            try {
                task()
            } catch (e: Exception) {
                Log.w(TAG, "IO task failed", e)
            }
        }
    }

    /**
     * Load history/sessions/chargers into cache on the IO thread.
     * [onReady] runs on the main thread only if a load was actually
     * needed, so the UI can rebuild once with real numbers.
     */
    fun preloadAsync(ctx: Context, onReady: (() -> Unit)? = null) {
        val app = remember(ctx)
        synchronized(this) {
            if (historyCache != null && sessionsCache != null &&
                chargersCache != null
            ) return
            if (onReady != null) preloadCallbacks.add(onReady)
            if (preloadQueued) return
            preloadQueued = true
        }
        io.execute {
            try {
                loadHistory(app); loadSessions(app); loadChargers(app)
            } catch (e: Exception) {
                Log.w(TAG, "preload failed", e)
            }
            val callbacks = synchronized(this) {
                preloadQueued = false
                val copy = preloadCallbacks.toList()
                preloadCallbacks.clear()
                copy
            }
            if (callbacks.isNotEmpty()) mainHandler.post {
                callbacks.forEach { try { it() } catch (_: Exception) {} }
            }
        }
    }

    /** True once all three caches are loaded (UI can show real numbers). */
    fun isLoaded(): Boolean = synchronized(this) {
        historyCache != null && sessionsCache != null && chargersCache != null
    }

    /**
     * Copy a corrupt data file to `<name>.corrupt-<timestamp>` before
     * anything overwrites it (keep newest 3). Runs on IO/background
     * threads only. If the copy fails, the file stays marked pending
     * and the next write retries the backup before overwriting.
     */
    private fun backupCorruptFile(ctx: Context, name: String, why: String) {
        synchronized(this) { if (name in corruptBackedUp) return }
        try {
            val f = File(ctx.filesDir, name)
            if (!f.exists()) return
            val dest = File(
                ctx.filesDir, "$name.corrupt-${System.currentTimeMillis()}"
            )
            f.copyTo(dest, overwrite = false)
            synchronized(this) {
                corruptBackedUp.add(name)
                corruptBackupPending.remove(name)
            }
            Log.w(TAG, "$name corrupt ($why); original backed up as ${dest.name}")
            // Keep only the newest 3 corrupt backups per file.
            ctx.filesDir.listFiles { _, n -> n.startsWith("$name.corrupt-") }
                ?.sortedByDescending { it.name }
                ?.drop(3)
                ?.forEach { try { it.delete() } catch (_: Exception) {} }
        } catch (e: Exception) {
            synchronized(this) { corruptBackupPending.add(name) }
            Log.w(TAG, "could not back up corrupt $name", e)
        }
    }

    /**
     * True if [name] is corrupt and its backup copy still cannot be
     * made (retries the copy first). While true, writes to that file
     * are aborted so the corrupt original is never overwritten
     * without a copy; new data stays in the in-memory cache.
     */
    private fun corruptBackupBlocks(ctx: Context, name: String): Boolean {
        if (synchronized(this) { name !in corruptBackupPending }) return false
        backupCorruptFile(ctx, name, "retry before overwrite")
        return synchronized(this) { name in corruptBackupPending }
    }

    /**
     * Atomic file write (temp + rename) on the IO thread. Aborts
     * (returns false) rather than overwrite a corrupt original whose
     * backup copy could not be made.
     */
    private fun writeJsonFile(ctx: Context, name: String, text: String): Boolean {
        if (corruptBackupBlocks(ctx, name)) {
            Log.w(TAG, "write $name aborted: corrupt original not backed up yet")
            return false
        }
        try {
            val target = File(ctx.filesDir, name)
            val tmp = File(ctx.filesDir, "$name.tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(target)) {
                target.writeText(text)
                try { tmp.delete() } catch (_: Exception) {}
            }
            return true
        } catch (e: Exception) {
            Log.w(TAG, "write $name failed", e)
            return false
        }
    }

    /**
     * Read a JSON-array data file as plain row maps. Null = file is
     * unparseable (already backed up); empty = no file yet. A row that
     * is not a JSON object becomes an empty map, which the row parsers
     * count as one bad row instead of dropping the rest.
     */
    private fun readRows(ctx: Context, name: String): List<Map<String, Any?>>? {
        val f = File(ctx.filesDir, name)
        if (!f.exists()) return emptyList()
        return try {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).map { i ->
                val o = arr.optJSONObject(i)
                if (o == null) emptyMap() else {
                    val row = mutableMapOf<String, Any?>()
                    val keys = o.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = o.opt(k)
                        if (v != null && v != JSONObject.NULL) row[k] = v
                    }
                    row
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "$name unparseable, loading empty", e)
            backupCorruptFile(ctx, name, "unparseable")
            null
        }
    }

    // ---- settings with defaults ----
    /**
     * v0.4.7 fresh defaults (MiraHz parity): Light theme + accent
     * #ABFF19, Dynamic off, effects on, vibration off — FRESH
     * installs only. Existing installs that never stored theme/
     * accent keep their old effective defaults (System + Violet):
     * this one-time migration writes those explicitly before any
     * palette read, so an update can never reset a user's look.
     */
    @Volatile private var defaultsMigrated = false
    fun ensureDefaultsMigration(ctx: Context) {
        if (defaultsMigrated) return
        synchronized(this) {
            if (defaultsMigrated) return
            try {
                val p = prefs(ctx)
                if (!p.getBoolean("v047_defaults_done", false)) {
                    val info = try {
                        ctx.packageManager.getPackageInfo(ctx.packageName, 0)
                    } catch (_: Exception) { null }
                    val fresh = Logic.isFreshInstall(
                        info?.firstInstallTime ?: 0L,
                        info?.lastUpdateTime ?: 0L,
                        p.all.isEmpty()
                    )
                    val e = p.edit()
                    if (!fresh) {
                        if (!p.contains("theme")) e.putString("theme", "system")
                        if (!p.contains("accent")) e.putInt("accent", 8)
                        if (!p.contains("accent_custom"))
                            e.putInt("accent_custom", 0xFF7C00E6.toInt())
                    }
                    e.putBoolean("v047_defaults_done", true)
                    e.apply()
                }
            } catch (_: Exception) {
                // Never crash launch over defaults; getters fall back.
            }
            defaultsMigrated = true
        }
    }

    fun themeMode(ctx: Context): String {
        ensureDefaultsMigration(ctx)
        return prefs(ctx).getString("theme", "light") ?: "light"
    }
    // Fresh default accent index 9 = custom slot holding #ABFF19.
    // Indices never shift: 0..8 presets, 9 = custom (v0.4.0), so
    // every stored choice keeps its meaning. Clamped for safety.
    fun accentIndex(ctx: Context): Int {
        ensureDefaultsMigration(ctx)
        return Logic.clampAccentIndex(prefs(ctx).getInt("accent", 9), 10)
    }
    fun accentCustom(ctx: Context): Int {
        ensureDefaultsMigration(ctx)
        val c = prefs(ctx).getInt("accent_custom", 0xFFABFF19.toInt())
        return if (Logic.validCustomAccent(c)) c else 0xFFABFF19.toInt()
    }
    /** Dynamic colours (MiraHz): system accent, default off.
     *  Picking any accent turns this off; never greys swatches. */
    fun dynamicColours(ctx: Context) =
        prefs(ctx).getBoolean("dynamic_colours", false)
    /** Motion on/off + Animation Intensity 0 Low/1 Medium/2 High. */
    fun motionOn(ctx: Context) = prefs(ctx).getBoolean("motion_on", true)
    fun animationIntensity(ctx: Context) =
        prefs(ctx).getInt("animation_intensity", 1).coerceIn(0, 2)
    /** Vibration (view haptics) on switch/tab, default off. */
    fun vibrationOn(ctx: Context) =
        prefs(ctx).getBoolean("vibration_on", false)
    /** Last 8 custom colours, newest first (picker Recent row). */
    fun recentColours(ctx: Context): List<Int> =
        Logic.parseRecentColours(
            prefs(ctx).getString("recent_colours", "") ?: ""
        )
    fun addRecentColour(ctx: Context, colour: Int) {
        val next = Logic.recentColoursUpdate(recentColours(ctx), colour)
        put(ctx, "recent_colours", Logic.encodeRecentColours(next))
    }
    fun monitoring(ctx: Context) = prefs(ctx).getBoolean("monitoring", true)
    fun monitorNotif(ctx: Context) = prefs(ctx).getBoolean("monitor_notif", false)
    // Rich expanded details inside the monitor notification (v0.3.2, default on).
    fun richNotif(ctx: Context) = prefs(ctx).getBoolean("rich_notif", true)
    fun unplugSummary(ctx: Context) = prefs(ctx).getBoolean("unplug_summary", true)
    fun chargeAlertOn(ctx: Context) = prefs(ctx).getBoolean("alert_charge_on", true)
    fun chargeAlertAt(ctx: Context) = prefs(ctx).getInt("alert_charge_at", 90)
    fun lowAlertOn(ctx: Context) = prefs(ctx).getBoolean("alert_low_on", true)
    fun lowAlertAt(ctx: Context) = prefs(ctx).getInt("alert_low_at", 20)
    fun tempAlertOn(ctx: Context) = prefs(ctx).getBoolean("alert_temp_on", true)
    fun tempAlertAt(ctx: Context) = prefs(ctx).getInt("alert_temp_at", 45)
    // v0.4.1 die-by alert: default OFF, warn when predicted empty
    // time is within this many hours.
    fun dieByAlertOn(ctx: Context) =
        prefs(ctx).getBoolean("alert_die_by_on", false)
    fun dieByAlertHours(ctx: Context) =
        prefs(ctx).getInt("alert_die_by_hours", 2).coerceIn(1, 12)
    fun designCapacityUser(ctx: Context) = prefs(ctx).getInt("design_capacity", 0)
    // v0.4.5: 80% limit reminder + calibration (defaults: limit OFF,
    // calibration reminder ON in-app; notification only when due).
    fun limit80AlertOn(ctx: Context) =
        prefs(ctx).getBoolean("alert_limit80_on", false)
    fun calibrationReminderOn(ctx: Context) =
        prefs(ctx).getBoolean("calibration_reminder_on", true)
    fun calibrationLastMs(ctx: Context) =
        prefs(ctx).getLong("calibration_last_ms", 0L)
    // v0.2 Smart settings
    fun wakeHour(ctx: Context) = prefs(ctx).getInt("wake_hour", 7)
    fun wakeMinute(ctx: Context) = prefs(ctx).getInt("wake_minute", 0)
    fun streakTarget(ctx: Context) = prefs(ctx).getInt("streak_target", 85)
    fun streakNotif(ctx: Context) = prefs(ctx).getBoolean("streak_notif", false)
    // v0.3.3: alert quiet hours + volume, charging screen (default off).
    fun quietOn(ctx: Context) = prefs(ctx).getBoolean("quiet_on", false)
    fun quietStart(ctx: Context) = prefs(ctx).getInt("quiet_start", 22).coerceIn(0, 23)
    fun quietEnd(ctx: Context) = prefs(ctx).getInt("quiet_end", 7).coerceIn(0, 23)
    /** 0 = silent, 1 = low, 2 = default sound. */
    fun alertVolume(ctx: Context) = prefs(ctx).getInt("alert_volume", 2).coerceIn(0, 2)
    fun chargingScreenOn(ctx: Context) =
        prefs(ctx).getBoolean("charging_screen", false)
    /** Glass style is opt-in; default off keeps the classic look. */
    fun glassOn(ctx: Context) = prefs(ctx).getBoolean("glass_style", false)
    // v0.3.5 notification settings.
    /** 0 = percentage+circle, 1 = percentage only, 2 = battery, 3 = app icon. */
    fun notifIconType(ctx: Context) =
        prefs(ctx).getInt("notif_icon_type", 0).coerceIn(0, 3)
    fun notifRefreshSec(ctx: Context) =
        prefs(ctx).getInt("notif_refresh_sec", 30)
            .takeIf { it in setOf(5, 15, 30, 60) } ?: 30
    fun notifLockscreen(ctx: Context) =
        prefs(ctx).getBoolean("notif_lockscreen", true)
    /** 0 = high priority, 1 = default, 2 = minimal. */
    fun notifAppearance(ctx: Context) =
        prefs(ctx).getInt("notif_appearance", 1).coerceIn(0, 2)
    fun notifKeepTop(ctx: Context) =
        prefs(ctx).getBoolean("notif_keep_top", false)
    fun notifNoUpdateScreenOff(ctx: Context) =
        prefs(ctx).getBoolean("notif_no_update_screen_off", true)
    fun notifShowDrain(ctx: Context) =
        prefs(ctx).getBoolean("notif_show_drain", true)
    fun notifShowScreen(ctx: Context) =
        prefs(ctx).getBoolean("notif_show_screen", true)
    fun notifShowSleep(ctx: Context) =
        prefs(ctx).getBoolean("notif_show_sleep", true)
    // v0.3.5 battery + general settings. Risky ones default OFF.
    fun batteryReplacedOn(ctx: Context) =
        prefs(ctx).getLong("battery_replaced_on", 0L)
    /** 0 = after every charge, 1 = only full charge, 2 = never. */
    fun newSessionMode(ctx: Context) =
        prefs(ctx).getInt("new_session_mode", 0).coerceIn(0, 2)
    fun dualCell(ctx: Context) = prefs(ctx).getBoolean("dual_cell", false)
    fun cellsSeries(ctx: Context) =
        prefs(ctx).getBoolean("cells_series", false)
    fun closeInactivity(ctx: Context) =
        prefs(ctx).getBoolean("close_inactivity", false)
    fun excludeRecents(ctx: Context) =
        prefs(ctx).getBoolean("exclude_recents", false)
    fun startAfterBoot(ctx: Context) =
        prefs(ctx).getBoolean("start_after_boot", true)

    /**
     * Transient (never exported in backups): set at boot when
     * Service is ON but "Start measuring after boot" is OFF, so
     * the persisted job / watchdog cannot bypass that choice.
     * Cleared on app open, plug/unplug and Service toggle.
     */
    fun bootBlocked(ctx: Context) =
        prefs(ctx).getBoolean("boot_blocked", false)

    /**
     * Transient (never exported): exact-alarm Home banner
     * snooze (v0.4.38). Dismissing the banner hides it until
     * this time (24h nag limit); the Settings/Permissions
     * rows stay visible so the option never disappears.
     */
    fun exactAlarmSnoozeUntil(ctx: Context) =
        prefs(ctx).getLong("exact_alarm_snooze_until", 0L)
    fun snoozeExactAlarmBanner(ctx: Context, untilMs: Long) {
        prefs(ctx).edit()
            .putLong("exact_alarm_snooze_until", untilMs).apply()
    }
    fun setBootBlocked(ctx: Context, blocked: Boolean) {
        // commit: the flag must survive an immediate process
        // kill right after boot.
        prefs(ctx).edit().putBoolean("boot_blocked", blocked).commit()
    }
    fun clearBootBlocked(ctx: Context) {
        if (bootBlocked(ctx))
            prefs(ctx).edit().remove("boot_blocked").apply()
    }

    fun put(ctx: Context, key: String, value: Any) {
        val e = prefs(ctx).edit()
        when (value) {
            is Boolean -> e.putBoolean(key, value)
            is Int -> e.putInt(key, value)
            is Long -> e.putLong(key, value)
            is Float -> e.putFloat(key, value)
            is String -> e.putString(key, value)
        }
        e.apply()
    }

    // ---- history ----
    fun loadHistory(ctx: Context): MutableList<Logic.Sample> {
        synchronized(this) { historyCache?.let { return ArrayList(it) } }
        if (onMainThread()) {
            // Never parse up to 20k rows on main; preload rebuilds UI.
            preloadAsync(ctx)
            return mutableListOf()
        }
        val app = remember(ctx)
        val rows = readRows(app, HISTORY_FILE)
        val parsed = if (rows == null) Logic.RowParse(emptyList(), 0)
        else Logic.parseHistoryRows(rows)
        if (parsed.badRows > 0) {
            Log.w(TAG, "history: skipped ${parsed.badRows} corrupt row(s), " +
                "kept ${parsed.items.size}")
            backupCorruptFile(app, HISTORY_FILE, "${parsed.badRows} bad row(s)")
        }
        return synchronized(this) {
            if (historyCache == null) {
                historyCache = parsed.items.toMutableList()
            }
            ArrayList(historyCache!!)
        }
    }

    private fun historyJson(samples: List<Logic.Sample>): String {
        val arr = JSONArray()
        for (s in samples) {
            arr.put(JSONObject().apply {
                put("t", s.t); put("l", s.level); put("c", s.charging)
                put("temp", s.tempC.toDouble()); put("s", s.screenOn)
                s.chargeMah?.let { put("mah", it) }
                if (s.watts > 0f) put("w", s.watts.toDouble())
                // v0.4.9 health voltage cross-check (mv + coarse flag).
                if (s.voltageMv > 0) put("mv", s.voltageMv)
                if (s.voltageCoarse) put("vc", true)
                // v0.4.37 period identity + clock bases.
                if (s.plugged >= 0) put("p", s.plugged)
                if (s.elapsedMs >= 0) put("e", s.elapsedMs)
                if (s.uptimeMs >= 0) put("u", s.uptimeMs)
            })
        }
        return arr.toString()
    }

    /** Cache updates now; the file write is queued/coalesced on IO. */
    fun saveHistory(ctx: Context, samples: List<Logic.Sample>) {
        remember(ctx)
        val snapshot = ArrayList(samples)
        val queue = synchronized(this) {
            historyCache = ArrayList(snapshot)
            historyPending = snapshot
            if (historyWriteQueued) false
            else { historyWriteQueued = true; true }
        }
        if (queue) io.execute { drainHistoryWrites() }
    }

    private fun drainHistoryWrites() {
        // try/finally: a throwing snapshot (e.g. JSON serialization)
        // must never leave historyWriteQueued=true forever, silently
        // stopping every future history save. drainWriteQueue logs
        // the bad snapshot and continues with the next one.
        try {
            Logic.drainWriteQueue(
                next = {
                    synchronized(this) {
                        val p = historyPending
                        historyPending = null
                        if (p == null) historyWriteQueued = false
                        p
                    }
                },
                write = { snapshot ->
                    val app = appCtx
                        ?: throw IllegalStateException("no context yet")
                    writeJsonFile(app, HISTORY_FILE, historyJson(snapshot))
                },
                onError = { e ->
                    Log.w(TAG, "history write failed; saves continue", e)
                }
            )
        } finally {
            val requeue = synchronized(this) {
                if (historyPending == null) {
                    historyWriteQueued = false; false
                } else true
            }
            if (requeue) io.execute { drainHistoryWrites() }
        }
    }

    /** Add a sample if level changed or 5 minutes passed; returns true if stored. */
    @Synchronized
    fun addSample(ctx: Context, sample: Logic.Sample): Boolean {
        // Cold cache on the main thread (v0.4.12): loadHistory
        // would return empty and saveHistory would overwrite the
        // real history file with this one sample. Queue on IO
        // (preload first, same single-thread queue) instead.
        if (onMainThread() &&
            synchronized(this) { historyCache == null }
        ) {
            val app = remember(ctx)
            preloadAsync(app)
            runIo { addSample(app, sample) }
            return false
        }
        val history = loadHistory(ctx)
        val last = history.lastOrNull()
        val due = last == null || last.level != sample.level ||
            last.charging != sample.charging || last.screenOn != sample.screenOn ||
            (sample.chargeMah != null && last.chargeMah != null &&
                kotlin.math.abs(sample.chargeMah - last.chargeMah) >= 10) ||
            sample.t - last.t >= 5 * 60 * 1000L
        if (!due) return false
        history.add(sample)
        saveHistory(ctx, Logic.pruneSamples(history, sample.t))
        return true
    }

    // ---- sessions ----
    fun loadSessions(ctx: Context): MutableList<Logic.Session> {
        synchronized(this) { sessionsCache?.let { return ArrayList(it) } }
        if (onMainThread()) {
            preloadAsync(ctx)
            return mutableListOf()
        }
        val app = remember(ctx)
        val rows = readRows(app, SESSIONS_FILE)
        val parsed = if (rows == null) Logic.RowParse(emptyList(), 0)
        else Logic.parseSessionRows(rows)
        if (parsed.badRows > 0) {
            Log.w(TAG, "sessions: skipped ${parsed.badRows} corrupt row(s), " +
                "kept ${parsed.items.size}")
            backupCorruptFile(app, SESSIONS_FILE, "${parsed.badRows} bad row(s)")
        }
        return synchronized(this) {
            if (sessionsCache == null) {
                sessionsCache = parsed.items.toMutableList()
            }
            ArrayList(sessionsCache!!)
        }
    }

    private fun sessionsJson(sessions: List<Logic.Session>): String {
        val arr = JSONArray()
        for (s in sessions.take(500)) {
            arr.put(JSONObject().apply {
                put("start", s.start); put("end", s.end)
                put("sl", s.startLevel); put("el", s.endLevel)
                put("pw", s.peakWatts.toDouble()); put("pt", s.peakTempC.toDouble())
                put("mah", s.chargeMah.toDouble())
                put("charger", s.chargerId); put("plugged", s.plugged)
            })
        }
        return arr.toString()
    }

    /** Cache updates now; the file write is queued/coalesced on IO. */
    fun saveSessions(ctx: Context, sessions: List<Logic.Session>) {
        remember(ctx)
        val snapshot = ArrayList(sessions.take(500))
        val queue = synchronized(this) {
            sessionsCache = ArrayList(snapshot)
            sessionsPending = snapshot
            if (sessionsWriteQueued) false
            else { sessionsWriteQueued = true; true }
        }
        if (queue) io.execute { drainSessionsWrites() }
    }

    private fun drainSessionsWrites() {
        // Same try/finally guard as drainHistoryWrites: one bad
        // snapshot must never wedge sessionsWriteQueued forever.
        try {
            Logic.drainWriteQueue(
                next = {
                    synchronized(this) {
                        val p = sessionsPending
                        sessionsPending = null
                        if (p == null) sessionsWriteQueued = false
                        p
                    }
                },
                write = { snapshot ->
                    val app = appCtx
                        ?: throw IllegalStateException("no context yet")
                    writeJsonFile(app, SESSIONS_FILE, sessionsJson(snapshot))
                },
                onError = { e ->
                    Log.w(TAG, "sessions write failed; saves continue", e)
                }
            )
        } finally {
            val requeue = synchronized(this) {
                if (sessionsPending == null) {
                    sessionsWriteQueued = false; false
                } else true
            }
            if (requeue) io.execute { drainSessionsWrites() }
        }
    }

    @Synchronized
    fun addSession(ctx: Context, session: Logic.Session) {
        // Same cold-cache guard as addSample (v0.4.12).
        if (onMainThread() &&
            synchronized(this) { sessionsCache == null }
        ) {
            val app = remember(ctx)
            preloadAsync(app)
            runIo { addSession(app, session) }
            return
        }
        val sessions = loadSessions(ctx)
        sessions.add(0, session)
        saveSessions(ctx, sessions)
    }

    // ---- backup / restore ----
    // Call export/import on the IO thread (Store.runIo): export reads
    // the cache (never a stale file behind queued writes) and import
    // writes files + replaces caches in queue order with other saves.
    fun exportBackup(ctx: Context): String {
        val p = prefs(ctx)
        val settings = JSONObject()
        for ((k, v) in p.all) {
            // Skip transient alert/session/period state; keep user
            // settings + totals. Exported keys must stay within the
            // import allowlist or our own backup won't restore.
            if (!Logic.isExportableSettingKey(k)) continue
            settings.put(k, v)
        }
        val root = JSONObject()
        root.put("app", "MiraVolt")
        root.put("version", 2)
        root.put("exportedAt", System.currentTimeMillis())
        root.put("settings", settings)
        // From cache, not the files: a queued async write must not
        // make the backup older than what the app is showing.
        root.put("history", JSONArray(historyJson(loadHistory(ctx))))
        root.put("sessions", JSONArray(sessionsJson(loadSessions(ctx))))
        root.put("chargers", JSONArray(chargersJson(loadChargers(ctx))))
        return root.toString(2)
    }

    /**
     * Returns null on success, or an error message. The whole backup is
     * validated (version, settings types+ranges, every history/session/
     * charger row) BEFORE anything is written: a corrupt file changes
     * nothing. v1 backups have no chargers and clear the charger list.
     */
    fun importBackup(ctx: Context, json: String): String? {
        fun damaged(why: String) = "Backup file is damaged ($why) — nothing was restored"
        val root = try {
            JSONObject(json)
        } catch (_: Exception) {
            return damaged("not valid JSON")
        }
        if (root.optString("app") != "MiraVolt") return "Not a MiraVolt backup file"
        // Exact integer 1/2 only: "2", 2.0, 2.9 are damaged, not coerced.
        val version = Logic.parseBackupVersion(root.opt("version"))
            ?: return damaged("unknown version")
        val now = System.currentTimeMillis()

        val settings = root.optJSONObject("settings") ?: return damaged("settings missing")
        val history = root.optJSONArray("history") ?: return damaged("history missing")
        val sessions = root.optJSONArray("sessions") ?: return damaged("sessions missing")
        val chargers = if (version >= 2) {
            root.optJSONArray("chargers") ?: return damaged("chargers missing")
        } else null // v1: no chargers in file; import clears them below
        if (history.length() > 20000 || sessions.length() > 500 ||
            (chargers?.length() ?: 0) > 50
        ) return damaged("too many records")

        // ---- validate settings (known keys, type + range) ----
        val cleanSettings = mutableListOf<Pair<String, Any>>()
        val keys = settings.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = settings.get(k)
            if (!Logic.isValidSettingValue(k, v)) return damaged("bad setting: $k")
            // hz_segments / streak_days are JSON strings: must parse.
            if (k == "hz_segments" || k == "streak_days") {
                try {
                    val arr = JSONArray(v as String)
                    if (arr.length() > 1000) return damaged("bad setting: $k")
                    for (i in 0 until arr.length()) {
                        if (k == "streak_days") {
                            if (arr.getLong(i) < 0) return damaged("bad setting: $k")
                        } else {
                            val o = arr.getJSONObject(i)
                            val segStart = o.getLong("s"); val segEnd = o.getLong("e")
                            if (segStart <= 0 || segEnd < segStart ||
                                o.getInt("sl") !in 0..100 ||
                                o.getInt("el") !in 0..100 ||
                                o.getInt("hz") !in 30..360
                            ) return damaged("bad setting: $k")
                        }
                    }
                } catch (_: Exception) {
                    return damaged("bad setting: $k")
                }
            }
            cleanSettings.add(k to v)
        }

        // ---- validate history rows (t, l, c, temp, s, mah) ----
        for (i in 0 until history.length()) {
            val o = history.optJSONObject(i) ?: return damaged("history row $i")
            // t/l must be integral JSON numbers; strings/fractions rejected.
            if (!Logic.isIntegralNumber(o.opt("t")) ||
                !Logic.isIntegralNumber(o.opt("l"))
            ) return damaged("history row $i")
            val t = (o.opt("t") as Number).toLong()
            val l = (o.opt("l") as Number).toInt()
            val c = o.opt("c"); val temp = o.opt("temp")
            val scr = o.opt("s"); val mah = o.opt("mah"); val w = o.opt("w")
            val mv = o.opt("mv"); val vc = o.opt("vc")
            val pl = o.opt("p"); val el = o.opt("e"); val up = o.opt("u")
            if (c !is Boolean || temp !is Number ||
                (scr != null && scr !is Boolean) ||
                (mah != null && mah !is Number) ||
                (w != null && w !is Number) ||
                (mv != null && mv !is Number) ||
                (vc != null && vc !is Boolean) ||
                (mv != null && !Logic.isIntegralNumber(mv)) ||
                (pl != null && !Logic.isIntegralNumber(pl)) ||
                (el != null && !Logic.isIntegralNumber(el)) ||
                (up != null && !Logic.isIntegralNumber(up)) ||
                (pl is Number && pl.toInt() !in -1..31) ||
                (el is Number && (el.toLong() < -1 ||
                    el.toLong() > Logic.MAX_STORED_TS)) ||
                (up is Number && (up.toLong() < -1 ||
                    up.toLong() > Logic.MAX_STORED_TS))
            ) return damaged("history row $i")
            val mahInt = (mah as? Number)?.let {
                if (it.toDouble() % 1.0 != 0.0) return damaged("history row $i")
                it.toInt()
            }
            if (!Logic.isValidHistorySample(
                    t, l, temp.toDouble(), mahInt, now,
                    (w as? Number)?.toDouble(),
                    (mv as? Number)?.toInt() ?: 0, vc as? Boolean ?: false
                ))
                return damaged("history row $i")
        }

        // ---- validate session rows ----
        for (i in 0 until sessions.length()) {
            val o = sessions.optJSONObject(i) ?: return damaged("session row $i")
            fun num(k: String): Double? = (o.opt(k) as? Number)?.toDouble()
            // Present-but-wrong-type numeric fields are damaged, not
            // silently defaulted/coerced.
            for (k in listOf("start", "end", "sl", "el", "pw", "pt", "mah", "plugged")) {
                val raw = o.opt(k)
                if (raw != null && raw !is Number) return damaged("session row $i")
            }
            for (k in listOf("start", "end", "sl", "el", "plugged")) {
                val raw = o.opt(k)
                if (raw != null && !Logic.isIntegralNumber(raw))
                    return damaged("session row $i")
            }
            val start = num("start")?.toLong(); val end = num("end")?.toLong()
            val sl = num("sl")?.toInt(); val el = num("el")?.toInt()
            if (start == null || end == null || sl == null || el == null
            ) return damaged("session row $i")
            val charger = o.opt("charger")
            if (charger != null && charger !is String) return damaged("session row $i")
            if (!Logic.isValidSessionRow(
                    start, end, sl, el,
                    num("pw") ?: 0.0, num("pt") ?: 0.0, num("mah") ?: 0.0,
                    charger as? String ?: "", num("plugged")?.toInt() ?: 0, now
                )
            ) return damaged("session row $i")
        }

        // ---- validate charger rows (v2) ----
        if (chargers != null) for (i in 0 until chargers.length()) {
            val o = chargers.optJSONObject(i) ?: return damaged("charger row $i")
            fun num(k: String): Double? = (o.opt(k) as? Number)?.toDouble()
            for (k in listOf("plugged", "mv", "pw", "first", "last")) {
                val raw = o.opt(k)
                if (raw != null && raw !is Number) return damaged("charger row $i")
            }
            for (k in listOf("plugged", "mv", "first", "last")) {
                val raw = o.opt(k)
                if (raw != null && !Logic.isIntegralNumber(raw))
                    return damaged("charger row $i")
            }
            val id = o.opt("id"); val name = o.opt("name")
            val verdict = o.opt("verdict"); val note = o.opt("note")
            if (id !is String || (name != null && name !is String) ||
                (verdict != null && verdict !is String) ||
                (note != null && note !is String)
            ) return damaged("charger row $i")
            if (!Logic.isValidChargerRow(
                    id, name as? String ?: "Charger",
                    num("plugged")?.toInt() ?: 1, num("mv")?.toInt() ?: 5000,
                    num("pw") ?: 0.0,
                    num("first")?.toLong() ?: 0, num("last")?.toLong() ?: 0,
                    verdict as? String ?: "", note as? String ?: ""
                )
            ) return damaged("charger row $i")
        }

        // A corrupt existing file whose backup copy cannot be made
        // blocks the restore before anything changes, so the restore
        // never overwrites it without a copy.
        for (name in listOf(HISTORY_FILE, SESSIONS_FILE, CHARGERS_FILE)) {
            if (corruptBackupBlocks(ctx, name)) {
                return "Existing $name is corrupt and could not be " +
                    "backed up — nothing was restored"
            }
        }

        // ---- all valid: only now write anything ----
        return try {
            val e = prefs(ctx).edit()
            for ((k, raw) in cleanSettings) {
                // Store each key in the exact type its readers use.
                // total_*_mah are getFloat-read: an integer value in the
                // backup MUST go through putFloat, never putInt, or every
                // later read throws ClassCastException (crash loop).
                val v = Logic.normalizeImportedSetting(k, raw)
                when {
                    k == "accent" -> e.putInt(k, Logic.clampAccentIndex(
                        (v as Number).toInt(), 10))
                    k == "total_charged_mah" || k == "total_discharged_mah" ->
                        e.putFloat(k, (v as Number).toFloat())
                    v is Boolean -> e.putBoolean(k, v)
                    v is Int -> e.putInt(k, v)
                    v is Long -> e.putLong(k, v)
                    v is Float -> e.putFloat(k, v)
                    v is Double -> e.putFloat(k, v.toFloat())
                    v is String -> e.putString(k, v)
                }
            }
            e.apply()
            // Replace caches + drop queued writes first, so no pending
            // save can overwrite the restored data afterwards. Rows
            // were fully validated above, so the parsers keep them all.
            fun rowsOf(arr: JSONArray): List<Map<String, Any?>> =
                (0 until arr.length()).map { i ->
                    val o = arr.optJSONObject(i)
                    if (o == null) emptyMap() else {
                        val row = mutableMapOf<String, Any?>()
                        val keys = o.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            val v = o.opt(k)
                            if (v != null && v != JSONObject.NULL) row[k] = v
                        }
                        row
                    }
                }
            synchronized(this) {
                historyCache = Logic.parseHistoryRows(rowsOf(history))
                    .items.toMutableList()
                sessionsCache = Logic.parseSessionRows(rowsOf(sessions))
                    .items.toMutableList()
                chargersCache = if (chargers == null) mutableListOf()
                else SmartLogic.parseChargerRows(rowsOf(chargers))
                    .items.toMutableList()
                historyPending = null
                sessionsPending = null
                chargersPending = null
            }
            val historyWritten =
                writeJsonFile(ctx, HISTORY_FILE, history.toString())
            val sessionsWritten =
                writeJsonFile(ctx, SESSIONS_FILE, sessions.toString())
            // v1 import clears chargers; v2 writes the validated list.
            val chargersWritten = writeJsonFile(
                ctx, CHARGERS_FILE, chargers?.toString() ?: "[]")
            // A failed file write (e.g. storage full) must not report
            // success: settings/cache already changed, so say plainly
            // that the restore may not survive a restart.
            if (!historyWritten || !sessionsWritten || !chargersWritten) {
                "Backup was only partly restored — writing to " +
                    "storage failed, so restored data may not " +
                    "survive restarting the app"
            } else null
        } catch (e: Exception) {
            "Could not restore backup: ${e.message}"
        }
    }

    fun exportCsv(ctx: Context): String {
        val sb = StringBuilder()
        sb.appendLine("MiraVolt export")
        sb.appendLine()
        sb.appendLine("History")
        sb.appendLine("timestamp_ms,level_percent,charging,temperature_c,screen_on,watts")
        for (s in loadHistory(ctx).sortedBy { it.t }) {
            sb.appendLine("${s.t},${s.level},${s.charging},${s.tempC},${s.screenOn},${s.watts}")
        }
        sb.appendLine()
        sb.appendLine("Charging sessions")
        sb.appendLine("start_ms,end_ms,start_level,end_level,peak_watts,peak_temp_c,charge_mah,score")
        for (s in loadSessions(ctx).sortedBy { it.start }) {
            sb.appendLine(
                "${s.start},${s.end},${s.startLevel},${s.endLevel}," +
                    "${s.peakWatts},${s.peakTempC},${s.chargeMah},${Logic.chargeScore(s)}"
            )
        }
        sb.appendLine()
        sb.appendLine("Chargers")
        sb.appendLine("id,name,plugged,typical_voltage_mv,peak_watts,cable_verdict")
        for (c in loadChargers(ctx)) {
            sb.appendLine("${c.id},\"${c.name.replace("\"", "'")}\",${c.plugged},${c.typicalVoltageMv},${c.peakWatts},${c.cableVerdict}")
        }
        return sb.toString()
    }

    // ---- v0.2 chargers ----
    fun loadChargers(ctx: Context): MutableList<SmartLogic.ChargerProfile> {
        synchronized(this) { chargersCache?.let { return ArrayList(it) } }
        if (onMainThread()) {
            preloadAsync(ctx)
            return mutableListOf()
        }
        val app = remember(ctx)
        val rows = readRows(app, CHARGERS_FILE)
        val parsed = if (rows == null) Logic.RowParse(emptyList(), 0)
        else SmartLogic.parseChargerRows(rows)
        if (parsed.badRows > 0) {
            Log.w(TAG, "chargers: skipped ${parsed.badRows} corrupt row(s), " +
                "kept ${parsed.items.size}")
            backupCorruptFile(app, CHARGERS_FILE, "${parsed.badRows} bad row(s)")
        }
        return synchronized(this) {
            if (chargersCache == null) {
                chargersCache = parsed.items.toMutableList()
            }
            ArrayList(chargersCache!!)
        }
    }

    private fun chargersJson(
        chargers: List<SmartLogic.ChargerProfile>
    ): String {
        val arr = JSONArray()
        for (c in chargers.take(50)) arr.put(JSONObject().apply {
            put("id", c.id); put("name", c.name); put("plugged", c.plugged)
            put("mv", c.typicalVoltageMv); put("pw", c.peakWatts.toDouble())
            put("first", c.firstSeen); put("last", c.lastSeen)
            put("verdict", c.cableVerdict); put("note", c.cableNote)
        })
        return arr.toString()
    }

    /** Cache updates now; the file write is queued/coalesced on IO. */
    fun saveChargers(ctx: Context, chargers: List<SmartLogic.ChargerProfile>) {
        remember(ctx)
        val snapshot = ArrayList(chargers.take(50))
        val queue = synchronized(this) {
            chargersCache = ArrayList(snapshot)
            chargersPending = snapshot
            if (chargersWriteQueued) false
            else { chargersWriteQueued = true; true }
        }
        if (queue) io.execute { drainChargersWrites() }
    }

    private fun drainChargersWrites() {
        // Same try/finally guard as drainHistoryWrites: one bad
        // snapshot must never wedge chargersWriteQueued forever.
        try {
            Logic.drainWriteQueue(
                next = {
                    synchronized(this) {
                        val p = chargersPending
                        chargersPending = null
                        if (p == null) chargersWriteQueued = false
                        p
                    }
                },
                write = { snapshot ->
                    val app = appCtx
                        ?: throw IllegalStateException("no context yet")
                    writeJsonFile(app, CHARGERS_FILE, chargersJson(snapshot))
                },
                onError = { e ->
                    Log.w(TAG, "chargers write failed; saves continue", e)
                }
            )
        } finally {
            val requeue = synchronized(this) {
                if (chargersPending == null) {
                    chargersWriteQueued = false; false
                } else true
            }
            if (requeue) io.execute { drainChargersWrites() }
        }
    }

    @Synchronized
    fun upsertCharger(ctx: Context, profile: SmartLogic.ChargerProfile) {
        // Same cold-cache guard as addSample (v0.4.12): renaming a
        // charger from the UI before preload finished must not
        // replace every charger profile with just the renamed one.
        if (onMainThread() &&
            synchronized(this) { chargersCache == null }
        ) {
            val app = remember(ctx)
            preloadAsync(app)
            runIo { upsertCharger(app, profile) }
            return
        }
        val list = loadChargers(ctx)
        val idx = list.indexOfFirst { it.id == profile.id }
        if (idx >= 0) list[idx] = profile else list.add(profile)
        saveChargers(ctx, list)
    }

    // ---- v0.2 Hz test segments (JSON in prefs) ----
    fun loadHzSegments(ctx: Context): MutableList<SmartLogic.HzSegment> {
        return try {
            val arr = JSONArray(prefs(ctx).getString("hz_segments", "[]"))
            val rows = (0 until arr.length()).map { i ->
                val o = arr.optJSONObject(i)
                if (o == null) emptyMap() else {
                    val row = mutableMapOf<String, Any?>()
                    val keys = o.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = o.opt(k)
                        if (v != null && v != JSONObject.NULL) row[k] = v
                    }
                    row
                }
            }
            val parsed = SmartLogic.parseHzSegmentRows(rows)
            if (parsed.badRows > 0) Log.w(
                TAG, "hz_segments: skipped ${parsed.badRows} corrupt row(s)"
            )
            parsed.items.toMutableList()
        } catch (e: Exception) {
            Log.w(TAG, "hz_segments unparseable, loading empty", e)
            mutableListOf()
        }
    }

    fun saveHzSegments(ctx: Context, segments: List<SmartLogic.HzSegment>) {
        val arr = JSONArray()
        for (s in segments.takeLast(100)) arr.put(JSONObject().apply {
            put("s", s.start); put("e", s.end); put("sl", s.startLevel)
            put("el", s.endLevel); put("hz", s.refreshHz)
        })
        prefs(ctx).edit().putString("hz_segments", arr.toString()).apply()
    }

    // ---- v0.2 streak days ----
    fun streakDays(ctx: Context): MutableSet<Long> {
        return try {
            val arr = JSONArray(prefs(ctx).getString("streak_days", "[]"))
            val values = (0 until arr.length()).map { i ->
                arr.opt(i).takeIf { it != JSONObject.NULL }
            }
            val parsed = SmartLogic.parseStreakDays(values)
            if (parsed.badRows > 0) Log.w(
                TAG, "streak_days: skipped ${parsed.badRows} corrupt entry(ies)"
            )
            parsed.items.toMutableSet()
        } catch (e: Exception) {
            Log.w(TAG, "streak_days unparseable, loading empty", e)
            mutableSetOf()
        }
    }

    fun addStreakDay(ctx: Context, epochDay: Long) {
        val days = streakDays(ctx); days.add(epochDay)
        val arr = JSONArray(); days.sorted().takeLast(730).forEach { arr.put(it) }
        prefs(ctx).edit().putString("streak_days", arr.toString()).apply()
    }
}
