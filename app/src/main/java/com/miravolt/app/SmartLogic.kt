package com.miravolt.app

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure logic for the v0.2.0 "Smart" features. Android-free so every rule
 * here is unit tested on the JVM. All estimates are labelled as estimates
 * in the UI; nothing here invents data it was not given.
 */
object SmartLogic {

    // ---------- 1. Charger pehchan (fingerprint) ----------

    data class ChargerProfile(
        val id: String,
        val name: String,
        val plugged: Int,          // BatteryManager plugged constant
        val typicalVoltageMv: Int, // representative charging voltage
        val peakWatts: Float,      // best observed power with this charger
        val firstSeen: Long,
        val lastSeen: Long,
        val cableVerdict: String = "",   // last cable test verdict, "" = untested
        val cableNote: String = ""
    )

    /**
     * Corrupt-row-safe charger parsing (v0.3.7): id required, rest
     * optional with the old defaults; a bad row is skipped and counted,
     * never drops the rows after it. Rows are plain maps (Store
     * converts org.json) so this is JVM-testable.
     */
    fun parseChargerRows(
        rows: List<Map<String, Any?>>
    ): Logic.RowParse<ChargerProfile> {
        val out = mutableListOf<ChargerProfile>()
        var bad = 0
        for (o in rows) {
            val id = o["id"] as? String
            val name = o["name"]; val plugged = o["plugged"]
            val mv = o["mv"]; val pw = o["pw"]
            val first = o["first"]; val last = o["last"]
            val verdict = o["verdict"]; val note = o["note"]
            // Same finite+range strictness as backup import: a
            // non-finite/out-of-range value (pw=Infinity from 1e999)
            // is a corrupt row, never kept to break the next save.
            if (id == null ||
                (name != null && name !is String) ||
                (plugged != null && plugged !is Number) ||
                (mv != null && mv !is Number) ||
                (pw != null && pw !is Number) ||
                (first != null && first !is Number) ||
                (last != null && last !is Number) ||
                (verdict != null && verdict !is String) ||
                (note != null && note !is String) ||
                (plugged is Number && !Logic.integralIn(plugged, 0, 31)) ||
                (mv is Number && !Logic.integralIn(mv, 0, 30000)) ||
                (first is Number &&
                    !Logic.integralIn(first, 0, Logic.MAX_STORED_TS)) ||
                (last is Number &&
                    !Logic.integralIn(last, 0, Logic.MAX_STORED_TS)) ||
                !Logic.isValidChargerRow(
                    id, name as? String ?: "Charger",
                    (plugged as? Number)?.toInt() ?: 1,
                    (mv as? Number)?.toInt() ?: 5000,
                    (pw as? Number)?.toDouble() ?: 0.0,
                    (first as? Number)?.toLong() ?: 0L,
                    (last as? Number)?.toLong() ?: 0L,
                    verdict as? String ?: "", note as? String ?: ""
                )
            ) {
                bad++
                continue
            }
            out.add(
                ChargerProfile(
                    id, name as? String ?: "Charger",
                    (plugged as? Number)?.toInt() ?: 1,
                    (mv as? Number)?.toInt() ?: 5000,
                    (pw as? Number)?.toFloat() ?: 0f,
                    (first as? Number)?.toLong() ?: 0L,
                    (last as? Number)?.toLong() ?: 0L,
                    verdict as? String ?: "", note as? String ?: ""
                )
            )
        }
        return Logic.RowParse(out, bad)
    }

