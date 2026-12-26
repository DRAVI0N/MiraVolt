package com.miravolt.app

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Pure calculations, kept Android-free so they can be unit tested on the JVM. */
object Logic {

    data class Sample(
        val t: Long,
        val level: Int,
        val charging: Boolean,
        val tempC: Float,
        val screenOn: Boolean,
        val chargeMah: Int? = null, // remaining charge counter, if reported
        val watts: Float = 0f // live power at sample time; 0 = not reported (v0.3)
    )

    data class Session(
        val start: Long,
        val end: Long,
        val startLevel: Int,
        val endLevel: Int,
        val peakWatts: Float,
        val peakTempC: Float,
        val chargeMah: Float,
        val chargerId: String = "",   // v0.2 charger pehchan; "" = unknown/old
        val plugged: Int = 0
    ) {
        val gained: Int get() = endLevel - startLevel
        val durationMs: Long get() = max(0L, end - start)
        val speedPerHour: Float
            get() = if (durationMs > 0) gained * 3600000f / durationMs else 0f
        /** Estimated full capacity from this session, or null if too small to trust. */
        val estimatedCapacityMah: Float?
            get() = if (gained >= 20 && chargeMah > 0f) chargeMah * 100f / gained else null
    }

    data class DrainStats(
        val activePerHour: Float?,
        val idlePerHour: Float?,
        val screenOnMs: Long,
        val totalDrop: Int,
        val estimatedTotalSotMs: Long?
    )

    /**
     * Active (screen-on) vs idle (screen-off) drain from stored samples.
     * Only discharging segments of at most 30 minutes are counted, so gaps
     * where the app was not running do not distort the rates.
     */

    /**
     * Fractional % drop from the charge counter, or null to fall back to
     * the level drop. A counter drop far beyond the level drop (more than
     * levelDrop + 3%) is a counter glitch/reset, not real drain — trusting
     * it once produced a 92%/h idle rate (Chowkidar v0.3.5 probe).
     */
    private fun counterDropPct(
        a: Sample, b: Sample, capacityMah: Int, levelDrop: Int
    ): Float? {
        if (capacityMah !in 500..20000) return null
        val am = a.chargeMah ?: return null
        val bm = b.chargeMah ?: return null
        val mahDrop = am - bm
        if (mahDrop !in 0..capacityMah) return null
        val pct = mahDrop * 100f / capacityMah
        return if (pct <= levelDrop + 3f) pct else null
    }

    fun drainStats(samples: List<Sample>, capacityMah: Int = 0): DrainStats {
        var activeDrop = 0f; var activeHours = 0f
        var idleDrop = 0f; var idleHours = 0f
        var screenOnMs = 0L; var totalDrop = 0; var totalDropPct = 0f
        val sorted = samples.sortedBy { it.t }
        for (i in 0 until sorted.size - 1) {
            val a = sorted[i]; val b = sorted[i + 1]
            val dt = b.t - a.t
            if (dt <= 0 || dt > 30 * 60 * 1000L) continue
            if (a.charging || b.charging) continue
            val levelDrop = a.level - b.level
            if (levelDrop < 0) continue
            // Charge-counter deltas give fractional % long before the
            // coarse level % moves — without them drain stayed
            // "learning…" for hours (v0.3.3 phone bug).
            val counterDropPct = counterDropPct(a, b, capacityMah, levelDrop)
            val drop = counterDropPct ?: levelDrop.toFloat()
            val hours = dt / 3600000f
            totalDrop += levelDrop; totalDropPct += drop
            if (a.screenOn) {
                activeDrop += drop; activeHours += hours; screenOnMs += dt
            } else {
                idleDrop += drop; idleHours += hours
            }
        }
        fun rate(drop: Float, hours: Float): Float? = when {
            hours >= 0.05f -> drop / hours
            drop > 0.2f && hours >= 0.02f -> drop / hours
            else -> null
        }
        val active = rate(activeDrop, activeHours)
        val idle = rate(idleDrop, idleHours)
        val estSot = if (totalDropPct >= 1f && screenOnMs > 0)
            (screenOnMs * 100.0 / totalDropPct).toLong() else null
        return DrainStats(active, idle, screenOnMs, totalDrop, estSot)
    }

    /**
     * Instant drain estimate %/h from live current and capacity.
     * Used (labelled "est.") when history is too short for drainStats.
     */
    fun instantDrainPerHour(currentMa: Int?, capacityMah: Int): Float? {
        if (currentMa == null || currentMa == 0) return null
        if (capacityMah !in 500..20000) return null
        val rate = kotlin.math.abs(currentMa) * 100f / capacityMah
        return rate.takeIf { it.isFinite() && it in 0.01f..100f }
    }

    /**
     * Idle (screen-off) drain estimate %/h from the last 24h of history,
     * for when the current period has no screen-off data yet (v0.3.5:
     * notification sat on "Idle drain: Measuring" all screen-on period).
     * Only discharging screen-off segments count; segments up to 1h are
     * accepted (overnight sampling is sparse). Needs at least 15 minutes
     * of observed screen-off time, or a clear counter/level drop over at
     * least 3 minutes — otherwise null and the UI says Measuring.
     * Callers must label the result as an estimate.
     */
    // ---- v0.3.5 battery / general settings ----

    /**
     * New-session mode: 0 = save after every charge, 1 = only when the
     * charge reached full (99%+), 2 = never save sessions. Plug blips
     * (under a minute, no gain) never save in any mode.
     */
    fun shouldSaveSession(
        mode: Int, endLevel: Int, durationMs: Long, gained: Int
    ): Boolean {
        if (durationMs < 60000 && gained <= 0) return false
        return when (mode) {
            1 -> endLevel >= 99
            2 -> false
            else -> true
        }
    }

    /** Dual-cell phones report one cell; readings double when enabled. */
    fun adjustCurrentMa(ma: Int, dualCell: Boolean): Int =
        if (dualCell) ma * 2 else ma

    fun adjustCapacityMah(mah: Int, dualCell: Boolean): Int =
        if (dualCell) mah * 2 else mah

    /**
     * Cells-in-series phones report combined voltage (~7.8V); halve only
     * implausible >7V readings so a normal 3.9V reading is never touched.
     */
    fun adjustVoltageMv(mv: Int, cellsInSeries: Boolean): Int =
        if (cellsInSeries && mv > 7000) mv / 2 else mv

    /** "Not set", "10 days", "3 months", "1 year 1 month" style age. */
    fun batteryAgeLabel(replacedOnMs: Long, nowMs: Long): String {
        if (replacedOnMs <= 0 || replacedOnMs > nowMs) return "Not set"
        val days = (nowMs - replacedOnMs) / 86400000L
        return when {
            days < 1 -> "Today"
            days < 30 -> "$days day${if (days == 1L) "" else "s"}"
            days < 365 -> {
                val m = days / 30
                "$m month${if (m == 1L) "" else "s"}"
            }
            else -> {
                val y = days / 365
                val m = (days % 365) / 30
                "$y year${if (y == 1L) "" else "s"}" +
                    if (m > 0) " $m month${if (m == 1L) "" else "s"}" else ""
            }
        }
    }

    /**
     * Share of the last 24h the app was observing, from history sample
     * spacing. Gaps count at most 30 minutes (app may have been killed),
     * so this is a floor estimate, labelled as such in the UI.
     */
    fun runningPercent24h(samples: List<Sample>, nowMs: Long): Float {
        val windowStart = nowMs - 24 * 3600 * 1000L
        val sorted = samples.filter { it.t in windowStart..nowMs }
            .sortedBy { it.t }
        var observed = 0L
        for (i in 0 until sorted.size - 1) {
            val dt = sorted[i + 1].t - sorted[i].t
            if (dt > 0) observed += min(dt, 30 * 60 * 1000L)
        }
        // Tail: last sample to now also counts, capped the same way.
        sorted.lastOrNull()?.let {
            val dt = nowMs - it.t
            if (dt > 0) observed += min(dt, 30 * 60 * 1000L)
        }
        return (observed * 100f / (24 * 3600 * 1000L)).coerceIn(0f, 100f)
    }

    fun idleDrainEstimate24h(
        samples: List<Sample>, nowMs: Long, capacityMah: Int = 0
    ): Float? {
        val windowStart = nowMs - 24 * 3600 * 1000L
        val sorted = samples.filter { it.t in windowStart..nowMs }
            .sortedBy { it.t }
        var drop = 0f; var hours = 0f
        for (i in 0 until sorted.size - 1) {
            val a = sorted[i]; val b = sorted[i + 1]
            val dt = b.t - a.t
            if (dt <= 0 || dt > 60 * 60 * 1000L) continue
            // Both ends screen-off: a segment ending screen-on turned on
            // somewhere inside it, counting it all as idle dilutes the rate.
            if (a.charging || b.charging || a.screenOn || b.screenOn) continue
            val levelDrop = a.level - b.level
            if (levelDrop < 0) continue
            val counterDropPct = counterDropPct(a, b, capacityMah, levelDrop)
            drop += counterDropPct ?: levelDrop.toFloat()
            hours += dt / 3600000f
        }
        val rate = when {
            hours >= 0.25f -> drop / hours
            drop > 0.2f && hours >= 0.05f -> drop / hours
            else -> return null
        }
        return rate.takeIf { it.isFinite() && it in 0f..100f }
    }

    /** Estimated total screen-on time per full charge from an active rate. */
    fun estimatedSotMs(activePerHour: Float?): Long? =
        if (activePerHour != null && activePerHour > 0.1f)
            (100f / activePerHour * 3600000f).toLong() else null

    /** Recent rate in %/h (positive = charging) from the last [windowMs] of samples. */
    fun recentRatePerHour(samples: List<Sample>, now: Long, windowMs: Long = 3600000L): Float? {
        val recent = samples.filter { it.t >= now - windowMs }.sortedBy { it.t }
        if (recent.size < 2) return null
        val first = recent.first(); val last = recent.last()
        val hours = (last.t - first.t) / 3600000f
        if (hours < 0.05f) return null
        return (last.level - first.level) / hours
    }

    /** Minutes to reach [target] at [ratePerHour]; null when not moving toward it. */
    fun minutesToTarget(level: Int, target: Int, ratePerHour: Float?): Long? {
        if (ratePerHour == null || ratePerHour == 0f) return null
        val diff = target - level
        if (diff == 0) return 0
        if ((diff > 0) != (ratePerHour > 0)) return null
        return (diff / ratePerHour * 60f).toLong().coerceAtLeast(0)
    }

    /**
     * Charge score 0-100 for a finished session.
     * 50 points for ending near full (80-100% is ideal), up to 30 for keeping
     * peak temperature low (full marks at <=35C, zero at >=48C), up to 20 for
     * a gentle-to-moderate speed (full marks <=25%/h, zero at >=80%/h).
     */
    fun chargeScore(s: Session): Int {
        val endPart = when {
            s.endLevel in 80..100 -> 50f
            s.endLevel > 100 -> 50f
            else -> 50f * s.endLevel / 80f
        }
        val tempPart = 30f * (1f - ((s.peakTempC - 35f) / 13f).coerceIn(0f, 1f))
        val speedPart = 20f * (1f - ((s.speedPerHour - 25f) / 55f).coerceIn(0f, 1f))
        return (endPart + tempPart + speedPart).roundToInt().coerceIn(0, 100)
    }

    fun chargingSpeedLabel(watts: Float): String = when {
        watts <= 0f -> "—"
        watts < 7.5f -> "Slow"
        watts < 18f -> "Normal"
        watts < 33f -> "Fast"
        else -> "Very fast"
    }

    /**
     * Sane estimated-capacity range: 500..20000 mAh absolute, and when the
     * design capacity is known also 30%..130% of it. Sessions outside are
     * measurement garbage (bad counter, coarse %) and must not skew health.
     */
    fun isSaneCapacity(capMah: Float, designMah: Int): Boolean {
        if (!capMah.isFinite() || capMah !in 500f..20000f) return false
        if (designMah > 0 && capMah !in designMah * 0.3f..designMah * 1.3f) return false
        return true
    }

    /**
     * Sessions trusted for health: 20%+ gained, measured mAh, sane implied
     * capacity. Implied capacity under 60% of design is suspect (usually
     * integrated current undercounting, e.g. one session implying 42%
     * health on a healthy battery) and is excluded until at least 3 such
     * sessions agree — then it is probably real degradation.
     */
    fun healthSessions(sessions: List<Session>, designMah: Int = 0): List<Session> {
        val sane = sessions.filter {
            it.gained >= 20 && it.chargeMah > 0f &&
                isSaneCapacity(it.chargeMah * 100f / it.gained, designMah)
        }
        if (designMah <= 0) return sane
        val low = sane.filter { it.chargeMah * 100f / it.gained < designMah * 0.6f }
        return if (low.size >= 3) sane else sane - low.toSet()
    }

