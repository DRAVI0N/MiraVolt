package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * v0.4.21 Chowkidar round-5 FAIL fix probes. Each hole test
 * failed on the 0.4.20 logic first. Design capacity 0 =
 * unknown, so the guard reference must be derived from the
 * samples.
 */
class V0421Test {

    private val hour = 3600000L
    private fun s(
        t: Long, level: Int, charging: Boolean, screen: Boolean,
        mah: Int? = null
    ) = Logic.Sample(t, level, charging, 30f, screen, mah)

    @Test
    fun close25SingleWitnessDoesNotFlipStrictMajority() {
        // Hole 1 below: single witness derived 6000 (3600 at
        // 60%), sane majority of 5 derived ~7500/7475 whose
        // only level move is one stuck segment (4500 at 60%
        // -> 4560 at 61%, slope 6000). Median 7475; picked
        // 6000 is within 25% of it, so the old close-25%
        // early return handed the reference to the single
        // witness: glitch gain 1200 mAh for +20% accepted,
        // sane 1500 null. Majority of 6 was the same.
        val t0 = 1_000_000L
        val below = listOf(
            s(t0, 60, true, true, 3600),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 61, true, false, 4560),
            s(t0 + 30 * 60000, 61, true, false, 4560),
            s(t0 + 40 * 60000, 61, true, false, 4560),
            s(t0 + 50 * 60000, 61, true, false, 4560)
        )
        for (samples in listOf(
            below, below + s(t0 + 60 * 60000, 61, true, false, 4560)
        )) {
            val end = samples.last().t
            assertEquals(
                1500f,
                Logic.chargingDetail(
                    samples, t0, end, 60, 80, 0, 1500f
                ).gainedMah!!, 1f
            )
            assertNull(
                Logic.chargingDetail(
                    samples, t0, end, 60, 80, 0, 1200f
                ).gainedMah
            )
        }

