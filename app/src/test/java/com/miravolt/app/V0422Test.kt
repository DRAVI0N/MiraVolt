package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * v0.4.22 Chowkidar round-6 FAIL fix probes. Each hole test
 * failed on the 0.4.21 logic first. Design capacity 0 =
 * unknown, so the guard reference must be derived from the
 * samples. Sane battery is 7500 mAh throughout: sane direct
 * gain 1500 mAh for +20% (3000 for +40%).
 */
class V0422Test {

    private val hour = 3600000L
    private fun s(
        t: Long, level: Int, charging: Boolean, screen: Boolean,
        mah: Int? = null
    ) = Logic.Sample(t, level, charging, 30f, screen, mah)

    private fun gain(
        samples: List<Logic.Sample>, startLevel: Int,
        currentLevel: Int, gainMah: Float
    ): Float? = Logic.chargingDetail(
        samples, samples.first().t, samples.last().t,
        startLevel, currentLevel, 0, gainMah
    ).gainedMah

    @Test
    fun tieSlopeCandidateSaneSideWins() {
        // Hole 1: derived votes tie 3 vs 3 — glitch cluster
        // 15000 x3 (7500 at 50% flat repeats), sane cluster
        // 7500 x3 (4500 at 60% -> 4575 at 61% -> 4650 at
        // 62%, slope 7500 over 2%). The slope candidate is
        // the sane side, but the below-median direction
        // guard returned the upper median 15000: sane gain
        // 1500 read null, glitch 3000 was accepted on
        // 0.4.21. 2 vs 2, 4 vs 4, 5 vs 5 and sane-first
        // order were the same.
        val t0 = 1_000_000L
        fun glitch(n: Int, startIdx: Int) = (0 until n).map {
            s(t0 + (startIdx + it) * 10 * 60000, 50, true, true, 7500)
        }
        fun sane(n: Int, startIdx: Int) = (0 until n).map {
            s(
                t0 + (startIdx + it) * 10 * 60000, 60 + it, true,
                false, 4500 + 75 * it
            )
        }
        for (samples in listOf(
            glitch(3, 0) + sane(3, 3),
            glitch(2, 0) + sane(2, 2),
            glitch(4, 0) + sane(4, 4),
            glitch(5, 0) + sane(5, 5),
            sane(3, 0) + glitch(3, 3)
        )) {
            assertEquals(1500f, gain(samples, 50, 70, 1500f)!!, 1f)
            assertNull(gain(samples, 50, 70, 3000f))
        }

        // Discharge mirror: glitch flat repeats first, then
        // sane 4650 at 62% -> 4575 at 61% -> 4500 at 60%
        // (150 mAh over a 2% drop). Against the 15000
        // median Used read "1.0% (150 mAh)" on 0.4.21.
        val discharge = Logic.periodStats(
            listOf(
                s(0, 50, false, false, 7500),
                s(10 * 60000, 50, false, false, 7500),
                s(20 * 60000, 50, false, false, 7500),
                s(30 * 60000, 62, false, false, 4650),
                s(40 * 60000, 61, false, false, 4575),
                s(50 * 60000, 60, false, false, 4500)
            ), 0, 50 * 60000, false, 0
        )
        assertEquals(2f, discharge.totalPercent!!, 0.15f)
        assertEquals(150f, discharge.totalMah!!, 1f)

        // Below tie 2 vs 2: sane low-level cluster (1500 at
        // 20% -> 1525 at 21%, one stuck segment sloping to
        // 2500) plus a stale glitch pair (1250 at 50%
        // twice, derived 2500). The stuck segment flipped
        // the reference to 2500: sane 1500 null, glitch 500
        // accepted on 0.4.21.
        val below = listOf(
            s(t0, 20, true, false, 1500),
            s(t0 + 10 * 60000, 21, true, false, 1525),
            s(t0 + 20 * 60000, 50, true, true, 1250),
            s(t0 + 30 * 60000, 50, true, true, 1250)
        )
        assertEquals(1500f, gain(below, 20, 40, 1500f)!!, 1f)
        assertNull(gain(below, 20, 40, 500f))
    }