    /** Health estimate from qualifying sessions. Returns (estimated mAh, qualifying count). */
    fun estimatedCapacity(sessions: List<Session>, designMah: Int = 0): Pair<Float?, Int> {
        val caps = healthSessions(sessions, designMah)
            .mapNotNull { it.estimatedCapacityMah }
        if (caps.isEmpty()) return null to 0
        // Median resists one bad session skewing the estimate.
        val sorted = caps.sorted()
        val median = if (sorted.size % 2 == 1) sorted[sorted.size / 2]
        else (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2f
        return median to caps.size
    }


    /**
     * Best mAh for a finished charging session (v0.3.4). Integrated current
     * undercounts badly when the app was killed/sparse (health stuck on
     * Learning), so prefer charge-counter evidence: the direct plug->unplug
     * counter delta, and history-sample counter deltas inside the session
     * window scaled by the level coverage of those samples. Candidates whose
     * implied capacity is absurd (>130% of design) are rejected; among the
     * rest the one implying a capacity closest to design wins. Falls back
     * to the integrated estimate only when no counter evidence exists.
     */
    fun sessionChargeMah(
        startMs: Long, endMs: Long, gainedPercent: Int, designMah: Int,
        directCounterDeltaMah: Float, integratedMah: Float,
        samples: List<Sample>
    ): Float {
        val candidates = mutableListOf<Float>()
        if (directCounterDeltaMah > 0f) candidates += directCounterDeltaMah
        val win = samples.filter {
            it.chargeMah != null && it.t in (startMs - 30 * 60 * 1000L)..(endMs + 30 * 60 * 1000L)
        }.sortedBy { it.t }
        if (win.size >= 2) {
            val first = win.first(); val last = win.last()
            val levelDelta = last.level - first.level
            var posDelta = 0
            for (i in 0 until win.size - 1) {
                val d = win[i + 1].chargeMah!! - win[i].chargeMah!!
                if (d > 0) posDelta += d
            }
            if (posDelta > 0) {
                candidates += posDelta.toFloat()
                // Scale partial coverage up to the full session gain.
                if (gainedPercent > 0 && levelDelta in 5 until gainedPercent) {
                    candidates += posDelta * gainedPercent.toFloat() / levelDelta
                }
            }
        }
        val sane = candidates.filter { c ->
            // Implied capacity must sit in 30%..130% of design: sparse
            // samples can also UNDERcount (e.g. 140 mAh for a 40% gain),
            // which must not beat a sane integrated estimate.
            c in 1f..30000f && (gainedPercent < 5 || designMah <= 0 ||
                c * 100f / gainedPercent in designMah * 0.3f..designMah * 1.3f)
        }
        if (sane.isNotEmpty()) {
            return if (designMah > 0 && gainedPercent >= 5) {
                sane.minByOrNull {
                    kotlin.math.abs(it * 100f / gainedPercent - designMah)
                }!!
            } else sane.max()
        }
        return integratedMah.coerceAtLeast(0f)
    }

    fun healthPercent(estimatedMah: Float, designMah: Int): Float =
        if (designMah > 0) (estimatedMah * 100f / designMah).coerceIn(40f, 110f) else 0f

    /** Real charge cycles: system extra, else Shizuku, else tracked est. */
    data class Cycles(val text: String, val source: String, val real: Boolean)
    fun resolveCycles(system: Int?, shizuku: Int?, estimate: Float?): Cycles = when {
        system != null && system > 0 -> Cycles("$system", "System", true)
        shizuku != null && shizuku > 0 -> Cycles("$shizuku", "Shizuku", true)
        estimate != null && estimate > 0f ->
            Cycles("%.1f".format(estimate), "Estimated", false)
        else -> Cycles("—", "Not available yet", false)
    }

    /** Cycle count from parsed dumpsys battery fields, null if absent/bad. */
    fun cycleFromDumpsys(fields: Map<String, String>): Int? =
        fields.entries.firstOrNull { it.key.contains("cycle", true) }
            ?.value?.trim()?.toIntOrNull()?.takeIf { it in 1..100000 }

    fun cycleCount(totalChargedMah: Float, designMah: Int): Float =
        if (designMah > 0) totalChargedMah / designMah else 0f

    fun formatDuration(ms: Long): String {
        if (ms <= 0) return "0m"
        val totalMin = ms / 60000
        val h = totalMin / 60; val m = totalMin % 60
        return when {
            h >= 24 -> "${h / 24}d ${h % 24}h"
            h > 0 -> "${h}h ${m}m"
            else -> "${m}m"
        }
    }

    fun formatMinutes(min: Long?): String {
        if (min == null) return "—"
        return formatDuration(min * 60000)
    }

    /** Validate a backup JSON string's basic shape before importing. */
    fun isValidBackup(json: String): Boolean {
        val s = json.trim()
        return s.startsWith("{") && s.contains("\"app\"") &&
            (s.contains("MiraVolt")) && s.contains("\"version\"")
    }

    fun clampLevel(level: Int, scale: Int): Int =
        if (scale > 0) (level * 100 / scale).coerceIn(0, 100) else level.coerceIn(0, 100)

    fun watts(currentMa: Int, voltageMv: Int): Float =
        if (currentMa == 0 || voltageMv <= 0) 0f
        else kotlin.math.abs(currentMa) / 1000f * (voltageMv / 1000f)

    fun avgChargeSpeed(sessions: List<Session>): Float? {
        val valid = sessions.filter { it.gained > 0 && it.durationMs > 60000 }
        if (valid.isEmpty()) return null
        val gained = valid.sumOf { it.gained }
        val hours = valid.sumOf { it.durationMs } / 3600000f
        return if (hours > 0) gained / hours else null
    }

    fun pruneSamples(samples: List<Sample>, now: Long, maxAgeMs: Long = 30L * 24 * 3600 * 1000, cap: Int = 20000): List<Sample> {
        val fresh = samples.filter { it.t >= now - maxAgeMs }.sortedBy { it.t }
        return if (fresh.size > cap) fresh.takeLast(cap) else fresh
    }

    // ---- corrupt-row-safe stored-data parsing (v0.3.7) ----
    // Rows arrive as plain maps (Store converts org.json), so this stays
    // JVM-testable. One bad row is skipped and counted; every other row
    // is kept. Before v0.3.7 the first bad row silently dropped the
    // rest of the file and the next save overwrote it for good.
    data class RowParse<T>(val items: List<T>, val badRows: Int)

    // Stored rows get the same finite+range strictness as backup
    // import (isValidHistorySample/isValidSessionRow/isValidChargerRow
    // below). org.json turns 1e999 into Infinity; keeping a non-finite
    // or out-of-range value would make the next JSONObject.put throw
    // on save, so such a row is corrupt and skipped like any bad row.
    /** Latest plausible stored timestamp (2100-01-01). */
    internal const val MAX_STORED_TS = 4102444800000L

    internal fun integralIn(value: Number?, min: Long, max: Long): Boolean {
        val d = value?.toDouble() ?: return false
        return d.isFinite() && d % 1.0 == 0.0 &&
            d >= min.toDouble() && d <= max.toDouble()
    }

    /**
     * Drain a coalesced write queue: [next] hands out snapshots until
     * null, [write] persists one. A throwing write (e.g. serializing
     * a bad snapshot) is reported via [onError] and draining
     * continues with the next snapshot — one bad snapshot must never
     * block every future save.
     */
    fun <T> drainWriteQueue(
        next: () -> T?, write: (T) -> Unit, onError: (Exception) -> Unit
    ) {
        while (true) {
            val item = next() ?: return
            try {
                write(item)
            } catch (e: Exception) {
                onError(e)
            }
        }
    }

    /** History rows: t/l/c/temp required; s/mah/w optional (old files). */
    fun parseHistoryRows(rows: List<Map<String, Any?>>): RowParse<Sample> {
        val out = mutableListOf<Sample>()
        var bad = 0
        for (o in rows) {
            val t = o["t"] as? Number
            val l = o["l"] as? Number
            val c = o["c"] as? Boolean
            val temp = o["temp"] as? Number
            val s = o["s"]
            val mah = o["mah"]
            val w = o["w"]
            if (t == null || l == null || c == null || temp == null ||
                (s != null && s !is Boolean) ||
                (mah != null && mah !is Number) ||
                (w != null && w !is Number) ||
                !integralIn(t, 1, MAX_STORED_TS) ||
                !integralIn(l, 0, 100) ||
                (mah is Number && !integralIn(mah, 0, 30000)) ||
                !isValidHistorySample(
                    t.toLong(), l.toInt(), temp.toDouble(),
                    (mah as? Number)?.toInt(), MAX_STORED_TS,
                    (w as? Number)?.toDouble()
                )
            ) {
                bad++
                continue
            }
            out.add(
                Sample(
                    t.toLong(), l.toInt(), c, temp.toFloat(),
                    s as? Boolean ?: false,
                    (mah as? Number)?.toInt(),
                    (w as? Number)?.toFloat() ?: 0f
                )
            )
        }
        return RowParse(out, bad)
    }

    /** Session rows: start/end/sl/el required, rest optional. Newest first. */
    fun parseSessionRows(rows: List<Map<String, Any?>>): RowParse<Session> {
        val out = mutableListOf<Session>()
        var bad = 0
        for (o in rows) {
            val start = o["start"] as? Number
            val end = o["end"] as? Number
            val sl = o["sl"] as? Number
            val el = o["el"] as? Number
            val pw = o["pw"]; val pt = o["pt"]; val mah = o["mah"]
            val charger = o["charger"]; val plugged = o["plugged"]
            if (start == null || end == null || sl == null || el == null ||
                (pw != null && pw !is Number) ||
                (pt != null && pt !is Number) ||
                (mah != null && mah !is Number) ||
                (charger != null && charger !is String) ||
                (plugged != null && plugged !is Number) ||
                !integralIn(start, 1, MAX_STORED_TS) ||
                !integralIn(end, 1, MAX_STORED_TS) ||
                !integralIn(sl, 0, 100) ||
                !integralIn(el, 0, 100) ||
                (plugged is Number && !integralIn(plugged, 0, 31)) ||
                !isValidSessionRow(
                    start.toLong(), end.toLong(), sl.toInt(), el.toInt(),
                    (pw as? Number)?.toDouble() ?: 0.0,
                    (pt as? Number)?.toDouble() ?: 0.0,
                    (mah as? Number)?.toDouble() ?: 0.0,
                    charger as? String ?: "",
                    (plugged as? Number)?.toInt() ?: 0,
                    MAX_STORED_TS
                )
            ) {
                bad++
                continue
            }
            out.add(
                Session(
                    start.toLong(), end.toLong(), sl.toInt(), el.toInt(),
                    (pw as? Number)?.toFloat() ?: 0f,
                    (pt as? Number)?.toFloat() ?: 0f,
                    (mah as? Number)?.toFloat() ?: 0f,
                    charger as? String ?: "",
                    (plugged as? Number)?.toInt() ?: 0
                )
            )
        }
        return RowParse(out.sortedByDescending { it.end }, bad)
    }

    fun minMaxTemp(samples: List<Sample>): Pair<Float, Float>? {
        if (samples.isEmpty()) return null
        return samples.minOf { it.tempC } to samples.maxOf { it.tempC }
    }

    fun boundedTempAlert(tempC: Float, threshold: Int): Boolean = tempC >= threshold
    fun boundedChargeAlert(level: Int, threshold: Int, charging: Boolean): Boolean =
        charging && level >= threshold
    fun boundedLowAlert(level: Int, threshold: Int, charging: Boolean): Boolean =
        !charging && level <= threshold

    /** App display name: real label when resolved, else package name. */
    fun displayAppName(label: String?, pkg: String): String =
        label?.trim()?.takeIf { it.isNotEmpty() } ?: pkg

    /** Floating header top margin: status-bar inset + base gap (px). */
    fun headerTopMargin(statusInsetPx: Int, basePx: Int): Int =
        statusInsetPx.coerceAtLeast(0) + basePx

    /** Scroll content bottom padding: nav inset + dock clearance (px). */
    fun contentBottomPadding(navInsetPx: Int, dockClearancePx: Int): Int =
        navInsetPx.coerceAtLeast(0) + dockClearancePx

    fun safePercent(part: Float, whole: Float): Int =
        if (whole <= 0f) 0 else min(100, max(0, (part * 100f / whole).roundToInt()))

    /** Share of total screen time in %; zero/negative totals are safe. */
    fun sharePercent(partMs: Long, totalMs: Long): Int =
        if (totalMs <= 0L || partMs <= 0L) 0
        else min(100, max(0, (partMs * 100.0 / totalMs).roundToInt()))

    /**
     * Service master switch: OFF stops everything (boot/plug included);
     * ON resumes, with the separate start-after-boot choice on boot.
     */
    fun serviceShouldRun(
        monitoringOn: Boolean, startAfterBoot: Boolean, isBootEvent: Boolean
    ): Boolean = monitoringOn && (!isBootEvent || startAfterBoot)



    const val EFFICIENCY_CAP = 150f

    /**
     * Efficiency % = actual mAh gained vs mAh the % gain implies at design
     * capacity. Null (not reliable yet) when under 5% was gained — level %
     * is too coarse there and produced absurd values like 887%. Capped at
     * [EFFICIENCY_CAP] so a coarse-% session can never show nonsense.
     */
    fun efficiencyPercent(gainedMah: Float?, gainedPct: Int, designMah: Int): Float? {
        if (gainedMah == null || !gainedMah.isFinite() || gainedMah <= 0f) return null
        if (gainedPct < 5 || designMah <= 0) return null
        val raw = gainedMah * 100f / (gainedPct * designMah / 100f)
        if (!raw.isFinite() || raw <= 0f) return null
        return raw.coerceAtMost(EFFICIENCY_CAP)
    }

    /**
     * Design capacity priority: a valid user-entered value wins over the
     * device PowerProfile value; clearing it (0/invalid) falls back to the
     * device. Returns (mAh, source label); 0 = unknown.
     */
    fun resolveDesignCapacity(userMah: Int, deviceMah: Int): Pair<Int, String> = when {
        userMah in 500..20000 -> userMah to "entered by you"
        deviceMah in 500..20000 -> deviceMah to "read from device"
        else -> 0 to "unknown — set it in Settings"
    }

    /** Parse a design-capacity dialog field: null = invalid, 0 = clear. */
    fun parseDesignCapacityInput(text: String): Int? {
        val t = text.trim()
        if (t.isEmpty()) return 0
        val v = t.toLongOrNull() ?: return null
        return if (v in 500..20000) v.toInt() else null
    }

    // ---- Backup validation (pure rules; Store does the JSON walking) ----
    // A corrupt backup must be rejected whole, before anything is written.

    fun isValidBackupVersion(v: Int): Boolean = v == 1 || v == 2

    /**
     * Strict backup version: only an exact JSON integer 1 or 2.
     * "2", 2.0 and 2.9 are all rejected (no coercion).
     */
    fun parseBackupVersion(value: Any?): Int? =
        if (value is Int && isValidBackupVersion(value)) value else null

    /** True only for a JSON number with no fractional part (not a string). */
    fun isIntegralNumber(value: Any?): Boolean = when (value) {
        is Int, is Long -> true
        is Double -> value.isFinite() && value % 1.0 == 0.0
        is Float -> value.isFinite() && value % 1f == 0f
        else -> false
    }

    /**
     * Normalize an imported setting to the exact type its readers use.
     * SharedPreferences is type-strict: total_*_mah are read with
     * getFloat, so an integer in a backup must be stored via putFloat —
     * putInt would make every later getFloat throw ClassCastException
     * (crash loop). Same for Int-read keys arriving as Long, and the
     * Long-read battery_replaced_on arriving as Int: JSON parses the
     * Clear value 0 as Int, and putInt would crash every getLong.
     * Audit (v0.3.5 fix2): every exportable numeric key is listed here
     * by reader type — Float: total_*_mah; Long: battery_replaced_on;
     * Int: all below. Boolean/String keys pass through (validation
     * already rejects wrong types for them).
     */
    fun normalizeImportedSetting(key: String, value: Any): Any = when (key) {
        "total_charged_mah", "total_discharged_mah" ->
            (value as Number).toFloat()
        "battery_replaced_on", "calibration_last_ms" ->
            (value as Number).toLong()
        "accent", "alert_charge_at", "alert_low_at", "alert_temp_at",
        "design_capacity", "wake_hour", "wake_minute", "streak_target",
        "quiet_start", "quiet_end", "alert_volume", "alert_die_by_hours",
        "new_session_mode", "notif_icon_type", "notif_appearance",
        "notif_refresh_sec", "accent_custom", "animation_intensity" ->
            (value as Number).toInt()
        else -> value
    }

    /**
     * Backup export filter: transient runtime state (alert/session/
     * period/cable/hz-test markers) must never be exported — import
     * only accepts the allowlist in isValidSettingValue, so exporting
     * a transient key would make our own backup unrestorable.
     */
    fun isExportableSettingKey(key: String): Boolean =
        !key.startsWith("alert_fired") && !key.startsWith("active_session") &&
            !key.startsWith("last_") && !key.startsWith("active_cable") &&
            !key.startsWith("hz_test_active") && !key.startsWith("period_")

    /** Known settings keys with type + range checks. Unknown key = invalid. */
    fun isValidSettingValue(key: String, value: Any?): Boolean {
        fun intIn(range: IntRange): Boolean = when (value) {
            is Int -> value in range
            is Long -> value in range.first.toLong()..range.last.toLong()
            else -> false
        }
        fun bool(): Boolean = value is Boolean
        fun str(maxLen: Int): Boolean = value is String && value.length <= maxLen
        return when (key) {
            "theme" -> value is String &&
                value in setOf("system", "light", "dark", "amoled")
            // Accent is clamped on import/access, but must still be a number.
            "accent" -> value is Int || value is Long
            // v0.4.0 custom wheel colour: opaque ARGB only.
            "accent_custom" -> (value is Int || value is Long) &&
                validCustomAccent(value.toInt()) &&
                value.toLong() == value.toInt().toLong()
            "monitoring", "monitor_notif", "rich_notif", "unplug_summary",
            "alert_charge_on", "alert_low_on", "alert_temp_on", "alert_die_by_on",
            "alert_limit80_on", "calibration_reminder_on",
            "streak_notif", "quiet_on", "charging_screen", "glass_style",
            "notif_lockscreen", "notif_keep_top",
            "notif_no_update_screen_off", "notif_show_drain",
            "notif_show_screen", "notif_show_sleep",
            "dynamic_colours", "motion_on", "vibration_on",
            "v047_defaults_done" -> bool()
            "dual_cell", "cells_series", "close_inactivity",
            "exclude_recents", "start_after_boot" -> bool()
            "new_session_mode" -> intIn(0..2)
            "calibration_last_ms" -> value is Number &&
                value.toDouble() == value.toLong().toDouble() &&
                value.toLong() in 0L..4102444800000L
            "battery_replaced_on" -> value is Number &&
                value.toDouble() == value.toLong().toDouble() &&
                value.toLong() in 0L..4102444800000L
            "notif_icon_type" -> intIn(0..3)
            "notif_appearance" -> intIn(0..2)
            "notif_refresh_sec" -> value is Number &&
                value.toInt() in setOf(5, 15, 30, 60) &&
                value.toDouble() == value.toInt().toDouble()
            "quiet_start", "quiet_end" -> intIn(0..23)
            "alert_volume" -> intIn(0..2)
            "animation_intensity" -> intIn(0..2)
            "recent_colours" -> str(200) && parseRecentColours(value as String).let { it.size <= 8 && (value.isEmpty() || it.isNotEmpty()) }
            "alert_die_by_hours" -> intIn(1..12)
            "alert_charge_at" -> intIn(1..100)
            "alert_low_at" -> intIn(0..99)
            "alert_temp_at" -> intIn(20..80)
            "design_capacity" -> intIn(0..0) || intIn(500..20000)
            "wake_hour" -> intIn(0..23)
            "wake_minute" -> intIn(0..59)
            "streak_target" -> intIn(50..100)
            "total_charged_mah", "total_discharged_mah" ->
                value is Number && value.toDouble().isFinite() &&
                    value.toDouble() in 0.0..10_000_000.0
            "hz_segments", "streak_days" -> str(200_000)
            "shutdown_log" -> str(20_000)
            else -> false
        }
    }

    fun clampAccentIndex(index: Int, accentCount: Int): Int =
        if (accentCount <= 0) 0 else index.coerceIn(0, accentCount - 1)

    fun isValidHistorySample(
        t: Long, level: Int, tempC: Double, chargeMah: Int?, nowMs: Long,
        watts: Double? = null
    ): Boolean =
        t > 0 && t <= nowMs + 24 * 3600 * 1000L && level in 0..100 &&
            tempC.isFinite() && tempC in -20.0..80.0 &&
            (chargeMah == null || chargeMah in 0..30000) &&
            (watts == null || (watts.isFinite() && watts in 0.0..300.0))

    fun isValidSessionRow(
        start: Long, end: Long, startLevel: Int, endLevel: Int,
        peakWatts: Double, peakTempC: Double, chargeMah: Double,
        chargerId: String, plugged: Int, nowMs: Long
    ): Boolean =
        start > 0 && end >= start && end <= nowMs + 24 * 3600 * 1000L &&
            end - start <= 30L * 24 * 3600 * 1000 &&
            startLevel in 0..100 && endLevel in 0..100 &&
            peakWatts.isFinite() && peakWatts in 0.0..300.0 &&
            peakTempC.isFinite() && peakTempC in -20.0..80.0 &&
            chargeMah.isFinite() && chargeMah in 0.0..30000.0 &&
            chargerId.length <= 100 && plugged in 0..31

    fun isValidChargerRow(
        id: String, name: String, plugged: Int, typicalVoltageMv: Int,
        peakWatts: Double, firstSeen: Long, lastSeen: Long,
        verdict: String, note: String
    ): Boolean =
        id.isNotEmpty() && id.length <= 100 && name.length <= 60 &&
            plugged in 0..31 && typicalVoltageMv in 0..30000 &&
            peakWatts.isFinite() && peakWatts in 0.0..300.0 &&
            firstSeen >= 0 && lastSeen >= 0 &&
            verdict.length <= 100 && note.length <= 500

    data class ChargingDetail(
        val durationMs: Long, val gainedPercent: Int, val gainedMah: Float?,
        val screenOnPercent: Int, val screenOffPercent: Int,
        val screenOnMah: Float?, val screenOffMah: Float?,
        val screenOnMs: Long, val screenOffMs: Long,
        val speedPerHour: Float?, val screenOnSpeedPerHour: Float?,
        val screenOffSpeedPerHour: Float?,
        val avgMa: Float?, val screenOnAvgMa: Float?, val screenOffAvgMa: Float?,
        val wearCycles: Float?, val efficiencyPercent: Float?,
        val efficiencyNote: String
    )

    /**
     * AccuBattery-style charging detail from session samples (original
     * implementation). mAh splits come from the charge counter when
     * samples carry it; efficiency = actual mAh gained vs the mAh the
     * percentage gain implies at design capacity. Values far from 100%
     * are measurement variance (level % is coarse), labelled as such.
     */
    fun chargingDetail(
        samples: List<Sample>, sessionStartMs: Long, nowMs: Long,
        startLevel: Int, currentLevel: Int, designMah: Int,
        counterGainedMah: Float? = null
    ): ChargingDetail {
        val sorted = samples.filter { it.t >= sessionStartMs }.sortedBy { it.t }
        var onPct = 0; var offPct = 0
        var onMah = 0f; var offMah = 0f; var mahSeen = false
        var onMs = 0L; var offMs = 0L
        for (i in 0 until sorted.size - 1) {
            val a = sorted[i]; val b = sorted[i + 1]
            val dt = b.t - a.t
            if (dt <= 0 || dt > 30 * 60 * 1000L) continue
            if (!a.charging && !b.charging) continue
            val pct = max(0, b.level - a.level)
            val mahDelta = if (a.chargeMah != null && b.chargeMah != null)
                max(0, b.chargeMah - a.chargeMah).toFloat() else null
            if (a.screenOn) {
                onPct += pct; onMs += dt
                if (mahDelta != null) { onMah += mahDelta; mahSeen = true }
            } else {
                offPct += pct; offMs += dt
                if (mahDelta != null) { offMah += mahDelta; mahSeen = true }
            }
        }
        val duration = max(0L, nowMs - sessionStartMs)
        val gainedPct = max(0, currentLevel - startLevel)
        val gainedMah = counterGainedMah?.takeIf { it > 0 }
            ?: if (mahSeen && onMah + offMah > 0) onMah + offMah else null
        fun speed(pct: Int, ms: Long): Float? =
            if (ms >= 60000) pct * 3600000f / ms else null
        fun avgMa(mah: Float?, ms: Long): Float? =
            if (mah != null && ms >= 60000) mah * 3600000f / ms else null
        val wear = when {
            gainedMah != null && designMah > 0 -> gainedMah / designMah
            gainedPct > 0 -> gainedPct / 100f
            else -> null
        }
        val efficiency = efficiencyPercent(gainedMah, gainedPct, designMah)
        val note = when {
            gainedPct in 1..4 ->
                "Efficiency not reliable yet — under 5% charged, level % is too coarse."
            efficiency == null -> "Efficiency needs charge-counter data (estimate)."
            efficiency >= EFFICIENCY_CAP ->
                "Capped at ${EFFICIENCY_CAP.toInt()}% — raw value was higher; " +
                    "level % is coarse, so this varies a lot. Estimate only."
            efficiency > 110f || efficiency < 50f ->
                "Estimate — level % is coarse, so this varies a lot on short sessions."
            else -> "Estimate from charge counter vs design capacity."
        }
        return ChargingDetail(
            durationMs = duration, gainedPercent = gainedPct, gainedMah = gainedMah,
            screenOnPercent = onPct, screenOffPercent = offPct,
            screenOnMah = if (mahSeen) onMah else null,
            screenOffMah = if (mahSeen) offMah else null,
            screenOnMs = onMs, screenOffMs = offMs,
            speedPerHour = speed(gainedPct, duration),
            screenOnSpeedPerHour = speed(onPct, onMs),
            screenOffSpeedPerHour = speed(offPct, offMs),
            avgMa = avgMa(gainedMah, duration),
            screenOnAvgMa = avgMa(if (mahSeen) onMah else null, onMs),
            screenOffAvgMa = avgMa(if (mahSeen) offMah else null, offMs),
            wearCycles = wear, efficiencyPercent = efficiency,
            efficiencyNote = note
        )
    }

    /**
     * "0.045 cycles (28% → 33%)" for the charging-detail Battery wear row.
     * Literal percent signs must be escaped as %% in a format string; the
     * unescaped form crashed with UnknownFormatConversionException ('→').
     */
    fun wearText(cycles: Float, startLevel: Int, currentLevel: Int): String =
        "%.3f cycles (%d%% \u2192 %d%%)".format(cycles, startLevel, currentLevel)


    data class DischargePeriod(
        val start: Long, val end: Long, val startLevel: Int, val endLevel: Int,
        val screenOnMs: Long, val lostMah: Float?
    ) {
        val durationMs: Long get() = max(0L, end - start)
        val dropped: Int get() = startLevel - endLevel
        val screenOnPercent: Float
            get() = if (durationMs > 0) screenOnMs * 100f / durationMs else 0f
    }

    /** Derive discharge periods (unplug to next plug) from history samples. */
    fun dischargePeriods(samples: List<Sample>): List<DischargePeriod> {
        val sorted = samples.sortedBy { it.t }
        val out = mutableListOf<DischargePeriod>()
        var run = mutableListOf<Sample>()
        fun flush() {
            if (run.size >= 2) {
                var screenOn = 0L
                for (i in 0 until run.size - 1) {
                    val dt = run[i + 1].t - run[i].t
                    // Cap each gap at 30 min: a long unobserved gap (app
                    // killed, phone off) must not count fully as screen-on.
                    if (run[i].screenOn && dt > 0)
                        screenOn += min(dt, 30 * 60 * 1000L)
                }
                val firstMah = run.firstOrNull { it.chargeMah != null }?.chargeMah
                val lastMah = run.lastOrNull { it.chargeMah != null }?.chargeMah
                val lost = if (firstMah != null && lastMah != null && firstMah > lastMah)
                    (firstMah - lastMah).toFloat() else null
                val period = DischargePeriod(
                    run.first().t, run.last().t, run.first().level, run.last().level,
                    screenOn, lost
                )
                if (period.durationMs >= 10 * 60000L && period.dropped > 0) out.add(period)
            }
            run = mutableListOf()
        }
        for (s in sorted) {
            if (s.charging) flush() else run.add(s)
        }
        flush()
        return out
    }

    data class HealthEstimate(
        val estimatedMah: Float?, val validSessions: Int,
        val totalPercentCharged: Int, val totalMahCharged: Float,
        val points: List<Pair<Long, Float>> // (session end, capacity estimate)
    )

    /**
     * Health from moving average of the last 5 valid sessions.
     * Valid = charged at least 20% with measured mAh (stated in UI).
     */
    fun healthEstimate(sessions: List<Session>, designMah: Int = 0): HealthEstimate {
        val valid = healthSessions(sessions, designMah).sortedBy { it.end }
        val points = valid.map {
            it.end to tempCorrectedCapacity(it.chargeMah * 100f / it.gained, it.peakTempC)
        }
        val last5 = points.takeLast(5)
        val avg = if (last5.isEmpty()) null
            else last5.sumOf { it.second.toDouble() }.toFloat() / last5.size
        return HealthEstimate(
            estimatedMah = avg,
            validSessions = valid.size,
            totalPercentCharged = valid.sumOf { it.gained },
            totalMahCharged = valid.sumOf { it.chargeMah.toDouble() }.toFloat(),
            points = points
        )
    }

    /** Linear regression slope/intercept for (x,y) points; null if degenerate. */
    fun trendLine(points: List<Pair<Long, Float>>): Pair<Double, Double>? {
        if (points.size < 2) return null
        val x0 = points.first().first.toDouble()
        val xs = points.map { (it.first - x0) / 86400000.0 } // days
        val ys = points.map { it.second.toDouble() }
        val mx = xs.average(); val my = ys.average()
        var num = 0.0; var den = 0.0
        for (i in xs.indices) { num += (xs[i] - mx) * (ys[i] - my); den += (xs[i] - mx) * (xs[i] - mx) }
        if (den == 0.0) return null
        val slope = num / den
        return slope to (my - slope * mx)
    }

    /** Last time battery was full: session ending >=99% or a 100% sample. */
    fun lastFullChargeMs(sessions: List<Session>, samples: List<Sample>): Long? {
        val fromSessions = sessions.filter { it.endLevel >= 99 }.maxOfOrNull { it.end }
        val fromSamples = samples.filter { it.level >= 100 }.maxOfOrNull { it.t }
        return listOfNotNull(fromSessions, fromSamples).maxOrNull()
    }

    // ---- Live current / voltage normalization (v0.2.1 phone-test fix) ----
    // ColorOS and some OEMs report CURRENT_NOW in mA instead of the
    // documented uA, or return 0 / Integer.MIN_VALUE. Dividing an mA
    // value by 1000 gave 0 mA on Dravion's OPPO, so magnitude decides units.

    /**
     * Normalize a raw current reading to signed mA (+ charging, - discharging).
     * Units by magnitude: |raw| > 10000 is uA (documented; 15000 uA = 15 mA),
     * |raw| <= 10000 is mA (ColorOS-style reporters; a phone battery never
     * legitimately exceeds ~10 A, so the ranges only overlap in theory).
     *
     * Exact +/-1000 is ambiguous: OPPO PLG110 returns -1000 uA as an
     * unavailable sentinel while charging, but a genuine 1000 mA reading
     * must not be rejected. When a charge-counter delta estimate exists and
     * contradicts 1000 mA by >250 mA, treat it as the sentinel (null, so
     * the fallback chain uses the delta). Otherwise accept 1000 mA.
     */
    fun normalizeCurrentMa(
        raw: Int?, charging: Boolean, counterDeltaMa: Int? = null
    ): Int? {
        if (raw == null || raw == Int.MIN_VALUE || raw == 0) return null
        if (raw == 1000 || raw == -1000) {
            if (counterDeltaMa != null &&
                kotlin.math.abs(kotlin.math.abs(counterDeltaMa) - 1000) > 250
            ) return null
            return if (charging) 1000 else -1000
        }
        val mag = kotlin.math.abs(raw.toLong())
        val ma = if (mag > 10000) (mag / 1000).toInt() else mag.toInt() // uA vs mA units
        if (ma <= 0 || ma > 20000) return null
        return if (charging) ma else -ma
    }

    /** Normalize a raw voltage reading to mV (handles V and uV reporters). */
    fun normalizeVoltageMv(raw: Int?): Int {
        if (raw == null || raw == Int.MIN_VALUE || raw <= 0) return 0
        return when {
            raw < 100 -> raw * 1000           // whole volts (OPPO returns 3 or 4)
            raw > 20000 -> raw / 1000        // microvolts
            else -> raw                      // millivolts (documented)
        }
    }

    /** Estimate current from charge-counter (uAh) change over time. */
    fun estimateCurrentMaFromChargeDelta(
        prevUah: Int?, nowUah: Int?, dtMs: Long, charging: Boolean
    ): Int? {
        if (prevUah == null || nowUah == null || dtMs < 3000 || dtMs > 600000) return null
        val deltaUah = nowUah.toLong() - prevUah.toLong()
        if (deltaUah == 0L) return null
        val ma = (kotlin.math.abs(deltaUah) * 3600000L / dtMs / 1000L).toInt()
        if (ma <= 0 || ma > 20000) return null
        return if (charging) ma else -ma
    }

    /** Estimate current from energy-counter (nWh) change over time. */
    fun estimateCurrentMaFromEnergyDelta(
        prevNwh: Long?, nowNwh: Long?, dtMs: Long, voltageMv: Int, charging: Boolean
    ): Int? {
        if (prevNwh == null || nowNwh == null || dtMs < 3000 || dtMs > 600000) return null
        if (voltageMv <= 0) return null
        val deltaNwh = kotlin.math.abs(nowNwh - prevNwh)
        if (deltaNwh == 0L) return null
        val watts = deltaNwh.toDouble() * 3600000.0 / dtMs / 1_000_000_000.0
        val ma = (watts * 1000.0 / (voltageMv / 1000.0)).toInt()
        if (ma <= 0 || ma > 20000) return null
        return if (charging) ma else -ma
    }

    data class CurrentPick(val ma: Int?, val source: String)

    /** Fallback chain: CURRENT_NOW, CURRENT_AVERAGE, charge delta, energy delta, Shizuku. */
    fun pickCurrent(
        nowRaw: Int?, averageRaw: Int?, chargeDeltaMa: Int?,
        energyDeltaMa: Int?, shizukuMa: Int?, charging: Boolean
    ): CurrentPick {
        normalizeCurrentMa(nowRaw, charging, chargeDeltaMa)
            ?.let { return CurrentPick(it, "device sensor") }
        normalizeCurrentMa(averageRaw, charging, chargeDeltaMa)
            ?.let { return CurrentPick(it, "device average") }
        chargeDeltaMa?.let { return CurrentPick(it, "estimated from charge counter") }
        energyDeltaMa?.let { return CurrentPick(it, "estimated from energy counter") }
        shizukuMa?.let { return CurrentPick(it, "Shizuku") }
        return CurrentPick(null, "not reported by device")
    }

    /** Parse current/voltage from `dumpsys batteryproperties` text. Returns (mA, mV). */
    fun parseBatteryProperties(text: String, charging: Boolean): Pair<Int?, Int> {
        fun find(vararg keys: String): Int? {
            for (key in keys) {
                val m = Regex(
                    Regex.escape(key) + "\\s*[:=]\\s*(-?[0-9]+)",
                    RegexOption.IGNORE_CASE
                ).find(text)
                if (m != null) return m.groupValues[1].toIntOrNull()
            }
            return null
        }
        val current = normalizeCurrentMa(
            find("batteryCurrentNow", "current now", "currentNow", "batteryCurrentAverage"),
            charging
        )
        val voltage = normalizeVoltageMv(find("batteryVoltage", "voltage"))
        return current to voltage
    }

    fun formatWakeTime(hour24: Int, minute: Int): String {
        val h = hour24.coerceIn(0, 23); val m = minute.coerceIn(0, 59)
        val ampm = if (h < 12) "AM" else "PM"
        val h12 = if (h % 12 == 0) 12 else h % 12
        return "%d:%02d %s".format(h12, m, ampm)
    }

    // ---- Shizuku dumpsys parsing (read-only extras) ----

    /** Parse `dumpsys battery` (+ batteryproperties) "key: value" lines. */
    fun parseDumpsysBattery(text: String): Map<String, String> {
        val wanted = listOf(
            "AC powered", "USB powered", "Wireless powered",
            "Max charging current", "Max charging voltage",
            "Charge counter", "status", "health", "present",
            "level", "scale", "voltage", "temperature", "technology",
            "cycle count", "Cycle count", "Battery cycle count"
        )
        val out = linkedMapOf<String, String>()
        for (line in text.lineSequence()) {
            val trimmed = line.trim()
            val idx = trimmed.indexOf(':')
            if (idx <= 0) continue
            val key = trimmed.substring(0, idx).trim()
            val value = trimmed.substring(idx + 1).trim()
            if (key in wanted && value.isNotEmpty() && key !in out) {
                out[key] = value
            }
        }
        return out
    }

    /**
     * Parse the "Estimated power use (mAh)" section of `dumpsys batterystats`.
     * Returns (label, mAh) sorted descending, capacity/computed lines excluded.
     */
    fun parsePowerUse(text: String): List<Pair<String, Float>> {
        val out = mutableListOf<Pair<String, Float>>()
        var inSection = false
        for (line in text.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("Estimated power use")) {
                inSection = true
                continue
            }
            if (!inSection) continue
            if (trimmed.isEmpty()) {
                if (out.isNotEmpty()) break else continue
            }
            if (trimmed.startsWith("Capacity:") || trimmed.startsWith("Computed drain")) {
                continue
            }
            // Lines look like: "Screen: 456" or "com.example.app: 123 ( ... )"
            // or "Uid u0a123: 45.6 ( fg: ... )"
            val match = Regex("""^(.+?):\s*([0-9]+(?:\.[0-9]+)?)\b""").find(trimmed)
                ?: continue
            val label = match.groupValues[1].trim()
            val mah = match.groupValues[2].toFloatOrNull() ?: continue
            if (label.length in 1..60 && mah > 0f) out.add(label to mah)
            if (out.size >= 40) break
        }
        return out.sortedByDescending { it.second }
    }

