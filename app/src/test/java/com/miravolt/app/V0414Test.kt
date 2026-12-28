package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * v0.4.14 Chowkidar FAIL fix probes: the counter glitch guard
 * must not switch off when capacity/design is unknown (0).
 * Each test was written against the 0.4.13 logic first and
 * failed there. Design capacity 7500 mAh unless stated.
 */
class V0414Test {

    private val hour = 3600000L
    private fun s(
        t: Long, level: Int, charging: Boolean, screen: Boolean,
        mah: Int? = null
    ) = Logic.Sample(t, level, charging, 30f, screen, mah)

    @Test
    fun periodStatsUnknownCapacityGlitchAndStuckGuarded() {
        // Counter 6000 -> 4000 -> 3925 while level drops
        // 80 -> 79 -> 78: first segment is a reset glitch
        // (2000 mAh for 1%). Known capacity reads 150 mAh;
        // capacity 0 read "2.0% (2075 mAh)" on 0.4.13 because
        // the guard only ran for a known capacity. Unknown
        // capacity must guard via counter/level reference and
        // read honest null mAh, never the glitch sum.
        val glitch = listOf(
            s(0, 80, false, true, 6000),
            s(hour, 79, false, true, 4000),
            s(2 * hour, 78, false, true, 3925)
        )
        val p = Logic.periodStats(glitch, 0, 2 * hour, false, 0)
        assertEquals(2f, p.totalPercent!!, 0.15f)
        assertNull(p.totalMah)
        assertEquals(
            150f,
            Logic.periodStats(glitch, 0, 2 * hour, false, 7500)
                .totalMah!!, 1f
        )
        // Stuck counter, capacity 0: 75 mAh for -1%, then
        // 10 mAh for -3%. Known capacity falls back for the
        // stuck segment (300 mAh total); 0.4.13 read 85 mAh
        // beside 4.0%. Unknown capacity: 4.0%, mAh null.
        val stuck = listOf(
            s(0, 80, false, false, 6000),
            s(hour, 79, false, false, 5925),
            s(2 * hour, 76, false, false, 5915)
        )
        val q = Logic.periodStats(stuck, 0, 2 * hour, false, 0)
        assertEquals(4f, q.totalPercent!!, 0.15f)
        assertNull(q.totalMah)
        assertEquals(
            300f,
            Logic.periodStats(stuck, 0, 2 * hour, false, 7500)
                .totalMah!!, 1f
        )
        // Charging direction, capacity 0: +2000 mAh for +1%
        // is a glitch there too.
        val charging = Logic.periodStats(
            listOf(
                s(0, 50, true, true, 3750),
                s(hour, 51, true, true, 5750),
                s(2 * hour, 52, true, false, 5825)
            ), 0, 2 * hour, true, 0
        )
        assertEquals(2f, charging.totalPercent!!, 0.15f)
        assertNull(charging.totalMah)
        // Sane counter with capacity 0 still counts: measured
        // 150 mAh for -2% is real data, pair stays honest.
        val sane = Logic.periodStats(
            listOf(
                s(0, 80, false, false, 6000),
                s(hour, 78, false, false, 5850)
            ), 0, hour, false, 0
        )
        assertEquals(2f, sane.totalPercent!!, 0.15f)
        assertEquals(150f, sane.totalMah!!, 1f)
    }

