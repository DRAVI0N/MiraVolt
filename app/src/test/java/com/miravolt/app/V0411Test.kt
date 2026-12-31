package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.StringReader

/**
 * v0.4.11 audit fixes: shared counter-glitch guard on every counter
 * path (periodStats notification Used/screen split, chargingDetail,
 * sessionChargeMah, dischargePeriods), backup export allowlist,
 * bounded import read. Design 7500 mAh unless stated.
 */
class V0411Test {

    private val hour = 3600000L

    @Test
    fun periodStatsGlitchSegmentDropped() {
        // Level 80 -> 79 -> 78, but counter drops 2000 mAh in the
        // first segment (reset glitch, implied 26.7% vs 1% level).
        // The glitch 2000 never counts; sane second segment is
        // 75 mAh. v0.4.13: the dropped segment's level-implied
        // mAh (1% of 7500 = 75) joins too, so mAh pairs with the
        // 2% total instead of reading "2.0% (75 mAh)".
        val samples = listOf(
            Logic.Sample(0, 80, false, 30f, true, 6000),
            Logic.Sample(hour, 79, false, 30f, true, 4000),
            Logic.Sample(2 * hour, 78, false, 30f, true, 3925)
        )
        val p = Logic.periodStats(samples, 0, 2 * hour, false, 7500)
        assertEquals(150f, p.totalMah!!, 0.1f)
        // 1% sane counter + 1% level from the dropped segment.
        assertEquals(2f, p.totalPercent!!, 0.1f)
        // Sane counter still counts fractionally (flat level).
        val flat = Logic.periodStats(
            listOf(
                Logic.Sample(0, 80, false, 30f, false, 6000),
                Logic.Sample(hour, 80, false, 30f, false, 5925)
            ), 0, hour, false, 7500
        )
        assertEquals(75f, flat.totalMah!!, 0.1f)
    }

    @Test
    fun chargingDetailGlitchSegmentDropped() {
        val t0 = 1_000_000L
        // Counter jumps +2000 while level gains 1%: glitch segment.
        // Sane segment +150 mAh for +2% is the only real gain.
        val samples = listOf(
            Logic.Sample(t0, 50, true, 36f, true, 3750),
            Logic.Sample(t0 + 10 * 60000, 51, true, 36f, true, 5750),
            Logic.Sample(t0 + 20 * 60000, 53, true, 36f, false, 5900)
        )
        val d = Logic.chargingDetail(samples, t0, t0 + 20 * 60000, 50, 53, 7500, null)
        // v0.4.12: glitch segment falls back to level-implied mAh
        // (1% of 7500 = 75) + sane 150 = 225, instead of counting
        // the glitch segment as 0 mAh.
        assertEquals(225f, d.screenOnMah!! + d.screenOffMah!!, 0.1f)
        assertEquals(225f, d.gainedMah!!, 0.1f)
        // Direct counter gain that is a glitch vs gained % is rejected.
        val d2 = Logic.chargingDetail(samples, t0, t0 + 20 * 60000, 50, 53, 7500, 2150f)
        assertEquals(225f, d2.gainedMah!!, 0.1f)
    }

    @Test
    fun sessionChargeMahGlitchSegmentDropped() {
        // 40% gain on a degraded battery (true cap ~6000): samples
        // counter +1200 sane over 20%, then +600 glitch while level
        // moves 1%. Glitch-inflated scaling must not win.
        val start = 0L; val end = 2 * hour
        val samples = listOf(
            Logic.Sample(start, 20, true, 35f, false, 1200),
            Logic.Sample(hour, 40, true, 35f, false, 2400),
            Logic.Sample(end, 41, true, 35f, false, 3000)
        )
        val mah = Logic.sessionChargeMah(start, end, 40, 7500, -1f, 900f, samples)
        // Sane evidence: +1200 over 20% scaled to 40% = 2400.
        assertEquals(2400f, mah, 1f)
        // Direct delta glitch (implied 80% for 40% gain) rejected,
        // integrated fallback wins when nothing else exists.
        assertEquals(
            900f,
            Logic.sessionChargeMah(0, hour, 40, 7500, 6000f, 900f, emptyList()),
            1f
        )
    }

    @Test
    fun dischargePeriodsGlitchNotCountedAsUsed() {
        // 90 -> 89 counter -2000 (glitch), then 89 -> 80 counter -675.
        val samples = listOf(
            Logic.Sample(0, 90, false, 30f, true, 6750),
            Logic.Sample(hour, 89, false, 30f, false, 4750),
            Logic.Sample(3 * hour, 80, false, 30f, false, 4075)
        )
        val periods = Logic.dischargePeriods(samples, 7500)
        assertEquals(1, periods.size)
        assertEquals(675f, periods[0].lostMah!!, 0.1f)
    }