    /** Parse time summary lines from `dumpsys batterystats`. */
    fun parseBatterystatsTimes(text: String): Map<String, String> {
        val wanted = listOf(
            "Time on battery", "Screen on", "Screen off",
            "Total run time", "Battery time remaining", "Charge time remaining"
        )
        val out = linkedMapOf<String, String>()
        for (line in text.lineSequence()) {
            val trimmed = line.trim()
            for (key in wanted) {
                if (trimmed.startsWith("$key:") && key !in out) {
                    out[key] = trimmed.substring(key.length + 1).trim()
                }
            }
        }
        return out
    }

    // ---- v0.3.0 ----

    data class PowerStats(
        val peakChargingW: Float?, val avgChargingW: Float?,
        val peakDischargingW: Float?, val avgDischargingW: Float?,
        val readings: Int
    )

    /** Peak/average power from samples that actually reported watts (> 0). */
    fun powerStats(samples: List<Sample>): PowerStats {
        val charging = samples.filter { it.charging && it.watts > 0f }.map { it.watts }
        val discharging = samples.filter { !it.charging && it.watts > 0f }.map { it.watts }
        fun avg(v: List<Float>) = if (v.isEmpty()) null else v.average().toFloat()
        return PowerStats(
            charging.maxOrNull(), avg(charging),
            discharging.maxOrNull(), avg(discharging),
            charging.size + discharging.size
        )
    }

