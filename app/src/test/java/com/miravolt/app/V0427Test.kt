package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * v0.4.27 Chowkidar round-11 FAIL fix probes. Each hole test
 * failed on the 0.4.26 logic first. Design capacity 0 =
 * unknown. Sane battery is 7500 mAh throughout: sane direct
 * gain 1500 mAh for +20%.
 *
 * Round 11: the v0.4.26 block rules judged a slope run only
 * inside its own contiguous block of relevant samples, so an
 * interleaved sample from the other cluster split the block
 * and hid the relevant samples before the run (prior drift /
 * trough) or after it (undo). A recovery run then read as
 * genuine new slope evidence.
 */
class V0427Test {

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
    fun interleavedTroughRecoveryDoesNotWinTie() {
        val t0 = 1_000_000L
        // Tie, high side: glitch cluster derived 15000 sits
        // at 52%, one sane 4500 at 60% splits the block, then
        // the glitch cluster recovers 50% -> 51% -> 52% in
        // its own block (span 2, block net +2) against sane
        // flat repeats. The recovery only returns to the
        // level the cluster already had before the split:
        // honestly null both, not glitch 3000.
        val trough = listOf(
            s(t0, 52, true, true, 7800),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 50, true, true, 7500),
            s(t0 + 30 * 60000, 51, true, true, 7650),
            s(t0 + 40 * 60000, 52, true, true, 7800),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 60, true, false, 4500),
            s(t0 + 70 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(trough, 50, 70, 1500f))
        assertNull(gain(trough, 50, 70, 3000f))