    /** Corrupt-row-safe Hz segment parsing (v0.3.7), same contract. */
    fun parseHzSegmentRows(
        rows: List<Map<String, Any?>>
    ): Logic.RowParse<HzSegment> {
        val out = mutableListOf<HzSegment>()
        var bad = 0
        for (o in rows) {
            val s = o["s"] as? Number
            val e = o["e"] as? Number
            val sl = o["sl"] as? Number
            val el = o["el"] as? Number
            val hz = o["hz"] as? Number
            if (s == null || e == null || sl == null || el == null || hz == null ||
                !Logic.integralIn(s, 1, Logic.MAX_STORED_TS) ||
                !Logic.integralIn(e, 1, Logic.MAX_STORED_TS) ||
                e.toLong() < s.toLong() ||
                !Logic.integralIn(sl, 0, 100) ||
                !Logic.integralIn(el, 0, 100) ||
                !Logic.integralIn(hz, 30, 360)
            ) {
                bad++
                continue
            }
            out.add(
                HzSegment(s.toLong(), e.toLong(), sl.toInt(), el.toInt(), hz.toInt())
            )
        }
        return Logic.RowParse(out, bad)
    }

    /**
     * Corrupt-entry-safe streak days (v0.3.7): only finite, integral,
     * non-negative epoch days are kept (NaN used to become day 0 and
     * negative days were kept). 200000 is far past any real streak.
     */
    fun parseStreakDays(values: List<Any?>): Logic.RowParse<Long> {
        val out = mutableListOf<Long>()
        var bad = 0
        for (v in values) {
            if (v is Number && Logic.integralIn(v, 0, 200000)) {
                out.add(v.toLong())
            } else bad++
        }
        return Logic.RowParse(out, bad)
    }

    private val VOLTAGE_STEPS = listOf(5000, 9000, 12000, 15000, 20000)
    private val POWER_STEPS = listOf(5f, 10f, 15f, 25f, 45f, 65f, 100f)

    fun voltageBucket(mv: Int): Int =
        if (mv <= 0) 0 else VOLTAGE_STEPS.minByOrNull { abs(it - mv) } ?: 0

    fun powerBucket(watts: Float): Float =
        if (watts <= 0f) 0f else POWER_STEPS.minByOrNull { abs(it - watts) } ?: 0f

    /** Stable signature id, e.g. "1-9000-25" (plugged-voltageBucket-powerBucket). */
    fun chargerSignature(plugged: Int, voltageMv: Int, watts: Float): String =
        "$plugged-${voltageBucket(voltageMv)}-${powerBucket(watts).toInt()}"

    /**
     * Match an observation to a known charger. Same plug type is required;
     * voltage must be in the same bucket (or within 800 mV), and observed
     * power must not exceed the profile peak by more than 60% (a much
     * stronger charger is a different charger; a weaker reading is normal
     * when the battery is nearly full).
     */
    fun matchCharger(
        profiles: List<ChargerProfile>, plugged: Int, voltageMv: Int, watts: Float
    ): ChargerProfile? {
        if (plugged == 0) return null
        return profiles
            .filter { it.plugged == plugged }
            .filter {
                voltageBucket(it.typicalVoltageMv) == voltageBucket(voltageMv) ||
                    abs(it.typicalVoltageMv - voltageMv) <= 800
            }
            .filter { watts <= 0f || it.peakWatts <= 0f || watts <= it.peakWatts * 1.6f + 2f }
            .minByOrNull { abs(it.typicalVoltageMv - voltageMv) }
    }

    data class ChargerStats(
        val sessions: Int,
        val avgSpeedPerHour: Float?,
        val peakWatts: Float,
        val avgPeakTempC: Float?,
        val rating: Int?,          // 0-100, null = not enough sessions
        val ratingLabel: String,
        val flag: String           // "" or a warning like "Check cable"
    )