    data class HeatStatus(val level: Int, val label: String, val advice: String)

    /** level 0 normal, 1 warm, 2 hot, 3 overheating. Thresholds 35/40/45 C. */
    fun heatStatus(tempC: Float): HeatStatus = when {
        tempC >= 45f -> HeatStatus(
            3, "Overheating",
            "Battery is very hot. Stop charging, move to a cool place, close heavy apps."
        )
        tempC >= 40f -> HeatStatus(
            2, "Hot",
            "Battery is hot. Charging will slow down; avoid gaming while charging."
        )
        tempC >= 35f -> HeatStatus(
            1, "Warm", "Slightly warm — normal during fast charging or gaming."
        )
        else -> HeatStatus(0, "Normal", "Temperature is in the healthy range.")
    }

    data class DeepSleep(
        val observedMs: Long, val screenOffMs: Long,
        val screenOffPercent: Int, val longestStretchMs: Long,
        val verdict: String
    )

    /**
     * Deep sleep = screen-off share of observed discharging time in the last
     * 24h. Gaps over 30 min are not counted (app may have been killed), the
     * same honesty rule as drainStats.
     */
    fun deepSleep(samples: List<Sample>, nowMs: Long): DeepSleep {
        val windowStart = nowMs - 24 * 3600 * 1000L
        val sorted = samples.filter { it.t >= windowStart && it.t <= nowMs }
            .sortedBy { it.t }
        var observed = 0L; var off = 0L
        var stretch = 0L; var longest = 0L
        for (i in 0 until sorted.size - 1) {
            val a = sorted[i]; val b = sorted[i + 1]
            val dt = b.t - a.t
            if (a.charging || b.charging || dt <= 0 || dt > 30 * 60 * 1000L) {
                stretch = 0L
                continue
            }
            observed += dt
            if (!a.screenOn) {
                off += dt
                stretch += dt
                if (stretch > longest) longest = stretch
            } else {
                stretch = 0L
            }
        }
        val pct = if (observed > 0) (off * 100 / observed).toInt() else 0
        val verdict = when {
            observed < 3600000L -> "Not enough data yet — needs a few hours off charger."
            pct >= 70 -> "Sleeping well. Background drain should stay low."
            pct >= 45 -> "Fair sleep. Some wake-ups are eating standby time."
            else -> "Poor sleep. Check Vampire apps in Smart for background drain."
        }
        return DeepSleep(observed, off, pct, longest, verdict)
    }

