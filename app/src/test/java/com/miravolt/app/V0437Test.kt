package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * v0.4.37 (2026-12-31 02:07 screenshot): fresh notification but
 * Used 0.0% (0 mAh) in 0s since unplug, Screen on/off 0s, Deep
 * sleep/Awake 0s, Active/Idle Measuring at 82% after long
 * unplugged use. A missed unplug / status flip rewrote the
 * period start to "now". Period now derives from history with
 * an honest source label and never resets on restart,
 * install-over, one flicker sample or a gauge bounce.
 */
class V0437Test {

    private val min = 60_000L
    private val hour = 60 * min
    private val t0 = 1_700_000_000_000L

    private fun s(
        t: Long, level: Int, charging: Boolean,
        screenOn: Boolean = true, mah: Int? = null,
        plugged: Int = -1
    ) = Logic.Sample(
        t, level, charging, 30f, screenOn, mah, plugged = plugged
    )

    private fun srcFile(name: String): String {
        val root = listOf(
            File("app/src/main/java/com/miravolt/app"),
            File("src/main/java/com/miravolt/app")
        ).firstOrNull { it.isDirectory }
            ?: fail("source tree not found")
        return File(root as File, name).readText()
    }

    @Test
    fun screenshotResetInMiddleRepairsFromHistory() {
        // 3h of discharging samples, then the stored start was
        // rewritten to now (the screenshot). Resolution must
        // walk back to the continuous run, not show 0s.
        val history = (0..18).map { i ->
            s(t0 + i * 10 * min, 95 - i * 13 / 18, false,
                screenOn = i % 3 != 2, mah = 6650 - i * 50)
        }
        val now = t0 + 3 * hour
        val r = Logic.resolvePeriod(history, false, now, now)
        assertEquals(t0, r.startMs)
        assertEquals(
            Logic.PeriodSource.HISTORY_CONTINUOUS, r.source)
        assertFalse(r.exactStartKnown)
        assertEquals("recorded", r.windowLabel(false))
        val period = Logic.periodStats(
            history, r.startMs, now, false, 7000)
        assertEquals(3 * hour, period.durationMs)
        assertTrue(period.totalPercent!! > 5f)
        assertTrue(period.screenOnMs > 0)
        val n = Logic.richNotification(
            charging = false, level = 82, precisePct = null,
            currentMa = -1648, watts = 6.6f, voltageApprox = true,
            tempC = 35.4f, period = period,
            activePerHour = 4f, idlePerHour = 1f, sleep = null,
            periodLabel = r.windowLabel(false)
        )
        val used = n.lines.first { it.startsWith("Used:") }
        assertTrue(used, used.contains("recorded"))
        assertFalse(used, used.contains("in 0s"))
        assertFalse(used, used.contains("since unplug"))
    }

    @Test
    fun missedUnplugDerivedFromTransition() {
        val history = listOf(
            s(t0, 90, true, screenOn = false, mah = 6300),
            s(t0 + 10 * min, 92, true, screenOn = false, mah = 6440),
            s(t0 + 15 * min, 92, false, mah = 6440),
            s(t0 + hour, 88, false, mah = 6160),
            s(t0 + 2 * hour, 84, false, mah = 5880)
        )
        // Stored start is the stale pre-charge period.
        val r = Logic.resolvePeriod(
            history, false, t0 + 2 * hour, t0 - 5 * hour)
        assertEquals(t0 + 15 * min, r.startMs)
        assertEquals(
            Logic.PeriodSource.HISTORY_TRANSITION, r.source)
        assertTrue(r.exactStartKnown)
        assertEquals("since unplug", r.windowLabel(false))
        assertEquals("derived from history", r.sourceLabel(false))
    }

    @Test
    fun missedUnplugLongGapIsRecordedNotZeroSeconds() {
        // Service dead from last charging sample until wake 3h
        // later; stored start was rewritten at wake. Duration
        // must cover the gap as Not observed, label recorded.
        val history = listOf(
            s(t0, 88, true, screenOn = false, mah = 6160),
            s(t0 + 10 * min, 90, true, screenOn = false, mah = 6300),
            s(t0 + 3 * hour, 82, false, mah = 5740)
        )
        val now = t0 + 3 * hour
        val r = Logic.resolvePeriod(history, false, now, now)
        assertEquals(t0 + 10 * min, r.startMs)
        assertFalse(r.exactStartKnown)
        assertEquals("recorded", r.windowLabel(false))
        val period = Logic.periodStats(
            history, r.startMs, now, false, 7000)
        assertTrue(period.durationMs > 2 * hour)
        assertTrue(period.unknownMs > 2 * hour)
    }