    /**
     * Rating: speed (50) + peak power (30) + cool running (20).
     * Needs at least 2 sessions with real gain, else "Learning".
     */
    fun chargerStats(profile: ChargerProfile, sessions: List<Logic.Session>): ChargerStats {
        val mine = sessions.filter { it.chargerId == profile.id }
        val valid = mine.filter { it.gained > 0 && it.durationMs > 60000 }
        val avgSpeed = Logic.avgChargeSpeed(valid)
        val peak = max(profile.peakWatts, mine.maxOfOrNull { it.peakWatts } ?: 0f)
        val avgTemp = if (valid.isEmpty()) null
        else valid.map { it.peakTempC }.average().toFloat()
        if (valid.size < 2 || avgSpeed == null) {
            return ChargerStats(mine.size, avgSpeed, peak, avgTemp, null, "Learning", "")
        }
        val speedPart = 50f * (avgSpeed / 45f).coerceIn(0f, 1f)
        val powerPart = 30f * (peak / 45f).coerceIn(0f, 1f)
        val tempPart = 20f * (1f - (((avgTemp ?: 35f) - 35f) / 13f).coerceIn(0f, 1f))
        val rating = (speedPart + powerPart + tempPart).roundToInt().coerceIn(0, 100)
        val label = when {
            rating >= 80 -> "Excellent"
            rating >= 60 -> "Good"
            rating >= 40 -> "Okay"
            else -> "Slow"
        }
        val flag = when {
            (avgTemp ?: 0f) >= 45f -> "Runs hot — check cable/charger"
            avgSpeed < 12f && peak >= 18f -> "Slow for its power — check cable"
            avgSpeed < 8f -> "Very slow — check cable"
            else -> ""
        }
        return ChargerStats(mine.size, avgSpeed, peak, avgTemp, rating, label, flag)
    }

    // ---------- 2. Kal subah kitna bachega (overnight prediction) ----------

    data class IdleEstimate(val perHour: Float?, val observedHours: Float)

    /**
     * Idle (screen-off, discharging) drain allowing long gaps: if the screen
     * was off at both ends and level only fell, the segment still tells the
     * overnight rate even when the monitor service was killed in between.
     */
    fun idleEstimate(samples: List<Logic.Sample>): IdleEstimate {
        var drop = 0f; var hours = 0f
        val sorted = samples.sortedBy { it.t }
        for (i in 0 until sorted.size - 1) {
            val a = sorted[i]; val b = sorted[i + 1]
            val dt = b.t - a.t
            if (dt <= 0 || dt > 12L * 3600 * 1000) continue
            if (a.charging || b.charging || a.screenOn || b.screenOn) continue
            val d = a.level - b.level
            if (d < 0) continue
            drop += d; hours += dt / 3600000f
        }
        val rate = if (hours >= 1f) drop / hours else null
        return IdleEstimate(rate, hours)
    }

    data class Prediction(
        val morningLevel: Int?,
        val confidence: String,   // "Good" / "Rough" / "Not enough data"
        val advice: String
    )

    fun predictMorning(
        level: Int, charging: Boolean, idle: IdleEstimate, hoursUntilWake: Float
    ): Prediction {
        if (charging) return Prediction(
            null, "—",
            "Charging now — unplug before sleep and MiraVolt will predict the morning level."
        )
        val rate = idle.perHour ?: return Prediction(
            null, "Not enough data",
            "MiraVolt is still learning your overnight drain. " +
                "Leave the phone unplugged overnight once and this card fills in."
        )
        val morning = (level - rate * hoursUntilWake).roundToInt().coerceIn(0, 100)
        val confidence = when {
            idle.observedHours >= 8f -> "Good"
            idle.observedHours >= 3f -> "Rough"
            else -> "Rough (little data)"
        }
        val advice = when {
            morning >= 50 -> "No need to charge tonight."
            morning >= 30 -> "Should be fine — charge in the morning."
            morning >= 15 -> "Better charge a bit before sleep."
            else -> "Charge tonight — battery may not last till morning."
        }
        return Prediction(morning, confidence, advice)
    }

    /** Hours from [nowMs] until the next occurrence of [wakeHour]:00 local. */
    fun hoursUntilWake(nowMs: Long, wakeHour: Int, tzOffsetMs: Long): Float =
        hoursUntilWake(nowMs, wakeHour, 0, tzOffsetMs)