    /** Plain-text battery report for the Android share sheet. */
    fun reportText(
        level: Int, stateLabel: String, tempC: Float, watts: Float,
        healthPercent: Float?, designMah: Int, estimatedMah: Float?,
        cycles: Float?, activePerHour: Float?, idlePerHour: Float?,
        deepSleepPercent: Int?, versionName: String
    ): String {
        fun pct(v: Float?) = v?.let { "%.0f%%".format(it) } ?: "not enough data yet"
        fun rate(v: Float?) = v?.let { "%.1f %%/h".format(it) } ?: "not enough data yet"
        val lines = mutableListOf(
            "MiraVolt battery report (v$versionName)",
            "Level: $level% ($stateLabel)",
            "Temperature: ${"%.1f".format(tempC)} C (${heatStatus(tempC).label})"
        )
        if (watts > 0f) lines.add("Power now: ${"%.1f".format(watts)} W")
        lines.add("Battery health: ${pct(healthPercent)}")
        if (designMah > 0) lines.add(
            "Capacity: ${estimatedMah?.let { "%.0f".format(it) } ?: "?"} / $designMah mAh (estimated / design)"
        )
        lines.add("Charge cycles (est.): ${cycles?.let { "%.1f".format(it) } ?: "not enough data yet"}")
        lines.add("Active drain: ${rate(activePerHour)}")
        lines.add("Idle drain: ${rate(idlePerHour)}")
        lines.add(
            "Deep sleep (24h): ${deepSleepPercent?.let { "$it% screen-off" } ?: "not enough data yet"}"
        )
        lines.add("Measured on-device by MiraVolt. Estimates, not lab values.")
        return lines.joinToString("\n")
    }

    // ---- v0.3.2 rich notification + precise level ----

    /**
     * Precise level % from remaining charge counter / capacity.
     * Capacity should be estimated actual capacity when known, else design.
     * Null when counter/capacity missing or result disagrees wildly with the
     * system level (counter semantics vary by OEM) — never fake precision.
     */
    fun precisePercent(
        counterMah: Int?, capacityMah: Int, level: Int, designMah: Int = 0
    ): Float? {
        if (counterMah == null || counterMah <= 0) return null
        fun attempt(capacity: Int): Float? {
            if (capacity !in 500..20000) return null
            val pct = counterMah * 100f / capacity
            if (!pct.isFinite() || pct < 0f || pct > 105f) return null
            if (kotlin.math.abs(pct - level) > 15f) return null
            return pct.coerceIn(0f, 100f)
        }
        // An estimated capacity far below design is unreliable (bad health
        // session): go straight to design capacity. Otherwise fall back
        // to design when the estimate hides a perfectly good counter
        // reading (5611 mAh at 80% showed "Not available", v0.3.3 bug).
        if (designMah in 500..20000 && capacityMah < designMah * 0.6f) {
            return attempt(designMah)
        }
        return attempt(capacityMah)
            ?: if (designMah != capacityMah) attempt(designMah) else null
    }

    data class PeriodStats(
        val durationMs: Long,
        val screenOnMs: Long, val screenOffMs: Long,
        val screenOnMah: Float?, val screenOffMah: Float?,
        val screenOnPercent: Float?, val screenOffPercent: Float?,
        val totalMah: Float?, val totalPercent: Float?
    )

    /**
     * Screen on/off split for the current charge/discharge period.
     * mAh from charge-counter deltas per segment (attributed to the screen
     * state at segment start); % from mAh/capacity, else level deltas.
     * Screen-on gaps capped at 30 min (unobserved time is not claimed);
     * screen-off is the remainder of the period.
     */
    fun periodStats(
        samples: List<Sample>, startMs: Long, nowMs: Long,
        charging: Boolean, capacityMah: Int
    ): PeriodStats {
        val sorted = samples.filter { it.t in startMs..nowMs }.sortedBy { it.t }
        var onMs = 0L
        var onMah = 0f; var offMah = 0f; var mahSeen = false
        var onPctLevel = 0f; var offPctLevel = 0f
        for (i in 0 until sorted.size - 1) {
            val a = sorted[i]; val b = sorted[i + 1]
            val dt = b.t - a.t
            if (dt <= 0) continue
            if (a.screenOn) onMs += min(dt, 30 * 60 * 1000L)
            val mahDelta = if (a.chargeMah != null && b.chargeMah != null) {
                val d = if (charging) b.chargeMah - a.chargeMah
                    else a.chargeMah - b.chargeMah
                max(0, d).toFloat()
            } else null
            val pctDelta = max(0f, if (charging) (b.level - a.level).toFloat()
                else (a.level - b.level).toFloat())
            if (a.screenOn) {
                onPctLevel += pctDelta
                if (mahDelta != null) { onMah += mahDelta; mahSeen = true }
            } else {
                offPctLevel += pctDelta
                if (mahDelta != null) { offMah += mahDelta; mahSeen = true }
            }
        }
        val duration = max(0L, nowMs - startMs)
        onMs = min(onMs, duration)
        fun pct(mah: Float, levelPct: Float): Float? = when {
            mahSeen && capacityMah in 500..20000 -> mah * 100f / capacityMah
            mahSeen -> null
            else -> levelPct
        }
        val onPct = pct(onMah, onPctLevel)
        val offPct = pct(offMah, offPctLevel)
        return PeriodStats(
            durationMs = duration,
            screenOnMs = onMs, screenOffMs = duration - onMs,
            screenOnMah = if (mahSeen) onMah else null,
            screenOffMah = if (mahSeen) offMah else null,
            screenOnPercent = onPct, screenOffPercent = offPct,
            totalMah = if (mahSeen) onMah + offMah else null,
            totalPercent = if (onPct != null && offPct != null) onPct + offPct else null
        )
    }

    data class SleepSplit(val deepSleepMs: Long, val awakeMs: Long)

    /**
     * Deep sleep vs screen-off awake from clock deltas:
     * elapsedRealtime includes deep sleep, uptimeMillis excludes it, so
     * deep = elapsedDelta - uptimeDelta, clamped to screen-off time.
     * Null on invalid deltas (e.g. reboot reset the baselines).
     */
    fun sleepSplit(
        periodMs: Long, screenOnMs: Long,
        elapsedDeltaMs: Long, uptimeDeltaMs: Long
    ): SleepSplit? {
        if (periodMs < 0 || elapsedDeltaMs < 0 || uptimeDeltaMs < 0) return null
        if (uptimeDeltaMs > elapsedDeltaMs + 5000) return null
        val screenOff = max(0L, periodMs - screenOnMs)
        val deep = (elapsedDeltaMs - uptimeDeltaMs).coerceIn(0L, screenOff)
        return SleepSplit(deep, screenOff - deep)
    }

    /** Short duration for notification lines: 4s, 9m, 1h 5m, 2d 3h. */
    fun formatDurationShort(ms: Long): String {
        if (ms < 60000) return "${max(0L, ms) / 1000}s"
        return formatDuration(ms)
    }

    data class NotifContent(val title: String, val collapsed: String, val lines: List<String>)