    @Test
    fun exportAllowlistNotDenylist() {
        // Unknown/future keys must never be exported: import rejects
        // unknown keys, so exporting one makes our own backup
        // unrestorable. Transient keys stay out too.
        assertFalse(Logic.isExportableSettingKey("some_future_key"))
        assertFalse(Logic.isExportableSettingKey("active_session_start"))
        assertFalse(Logic.isExportableSettingKey("last_level"))
        assertTrue(Logic.isExportableSettingKey("theme"))
        assertTrue(Logic.isExportableSettingKey("total_charged_mah"))
        assertTrue(Logic.isExportableSettingKey("hz_segments"))
    }

    @Test
    fun boundedImportRead() {
        assertEquals("abc", Logic.readBoundedText(StringReader("abc"), 10))
        assertEquals("abc", Logic.readBoundedText(StringReader("abc"), 3))
        assertNull(Logic.readBoundedText(StringReader("abcdef"), 3))
        assertEquals("", Logic.readBoundedText(StringReader(""), 3))
    }

    @Test
    fun screenshotStalePeriodAfterChargeEvent() {
        // Screenshot case: old discharge period stored, then a charge
        // to 69% the app missed the unplug for, now 65% one hour
        // later. Used must be ~4% in ~1h, not 36.9% in 6h20m, and
        // screen-off drain must not be 0.0 when level fell off-screen.
        val t0 = 0L
        val history = listOf(
            Logic.Sample(t0, 100, false, 30f, true, 7500),
            Logic.Sample(t0 + 5 * hour, 40, false, 30f, true, 3000),
            Logic.Sample(t0 + 5 * hour + 1800000, 55, true, 35f, false, 4125),
            Logic.Sample(t0 + 6 * hour, 69, true, 35f, false, 5175),
            // Unplug missed by stored period; discharge resumes.
            Logic.Sample(t0 + 6 * hour + 600000, 68, false, 30f, true, 5100),
            Logic.Sample(t0 + 6 * hour + 2400000, 66, false, 30f, false, 4950),
            Logic.Sample(t0 + 7 * hour, 65, false, 30f, true, 4875)
        )
        val now = t0 + 7 * hour
        val start = Logic.currentPeriodStart(history, false, now, t0)
        assertEquals(t0 + 6 * hour + 600000, start)
        val samples = history.filter { it.t in start..now }
        val p = Logic.periodStats(samples, start, now, false, 7500)
        assertTrue("used ${p.totalPercent}", p.totalPercent!! in 2f..6f)
        assertTrue(p.screenOffPercent!! > 0f)
        assertTrue(p.screenOnPercent!! > 0f)
        // Missed charge with NO charging samples at all: level jump
        // 40 -> 69 between discharging samples still resets.
        val missed = listOf(
            Logic.Sample(t0, 50, false, 30f, true, 3750),
            Logic.Sample(t0 + hour, 40, false, 30f, true, 3000),
            Logic.Sample(t0 + 2 * hour, 69, false, 30f, true, 5175),
            Logic.Sample(t0 + 3 * hour, 65, false, 30f, true, 4875)
        )
        assertEquals(
            t0 + 2 * hour,
            Logic.currentPeriodStart(missed, false, t0 + 3 * hour, t0)
        )
        // No charge event: stored start (before history) still wins.
        val plain = listOf(
            Logic.Sample(t0 + hour, 80, false, 30f, true, 6000),
            Logic.Sample(t0 + 2 * hour, 75, false, 30f, true, 5625)
        )
        assertEquals(500L, Logic.currentPeriodStart(plain, false, t0 + 2 * hour, 500L))
    }

    @Test
    fun periodStatsLongScreenOnGapSplitsDrain() {
        // Sample screen-on, then a 2h gap (screen off inside it,
        // no samples), level -4%. Screen-on time is capped at
        // 30m for the segment, so drain must split the same way:
        // off must not read 0.0% and on %/h must not explode.
        val samples = listOf(
            Logic.Sample(0, 80, false, 30f, true, 6000),
            Logic.Sample(2 * hour, 76, false, 30f, true, 5700)
        )
        val p = Logic.periodStats(samples, 0, 2 * hour, false, 7500)
        // v0.4.36: 2h gap is unknown, not split by guess.
        assertEquals(0L, p.screenOnMs)
        assertEquals(2 * hour, p.unknownMs)
        assertEquals(4f, p.totalPercent!!, 0.1f)
        assertEquals(4f, p.unknownPercent!!, 0.1f)
        assertEquals(0f, p.screenOffPercent!!, 0.1f)
    }
}