    @Test
    fun tieAndTwoSampleTwentyPercentDisagreement() {
        // Hole 2: derived votes tie 3 vs 3 only 20% apart —
        // glitch 9000 x3 (5400 at 60% flat repeats), sane
        // ~7500 x3 (4500 at 60% -> 4590 at 61% twice, one
        // jump segment sloping to 9000). The tie check used
        // a 25% far threshold, so this was no tie at all and
        // the upper median 9000 stood: sane 1500 null,
        // glitch 1800 accepted on 0.4.21. A tie with no
        // slope-evidence majority is honestly null —
        // neither gain can be guarded.
        val t0 = 1_000_000L
        val tie = listOf(
            s(t0, 60, true, true, 5400),
            s(t0 + 10 * 60000, 60, true, true, 5400),
            s(t0 + 20 * 60000, 60, true, true, 5400),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 61, true, false, 4590),
            s(t0 + 50 * 60000, 61, true, false, 4590)
        )
        assertNull(gain(tie, 60, 80, 1500f))
        assertNull(gain(tie, 60, 80, 1800f))

        // 9375 variant: glitch derived 9375 x3 (5625 at
        // 60%), sane jump segment sloping to ~9400 (4500 at
        // 60% -> 4594 at 61% twice). Glitch gain 1875 was
        // accepted and sane 1500 null on 0.4.21; honestly
        // null both now.
        val tie9375 = listOf(
            s(t0, 60, true, true, 5625),
            s(t0 + 10 * 60000, 60, true, true, 5625),
            s(t0 + 20 * 60000, 60, true, true, 5625),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 61, true, false, 4594),
            s(t0 + 50 * 60000, 61, true, false, 4594)
        )
        assertNull(gain(tie9375, 60, 80, 1500f))
        assertNull(gain(tie9375, 60, 80, 1875f))

        // Flat variant: both clusters flat repeats, no slope
        // segment at all. Two distinct derived values 20%
        // apart have no majority: honestly null, neither
        // gain can be guarded. The 9000 median accepted
        // glitch 1800 on 0.4.21.
        val flat = listOf(
            s(t0, 60, true, true, 5400),
            s(t0 + 10 * 60000, 60, true, true, 5400),
            s(t0 + 20 * 60000, 60, true, true, 5400),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 60, true, false, 4500),
            s(t0 + 50 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(flat, 60, 80, 1500f))
        assertNull(gain(flat, 60, 80, 1800f))

        // Two samples only, derived 9000 vs 7500 (20%
        // apart): the two-sample disagreement threshold was
        // 25%, so the upper median 9000 stood and glitch
        // 1800 was accepted on 0.4.21. No majority at all
        // is honestly null.
        val two = listOf(
            s(t0, 60, true, true, 5400),
            s(t0 + 10 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(two, 60, 80, 1500f))
        assertNull(gain(two, 60, 80, 1800f))
    }

    @Test
    fun flatDuplicateTimesThreeResetJumpUpStillTwoPercent() {
        // Hole 3: must-keep counter-reset shape plus flat
        // duplicates of the last sample x3 total (3925 at
        // 78% three times). The v0.4.21 duplicate discount
        // only covered one repeat, so the offset majority
        // read 4, the 2% rule blocked the override and Used
        // read 2.490% instead of 2.0% (mAh null).
        val reset = Logic.periodStats(
            listOf(
                s(0, 80, false, true, 6000),
                s(hour, 79, false, true, 4000),
                s(2 * hour, 78, false, true, 3925),
                s(3 * hour, 78, false, true, 3925),
                s(4 * hour, 78, false, true, 3925)
            ), 0, 4 * hour, false, 0
        )
        assertEquals(2f, reset.totalPercent!!, 0.15f)
        assertNull(reset.totalMah)

        // Jump-up mirror, last sample x3 total (5825 at 52%
        // three times): read 1.670% instead of 2.0% on
        // 0.4.21.
        val jumpUp = Logic.periodStats(
            listOf(
                s(0, 50, true, true, 3750),
                s(hour, 51, true, true, 5750),
                s(2 * hour, 52, true, false, 5825),
                s(3 * hour, 52, true, false, 5825),
                s(4 * hour, 52, true, false, 5825)
            ), 0, 4 * hour, true, 0
        )
        assertEquals(2f, jumpUp.totalPercent!!, 0.15f)
        assertNull(jumpUp.totalMah)
    }

    @Test
    fun duplicateDiscountAbuseMajorityThree() {
        // Hole 4 below: single witness derived 6000 (3540 at
        // 59%), sane majority of 3 with one flat duplicate
        // (4500 at 60% -> 4560 at 61% twice, one stuck
        // segment sloping to 6000). The v0.4.21 flat-repeat
        // discount — meant for the reset shape — discounted
        // this majority to 2 and let the stuck segment
        // override it: sane 1500 null, glitch 1200 accepted.
        val t0 = 1_000_000L
        val below = listOf(
            s(t0, 59, true, true, 3540),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 61, true, false, 4560),
            s(t0 + 30 * 60000, 61, true, false, 4560)
        )
        assertEquals(1500f, gain(below, 59, 79, 1500f)!!, 1f)
        assertNull(gain(below, 59, 79, 1200f))

        // Above: single witness derived 9000 (5310 at 59%),
        // sane majority of 3 with one flat duplicate (4500
        // at 60% -> 4590 at 61% twice, one jump segment
        // sloping to 9000). Same discount abuse: sane 1500
        // null, glitch 1800 accepted on 0.4.21.
        val above = listOf(
            s(t0, 59, true, true, 5310),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 61, true, false, 4590),
            s(t0 + 30 * 60000, 61, true, false, 4590)
        )
        assertEquals(1500f, gain(above, 59, 79, 1500f)!!, 1f)
        assertNull(gain(above, 59, 79, 1800f))
    }

    @Test
    fun close15EarlyReturnPickedMinority() {
        // Hole 5: single witness derived 6520 (3912 at 60%),
        // sane majority (4500 at 60% -> 4565 at 61% x4, one
        // segment sloping to 6500). The slope candidate
        // agreed with the ~7483 median within 15%, so the
        // early return handed back the picked minority
        // witness 6520 instead of the median: sane 1500
        // null, glitch 1304 accepted on 0.4.21.
        val t0 = 1_000_000L
        val below = listOf(
            s(t0, 60, true, true, 3912),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 61, true, false, 4565),
            s(t0 + 30 * 60000, 61, true, false, 4565),
            s(t0 + 40 * 60000, 61, true, false, 4565),
            s(t0 + 50 * 60000, 61, true, false, 4565)
        )
        assertEquals(1500f, gain(below, 60, 80, 1500f)!!, 1f)
        assertNull(gain(below, 60, 80, 1304f))

        // Witness 6600/8500 at +20% too: glitch gains
        // 1320/1700 imply 17.6%/22.7% against the ~7483
        // majority reference, outside the +-2% derived
        // direct-gain bound; sane 1500 counts.
        val below20 = listOf(
            s(t0, 60, true, true, 3960),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 61, true, false, 4566),
            s(t0 + 30 * 60000, 61, true, false, 4566),
            s(t0 + 40 * 60000, 61, true, false, 4566),
            s(t0 + 50 * 60000, 61, true, false, 4566)
        )
        assertEquals(1500f, gain(below20, 60, 80, 1500f)!!, 1f)
        assertNull(gain(below20, 60, 80, 1320f))
        val above20 = listOf(
            s(t0, 60, true, true, 5100),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 61, true, false, 4585),
            s(t0 + 30 * 60000, 61, true, false, 4585),
            s(t0 + 40 * 60000, 61, true, false, 4585),
            s(t0 + 50 * 60000, 61, true, false, 4585)
        )
        assertEquals(1500f, gain(above20, 60, 80, 1500f)!!, 1f)
        assertNull(gain(above20, 60, 80, 1700f))

        // +40% variant, witness derived 6600 (3960 at 60%),
        // sane segment sloping to 6600 (4500 -> 4566).
        // Sane gain 3000 for +40%, glitch 2640.
        val below40 = listOf(
            s(t0, 60, true, true, 3960),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 61, true, false, 4566),
            s(t0 + 30 * 60000, 61, true, false, 4566),
            s(t0 + 40 * 60000, 61, true, false, 4566),
            s(t0 + 50 * 60000, 61, true, false, 4566)
        )
        assertEquals(3000f, gain(below40, 60, 100, 3000f)!!, 1f)
        assertNull(gain(below40, 60, 100, 2640f))

        // +40% variant above, witness derived 8500 (5100 at
        // 60%), sane segment sloping to 8500 (4500 ->
        // 4585). Sane gain 3000 for +40%, glitch 3400.
        val above40 = listOf(
            s(t0, 60, true, true, 5100),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 61, true, false, 4585),
            s(t0 + 30 * 60000, 61, true, false, 4585),
            s(t0 + 40 * 60000, 61, true, false, 4585),
            s(t0 + 50 * 60000, 61, true, false, 4585)
        )
        assertEquals(3000f, gain(above40, 60, 100, 3000f)!!, 1f)
        assertNull(gain(above40, 60, 100, 3400f))
    }
}