    @Test
    fun restartAndInstallOverKeepSamePeriod() {
        // Prefs + history survive restart/install-over: resolving
        // the same stored start + history twice is identical.
        val stored = t0
        val history = (1..12).map { i ->
            s(t0 + i * 10 * min, 92 - i, false, mah = 6440 - i * 70)
        }
        val now = t0 + 2 * hour
        val first = Logic.resolvePeriod(history, false, now, stored)
        val afterRestart =
            Logic.resolvePeriod(history, false, now, stored)
        val afterInstallOver =
            Logic.resolvePeriod(history, false, now, stored)
        assertEquals(stored, first.startMs)
        assertEquals(first, afterRestart)
        assertEquals(first, afterInstallOver)
        assertEquals(Logic.PeriodSource.EVENT, first.source)
        // Exact-event marker (receiver/reset) wins even when
        // samples exist before the stored start.
        val reset = Logic.resolvePeriod(
            history, false, now, t0 + hour, storedExactEvent = true)
        assertEquals(t0 + hour, reset.startMs)
        assertTrue(reset.exactStartKnown)
    }

    @Test
    fun singleFlickerChargingSampleDoesNotReset() {
        val history = mutableListOf<Logic.Sample>()
        for (i in 0..12) {
            history.add(s(t0 + i * 10 * min, 90 - i, false,
                mah = 6300 - i * 70))
        }
        // One status-flicker charging sample, no level/counter gain.
        history.add(s(t0 + 65 * min, 84, true, mah = 5880))
        val now = t0 + 2 * hour
        val r = Logic.resolvePeriod(history, false, now, t0 - min)
        assertEquals(t0 - min, r.startMs)
        assertEquals(Logic.PeriodSource.EVENT, r.source)
        // Since-unplug drain still has data (not Measuring).
        val drain = Logic.drainStats(
            history.filter { it.t >= r.startMs }, 7000)
        assertTrue(drain.activePerHour != null)
    }

    @Test
    fun gaugeBounceDoesNotResetButMissedChargeDoes() {
        // Level falls to 80 under load, bounces to 82 in 5m with
        // the counter still falling: recalibration, no reset.
        val bounce = listOf(
            s(t0, 90, false, mah = 6300),
            s(t0 + hour, 84, false, mah = 5880),
            s(t0 + 2 * hour, 80, false, mah = 5600),
            s(t0 + 2 * hour + 5 * min, 82, false, mah = 5580),
            s(t0 + 3 * hour, 81, false, mah = 5510)
        )
        val r1 = Logic.resolvePeriod(
            bounce, false, t0 + 3 * hour, t0 - min)
        assertEquals(t0 - min, r1.startMs)
        // Same shape but counter rises with the level over 30m:
        // a real missed charge, period restarts at the peak.
        val charge = listOf(
            s(t0, 70, false, mah = 4900),
            s(t0 + hour, 64, false, mah = 4480),
            s(t0 + hour + 10 * min, 65, false, screenOn = false,
                mah = 4550),
            s(t0 + hour + 20 * min, 66, false, screenOn = false,
                mah = 4620),
            s(t0 + hour + 30 * min, 67, false, mah = 4690),
            s(t0 + 2 * hour, 65, false, mah = 4550)
        )
        val r2 = Logic.resolvePeriod(
            charge, false, t0 + 2 * hour, t0 - min)
        assertTrue("start=${r2.startMs}",
            r2.startMs >= t0 + hour + 20 * min)
        assertEquals(
            Logic.PeriodSource.HISTORY_TRANSITION, r2.source)
        assertEquals("recorded", r2.windowLabel(false))
    }

    @Test
    fun continuousRunAndFallbackLabelsAreHonest() {
        val history = (0..6).map { i ->
            s(t0 + i * 20 * min, 90 - i, false, mah = 6300 - i * 70)
        }
        val r = Logic.resolvePeriod(
            history, false, t0 + 2 * hour, 0)
        assertEquals(t0, r.startMs)
        assertEquals(
            Logic.PeriodSource.HISTORY_CONTINUOUS, r.source)
        assertEquals("recorded", r.windowLabel(false))
        assertTrue(r.sourceLabel(false)
            .contains("derived from history"))
        // No history, no stored start: fallback now, recorded.
        val fb = Logic.resolvePeriod(
            emptyList(), false, t0, 0)
        assertEquals(t0, fb.startMs)
        assertEquals(Logic.PeriodSource.FALLBACK, fb.source)
        assertEquals("recorded", fb.windowLabel(false))
        assertEquals("fallback (no history)", fb.sourceLabel(false))
        // Event source label for the log.
        val ev = Logic.PeriodResolution(
            t0, Logic.PeriodSource.EVENT, true)
        assertEquals("unplug event", ev.sourceLabel(false))
        assertEquals("plug-in event", ev.sourceLabel(true))
    }