        // Hole 1 above: single witness derived 9000 (5400 at
        // 60%), sane majority of 5 derived ~7500/7524 whose
        // only level move is one jump segment (4500 at 60%
        // -> 4590 at 61%, slope 9000). Picked 9000 is within
        // 25% of the 7524 median: glitch gain 1800 accepted,
        // sane 1500 null on 0.4.20. Majority of 6 same.
        val above = listOf(
            s(t0, 60, true, true, 5400),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 61, true, false, 4590),
            s(t0 + 30 * 60000, 61, true, false, 4590),
            s(t0 + 40 * 60000, 61, true, false, 4590),
            s(t0 + 50 * 60000, 61, true, false, 4590)
        )
        for (samples in listOf(
            above, above + s(t0 + 60 * 60000, 61, true, false, 4590)
        )) {
            val end = samples.last().t
            assertEquals(
                1500f,
                Logic.chargingDetail(
                    samples, t0, end, 60, 80, 0, 1500f
                ).gainedMah!!, 1f
            )
            assertNull(
                Logic.chargingDetail(
                    samples, t0, end, 60, 80, 0, 1800f
                ).gainedMah
            )
        }
    }

    @Test
    fun aboveTieHasNoMajorityHonestNull() {
        // Hole 2: derived votes tie 3 vs 3 — glitch cluster
        // 15000 x3 (7500 at 50%, 7650 at 51% x2), sane
        // cluster ~7500/7622 x3 (4500 at 60%, 4650 at 61%
        // x2, one jump segment sloping to 15000). The upper
        // median arbitrarily picked the 15000 cluster, so
        // glitch gain 3000 mAh for +20% was accepted and
        // sane 1500 read null. A tie has no majority (same
        // principle as two disagreeing samples, v0.4.18):
        // the reference is honestly null and neither gain
        // can be guarded. 4 vs 4 was the same.
        val t0 = 1_000_000L
        val tie3 = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 51, true, true, 7650),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 61, true, false, 4650),
            s(t0 + 50 * 60000, 61, true, false, 4650)
        )
        val tie4 = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 51, true, true, 7650),
            s(t0 + 30 * 60000, 51, true, true, 7650),
            s(t0 + 40 * 60000, 60, true, false, 4500),
            s(t0 + 50 * 60000, 61, true, false, 4650),
            s(t0 + 60 * 60000, 61, true, false, 4650),
            s(t0 + 70 * 60000, 61, true, false, 4650)
        )
        for (samples in listOf(tie3, tie4)) {
            val end = samples.last().t
            assertNull(
                Logic.chargingDetail(
                    samples, t0, end, 50, 70, 0, 3000f
                ).gainedMah
            )
            assertNull(
                Logic.chargingDetail(
                    samples, t0, end, 50, 70, 0, 1500f
                ).gainedMah
            )
        }
    }

    @Test
    fun spreadSaneVotesTightClusterTwoDoesNotFlip() {
        // Hole 3 above: glitch pair derived 15000 x2 (7500
        // at 50% twice), sane votes spread — tight cluster
        // of only 2 near the 7622 median (4500 at 60%,
        // 4650 at 61%, one jump segment sloping to 15000)
        // plus spread derived votes
        // 3600/4500/5625/9375/11718 (flat 61% counters
        // 2196/2745/3431/5719/7148). The 2% rule keyed on
        // the tight cluster (2) let the 1% jump segment
        // override seven sane votes: glitch gain 3000
        // accepted, sane 1500 null on 0.4.20.
        val t0 = 1_000_000L
        val above = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 50, true, true, 7500),
            s(t0 + 20 * 60000, 60, true, false, 4500),
            s(t0 + 30 * 60000, 61, true, false, 4650),
            s(t0 + 40 * 60000, 61, true, false, 2196),
            s(t0 + 50 * 60000, 61, true, false, 2745),
            s(t0 + 60 * 60000, 61, true, false, 3431),
            s(t0 + 70 * 60000, 61, true, false, 5719),
            s(t0 + 80 * 60000, 61, true, false, 7148)
        )
        assertEquals(
            1500f,
            Logic.chargingDetail(
                above, t0, t0 + 80 * 60000, 50, 70, 0, 1500f
            ).gainedMah!!, 1f
        )
        assertNull(
            Logic.chargingDetail(
                above, t0, t0 + 80 * 60000, 50, 70, 0, 3000f
            ).gainedMah
        )

        // Hole 3 below: tight cluster of 2 near the 7261
        // median (1500 at 20%, 1525 at 21%, one stuck
        // segment sloping to 2500), spread sane votes
        // 5625/9375/11718 (flat 21% counters
        // 1181/1969/2461), then a stale glitch pair derived
        // 2500 x2 (1250 at 50% twice). Sane gain 1500 read
        // null and glitch 500 was accepted on 0.4.20.
        val below = listOf(
            s(t0, 20, true, false, 1500),
            s(t0 + 10 * 60000, 21, true, false, 1525),
            s(t0 + 20 * 60000, 21, true, false, 1181),
            s(t0 + 30 * 60000, 21, true, false, 1969),
            s(t0 + 40 * 60000, 21, true, false, 2461),
            s(t0 + 50 * 60000, 50, true, true, 1250),
            s(t0 + 60 * 60000, 50, true, true, 1250)
        )
        assertEquals(
            1500f,
            Logic.chargingDetail(
                below, t0, t0 + 60 * 60000, 20, 40, 0, 1500f
            ).gainedMah!!, 1f
        )
        assertNull(
            Logic.chargingDetail(
                below, t0, t0 + 60 * 60000, 20, 40, 0, 500f
            ).gainedMah
        )

        // Hole 3 discharge: glitch pair, tight cluster of 2
        // (4650 at 61% -> 4500 at 60%, jump drop sloping to
        // 15000), a further 900 mAh drop over 3% (4500 ->
        // 3600 at 57%, derived 6316), spread flat votes at
        // 57% (derived 4500/5625/9375/11718). Against the
        // 15000 candidate Used read "7.0% (1050 mAh)" on
        // 0.4.20. Against the sane 7622 median the jump
        // drop reads ~1.97%, the 900 mAh drop is a glitch
        // segment falling back to its 3% level drop, and
        // mAh is honestly null beside the fallback.
        val discharge = Logic.periodStats(
            listOf(
                s(0, 50, false, false, 7500),
                s(10 * 60000, 50, false, false, 7500),
                s(20 * 60000, 61, false, false, 4650),
                s(30 * 60000, 60, false, false, 4500),
                s(40 * 60000, 57, false, false, 3600),
                s(50 * 60000, 57, false, false, 2565),
                s(60 * 60000, 57, false, false, 3206),
                s(70 * 60000, 57, false, false, 5344),
                s(80 * 60000, 57, false, false, 6679)
            ), 0, 80 * 60000, false, 0
        )
        assertEquals(4.97f, discharge.totalPercent!!, 0.15f)
        assertNull(discharge.totalMah)
    }

    @Test
    fun resetJumpUpFlatDuplicateStillReadsTwoPercent() {
        // Hole 4: the must-keep counter-reset shape plus one
        // flat duplicate of the last sample (3925 at 78%
        // twice). The duplicate inflated the offset
        // majority from 2 to 3, the 2% rule then blocked
        // the override, the median 5063 reference stood and
        // Used read 2.481% instead of 2.0% (mAh null).
        val reset = Logic.periodStats(
            listOf(
                s(0, 80, false, true, 6000),
                s(hour, 79, false, true, 4000),
                s(2 * hour, 78, false, true, 3925),
                s(3 * hour, 78, false, true, 3925)
            ), 0, 3 * hour, false, 0
        )
        assertEquals(2f, reset.totalPercent!!, 0.15f)
        assertNull(reset.totalMah)

        // Jump-up mirror plus one flat duplicate (5825 at
        // 52% twice): median 11201 stood, read 1.670%
        // instead of 2.0% (mAh null) on 0.4.20.
        val jumpUp = Logic.periodStats(
            listOf(
                s(0, 50, true, true, 3750),
                s(hour, 51, true, true, 5750),
                s(2 * hour, 52, true, false, 5825),
                s(3 * hour, 52, true, false, 5825)
            ), 0, 3 * hour, true, 0
        )
        assertEquals(2f, jumpUp.totalPercent!!, 0.15f)
        assertNull(jumpUp.totalMah)
    }
}
