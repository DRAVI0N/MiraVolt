package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * v0.4.15 Chowkidar 3-hole fix probes. Each test was written
 * against the 0.4.14 logic first and failed there.
 * Design capacity 7500 mAh unless stated.
 */
class V0415Test {

    private val hour = 3600000L
    private fun s(
        t: Long, level: Int, charging: Boolean, screen: Boolean,
        mah: Int? = null
    ) = Logic.Sample(t, level, charging, 30f, screen, mah)

    @Test
    fun chargingDetailFlatHistorySplitsDirectGain() {
        // Hole 1: history samples are flat — level 50 and the
        // counter never moves in the kept samples — but the
        // direct plug->now counter gain is a sane 1500 mAh for
        // +20%. 0.4.14 counted the flat 0 mAh segments as
        // counter evidence, so the split read 0/0 beside a
        // 1500 mAh gain. The gain must split by time share
        // (level never moved in history): first half screen-on
        // (30m cap), second half screen-off.
        val t0 = 1_000_000L
        val flat = listOf(
            s(t0, 50, true, true, 3750),
            s(t0 + 30 * 60000, 50, true, false, 3750),
            s(t0 + hour, 50, true, false, 3750)
        )
        val d = Logic.chargingDetail(flat, t0, t0 + hour, 50, 70, 7500, 1500f)
        assertEquals(1500f, d.gainedMah!!, 1f)
        assertEquals(750f, d.screenOnMah!!, 1f)
        assertEquals(750f, d.screenOffMah!!, 1f)
        // Same with design unknown.
        val u = Logic.chargingDetail(flat, t0, t0 + hour, 50, 70, 0, 1500f)
        assertEquals(1500f, u.gainedMah!!, 1f)
        assertEquals(750f, u.screenOnMah!!, 1f)
        assertEquals(750f, u.screenOffMah!!, 1f)
        // Flat history, no direct gain: nothing invented.
        val bare = Logic.chargingDetail(flat, t0, t0 + hour, 50, 70, 7500, null)
        assertNull(bare.gainedMah)
        assertNull(bare.screenOnMah)
        assertNull(bare.screenOffMah)
    }

    @Test
    fun periodStatsUnknownCapacityPercentPairsWithMah() {
        // Hole 2: capacity unknown, level flat 80 -> 80, sane
        // counter drop 75 mAh. 0.4.14 read "0.0% (75 mAh)":
        // % from level only, mAh from counter. The counter
        // implies ~1.0% of the derived capacity (6000/80% =
        // 7500), so the pair must read ~1.0% (75 mAh).
        val flat = Logic.periodStats(
            listOf(
                s(0, 80, false, false, 6000),
                s(hour, 80, false, false, 5925)
            ), 0, hour, false, 0
        )
        assertEquals(1f, flat.totalPercent!!, 0.15f)
        assertEquals(75f, flat.totalMah!!, 1f)
        assertEquals(1f, flat.screenOffPercent!!, 0.15f)
        assertEquals(75f, flat.screenOffMah!!, 1f)
        // Charging direction, capacity unknown, flat level.
        val charging = Logic.periodStats(
            listOf(
                s(0, 50, true, true, 3750),
                s(hour, 50, true, true, 3825)
            ), 0, hour, true, 0
        )
        assertEquals(1f, charging.totalPercent!!, 0.15f)
        assertEquals(75f, charging.totalMah!!, 1f)
        // Sane counter + level move, capacity unknown: %
        // follows the counter (150 mAh = 2%), pair honest.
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
    fun chargingDetailPartialSegmentSumIsHonestNull() {
        // Hole 3: history covers only the first half of the
        // session (samples 50 -> 60, counter +750) while the
        // session gained +20% (50 -> 70). 0.4.14 showed the
        // partial 750 mAh sum as the gained total beside
        // +20%. Without a direct gain it must read null.
        val t0 = 1_000_000L
        val half = listOf(
            s(t0, 50, true, true, 3750),
            s(t0 + 30 * 60000, 60, true, false, 4500)
        )
        val d = Logic.chargingDetail(half, t0, t0 + hour, 50, 70, 7500, null)
        assertNull(d.gainedMah)
        assertNull(d.screenOnMah)
        assertNull(d.screenOffMah)
        // History starting late (first sample 60) is partial too.
        val late = Logic.chargingDetail(
            listOf(
                s(t0 + 30 * 60000, 60, true, false, 4500),
                s(t0 + hour, 70, true, false, 5250)
            ), t0, t0 + hour, 50, 70, 7500, null
        )
        assertNull(late.gainedMah)
        assertNull(late.screenOnMah)
        assertNull(late.screenOffMah)
        // Sane direct gain covers the session: gained counts,
        // but the missing half's screen state is unknown, so
        // the split stays honest null instead of dumping the
        // whole gain on the covered half.
        val direct = Logic.chargingDetail(half, t0, t0 + hour, 50, 70, 7500, 1500f)
        assertEquals(1500f, direct.gainedMah!!, 1f)
        assertNull(direct.screenOnMah)
        assertNull(direct.screenOffMah)
        // Full coverage still sums: samples 50 -> 70, +1500.
        val full = Logic.chargingDetail(
            listOf(
                s(t0, 50, true, true, 3750),
                s(t0 + 30 * 60000, 60, true, false, 4500),
                s(t0 + hour, 70, true, false, 5250)
            ), t0, t0 + hour, 50, 70, 7500, null
        )
        assertEquals(1500f, full.gainedMah!!, 1f)
        assertEquals(750f, full.screenOnMah!!, 1f)
        assertEquals(750f, full.screenOffMah!!, 1f)
        // One percent short is level coarseness, not partial:
        // last sample 69, current 70.
        val coarse = Logic.chargingDetail(
            listOf(
                s(t0, 50, true, true, 3750),
                s(t0 + hour, 69, true, false, 5175)
            ), t0, t0 + hour, 50, 70, 7500, null
        )
        assertEquals(1425f, coarse.gainedMah!!, 1f)
    }
}