    @Test
    fun plugStateBeatsChargingStatus() {
        // Plugged but not charging (charge limit): still the
        // charge period, stored plug-in start stands.
        val plugged = (0..6).map { i ->
            s(t0 + i * 10 * min, 80, false, screenOn = false,
                mah = 5600, plugged = 1)
        }
        val r1 = Logic.resolvePeriod(
            plugged, true, t0 + hour, t0 - min)
        assertEquals(t0 - min, r1.startMs)
        assertEquals("since plug-in", r1.windowLabel(true))
        // Status says charging but plug is out: discharge side.
        val unplugged = (0..6).map { i ->
            s(t0 + i * 10 * min, 90 - i, true,
                mah = 6300 - i * 70, plugged = 0)
        }
        val r2 = Logic.resolvePeriod(
            unplugged, false, t0 + hour, t0 - min)
        assertEquals(t0 - min, r2.startMs)
        assertEquals(Logic.PeriodSource.EVENT, r2.source)
    }

    @Test
    fun historyRowsRoundTripPlugAndClocks() {
        val rows = listOf(
            mapOf<String, Any?>(
                "t" to t0, "l" to 82, "c" to false, "temp" to 30.0,
                "s" to true, "mah" to 5740, "p" to 0,
                "e" to 123456L, "u" to 100000L),
            // Old row without the new fields still parses.
            mapOf<String, Any?>(
                "t" to t0 + min, "l" to 82, "c" to false,
                "temp" to 30.0),
            // Crafted bad plug value: row skipped, rest kept.
            mapOf<String, Any?>(
                "t" to t0 + 2 * min, "l" to 82, "c" to false,
                "temp" to 30.0, "p" to 999)
        )
        val parsed = Logic.parseHistoryRows(rows)
        assertEquals(2, parsed.items.size)
        assertEquals(1, parsed.badRows)
        assertEquals(0, parsed.items[0].plugged)
        assertEquals(123456L, parsed.items[0].elapsedMs)
        assertEquals(100000L, parsed.items[0].uptimeMs)
        assertEquals(-1, parsed.items[1].plugged)
        assertFalse(parsed.items[0].periodSide)
    }

    @Test
    fun longGapTransitionDrainCountsAsUnknownEstimate() {
        // Chowkidar attack: charging 90% then wake 82% 3h later.
        // Used must show the -8% gap drain as Not observed est.,
        // never 0.0% in 2h50m.
        val history = listOf(
            s(t0, 88, true, screenOn = false, mah = 6160),
            s(t0 + 10 * min, 90, true, screenOn = false, mah = 6300),
            s(t0 + 3 * hour, 82, false, mah = 5740),
            s(t0 + 3 * hour + 10 * min, 81, false, mah = 5670)
        )
        val now = t0 + 3 * hour + 10 * min
        val r = Logic.resolvePeriod(history, false, now, now)
        val period = Logic.periodStats(
            history, r.startMs, now, false, 7000)
        assertTrue("unknown=${period.unknownPercent}",
            period.unknownPercent!! > 7f)
        assertTrue("total=${period.totalPercent}",
            period.totalPercent!! > 8f)
        val n = Logic.richNotification(
            charging = false, level = 81, precisePct = null,
            currentMa = -500, watts = 2f, voltageApprox = false,
            tempC = 30f, period = period,
            activePerHour = null, idlePerHour = null, sleep = null,
            periodLabel = r.windowLabel(false)
        )
        val used = n.lines.first { it.startsWith("Used:") }
        assertFalse(used, used.contains("0.0%"))
        assertTrue(n.lines.any {
            it.startsWith("Not observed") && !it.contains("0.0%") })
    }

    @Test
    fun flickerAttacksDoNotReset() {
        // (a) Single flicker sample, level +2, counter flat.
        val a = mutableListOf<Logic.Sample>()
        for (i in 0..12) a.add(
            s(t0 + i * 10 * min, 90 - i, false, mah = 6300 - i * 70))
        a.add(s(t0 + 65 * min, 86, true, mah = 5880))
        assertEquals(t0 - min, Logic.resolvePeriod(
            a, false, t0 + 2 * hour, t0 - min).startMs)
        // (b) Two flicker samples 1m apart, no gain.
        val b = mutableListOf<Logic.Sample>()
        for (i in 0..12) b.add(
            s(t0 + i * 10 * min, 90 - i, false, mah = 6300 - i * 70))
        b.add(s(t0 + 65 * min, 84, true, mah = 5880))
        b.add(s(t0 + 66 * min, 84, true, mah = 5875))
        assertEquals(t0 - min, Logic.resolvePeriod(
            b, false, t0 + 2 * hour, t0 - min).startMs)
        // (c) 4% bounce in 5m, counter falling.
        val c = listOf(
            s(t0, 90, false, mah = 6300),
            s(t0 + hour, 84, false, mah = 5880),
            s(t0 + 2 * hour, 80, false, mah = 5600),
            s(t0 + 2 * hour + 5 * min, 84, false, mah = 5560),
            s(t0 + 3 * hour, 83, false, mah = 5490)
        )
        assertEquals(t0 - min, Logic.resolvePeriod(
            c, false, t0 + 3 * hour, t0 - min).startMs)
        // Long full-battery charge run (flat level/counter)
        // still resets: unplug after full is a new period.
        val full = listOf(
            s(t0, 60, false, mah = 4200),
            s(t0 + hour, 100, true, screenOn = false, mah = 7000),
            s(t0 + 2 * hour, 100, true, screenOn = false, mah = 7000),
            s(t0 + 3 * hour, 100, true, screenOn = false, mah = 7000),
            s(t0 + 3 * hour + 10 * min, 99, false, mah = 6930),
            s(t0 + 4 * hour, 95, false, mah = 6650)
        )
        val r = Logic.resolvePeriod(
            full, false, t0 + 4 * hour, t0 - min)
        assertEquals(t0 + 3 * hour + 10 * min, r.startMs)
    }

