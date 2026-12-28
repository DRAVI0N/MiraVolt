package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * v0.4.16 Chowkidar FAIL fix probes (holes found verifying
 * 0.4.15). Each test failed on the 0.4.15 logic first.
 * Design capacity 7500 mAh unless stated.
 */
class V0416Test {

    private val hour = 3600000L
    private fun s(
        t: Long, level: Int, charging: Boolean, screen: Boolean,
        mah: Int? = null
    ) = Logic.Sample(t, level, charging, 30f, screen, mah)

    @Test
    fun periodStatsReferenceIgnoresStaleOppositeStateSample() {
        // Hole A: periodReference scanned every sample, so a
        // stale opposite-state sample poisoned it. Stale
        // charging sample (80%, counter 2000) derived a 2500
        // reference; the sane flat drop 6000 -> 5925 then read
        // 3.0% (75 mAh) instead of 1.0% (75 mAh).
        val stale = Logic.periodStats(
            listOf(
                s(0, 80, true, false, 2000),
                s(60000, 80, false, false, 6000),
                s(60000 + hour, 80, false, false, 5925)
            ), 0, 60000 + hour, false, 0
        )
        assertEquals(1f, stale.totalPercent!!, 0.15f)
        assertEquals(75f, stale.totalMah!!, 1f)
        // Stale sample implying a 20000 battery must not shrink
        // the percent either: level drop 2%, counter 150 mAh
        // reads 2.0% (150 mAh), not 0.75%.
        val big = Logic.periodStats(
            listOf(
                s(0, 10, true, false, 2000),
                s(60000, 80, false, false, 6000),
                s(60000 + hour, 78, false, false, 5850)
            ), 0, 60000 + hour, false, 0
        )
        assertEquals(2f, big.totalPercent!!, 0.15f)
        assertEquals(150f, big.totalMah!!, 1f)
    }

    @Test
    fun chargingDetailFallbackSplitNeedsCoverage() {
        // Hole B: full-time history, segment level gain only
        // 10 of 20%, direct gain 1500. With counter missing
        // 0.4.15 invented a 750/750 pct-share split, while the
        // same data with a sane counter read split null/null.
        // Less evidence must not split more: both null.
        val t0 = 1_000_000L
        val missing = Logic.chargingDetail(
            listOf(
                s(t0, 50, true, true, null),
                s(t0 + 30 * 60000, 60, true, false, null),
                s(t0 + hour, 60, true, false, null)
            ), t0, t0 + hour, 50, 70, 7500, 1500f
        )
        assertEquals(1500f, missing.gainedMah!!, 1f)
        assertNull(missing.screenOnMah)
        assertNull(missing.screenOffMah)
        // Over-coverage (segment 25 of 20%) no-counter: null too.
        val over = Logic.chargingDetail(
            listOf(
                s(t0, 50, true, true, null),
                s(t0 + 30 * 60000, 75, true, false, null),
                s(t0 + hour, 75, true, false, null)
            ), t0, t0 + hour, 50, 70, 7500, 1500f
        )
        assertEquals(1500f, over.gainedMah!!, 1f)
        assertNull(over.screenOnMah)
        assertNull(over.screenOffMah)
        // Flat history (segment gain 0, full time) still splits
        // by time share — the 0.4.15 hole-1 fix must survive.
        val flat = Logic.chargingDetail(
            listOf(
                s(t0, 50, true, true, null),
                s(t0 + 30 * 60000, 50, true, false, null),
                s(t0 + hour, 50, true, false, null)
            ), t0, t0 + hour, 50, 70, 7500, 1500f
        )
        assertEquals(750f, flat.screenOnMah!!, 1f)
        assertEquals(750f, flat.screenOffMah!!, 1f)
        // Missing mid counter with full level coverage still
        // splits by pct share (v0.4.13 behaviour kept).
        val mid = Logic.chargingDetail(
            listOf(
                s(t0, 50, true, true, 3750),
                s(t0 + 30 * 60000, 60, true, false, null),
                s(t0 + hour, 70, true, false, 5250)
            ), t0, t0 + hour, 50, 70, 7500, 1500f
        )
        assertEquals(750f, mid.screenOnMah!!, 1f)
        assertEquals(750f, mid.screenOffMah!!, 1f)
    }
}