    fun hoursUntilWake(nowMs: Long, wakeHour: Int, wakeMinute: Int, tzOffsetMs: Long): Float {
        val dayMs = 24L * 3600 * 1000
        val local = nowMs + tzOffsetMs
        val dayStart = local - (local % dayMs)
        var wake = dayStart + wakeHour.coerceIn(0, 23) * 3600000L +
            wakeMinute.coerceIn(0, 59) * 60000L
        if (wake <= local) wake += dayMs
        return ((wake - local) / 3600000f).coerceIn(0.5f, 24f)
    }

    // ---------- 3. Vampire app hunter ----------

    data class AppActivity(
        val pkg: String,
        val foregroundMs: Long,
        val visibleMs: Long,          // totalTimeVisible (API 29+), 0 if unknown
        val foregroundServiceMs: Long // totalTimeForegroundServiceUsed
    )

    data class Vampire(
        val pkg: String,
        val backgroundMs: Long,  // estimated background activity
        val foregroundMs: Long,
        val score: Float         // 0-100 relative to the worst app
    )

    /**
     * Rank by estimated background activity: foreground-service time plus
     * visible-but-not-foreground time. This is an activity estimate, not a
     * mAh measurement (Android does not share that with normal apps).
     */
    fun rankVampires(apps: List<AppActivity>, limit: Int = 10): List<Vampire> {
        val scored = apps.map { a ->
            val bg = a.foregroundServiceMs + max(0L, a.visibleMs - a.foregroundMs)
            Triple(a.pkg, bg, a.foregroundMs)
        }.filter { it.second > 60000 }
            .sortedByDescending { it.second }
            .take(limit)
        val worst = scored.firstOrNull()?.second?.toFloat() ?: return emptyList()
        return scored.map { (pkg, bg, fg) ->
            Vampire(pkg, bg, fg, if (worst > 0) bg * 100f / worst else 0f)
        }
    }

    // ---------- 4. MiraHz 60 vs 120 Hz drain test ----------

    data class HzSegment(
        val start: Long,
        val end: Long,
        val startLevel: Int,
        val endLevel: Int,
        val refreshHz: Int
    ) {
        val durationMs: Long get() = max(0L, end - start)
        val drop: Int get() = startLevel - endLevel
        val perHour: Float?
            get() = if (durationMs >= 10 * 60 * 1000L && drop > 0)
                drop * 3600000f / durationMs else null
    }

    /** Nearest standard refresh-rate bucket (60/90/120/144). */
    fun hzBucket(hz: Float): Int =
        listOf(60, 90, 120, 144).minByOrNull { abs(it - hz) } ?: 60

    data class HzCompare(
        val lowHz: Int?, val lowPerHour: Float?,
        val highHz: Int?, val highPerHour: Float?,
        val verdict: String
    )

    fun compareHz(segments: List<HzSegment>): HzCompare {
        val usable = segments.filter { it.perHour != null }
        val byBucket = usable.groupBy { it.refreshHz }
        fun weighted(list: List<HzSegment>): Float {
            val drop = list.sumOf { it.drop }
            val hours = list.sumOf { it.durationMs } / 3600000f
            return if (hours > 0) drop / hours else 0f
        }
        val buckets = byBucket.keys.sorted()
        if (buckets.size < 2) {
            val only = buckets.firstOrNull()
            return HzCompare(
                only, only?.let { weighted(byBucket[it]!!) }, null, null,
                if (only == null)
                    "No test yet. Set a refresh rate in MiraHz, tap Start test, " +
                        "use the phone normally for 30+ minutes, then Stop. " +
                        "Repeat at the other rate."
                else
                    "Got ${only}Hz data. Now repeat the test at the other " +
                        "refresh rate (change it in MiraHz) to compare."
            )
        }
        val low = buckets.first(); val high = buckets.last()
        val lowRate = weighted(byBucket[low]!!)
        val highRate = weighted(byBucket[high]!!)
        val verdict = when {
            lowRate <= 0f || highRate <= 0f -> "Data too thin — run longer tests."
            highRate > lowRate * 1.05f -> {
                val extra = ((highRate - lowRate) / lowRate * 100).roundToInt()
                "${high}Hz drained about $extra% faster than ${low}Hz in your tests."
            }
            lowRate > highRate * 1.05f ->
                "Surprise: ${low}Hz drained faster in these tests — " +
                    "usage probably differed. Run both again for a fair result."
            else -> "Almost no difference between ${low}Hz and ${high}Hz in your tests."
        }
        return HzCompare(low, lowRate, high, highRate, verdict)
    }