    /**
     * Rich monitor notification text (original wording). Charging shows the
     * charged split + speed; discharging shows active/idle drain, used
     * split and deep sleep/awake. Missing data says Measuring, never fake.
     */
    fun richNotification(
        charging: Boolean, level: Int, precisePct: Float?,
        currentMa: Int?, watts: Float, voltageApprox: Boolean, tempC: Float,
        period: PeriodStats,
        activePerHour: Float?, idlePerHour: Float?,
        sleep: SleepSplit?,
        idleEstimated: Boolean = false,
        showDrain: Boolean = true,
        showScreen: Boolean = true,
        showSleep: Boolean = true
    ): NotifContent {
        val approx = if (voltageApprox) "~" else ""
        val nowPart = when {
            currentMa != null && watts > 0f ->
                "Now: ${kotlin.math.abs(currentMa)} mA ($approx${"%.1f".format(watts)} W)"
            currentMa != null -> "Now: ${kotlin.math.abs(currentMa)} mA"
            else -> "Now: measuring current"
        }
        val title = "$nowPart • ${"%.1f".format(tempC)}°C"
        // v0.4.3: no precise-estimate percent in the notification (it
        // confused vs the phone level); collapsed shows plain level,
        // time left, and the Used/Charged period split instead.
        val state = if (charging) "Charging" else "Discharging"
        val periodText = if (charging) {
            val gained = period.totalPercent?.let { "+%.1f%%".format(it) }
            if (gained != null) "Charged $gained in ${formatDurationShort(period.durationMs)}"
            else "Charged measuring"
        } else {
            val used = period.totalPercent?.let { "%.1f%%".format(it) }
            val mah = period.totalMah?.let { " (${"%.0f".format(it)} mAh)" } ?: ""
            if (used != null) "Used $used$mah in ${formatDurationShort(period.durationMs)}"
            else "Used measuring"
        }
        val ratePerHour = if (!charging && period.durationMs >= 60000 &&
            period.totalPercent != null && period.totalPercent > 0f)
            period.totalPercent * 3600000f / period.durationMs else null
        val leftText = timeLeftMinutes(level, ratePerHour)
            ?.let { " • ${formatMinutes(it)} left" } ?: ""
        val collapsed = "$level% • $state$leftText • $periodText"
        fun split(label: String, ms: Long, pct: Float?, mah: Float?): String {
            val pctText = pct?.let { "%.1f%%".format(it) } ?: "—%"
            val mahText = mah?.let { " (${"%.0f".format(it)} mAh)" } ?: ""
            return "$label: ${formatDurationShort(ms)} • $pctText$mahText"
        }
        val lines = mutableListOf<String>()
        if (charging) {
            val gained = period.totalPercent?.let { "+%.1f%%".format(it) } ?: "measuring"
            val mah = period.totalMah?.let { " (${"%.0f".format(it)} mAh)" } ?: ""
            val speed = if (period.durationMs >= 60000 && period.totalPercent != null)
                " • ${"%.1f".format(period.totalPercent * 3600000f / period.durationMs)}%/h"
                else ""
            lines.add("Charged: $gained$mah in ${formatDurationShort(period.durationMs)}$speed")
        } else {
            fun drain(v: Float?) = v?.let { "%.1f%%/h".format(it) } ?: "Measuring"
            val idleText = drain(idlePerHour) +
                if (idlePerHour != null && idleEstimated) " est." else ""
            if (showDrain)
                lines.add("Active drain: ${drain(activePerHour)} • Idle drain: $idleText")
            val used = period.totalPercent?.let { "%.1f%%".format(it) } ?: "measuring"
            val mah = period.totalMah?.let { " (${"%.0f".format(it)} mAh)" } ?: ""
            lines.add("Used: $used$mah in ${formatDurationShort(period.durationMs)}")
        }
        if (showScreen) {
            lines.add(split("Screen on", period.screenOnMs, period.screenOnPercent, period.screenOnMah))
            lines.add(split("Screen off", period.screenOffMs, period.screenOffPercent, period.screenOffMah))
        }
        if (!charging && showSleep) {
            if (sleep != null) {
                // Percent is the share of screen-off time (v0.3.5; it was
                // share of the whole period, so 10s awake read "0.3%").
                // Under 5m of screen-off the percent misleads: time only.
                val offMs = period.screenOffMs
                fun share(ms: Long) = if (offMs >= 5 * 60000L)
                    " • ${"%.1f%%".format(ms * 100f / offMs)}" else ""
                lines.add("Deep sleep: ${formatDurationShort(sleep.deepSleepMs)}${share(sleep.deepSleepMs)}")
                lines.add("Awake (screen off): ${formatDurationShort(sleep.awakeMs)}${share(sleep.awakeMs)}")
            } else {
                lines.add("Deep sleep: Measuring")
            }
        }
        return NotifContent(title, collapsed, lines)
    }

    // ---- v0.3.3 dashboard details ----

    data class DaySummary(
        val usedPercent: Int, val chargedPercent: Int,
        val windowStartMs: Long, val firstSampleMs: Long?,
        val hasData: Boolean
    )

    /**
     * Used vs charged % over the last 24h from stored samples. Each
     * segment's level change is attributed by its sign (gain = charged,
     * loss = used), so plug/unplug flips inside a segment still count
     * honestly as an estimate. Segments longer than 12h are unobserved
     * (app not running) and are not attributed.
     */
    fun last24hSummary(samples: List<Sample>, now: Long): DaySummary {
        val windowStart = now - 24 * 3600 * 1000L
        val sorted = samples.filter { it.t in windowStart..now }.sortedBy { it.t }
        var used = 0; var charged = 0
        for (i in 0 until sorted.size - 1) {
            val a = sorted[i]; val b = sorted[i + 1]
            val dt = b.t - a.t
            if (dt <= 0 || dt > 12 * 3600 * 1000L) continue
            val delta = b.level - a.level
            if (delta > 0) charged += delta else used += -delta
        }
        return DaySummary(
            used, charged, windowStart,
            sorted.firstOrNull()?.t, sorted.size >= 2
        )
    }

    /** Plain quality word for a health %; null when health is unknown. */
    fun healthQuality(healthPct: Float?): String? = when {
        healthPct == null || healthPct <= 0f || !healthPct.isFinite() -> null
        healthPct >= 90f -> "Excellent"
        healthPct >= 80f -> "Good"
        healthPct >= 70f -> "Fair"
        else -> "Poor"
    }

    /** Min/max temperature over the trailing window; null with no samples. */
    fun tempRange(
        samples: List<Sample>, now: Long, windowMs: Long = 24 * 3600 * 1000L
    ): Pair<Float, Float>? {
        val recent = samples.filter { it.t in (now - windowMs)..now }
        if (recent.isEmpty()) return null
        return recent.minOf { it.tempC } to recent.maxOf { it.tempC }
    }

    /**
     * How much to trust the health estimate, in plain words.
     * Verified needs several large sessions; one session is Approximate.
     */
    fun healthConfidence(validSessions: Int, totalPercentCharged: Int): String = when {
        validSessions <= 0 -> "Learning"
        validSessions >= 5 && totalPercentCharged >= 200 -> "Verified"
        validSessions >= 2 -> "Estimated"
        else -> "Approximate"
    }

    /** Quiet-hours window check; window may wrap past midnight (22 -> 7). */
    fun isQuietHour(hour: Int, startHour: Int, endHour: Int): Boolean {
        val h = ((hour % 24) + 24) % 24
        val s = ((startHour % 24) + 24) % 24
        val e = ((endHour % 24) + 24) % 24
        if (s == e) return false
        return if (s < e) h in s until e else h >= s || h < e
    }

    data class OvernightReport(
        val startMs: Long, val endMs: Long,
        val usedPercent: Int, val chargedPercent: Int,
        val observedMs: Long, val hasData: Boolean
    )

    /**
     * Last completed night (22:00 -> 07:00 local) summary for the
     * morning report. Same sign-attribution as last24hSummary.
     */
    fun overnightReport(samples: List<Sample>, now: Long): OvernightReport {
        val cal = java.util.Calendar.getInstance()
        cal.timeInMillis = now
        cal.set(java.util.Calendar.HOUR_OF_DAY, 7)
        cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        if (now < cal.timeInMillis) cal.add(java.util.Calendar.DAY_OF_YEAR, -1)
        val end = cal.timeInMillis
        val start = end - 9 * 3600 * 1000L
        val sorted = samples.filter { it.t in start..end }.sortedBy { it.t }
        var used = 0; var charged = 0
        for (i in 0 until sorted.size - 1) {
            val dt = sorted[i + 1].t - sorted[i].t
            if (dt <= 0 || dt > 12 * 3600 * 1000L) continue
            val delta = sorted[i + 1].level - sorted[i].level
            if (delta > 0) charged += delta else used += -delta
        }
        val observed = if (sorted.size >= 2)
            sorted.last().t - sorted.first().t else 0L
        return OvernightReport(start, end, used, charged, observed, sorted.size >= 2)
    }

    /** Recent values for a sparkline; [pick] returns null to skip a sample. */
    fun recentValues(
        samples: List<Sample>, now: Long, windowMs: Long,
        pick: (Sample) -> Float?
    ): List<Float> = samples
        .filter { it.t in (now - windowMs)..now }
        .sortedBy { it.t }
        .mapNotNull(pick)
        .filter { it.isFinite() }