    @Test
    fun flickerInsidePeriodDoesNotDoubleCountDrain() {
        // Chowkidar round 2: net 90->78% (12%, 840mAh) with one
        // charging flicker at +65m level 86 counter flat. Used
        // must stay 12%, not inflate to 14% by the bounce.
        val history = mutableListOf<Logic.Sample>()
        for (i in 0..12) history.add(
            s(t0 + i * 10 * min, 90 - i, false, mah = 6300 - i * 70))
        history.add(s(t0 + 65 * min, 86, true, mah = 5880))
        val now = t0 + 2 * hour
        val r = Logic.resolvePeriod(history, false, now, t0 - min)
        assertEquals(t0 - min, r.startMs)
        val period = Logic.periodStats(
            history, r.startMs, now, false, 7000)
        assertEquals(12f, period.totalPercent!!, 0.2f)
        assertEquals(840f, period.totalMah!!, 20f)
    }

    @Test
    fun twoSampleFlickerRunDoesNotDoubleCountDrain() {
        // Chowkidar round 3: same shape, flicker run of two
        // charging samples 1m apart, level 86 counter flat.
        val history = mutableListOf<Logic.Sample>()
        for (i in 0..12) history.add(
            s(t0 + i * 10 * min, 90 - i, false, mah = 6300 - i * 70))
        history.add(s(t0 + 65 * min, 86, true, mah = 5880))
        history.add(s(t0 + 66 * min, 86, true, mah = 5880))
        val now = t0 + 2 * hour
        val period = Logic.periodStats(
            history, t0 - min, now, false, 7000)
        assertEquals(12f, period.totalPercent!!, 0.2f)
        assertEquals(840f, period.totalMah!!, 20f)
    }

    @Test
    fun loneChargingSampleAtHeadStillDerivesPeriod() {
        // Chowkidar round 2 secondary: one charging sample,
        // wake discharge 3h later, stored reset at wake.
        val history = listOf(
            s(t0, 90, true, screenOn = false, mah = 6300),
            s(t0 + 3 * hour, 82, false, mah = 5740)
        )
        val now = t0 + 3 * hour
        val r = Logic.resolvePeriod(history, false, now, now)
        assertEquals(t0, r.startMs)
        assertEquals("recorded", r.windowLabel(false))
        val period = Logic.periodStats(
            history, r.startMs, now, false, 7000)
        assertEquals(3 * hour, period.durationMs)
        assertTrue("total=${period.totalPercent}",
            period.totalPercent!! > 7f)
    }

    @Test
    fun wiringAndVersion() {
        val monitor = srcFile("Monitor.kt")
        assertTrue(monitor.contains("fun periodResolution"))
        assertTrue(monitor.contains("Logic.resolvePeriod"))
        assertTrue(monitor.contains("source="))
        assertTrue(monitor.contains("period_exact_t"))
        // Period identity from plug state in trackPeriod.
        assertTrue(monitor.contains("val side = snap.plugged != 0"))
        val main = srcFile("MainActivity.kt")
        assertFalse(main.contains("samplesSinceUnplug"))
        assertTrue(main.contains("Period start"))
        assertTrue(main.contains("sourceLabel"))
        val manifest = listOf(
            File("app/src/main/AndroidManifest.xml"),
            File("src/main/AndroidManifest.xml")
        ).first { it.isFile }.readText()
        assertFalse(manifest.contains("android.permission.INTERNET"))
        val gradle = listOf(
            File("app/build.gradle"), File("build.gradle")
        ).firstOrNull { it.isFile }?.readText() ?: ""
        if (gradle.contains("versionCode")) {
            assertTrue(gradle.contains("versionCode 52"))
            assertTrue(gradle.contains("0.4.40"))
        }
    }
}