    // ---------- 5. Charge habit streak ----------

    /** Success = unplugged inside target ±5 (e.g. target 85 → 80..90). */
    fun streakSuccess(endLevel: Int, target: Int): Boolean {
        val lo = max(50, target - 5); val hi = min(100, target + 5)
        return endLevel in lo..hi
    }

    /**
     * Current streak from a set of successful day numbers (epoch days).
     * Counts back from today, or yesterday if today has no success yet.
     */
    fun currentStreak(successDays: Set<Long>, todayEpochDay: Long): Int {
        var day = if (todayEpochDay in successDays) todayEpochDay else todayEpochDay - 1
        var streak = 0
        while (day in successDays) {
            streak++; day--
        }
        return streak
    }

    fun bestStreak(successDays: Set<Long>): Int {
        if (successDays.isEmpty()) return 0
        val sorted = successDays.sorted()
        var best = 1; var run = 1
        for (i in 1 until sorted.size) {
            run = if (sorted[i] == sorted[i - 1] + 1) run + 1 else 1
            best = max(best, run)
        }
        return best
    }

    // ---------- 6. Cable quality test ----------

    data class CableSample(val voltageMv: Int, val currentMa: Int, val watts: Float)

    data class CableVerdict(
        val label: String,        // Fast / Normal / Slow / Unknown
        val avgWatts: Float,
        val peakWatts: Float,
        val stabilityPercent: Int, // 100 = perfectly steady current
        val reasons: List<String>
    )

    /**
     * Verdict from observed charging samples (first minutes after plug-in).
     * Slow + unstable current or big voltage sag points at a weak cable.
     */
    fun cableVerdict(samples: List<CableSample>): CableVerdict {
        val valid = samples.filter { it.watts > 0f && it.voltageMv > 0 }
        if (valid.size < 3) {
            return CableVerdict(
                "Unknown", 0f, 0f, 0,
                listOf("Not enough readings yet — keep the charger plugged in a minute.")
            )
        }
        val avgW = valid.map { it.watts }.average().toFloat()
        val peakW = valid.maxOf { it.watts }
        val currents = valid.map { abs(it.currentMa).toFloat() }.filter { it > 0 }
        val stability = if (currents.size >= 3) {
            val mean = currents.average().toFloat()
            val variance = currents.map { (it - mean) * (it - mean) }.average().toFloat()
            val cv = if (mean > 0) sqrt(variance) / mean else 1f
            (100f * (1f - cv.coerceIn(0f, 1f))).roundToInt()
        } else 0
        val voltages = valid.map { it.voltageMv }
        val sag = (voltages.max() - voltages.min())
        val reasons = mutableListOf<String>()
        val label = when {
            peakW >= 18f && stability >= 60 -> "Fast"
            peakW >= 10f -> "Normal"
            else -> "Slow"
        }
        reasons += "Peak ${"%.1f".format(peakW)} W, average ${"%.1f".format(avgW)} W"
        if (stability in 1..59) reasons += "Current is unstable ($stability% steady) — weak cable or loose contact"
        else if (stability >= 85) reasons += "Current is steady ($stability%)"
        if (sag > 1000) reasons += "Voltage sagged ${sag} mV under load — cable may be thin/long"
        if (label == "Slow") reasons += "Under 10 W — try another cable to compare"
        if (valid.any { it.voltageMv in 4000..6000 } && peakW < 10f)
            reasons += "Charging at 5 V only — fast-charge handshake may have failed"
        return CableVerdict(label, avgW, peakW, stability, reasons)
    }
}