        // Prior-drift variant: glitch drifts 50% -> 51% ->
        // 48%, a sane sample splits the block, then it
        // recovers 49% -> 50% (span 2 in its own block).
        // Prior relevant peak 51% means the recovery reaches
        // no new territory: null both.
        val drift = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 48, true, true, 7200),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 49, true, true, 7350),
            s(t0 + 50 * 60000, 50, true, true, 7500),
            s(t0 + 60 * 60000, 60, true, false, 4500),
            s(t0 + 70 * 60000, 60, true, false, 4500),
            s(t0 + 80 * 60000, 60, true, false, 4500),
            s(t0 + 90 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(drift, 50, 70, 1500f))
        assertNull(gain(drift, 50, 70, 3000f))
    }

    @Test
    fun interleavedLowRecoveryDoesNotWinTie() {
        val t0 = 1_000_000L
        // Tie, low side: low glitch cluster derived 5000
        // sits at 52%, a sane sample splits the block, then
        // it recovers 50% -> 51% -> 52% in its own block
        // against sane flat repeats. No new territory past
        // the prior 52%: honestly null both, not low 1000.
        val trough = listOf(
            s(t0, 52, true, true, 2600),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 50, true, true, 2500),
            s(t0 + 30 * 60000, 51, true, true, 2550),
            s(t0 + 40 * 60000, 52, true, true, 2600),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 60, true, false, 4500),
            s(t0 + 70 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(trough, 50, 70, 1500f))
        assertNull(gain(trough, 50, 70, 1000f))

        // Low drift ending net +1, split: low cluster
        // drifts 50% -> 51% -> 49%, a sane sample splits
        // the block, then 50% -> 51% reads as a decisive
        // genuine 1% low slope in its own block. Prior
        // relevant peak is already 51%: null both.
        val drift = listOf(
            s(t0, 50, true, true, 2500),
            s(t0 + 10 * 60000, 51, true, true, 2550),
            s(t0 + 20 * 60000, 49, true, true, 2450),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 50, true, true, 2500),
            s(t0 + 50 * 60000, 51, true, true, 2550),
            s(t0 + 60 * 60000, 60, true, false, 4500),
            s(t0 + 70 * 60000, 60, true, false, 4500),
            s(t0 + 80 * 60000, 60, true, false, 4500),
            s(t0 + 90 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(drift, 50, 70, 1500f))
        assertNull(gain(drift, 50, 70, 1000f))
    }

    @Test
    fun splitMajorityRecoveryDoesNotOverride() {
        val t0 = 1_000_000L
        // Override: stuck witness 2950 at 59% (derived
        // 5000), majority derived ~7500 drifts 60% -> 61%
        // -> 58%, the witness splits the majority block,
        // then the majority recovers 58% -> 59% -> 60% in
        // its own block. That recovery span 2 met the
        // override's 2% majority-slope requirement and
        // flipped the majority (sane 1500 null, glitch
        // 1000 accepted). Prior majority peak 61% and the
        // later trough 58% leave no retained new
        // territory: the majority stands.
        val override = listOf(
            s(t0, 60, true, false, 4500),
            s(t0 + 10 * 60000, 61, true, false, 4550),
            s(t0 + 20 * 60000, 58, true, false, 4400),
            s(t0 + 30 * 60000, 59, true, true, 2950),
            s(t0 + 40 * 60000, 58, true, false, 4400),
            s(t0 + 50 * 60000, 59, true, false, 4450),
            s(t0 + 60 * 60000, 60, true, false, 4500)
        )
        assertEquals(1500f, gain(override, 60, 80, 1500f)!!, 1f)
        assertNull(gain(override, 60, 80, 1000f))
    }

    @Test
    fun splitStuckDriftDoesNotBlockGenuineLow() {
        val t0 = 1_000_000L
        // segmentSlopesTo: low cluster derived 5000 has a
        // genuine monotonic 1% slope (2500 at 50% -> 2550
        // at 51%, then flat repeats split by the high
        // cluster). The high cluster's stuck segments slope
        // to 5000 only by drifting 60% -> 61%, then (split
        // by a low repeat) 59% -> 60%. Each stuck segment
        // sat in its own block with net +1 and blocked the
        // genuine low 1% (sane-looking 1500 accepted, low
        // 1000 null). The later trough 59% undoes the
        // first segment and the prior peak 61% caps the
        // second: the genuine low reference stands.
        val samples = listOf(
            s(t0, 50, true, true, 2500),
            s(t0 + 10 * 60000, 51, true, true, 2550),
            s(t0 + 20 * 60000, 60, true, false, 4500),
            s(t0 + 30 * 60000, 61, true, false, 4550),
            s(t0 + 40 * 60000, 51, true, true, 2550),
            s(t0 + 50 * 60000, 59, true, false, 4400),
            s(t0 + 60 * 60000, 60, true, false, 4500),
            s(t0 + 70 * 60000, 51, true, true, 2550)
        )
        assertNull(gain(samples, 50, 70, 1500f))
        assertEquals(1000f, gain(samples, 50, 70, 1000f)!!, 1f)
    }

    @Test
    fun splitAfterUndoDoesNotWinTie() {
        val t0 = 1_000_000L
        // After-undo split, full: glitch cluster derived
        // 15000 runs 50% -> 51% -> 52%, a sane sample
        // splits the block, then the cluster undoes
        // 51% -> 50% in another block. The run block alone
        // netted +2 and won the tie (glitch 3000 accepted).
        // The later undo leaves no retained territory:
        // honestly null both.
        val fullUndo = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 52, true, true, 7800),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 51, true, true, 7650),
            s(t0 + 50 * 60000, 50, true, true, 7500),
            s(t0 + 60 * 60000, 60, true, false, 4500),
            s(t0 + 70 * 60000, 60, true, false, 4500),
            s(t0 + 80 * 60000, 60, true, false, 4500),
            s(t0 + 90 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(fullUndo, 50, 70, 1500f))
        assertNull(gain(fullUndo, 50, 70, 3000f))

        // Partial undo split: run 50% -> 52%, split, then
        // back to 51%. Retained territory 1 is below the
        // span 2, so it is not a genuine decisive slope:
        // null both.
        val partialUndo = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 52, true, true, 7800),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 51, true, true, 7650),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 60, true, false, 4500),
            s(t0 + 70 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(partialUndo, 50, 70, 1500f))
        assertNull(gain(partialUndo, 50, 70, 3000f))

        // Low decisive-1% after-undo split: low cluster
        // 50% -> 51%, split, then back to 50%. The 1%
        // slope is fully undone in another block: null
        // both, not low 1000.
        val lowUndo = listOf(
            s(t0, 50, true, true, 2500),
            s(t0 + 10 * 60000, 51, true, true, 2550),
            s(t0 + 20 * 60000, 60, true, false, 4500),
            s(t0 + 30 * 60000, 50, true, true, 2500),
            s(t0 + 40 * 60000, 60, true, false, 4500),
            s(t0 + 50 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(lowUndo, 50, 70, 1500f))
        assertNull(gain(lowUndo, 50, 70, 1000f))
    }

    @Test
    fun dischargeSplitRecoveryIsNotFourPercent600() {
        // Discharge mirror: glitch cluster derived 15000
        // at 48%, a sane 3600 at 48% (derived 7500) splits
        // the block, then the glitch cluster discharges
        // 52% -> 51% -> 50% -> 49% -> 48% (600 mAh over
        // 4%) in its own block against sane flat repeats.
        // The recovery only returns to the prior relevant
        // position, so Used must not read 4.0% (600 mAh)
        // against the 15000 reference: level % stands and
        // mAh is honestly null.
        val samples = listOf(
            s(0, 48, false, false, 7200),
            s(10 * 60000, 48, false, false, 3600),
            s(20 * 60000, 52, false, false, 7800),
            s(30 * 60000, 51, false, false, 7650),
            s(40 * 60000, 50, false, false, 7500),
            s(50 * 60000, 49, false, false, 7350),
            s(60 * 60000, 48, false, false, 7200),
            s(70 * 60000, 48, false, false, 3600),
            s(80 * 60000, 48, false, false, 3600),
            s(90 * 60000, 48, false, false, 3600),
            s(100 * 60000, 48, false, false, 3600),
            s(110 * 60000, 48, false, false, 3600)
        )
        val discharge = Logic.periodStats(
            samples, 0, 110 * 60000, false, 0
        )
        assertEquals(4f, discharge.totalPercent!!, 0.15f)
        assertNull(discharge.totalMah)
    }

    @Test
    fun genuineRetainedTerritoryStillStands() {
        val t0 = 1_000_000L
        // Genuine monotonic 2% on the high side, then flat
        // repeats in another block after a sane interleave:
        // new territory is retained, so the high cluster
        // still wins the tie.
        val genuineHigh = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 52, true, true, 7800),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 52, true, true, 7800),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 60, true, false, 4500),
            s(t0 + 70 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(genuineHigh, 50, 70, 1500f))
        assertEquals(
            3000f, gain(genuineHigh, 50, 70, 3000f)!!, 1f)

        // Genuine monotonic 1% on the low side with flat
        // repeats in another block still overturns the
        // arbitrary upper median.
        val genuineLow = listOf(
            s(t0, 50, true, true, 2500),
            s(t0 + 10 * 60000, 51, true, true, 2550),
            s(t0 + 20 * 60000, 60, true, false, 4500),
            s(t0 + 30 * 60000, 51, true, true, 2550),
            s(t0 + 40 * 60000, 60, true, false, 4500),
            s(t0 + 50 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(genuineLow, 50, 70, 1500f))
        assertEquals(
            1000f, gain(genuineLow, 50, 70, 1000f)!!, 1f)

        // Genuine majority slope 2% for the override, with
        // an earlier majority sample below the run: stuck
        // witness 2950 at 59%, majority 4350 at 58% before
        // it, then majority stuck segments 60% -> 61% ->
        // 62% slope to 5000 over retained new territory.
        // The override still stands.
        val genuineOverride = listOf(
            s(t0, 58, true, false, 4350),
            s(t0 + 10 * 60000, 59, true, true, 2950),
            s(t0 + 20 * 60000, 60, true, false, 4500),
            s(t0 + 30 * 60000, 61, true, false, 4550),
            s(t0 + 40 * 60000, 62, true, false, 4600)
        )
        assertNull(gain(genuineOverride, 60, 80, 1500f))
        assertEquals(
            1000f, gain(genuineOverride, 60, 80, 1000f)!!, 1f)

        // Counter reset net 1% segment still overrides a
        // majority of 2 (discharge).
        val hour = 3600000L
        val reset = Logic.periodStats(
            listOf(
                s(0, 79, false, true, 5925),
                s(hour, 79, false, true, 4000),
                s(2 * hour, 78, false, true, 3925),
                s(3 * hour, 78, false, true, 3925)
            ), 0, 3 * hour, false, 0
        )
        assertEquals(1f, reset.totalPercent!!, 0.15f)
        assertEquals(75f, reset.totalMah!!, 1f)
    }
}