    /**
     * Readable text colour on an accent: white or dark plum, whichever has
     * the higher WCAG contrast ratio against the accent. Fixes white text
     * on the light Amber accent.
     */
    fun luminance(argb: Int): Double {
        fun channel(v: Int): Double {
            val c = v / 255.0
            return if (c <= 0.03928) c / 12.92
            else Math.pow((c + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * channel(argb shr 16 and 0xFF) +
            0.7152 * channel(argb shr 8 and 0xFF) +
            0.0722 * channel(argb and 0xFF)
    }

    /** WCAG contrast ratio between two ARGB colours (1.0 .. 21.0). */
    fun contrastRatio(a: Int, b: Int): Double {
        val la = luminance(a); val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    fun onAccentFor(accentArgb: Int): Int {
        val white = 0xFFFFFFFF.toInt()
        val dark = 0xFF211631.toInt()
        return if (contrastRatio(white, accentArgb) >= contrastRatio(dark, accentArgb)) white else dark
    }

    /**
     * Accent as TEXT on [bg] (dialog buttons): the accent itself only when
     * it reaches 4.5:1 against the background, otherwise the accent blended
     * toward white (dark bg) or black (light bg) in 5% steps until it does,
     * keeping the hue. Falls back to [fallbackText] if even that fails.
     * Fixes Dark+Olive (~2.3:1) and Light+Amber (~2.0:1) dialog buttons.
     */
    fun accentTextOn(accentArgb: Int, bg: Int, fallbackText: Int): Int {
        if (contrastRatio(accentArgb, bg) >= 4.5) return accentArgb
        val target = if (luminance(bg) < 0.18) 255 else 0
        fun blend(v: Int, t: Double): Int =
            (v + (target - v) * t).toInt().coerceIn(0, 255)
        for (step in 1..20) {
            val t = step * 0.05
            val c = (0xFF shl 24) or
                (blend(accentArgb shr 16 and 0xFF, t) shl 16) or
                (blend(accentArgb shr 8 and 0xFF, t) shl 8) or
                blend(accentArgb and 0xFF, t)
            if (contrastRatio(c, bg) >= 4.5) return c
        }
        return fallbackText
    }

    /** Blend two ARGB colours (t=0 -> a, t=1 -> b), alpha forced opaque. */
    fun blendArgb(a: Int, b: Int, t: Double): Int {
        fun ch(shift: Int): Int {
            val av = a shr shift and 0xFF; val bv = b shr shift and 0xFF
            return (av + (bv - av) * t).toInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** Chip background: the chip colour tinted into the card, so chips
     *  follow the accent/theme instead of a fixed purple cardAlt. */
    fun chipTint(color: Int, card: Int, dark: Boolean): Int =
        blendArgb(card, color, if (dark) 0.28 else 0.16)

    /** Jelly switch thumb when ON: white in every theme (MiraHz). */
    fun switchThumbOn(): Int = 0xFFFFFFFF.toInt()

    fun withAlpha(argb: Int, alpha: Int): Int =
        (alpha.coerceIn(0, 255) shl 24) or (argb and 0x00FFFFFF)

    // Glass style (opt-in, default off): accent-tinted gradient background,
    // semi-transparent cards + light border. No blur (performance); the
    // translucency levels below keep text/muted >= 4.5:1 over the gradient
    // for every accent in Light/Dark/AMOLED (unit-tested).
    fun glassGradientTop(bg: Int, accent: Int, dark: Boolean): Int =
        blendArgb(bg, accent, if (dark) 0.35 else 0.22)

    fun glassCardAlpha(dark: Boolean): Int = if (dark) 184 else 191 // ~72% / 75%

    /** Effective colour of a translucent card colour over a background. */
    fun effectiveOver(cardArgb: Int, alpha: Int, bg: Int): Int =
        blendArgb(bg, cardArgb, alpha / 255.0)

    // ---- MiraHz-style components (v0.4.0), pure math for unit tests ----

    fun clamp01(v: Float): Float =
        if (v.isNaN()) 0f else v.coerceIn(0f, 1f)

    /** HSV (hue 0..360, sat/val 0..1) to opaque ARGB. */
    fun hsvToArgb(hue: Float, saturation: Float, value: Float): Int {
        val h = ((hue % 360f) + 360f) % 360f
        val s = clamp01(saturation)
        val v = clamp01(value)
        val c = v * s
        val x = c * (1f - kotlin.math.abs((h / 60f) % 2f - 1f))
        val m = v - c
        val (r, g, b) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        fun ch(f: Float) = ((f + m) * 255f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(r) shl 16) or (ch(g) shl 8) or ch(b)
    }

    /** Custom accent must be a fully opaque colour, never transparent. */
    fun validCustomAccent(argb: Int): Boolean =
        (argb ushr 24) == 0xFF

    // ---- v0.4.1 MiraHz-exact components, pure math for unit tests ----

    /** Dock glow gradient alphas (centre, 0.55 stop, edge): MiraHz values. */
    fun dockGlowAlphas(dark: Boolean): IntArray =
        if (dark) intArrayOf(0x70, 0x2D, 0) else intArrayOf(0x40, 0x1A, 0)

    /**
     * Rotated dock-glow ellipse half-extents in dp: base radius 52dp,
     * scaled 1.45x wide / 0.78x tall, rotated -16 degrees. The glow is
     * meant to spill past the tab (clipChildren=false), MiraHz style.
     */
    fun dockGlowHalfExtents(): Pair<Float, Float> {
        val a = 52f * 1.45f; val b = 52f * 0.78f
        val rad = Math.toRadians(16.0)
        val c = kotlin.math.cos(rad); val s = kotlin.math.sin(rad)
        val hx = kotlin.math.sqrt((a * c) * (a * c) + (b * s) * (b * s))
        val hy = kotlin.math.sqrt((a * s) * (a * s) + (b * c) * (b * c))
        return hx.toFloat() to hy.toFloat()
    }

    /** Jelly switch mid-travel stretch: +55% width at centre (sin curve). */
    fun jellyStretch(fraction: Float): Float =
        1f + 0.55f * kotlin.math.sin(clamp01(fraction) * Math.PI).toFloat()

    /** Jelly switch mid-travel height squeeze: -22% at centre. */
    fun jellySqueeze(fraction: Float): Float =
        1f - 0.22f * kotlin.math.sin(clamp01(fraction) * Math.PI).toFloat()

    /** Switch animation duration by state distance (MiraHz 320/450/550). */
    fun jellyDurationMs(from: Float, to: Float): Long {
        val d = kotlin.math.abs(to - from)
        return when {
            d <= 0.35f -> 320L
            d <= 0.75f -> 450L
            else -> 550L
        }
    }

    /**
     * Minutes of battery left at [ratePerHour] %/h. Null (Measuring) for
     * null/zero/negative/NaN/absurd rates: below 0.05%/h the implied
     * time is not believable, above 200%/h neither.
     */
    fun timeLeftMinutes(level: Int, ratePerHour: Float?): Long? {
        val r = ratePerHour ?: return null
        if (r.isNaN() || r.isInfinite() || r <= 0.05f || r > 200f) return null
        var mins = kotlin.math.round(level.coerceIn(0, 100) / r * 60f).toLong()
        // Day-scale estimates round up to whole hours, not minutes.
        if (mins >= 1440) mins = ((mins + 59) / 60) * 60
        // Cap at 30 days: beyond that it is not a useful estimate.
        return if (mins in 0..(30L * 24 * 60)) mins else null
    }

    /**
     * Screen-off time left: today's measured idle rate wins (est.),
     * else the last-24h idle estimate (est. from last 24h), else
     * Measuring. Never an absurd time from a 0/negative estimate.
     */
    fun timeLeftText(level: Int, idlePerHour: Float?, idleEstimate24h: Float?): String {
        timeLeftMinutes(level, idlePerHour)?.let {
            return formatMinutes(it) + " (est.)"
        }
        timeLeftMinutes(level, idleEstimate24h)?.let {
            return formatMinutes(it) + " (est. from last 24h)"
        }
        return "Measuring"
    }

    /**
     * Settings categories (v0.4.1 subpages): every option id lives in
     * exactly one category. Ids are the stored preference keys where
     * one exists, else a stable action id. Audit-tested.
     */
    val settingsCategories: List<Pair<String, List<String>>> = listOf(
        "Appearance" to listOf(
            "theme", "accent", "accent_custom", "glass_style", "charging_screen"
        ),
        "Notifications" to listOf(
            "monitor_notif", "rich_notif", "notif_icon_type",
            "notif_refresh_sec", "notif_appearance", "notif_lockscreen",
            "notif_keep_top", "notif_no_update_screen_off",
            "notif_show_drain", "notif_show_screen", "notif_show_sleep",
            "notification_settings", "unplug_summary"
        ),
        "Alerts" to listOf(
            "alert_charge_on", "alert_charge_at", "alert_low_on",
            "alert_low_at", "alert_temp_on", "alert_temp_at",
            "quiet_on", "quiet_start", "quiet_end", "alert_volume",
            "alert_die_by_on", "alert_die_by_hours", "alert_limit80_on",
            "calibration_reminder_on"
        ),
        "Battery" to listOf(
            "reset_battery_stats", "design_capacity",
            "battery_replaced_on", "calibration_last_ms", "new_session_mode",
            "dual_cell",
            "cells_series"
        ),
        "General" to listOf(
            "select_language", "reconfigure_app", "close_inactivity",
            "exclude_recents", "start_after_boot"
        ),
        "Permissions" to listOf("permission_manager"),
        "Data" to listOf("data_management"),
        "Diagnostics" to listOf("diagnostics"),
        "About" to listOf("about_miravolt", "shizuku_status")
    )

    // ---- v0.4.1 new features, pure logic ----

    data class DayHeat(
        val dayOfMonth: Int, val usedPercent: Int,
        val chargedPercent: Int, val screenOnMs: Long,
        val hasData: Boolean
    )

    /**
     * Calendar heatmap aggregation: per-day used/charged % and
     * screen-on time for one month. [monthStartMs] is local midnight
     * of the 1st; [tzOffsetMs] shifts sample times to local days.
     * Segments over 12h are unobserved and not attributed; screen-on
     * only counts discharging segments up to 30 min (like drainStats).
     */
    fun heatmapDays(
        samples: List<Sample>, monthStartMs: Long, daysInMonth: Int,
        tzOffsetMs: Long
    ): List<DayHeat> {
        val used = IntArray(daysInMonth)
        val charged = IntArray(daysInMonth)
        val screen = LongArray(daysInMonth)
        val seen = BooleanArray(daysInMonth)
        val dayMs = 24L * 3600 * 1000
        val sorted = samples.sortedBy { it.t }
        for (s in sorted) {
            val idx = ((s.t - monthStartMs) / dayMs).toInt()
            if (idx in 0 until daysInMonth) seen[idx] = true
        }
        for (i in 0 until sorted.size - 1) {
            val a = sorted[i]; val b = sorted[i + 1]
            val dt = b.t - a.t
            if (dt <= 0 || dt > 12 * 3600 * 1000L) continue
            val idx = ((a.t - monthStartMs) / dayMs).toInt()
            if (idx !in 0 until daysInMonth) continue
            val delta = b.level - a.level
            if (delta > 0) charged[idx] += delta else used[idx] += -delta
            if (a.screenOn && !a.charging && !b.charging && dt <= 30 * 60 * 1000L)
                screen[idx] += dt
        }
        return (0 until daysInMonth).map {
            DayHeat(it + 1, used[it], charged[it], screen[it], seen[it])
        }
    }

    /** Heat intensity 0 (no data) .. 4 (heavy day), by total movement. */
    fun heatLevel(day: DayHeat): Int {
        if (!day.hasData) return 0
        val total = day.usedPercent + day.chargedPercent
        return when {
            total <= 0 -> 1
            total < 40 -> 2
            total < 90 -> 3
            else -> 4
        }
    }

    /**
     * Per-app estimated mAh: split [totalMah] by foreground time
     * share. Shares sum to the total (rounding fixed on the largest
     * app). Estimate only — Android gives no exact per-app split.
     */
    fun perAppMahShares(timesMs: List<Long>, totalMah: Float): List<Float> {
        if (timesMs.isEmpty()) return emptyList()
        val total = timesMs.sum()
        if (total <= 0 || totalMah <= 0f || !totalMah.isFinite())
            return timesMs.map { 0f }
        val shares = timesMs.map { totalMah * it / total }.toMutableList()
        val drift = totalMah - shares.sum()
        val biggest = timesMs.indices.maxByOrNull { timesMs[it] } ?: 0
        shares[biggest] = (shares[biggest] + drift).coerceAtLeast(0f)
        return shares
    }

    /** Total screen-on mAh estimate from active drain rate + capacity. */
    fun screenMahEstimate(
        activePerHour: Float?, capacityMah: Int, screenMs: Long
    ): Float? {
        val rate = activePerHour ?: return null
        if (rate.isNaN() || rate <= 0.05f || rate > 200f) return null
        if (capacityMah !in 500..20000 || screenMs <= 0) return null
        val mah = rate / 100f * capacityMah * (screenMs / 3600000f)
        return mah.takeIf { it.isFinite() && it > 0f }
    }

    data class ChargerCurve(
        val points: List<Pair<Float, Float>>, // minutes -> avg % gained
        val avgSpeedPerHour: Float?, val peakWatts: Float,
        val sessions: Int
    )

    /**
     * Average charging curve for one charger from its sessions:
     * each session is a straight line start->end level over its
     * duration; at each 10-min mark the average % gained across
     * sessions that ran at least that long (shorter sessions cap at
     * their final gain, never extrapolated beyond it).
     */
    fun chargerCurve(sessions: List<Session>): ChargerCurve {
        val mine = sessions.filter { it.gained > 0 && it.durationMs >= 60000 }
        if (mine.isEmpty()) return ChargerCurve(emptyList(), null, 0f, 0)
        val points = mutableListOf<Pair<Float, Float>>()
        for (min in 0..120 step 10) {
            val gains = mine.map { s ->
                val frac = (min * 60000f / s.durationMs).coerceIn(0f, 1f)
                s.gained * frac
            }
            points.add(min.toFloat() to gains.average().toFloat())
        }
        val speeds = mine.map { it.speedPerHour }.filter { it > 0f }
        return ChargerCurve(
            points,
            if (speeds.isEmpty()) null else speeds.average().toFloat(),
            mine.maxOf { it.peakWatts }, mine.size
        )
    }

    /**
     * Predicted empty ("die-by") time. Null when charging, level
     * unknown, or drain rate is 0/negative/absurd — never a fake
     * time. [ratePerHour] is positive drain %/h.
     */
    fun dieByMs(
        nowMs: Long, level: Int, ratePerHour: Float?, charging: Boolean
    ): Long? {
        if (charging) return null
        val mins = timeLeftMinutes(level, ratePerHour) ?: return null
        return nowMs + mins * 60000L
    }


    // ---- v0.4.5 article improvements (pure logic, estimates labelled) ----

    /** Extreme-temperature session capacity adjustment (approx.).
     * Normal 15..40C charging peaks are left alone; cold sessions read
     * low and very hot sessions read high, so nudge toward 25C, capped. */
    fun tempCorrectedCapacity(capMah: Float, peakTempC: Float): Float {
        if (!capMah.isFinite() || !peakTempC.isFinite()) return capMah
        val factor = when {
            peakTempC < 15f -> 1f + (15f - peakTempC) * 0.002f
            peakTempC > 40f -> 1f - (peakTempC - 40f) * 0.0015f
            else -> 1f
        }.coerceIn(0.97f, 1.03f)
        return capMah * factor
    }

    /** Health confidence range text from last-5 session spread. */
    fun healthRangeText(points: List<Pair<Long, Float>>, designMah: Int): String? {
        if (points.isEmpty() || designMah <= 0) return null
        val pcts = points.takeLast(5).map { healthPercent(it.second, designMah) }
        val centre = pcts.average().toFloat()
        // Few sessions = wider honest range; never narrower than +-1.
        val pad = when {
            pcts.size >= 5 -> 1f
            pcts.size >= 3 -> 2f
            pcts.size == 2 -> 3f
            else -> 4f
        }
        val lo = minOf(pcts.min(), centre - pad).coerceIn(0f, 110f)
        val hi = maxOf(pcts.max(), centre + pad).coerceIn(0f, 110f)
        return "%.0f–%.0f%% (est. range, %d session%s)".format(
            lo, hi, pcts.size, if (pcts.size == 1) "" else "s")
    }

    /** Health trend summary: %/month slope, null if <2 points/<7 days span. */
    fun healthTrendText(points: List<Pair<Long, Float>>, designMah: Int): String? {
        if (designMah <= 0 || points.size < 2) return null
        val sorted = points.sortedBy { it.first }
        if (sorted.last().first - sorted.first().first < 7L * 86400000L) return null
        val trend = trendLine(sorted) ?: return null
        val perMonth = (trend.first * 100.0 / designMah * 30.0).toFloat()
        if (!perMonth.isFinite()) return null
        return when {
            perMonth <= -0.2f -> "Falling about %.1f%%/month (est.)".format(-perMonth)
            perMonth >= 0.2f -> "Rising about %.1f%%/month (est., measurement drift)".format(perMonth)
            else -> "Stable (est. trend)"
        }
    }

    /** Calibration due after ~3 months, or never recorded. */
    fun calibrationDue(lastMs: Long, nowMs: Long): Boolean =
        lastMs <= 0L || nowMs - lastMs >= 90L * 86400000L

    fun calibrationGuide(level: Int, charging: Boolean, lastMs: Long, nowMs: Long): String {
        val last = if (lastMs > 0L)
            "Last calibration: ${(nowMs - lastMs) / 86400000L} day(s) ago."
        else "No calibration recorded yet."
        val step = when {
            charging && level >= 99 -> "Almost there: keep plugged in 30–60 min, then mark done."
            charging -> "Charging now: keep it uninterrupted to 100%."
            level <= 5 -> "Low enough: plug in and charge uninterrupted to 100%."
            else -> "Use normally down to about 3–5% (do not let it shut down), " +
                "rest briefly, then charge uninterrupted to 100% and leave " +
                "plugged in 30–60 min."
        }
        return "$step $last Calibration only re-anchors the percentage " +
            "estimate; it does not restore lost capacity."
    }

    data class SagResult(val sagMv: Int, val resistanceMohm: Float?, val label: String)

    /** Voltage sag / internal-resistance proxy. Null on bad inputs. */
    fun voltageSag(restMv: Int, loadMv: Int, loadMa: Int): SagResult? {
        if (restMv !in 2500..5000 || loadMv !in 2500..5000) return null
        val sag = restMv - loadMv
        if (sag < 0 || sag > 1000) return null
        val amps = kotlin.math.abs(loadMa) / 1000f
        val mohm = if (amps >= 0.2f) sag / amps else null
        val label = when {
            mohm == null -> "Recorded (load current too low for resistance est.)"
            mohm < 80f -> "Low resistance (est.)"
            mohm < 150f -> "Normal resistance (est.)"
            mohm < 250f -> "High resistance (est.) — ageing sign"
            else -> "Very high resistance (est.) — ageing sign"
        }
        return SagResult(sag, mohm, label)
    }

    /** Partial-cycle equivalent from saved sessions (40->70% = 0.30). */
    fun partialCycles(sessions: List<Session>): Float =
        sessions.filter { it.gained > 0 }.sumOf { it.gained } / 100f

    /** Battery age estimate from cycles/health (rough, labelled by caller).
     * ~80% health typically after 500–800 full cycles; assume ~1 cycle/day
     * only as a wear-age equivalent, never a manufacture date. */
    fun batteryAgeEstimateText(cycles: Float?, healthPct: Float?): String? {
        if (cycles == null || cycles <= 0f || !cycles.isFinite()) return null
        val years = cycles / 365f
        val wear = when {
            healthPct == null -> ""
            healthPct >= 90f -> ", light wear"
            healthPct >= 80f -> ", normal wear"
            else -> ", heavy wear"
        }
        return "About %.1f years of typical use (est. from %.0f cycles%s)"
            .format(years, cycles, wear)
    }

    /** When health may reach 80%: trend slope first, else cycle wear model.
     * Returns months from now, null if already <=80 or no basis. */
    fun monthsTo80Health(
        healthPct: Float?, points: List<Pair<Long, Float>>, designMah: Int,
        cycles: Float?
    ): Float? {
        if (healthPct == null || healthPct <= 80f || !healthPct.isFinite()) return null
        if (designMah > 0 && points.size >= 2) {
            val sorted = points.sortedBy { it.first }
            if (sorted.last().first - sorted.first().first >= 7L * 86400000L) {
                val slope = trendLine(sorted)?.first
                if (slope != null) {
                    val perMonth = (slope * 100.0 / designMah * 30.0).toFloat()
                    if (perMonth < -0.05f)
                        return ((healthPct - 80f) / -perMonth).takeIf { it in 0.1f..600f }
                }
            }
        }
        // Wear model: 100->80% over ~650 cycles => 0.031%/cycle,
        // assume ~25 cycles/month typical use (labelled estimate).
        if (cycles != null && cycles > 0f) {
            val perMonth = 25f * 20f / 650f
            return ((healthPct - 80f) / perMonth).takeIf { it in 0.1f..600f }
        }
        return null
    }

    /** Passport line for the 80% prediction. Literal % must be %% here:
     * "80% health ... %.0f".format() crashed v0.4.5 (Conversion = h). */
    fun months80Text(months: Float): String =
        "80%% health in about %.0f months (est.)".format(months)

    /** Overnight self-discharge %/night from screen-off discharging
     * segments in the last 7 days (idle drain x 8h). Null if thin data. */
    fun selfDischargePerNight(samples: List<Sample>, nowMs: Long, capacityMah: Int): Float? {
        val recent = samples.filter { it.t >= nowMs - 7L * 86400000L }
        val idle = idleDrainEstimate24h(recent, nowMs, capacityMah)
            ?: drainStats(recent, capacityMah).idlePerHour ?: return null
        if (!idle.isFinite() || idle < 0f || idle > 5f) return null
        return idle * 8f
    }

    fun chargerHeatLabel(avgPeakTempC: Float?): String = when {
        avgPeakTempC == null || !avgPeakTempC.isFinite() -> "Heat: learning"
        avgPeakTempC < 38f -> "Heat: cool (avg peak %.1f°C)".format(avgPeakTempC)
        avgPeakTempC < 42f -> "Heat: warm (avg peak %.1f°C)".format(avgPeakTempC)
        avgPeakTempC < 45f -> "Heat: hot (avg peak %.1f°C)".format(avgPeakTempC)
        else -> "Heat: very hot (avg peak %.1f°C) — check cable/charger".format(avgPeakTempC)
    }

    /** Warning signs from behaviour, stronger than any single %. */
    fun warningSigns(
        healthPct: Float?, maxTempC: Float?, idlePerHour: Float?,
        shutdownCount: Int, cycles: Float?
    ): List<String> {
        val out = mutableListOf<String>()
        if (healthPct != null && healthPct < 80f)
            out += "Health estimate under 80% — replacement planning time."
        if (maxTempC != null && maxTempC >= 45f)
            out += "Battery reached %.1f°C recently — heat speeds ageing.".format(maxTempC)
        if (idlePerHour != null && idlePerHour > 1.5f)
            out += "Standby drain is high (est. %.1f%%/h screen-off).".format(idlePerHour)
        if (shutdownCount > 0)
            out += "$shutdownCount possible sudden shutdown/restart event(s) logged."
        if (cycles != null && cycles >= 800f)
            out += "%.0f cycles — beyond the typical 500–800 cycle 80%%-health range.".format(cycles)
        return out
    }

    /** Possible sudden shutdown: restart after a gap with a big level drop
     * from a level that should not have died. Honest "possible" label. */
    fun possibleSuddenShutdown(
        lastLevel: Int, lastSeenMs: Long, bootMs: Long, bootLevel: Int
    ): Boolean =
        lastLevel >= 15 && lastSeenMs > 0L && bootMs - lastSeenMs >= 10L * 60000L &&
            bootLevel in 0..100 && lastLevel - bootLevel >= 10

    /** Battery passport grade from health % (null health = Learning). */
    fun passportGrade(healthPct: Float?): String = when {
        healthPct == null || healthPct <= 0f || !healthPct.isFinite() ->
            "Learning"
        healthPct >= 95f -> "A+"
        healthPct >= 90f -> "A"
        healthPct >= 85f -> "B"
        healthPct >= 80f -> "C"
        healthPct >= 70f -> "D"
        else -> "E"
    }

    /** Plain-text battery passport for share/export. Estimates labelled. */
    fun passportText(
        healthPct: Float?, estimatedMah: Float?, designMah: Int,
        cycles: Float?, replacedLabel: String, ageDays: Long?,
        dateLabel: String, extraLines: List<String> = emptyList()
    ): String = buildString {
        appendLine("MiraVolt Battery Passport")
        appendLine("Issued: $dateLabel")
        appendLine("Grade: ${passportGrade(healthPct)}")
        appendLine(
            "Health: " + (healthPct?.let { "%.0f%% (estimated)".format(it) }
                ?: "Learning — not enough charging sessions yet")
        )
        appendLine(
            "Capacity: " + (estimatedMah?.let { "%.0f mAh (estimated)".format(it) }
                ?: "unknown") +
                if (designMah > 0) " of $designMah mAh design" else ""
        )
        appendLine(
            "Cycles: " + (cycles?.let { "%.1f (tracked estimate)".format(it) }
                ?: "unknown")
        )
        if (replacedLabel.isNotEmpty()) appendLine("Battery replaced: $replacedLabel")
        if (ageDays != null && ageDays >= 0)
            appendLine("Battery age: $ageDays days (from replaced date)")
        extraLines.filter { it.isNotBlank() }.forEach { appendLine(it) }
        appendLine("Estimates from MiraVolt on-device history; " +
            "not a lab measurement.")
    }

    // ---- v0.4.7 MiraHz parity (pure, unit-tested) ----

    /** Ripple: accent at 18% alpha (46/255), MiraHz DravionMotion. */
    fun rippleColour(accentArgb: Int): Int = withAlpha(accentArgb, 46)

    /** Jelly switch duration by Animation Intensity; Motion off = 0. */
    fun switchDurationMs(intensity: Int, motionOn: Boolean): Long =
        if (!motionOn) 0L else when (intensity.coerceIn(0, 2)) {
            0 -> 320L; 2 -> 550L; else -> 450L
        }

    /** Dock slide duration by Animation Intensity; Motion off = 0. */
    fun dockDurationMs(intensity: Int, motionOn: Boolean): Long =
        if (!motionOn) 0L else when (intensity.coerceIn(0, 2)) {
            0 -> 160L; 2 -> 380L; else -> 270L
        }

    /**
     * Fresh install = never updated (first == last install time) or
     * no stored settings at all. Existing installs keep their old
     * effective defaults; only fresh installs get Light + #ABFF19.
     */
    fun isFreshInstall(
        firstInstallMs: Long, lastUpdateMs: Long, prefsEmpty: Boolean
    ): Boolean = prefsEmpty ||
        (firstInstallMs > 0 && firstInstallMs == lastUpdateMs)

    fun formatHexColour(argb: Int): String =
        "#%06X".format(argb and 0xFFFFFF)

    /** HEX input: #RRGGBB / RRGGBB / #RGB. Null on any bad input. */
    fun parseHexColour(text: String): Int? {
        val t = text.trim().removePrefix("#").trim()
        if (t.length != 6 && t.length != 3) return null
        if (!t.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' })
            return null
        val full = if (t.length == 3)
            t.map { "$it$it" }.joinToString("") else t
        return try {
            (0xFF shl 24) or full.toInt(16)
        } catch (_: Exception) { null }
    }

    private fun parseTriplet(text: String): List<Double>? {
        val parts = text.trim().trim('(', ')')
            .split(',', ' ', ';').filter { it.isNotBlank() }
        if (parts.size != 3) return null
        val nums = parts.map {
            it.trim().removeSuffix("%").toDoubleOrNull() ?: return null
        }
        if (nums.any { !it.isFinite() }) return null
        return nums
    }

    /** RGB input: "255, 0, 128" (0-255 each). Null on bad input. */
    fun parseRgbColour(text: String): Int? {
        val n = parseTriplet(text) ?: return null
        if (n.any { it < 0 || it > 255 || it % 1.0 != 0.0 }) return null
        return (0xFF shl 24) or (n[0].toInt() shl 16) or
            (n[1].toInt() shl 8) or n[2].toInt()
    }

    fun formatRgbColour(argb: Int): String =
        "${argb shr 16 and 0xFF}, ${argb shr 8 and 0xFF}, ${argb and 0xFF}"

    /** HSB/HSV of an opaque colour: hue 0-360, sat/bright 0-1. */
    fun argbToHsv(argb: Int): FloatArray {
        val r = (argb shr 16 and 0xFF) / 255f
        val g = (argb shr 8 and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        val mx = maxOf(r, g, b); val mn = minOf(r, g, b)
        val d = mx - mn
        var h = when {
            d == 0f -> 0f
            mx == r -> 60f * (((g - b) / d) % 6f)
            mx == g -> 60f * ((b - r) / d + 2f)
            else -> 60f * ((r - g) / d + 4f)
        }
        if (h < 0f) h += 360f
        val s = if (mx == 0f) 0f else d / mx
        return floatArrayOf(h, s, mx)
    }

    fun formatHsbColour(argb: Int): String {
        val hsv = argbToHsv(argb)
        return "${hsv[0].roundToInt()}, ${(hsv[1] * 100).roundToInt()}, " +
            "${(hsv[2] * 100).roundToInt()}"
    }

    /** HSB input: "265, 85, 90" (hue 0-360, sat/bright 0-100). */
    fun parseHsbColour(text: String): Int? {
        val n = parseTriplet(text) ?: return null
        if (n[0] < 0 || n[0] > 360 || n[1] < 0 || n[1] > 100 ||
            n[2] < 0 || n[2] > 100) return null
        return hsvToArgb(
            n[0].toFloat(), (n[1] / 100).toFloat(), (n[2] / 100).toFloat()
        )
    }

    /** Recent custom colours: newest first, deduped, max 8. */
    fun recentColoursUpdate(existing: List<Int>, colour: Int): List<Int> =
        (listOf(colour) + existing.filter { it != colour })
            .filter { validCustomAccent(it) }.take(8)

    fun encodeRecentColours(colours: List<Int>): String =
        colours.filter { validCustomAccent(it) }.take(8)
            .joinToString(",") { "%08X".format(it) }

    /** Corrupt entries are dropped, never crash the picker. */
    fun parseRecentColours(text: String): List<Int> =
        text.split(',').mapNotNull { part ->
            val t = part.trim()
            if (t.length != 8) null
            else try {
                t.toLong(16).toInt().takeIf { validCustomAccent(it) }
            } catch (_: Exception) { null }
        }.distinct().take(8)
}
