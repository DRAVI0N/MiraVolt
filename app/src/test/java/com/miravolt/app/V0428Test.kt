package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * v0.4.28 Chowkidar round-12 FAIL fix probes. Each hole test
 * failed on the 0.4.27 logic first. Design capacity 0 =
 * unknown. Sane battery is 7500 mAh throughout: sane direct
 * gain 1500 mAh for +20%.
 *
 * Round 12: (1) a prior/later sample derived 6-7% off a
 * cluster sat outside its exact tight group, so the
 * retained-territory cap never saw its peak/trough and a
 * recovery/undone run won; (2) the same at the 15% relevant
 * boundary in clean tie (prior/later 12500 against a 15000
 * target) and override (8790 against a 7500 majority);
 * (3) a genuine run split by an interleave, then a partial
 * dip and recovery, was destroyed by the later trough,
 * while the same shape in one block stood.
 */
class V0428Test {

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
    fun nearClusterPriorLaterOutsideTightDoesNotWinTie() {
        val t0 = 1_000_000L
        // Prior near sample: 7300 at 52% derives 14038,
        // 6.4% below the 15000 cluster — outside its exact
        // tight group, so the recovery 50% -> 52% read as
        // new territory and won the tie (glitch 3000).
        // Assigned to the nearer cluster it caps the
        // recovery: honestly null both. 7420 is the
        // counter just outside tight-group membership
        // (7430 would join the tight group); relevant
        // assignment must not flip at that boundary.
        for (priorMah in listOf(7300, 7420)) {
            val prior = listOf(
                s(t0, 52, true, true, priorMah),
                s(t0 + 10 * 60000, 60, true, false, 4500),
                s(t0 + 20 * 60000, 50, true, true, 7500),
                s(t0 + 30 * 60000, 51, true, true, 7650),
                s(t0 + 40 * 60000, 52, true, true, 7800),
                s(t0 + 50 * 60000, 60, true, false, 4500),
                s(t0 + 60 * 60000, 60, true, false, 4500)
            )
            assertNull(gain(prior, 50, 70, 1500f))
            assertNull(gain(prior, 50, 70, 3000f))
        }

        // Later near undo: run 50% -> 52%, a sane sample
        // splits the block, then 7019 at 50% derives
        // 14038 and undoes the run. Outside the tight
        // group the undo was invisible (glitch 3000).
        val later = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 52, true, true, 7800),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 50, true, true, 7019),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(later, 50, 70, 1500f))
        assertNull(gain(later, 50, 70, 3000f))
    }

    @Test
    fun nearClusterLowAndSegmentVariants() {
        val t0 = 1_000_000L
        // Low prior near: 2430 at 52% derives 4673, 6.5%
        // below the 5000 cluster. The low recovery
        // 50% -> 52% won the tie (low 1000) because the
        // prior peak was outside the exact tight group.
        val lowPrior = listOf(
            s(t0, 52, true, true, 2430),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 50, true, true, 2500),
            s(t0 + 30 * 60000, 51, true, true, 2550),
            s(t0 + 40 * 60000, 52, true, true, 2600),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(lowPrior, 50, 70, 1500f))
        assertNull(gain(lowPrior, 50, 70, 1000f))

        // segmentSlopesTo near prior: genuine low 1%
        // (2500 at 50% -> 2550 at 51%), a near sample
        // 4270 at 61% derives 7000 (6.7% below the 7500
        // cluster), then the high cluster's stuck segment
        // 59% -> 60% slopes to 5000. Outside the tight
        // group the prior 61% peak was invisible, the
        // stuck segment blocked the genuine low (sane
        // 1500 accepted, low 1000 null). Assigned to the
        // high cluster it caps the segment: low stands.
        val segment = listOf(
            s(t0, 50, true, true, 2500),
            s(t0 + 10 * 60000, 51, true, true, 2550),
            s(t0 + 20 * 60000, 61, true, false, 4270),
            s(t0 + 30 * 60000, 59, true, false, 4400),
            s(t0 + 40 * 60000, 60, true, false, 4500),
            s(t0 + 50 * 60000, 51, true, true, 2550),
            s(t0 + 60 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(segment, 50, 70, 1500f))
        assertEquals(1000f, gain(segment, 50, 70, 1000f)!!, 1f)
    }

    @Test
    fun nearClusterDischargePriorIsNotFourPercent600() {
        // Discharge mirror: prior 6738 at 48% derives
        // 14037, outside the 15000 tight group, then the
        // glitch cluster discharges 52% -> 48% (600 mAh
        // over 4%) against sane flat repeats. The prior
        // position was invisible: Used read 4.0% (600).
        // Assigned to the nearer cluster the recovery
        // reaches no new territory: mAh honestly null.
        val samples = mutableListOf(
            s(0, 48, false, false, 6738),
            s(10 * 60000, 48, false, false, 3600),
            s(20 * 60000, 52, false, false, 7800),
            s(30 * 60000, 51, false, false, 7650),
            s(40 * 60000, 50, false, false, 7500),
            s(50 * 60000, 49, false, false, 7350),
            s(60 * 60000, 48, false, false, 7200)
        )
        for (i in 7..10)
            samples += s(i * 10L * 60000, 48, false, false, 3600)
        val discharge = Logic.periodStats(
            samples, 0, 110 * 60000, false, 0
        )
        assertEquals(4f, discharge.totalPercent!!, 0.15f)
        assertNull(discharge.totalMah)
    }

    @Test
    fun fifteenBoundaryCleanTieAndOverride() {
        val t0 = 1_000_000L
        // Clean tie, prior 12500: 6500 at 52% derives
        // 12500, more than 15% below the 15000 target, so
        // the relevant set excluded it and the recovery
        // 50% -> 52% won (glitch 3000). It is far nearer
        // 15000 than 7500: assigned, it caps the recovery.
        val prior = listOf(
            s(t0, 52, true, true, 6500),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 50, true, true, 7500),
            s(t0 + 30 * 60000, 51, true, true, 7650),
            s(t0 + 40 * 60000, 52, true, true, 7800),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 60, true, false, 4500),
            s(t0 + 70 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(prior, 50, 70, 1500f))
        assertNull(gain(prior, 50, 70, 3000f))

        // Clean tie, later 12500: run 50% -> 52%, split,
        // then 6250 at 50% derives 12500 and undoes it.
        // Outside the 15% relevant set the undo was
        // invisible (glitch 3000).
        val later = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 52, true, true, 7800),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 50, true, true, 6250),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 60, true, false, 4500),
            s(t0 + 70 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(later, 50, 70, 1500f))
        assertNull(gain(later, 50, 70, 3000f))

        // Override 8790: majority peak 5362 at 61%
        // derives 8790, more than 15% above the 7500
        // majority, so the majority recovery 60% -> 62%
        // read as 2% of new territory and met the
        // override requirement (glitch 1000). Nearer the
        // majority than the 5000 candidate, assigned it
        // caps the recovery at 1%: majority stands.
        val override = listOf(
            s(t0, 60, true, false, 4500),
            s(t0 + 10 * 60000, 61, true, false, 5362),
            s(t0 + 20 * 60000, 58, true, false, 4400),
            s(t0 + 30 * 60000, 59, true, true, 2950),
            s(t0 + 40 * 60000, 60, true, false, 4500),
            s(t0 + 50 * 60000, 61, true, false, 4550),
            s(t0 + 60 * 60000, 62, true, false, 4600)
        )
        assertEquals(1500f, gain(override, 60, 80, 1500f)!!, 1f)
        assertNull(gain(override, 60, 80, 1000f))
    }

    @Test
    fun splitDipRecoverGenuineStandsFullUndoDoesNot() {
        val t0 = 1_000_000L
        // Genuine high 50% -> 52%, a sane interleave, a
        // partial dip to 51% and recovery to 52%. The
        // later trough destroyed the span (null both),
        // while the same dip+recover in one block stood.
        // Retained territory is credited when the dip
        // never reaches the run start and the level
        // recovers to the run end: high wins the tie.
        val dipRecover = mutableListOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 52, true, true, 7800),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 51, true, true, 7650),
            s(t0 + 50 * 60000, 52, true, true, 7800)
        )
        for (i in 6..9)
            dipRecover += s(
                t0 + i * 10L * 60000, 60, true, false, 4500)
        assertNull(gain(dipRecover, 50, 70, 1500f))
        assertEquals(
            3000f, gain(dipRecover, 50, 70, 3000f)!!, 1f)

        // Low mirror: genuine low 50% -> 52%, split,
        // dip to 51%, recover to 52% against sane flat.
        val lowDip = mutableListOf(
            s(t0, 50, true, true, 2500),
            s(t0 + 10 * 60000, 51, true, true, 2550),
            s(t0 + 20 * 60000, 52, true, true, 2600),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 51, true, true, 2550),
            s(t0 + 50 * 60000, 52, true, true, 2600)
        )
        for (i in 6..9)
            lowDip += s(
                t0 + i * 10L * 60000, 60, true, false, 4500)
        assertNull(gain(lowDip, 50, 70, 1500f))
        assertEquals(1000f, gain(lowDip, 50, 70, 1000f)!!, 1f)

        // Override mirror: majority stuck segments
        // 60% -> 62%, witness splits the block, dip to
        // 61% and recovery to 62%. In one block this
        // partial overlap overrides; split it must too.
        val overrideDip = listOf(
            s(t0, 60, true, false, 4500),
            s(t0 + 10 * 60000, 61, true, false, 4550),
            s(t0 + 20 * 60000, 62, true, false, 4600),
            s(t0 + 30 * 60000, 61, true, true, 3050),
            s(t0 + 40 * 60000, 61, true, false, 4550),
            s(t0 + 50 * 60000, 62, true, false, 4600)
        )
        assertNull(gain(overrideDip, 60, 80, 1500f))
        assertEquals(
            1000f, gain(overrideDip, 60, 80, 1000f)!!, 1f)

        // Full undo + recovery, split: 50% -> 52%, split,
        // back to 50%, then 51% -> 52% again. The dip
        // reaches the run start: oscillation, no credit,
        // honestly null both (preserve).
        val fullUndoSplit = mutableListOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 52, true, true, 7800),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 50, true, true, 7500),
            s(t0 + 50 * 60000, 51, true, true, 7650),
            s(t0 + 60 * 60000, 52, true, true, 7800)
        )
        for (i in 7..11)
            fullUndoSplit += s(
                t0 + i * 10L * 60000, 60, true, false, 4500)
        assertNull(gain(fullUndoSplit, 50, 70, 1500f))
        assertNull(gain(fullUndoSplit, 50, 70, 3000f))

        // Full undo + recovery in one block must decide
        // the same way: 50% -> 52% -> 50% -> 52% in one
        // block won the tie on 0.4.27 (glitch 3000).
        val fullUndoBlock = mutableListOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 52, true, true, 7800),
            s(t0 + 30 * 60000, 51, true, true, 7650),
            s(t0 + 40 * 60000, 50, true, true, 7500),
            s(t0 + 50 * 60000, 51, true, true, 7650),
            s(t0 + 60 * 60000, 52, true, true, 7800)
        )
        for (i in 7..13)
            fullUndoBlock += s(
                t0 + i * 10L * 60000, 60, true, false, 4500)
        assertNull(gain(fullUndoBlock, 50, 70, 1500f))
        assertNull(gain(fullUndoBlock, 50, 70, 3000f))

        // Partial dip without recovery stays destroyed:
        // split dip to 51% and flat there (preserve).
        val dipNoRecover = mutableListOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 52, true, true, 7800),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 51, true, true, 7650),
            s(t0 + 50 * 60000, 51, true, true, 7650)
        )
        for (i in 6..9)
            dipNoRecover += s(
                t0 + i * 10L * 60000, 60, true, false, 4500)
        assertNull(gain(dipNoRecover, 50, 70, 1500f))
        assertNull(gain(dipNoRecover, 50, 70, 3000f))
    }

    @Test
    fun genuineNearAndRetainedStillStand() {
        val t0 = 1_000_000L
        // Genuine high slope with a near sample that does
        // not cap it: prior near 7019 at 50% derives
        // 14038 at the run start level, then the run
        // 50% -> 52% reaches new territory and retains
        // it in flat repeats. High still wins.
        val genuineNear = listOf(
            s(t0, 50, true, true, 7019),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 50, true, true, 7500),
            s(t0 + 30 * 60000, 51, true, true, 7650),
            s(t0 + 40 * 60000, 52, true, true, 7800),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(genuineNear, 50, 70, 1500f))
        assertEquals(
            3000f, gain(genuineNear, 50, 70, 3000f)!!, 1f)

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