    @Test
    fun chargingDetailUnknownDesignGlitchGuarded() {
        val t0 = 1_000_000L
        // Missing mid counter + glitch direct gain 6000 mAh
        // for +20%, design 0: 0.4.13 read gained 6000 split
        // 3000/3000; known design reads null. The start
        // counter/level (3750 at 50%) derives the reference.
        val missingMid = listOf(
            s(t0, 50, true, true, 3750),
            s(t0 + 30 * 60000, 60, true, false, null),
            s(t0 + hour, 70, true, false, 9750)
        )
        val d = Logic.chargingDetail(
            missingMid, t0, t0 + hour, 50, 70, 0, 6000f
        )
        assertNull(d.gainedMah)
        assertNull(d.screenOnMah)
        assertNull(d.screenOffMah)
        // Sane missing-mid direct gain, design 0, still works.
        val saneMid = Logic.chargingDetail(
            listOf(
                s(t0, 50, true, true, 3750),
                s(t0 + 30 * 60000, 60, true, false, null),
                s(t0 + hour, 70, true, false, 5250)
            ), t0, t0 + hour, 50, 70, 0, 1500f
        )
        assertEquals(1500f, saneMid.gainedMah!!, 1f)
        assertEquals(750f, saneMid.screenOnMah!!, 1f)
        assertEquals(750f, saneMid.screenOffMah!!, 1f)
        // Glitch segment +2000/+1% then sane +75, design 0,
        // no direct gain: 0.4.13 read 2075. Guarded segment
        // falls back, and with design unknown the total is
        // honest null, not 2075 and not the partial 75.
        val seg = Logic.chargingDetail(
            listOf(
                s(t0, 50, true, true, 3750),
                s(t0 + 10 * 60000, 51, true, true, 5750),
                s(t0 + 20 * 60000, 52, true, false, 5825)
            ), t0, t0 + 20 * 60000, 50, 52, 0, null
        )
        assertNull(seg.gainedMah)
        assertNull(seg.screenOnMah)
        assertNull(seg.screenOffMah)
        // Sane segments, design 0: measured gain and split
        // still count.
        val sane = Logic.chargingDetail(
            listOf(
                s(t0, 50, true, true, 3750),
                s(t0 + 30 * 60000, 60, true, false, 4500),
                s(t0 + hour, 70, true, false, 5250)
            ), t0, t0 + hour, 50, 70, 0, 1500f
        )
        assertEquals(1500f, sane.gainedMah!!, 1f)
        assertEquals(750f, sane.screenOnMah!!, 1f)
        assertEquals(750f, sane.screenOffMah!!, 1f)
        // No counter samples at all, design 0: a direct gain
        // implying a >20000 mAh battery is not evidence;
        // a plausible one still is.
        val bare = listOf(
            s(t0, 50, true, true, null),
            s(t0 + hour, 70, true, false, null)
        )
        assertNull(
            Logic.chargingDetail(bare, t0, t0 + hour, 50, 70, 0, 6000f)
                .gainedMah
        )
        assertEquals(
            1500f,
            Logic.chargingDetail(bare, t0, t0 + hour, 50, 70, 0, 1500f)
                .gainedMah!!, 1f
        )
        // Partial segments + sane direct gain, design 0:
        // split follows the level-% share (600/600), not the
        // sane segment alone (1200/0).
        val partial = Logic.chargingDetail(
            listOf(
                s(t0, 50, true, true, 3000),
                s(t0 + 30 * 60000, 60, true, false, 3600),
                s(t0 + hour, 70, true, false, null)
            ), t0, t0 + hour, 50, 70, 0, 1200f
        )
        assertEquals(1200f, partial.gainedMah!!, 1f)
        assertEquals(600f, partial.screenOnMah!!, 1f)
        assertEquals(600f, partial.screenOffMah!!, 1f)
        // Non-finite direct gain is never evidence.
        assertNull(
            Logic.chargingDetail(
                bare, t0, t0 + hour, 50, 70, 0,
                Float.POSITIVE_INFINITY
            ).gainedMah
        )
    }

    @Test
    fun chargingDetailPartialSplitSumsToGained() {
        // Observation: degraded battery (true ~6000), sane
        // segment 600 mAh/+10% screen-on, missing-counter
        // segment +10% screen-off, measured direct gain 1200.
        // The missing segment's design-implied fallback
        // (10% of 7500 = 750) made the split sum 1350 beside
        // gained 1200. The split must sum to the measured
        // gain, keeping the segment proportions.
        val t0 = 1_000_000L
        val d = Logic.chargingDetail(
            listOf(
                s(t0, 50, true, true, 3000),
                s(t0 + 30 * 60000, 60, true, false, 3600),
                s(t0 + hour, 70, true, false, null)
            ), t0, t0 + hour, 50, 70, 7500, 1200f
        )
        assertEquals(1200f, d.gainedMah!!, 1f)
        assertEquals(
            d.gainedMah!!, d.screenOnMah!! + d.screenOffMah!!, 1f
        )
        assertEquals(533.3f, d.screenOnMah!!, 1f)
        assertEquals(666.7f, d.screenOffMah!!, 1f)
        // Stuck direct gain (10 mAh for +20%) must not beat
        // sane segment evidence (1500 mAh).
        val stuckDirect = Logic.chargingDetail(
            listOf(
                s(t0, 50, true, true, 3750),
                s(t0 + 30 * 60000, 60, true, false, 4500),
                s(t0 + hour, 70, true, false, 5250)
            ), t0, t0 + hour, 50, 70, 7500, 10f
        )
        assertEquals(1500f, stuckDirect.gainedMah!!, 1f)
        assertEquals(
            1500f,
            stuckDirect.screenOnMah!! + stuckDirect.screenOffMah!!, 1f
        )
    }
}
