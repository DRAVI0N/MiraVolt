package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * v0.4.29 Chowkidar round-13 FAIL fix probes. Each hole test
 * failed on the 0.4.28 logic first. Design capacity 0 =
 * unknown. Sane battery is 7500 mAh throughout: sane direct
 * gain 1500 mAh for +20%.
 *
 * Round 13: nearest-cluster assignment (v0.4.28) flips at
 * the exact geometric midpoint of the competing centres.
 * A prior/later/peak sample derived just on the other side
 * of the midpoint (10200 against 15000/7500, midpoint
 * 10607; 6300 or 5950 against 7500/5000, midpoint 6124)
 * was assigned to the wrong side only, so its peak/trough
 * never capped the recovery/undone run and the glitch won.
 * A sample within the tight 5% tolerance of the midpoint,
 * and tight to neither centre, is honestly ambiguous: it
 * is assigned to both sides and caps both. Outside that
 * band the nearer centre still owns the sample, so a
 * genuine run past a clearly other-side peak still stands.
 */
class V0429Test {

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
    fun midpointBandTiePriorLaterCapsBoth() {
        val t0 = 1_000_000L
        // Prior peak at 52% derived in the midpoint band:
        // 10200 is below the 10607 midpoint (assigned to
        // the sane side only on 0.4.28, recovery won the
        // tie, glitch 3000), 10607 is the midpoint itself
        // and 10900 just above it. All three are within
        // tight 5% of the midpoint and tight to neither
        // centre: ambiguous, assigned to both, honestly
        // null both.
        for (priorMah in listOf(5304, 5516, 5668)) {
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

        // Later undo in the band: run 50% -> 52%, a sane
        // sample splits the block, then 5100 at 50%
        // derives 10200 and undoes the run. Assigned to
        // the sane side only, the undo was invisible
        // (glitch 3000).
        val later = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 52, true, true, 7800),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 50, true, true, 5100),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(later, 50, 70, 1500f))
        assertNull(gain(later, 50, 70, 3000f))

        // Close clusters: 8400 against 7500, midpoint
        // 7937. A prior peak at 52% derived 7900
        // (4108 at 52%) is in the band and tight to
        // neither centre, so it caps the 8400 recovery
        // too instead of flipping to the sane side.
        val closeClusters = listOf(
            s(t0, 52, true, true, 4108),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 50, true, true, 4200),
            s(t0 + 30 * 60000, 51, true, true, 4284),
            s(t0 + 40 * 60000, 52, true, true, 4368),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(closeClusters, 50, 70, 1500f))
        assertNull(gain(closeClusters, 50, 70, 1680f))
    }

    @Test
    fun midpointBandLowAndSegmentVariants() {
        val t0 = 1_000_000L
        // Low prior peak at 52% derived in the band above
        // the 6124 midpoint of 5000/7500: 3276 derives
        // 6300, assigned to the sane side only, so the
        // low recovery 50% -> 52% won the tie (low 1000).
        // 3094 derives 5950, below the midpoint, and
        // 3184 derives 6123 at it: all ambiguous, null.
        for (priorMah in listOf(3276, 3184, 3094)) {
            val lowPrior = listOf(
                s(t0, 52, true, true, priorMah),
                s(t0 + 10 * 60000, 60, true, false, 4500),
                s(t0 + 20 * 60000, 50, true, true, 2500),
                s(t0 + 30 * 60000, 51, true, true, 2550),
                s(t0 + 40 * 60000, 52, true, true, 2600),
                s(t0 + 50 * 60000, 60, true, false, 4500),
                s(t0 + 60 * 60000, 60, true, false, 4500)
            )
            assertNull(gain(lowPrior, 50, 70, 1500f))
            assertNull(gain(lowPrior, 50, 70, 1000f))
        }

        // Low later undo in the band: run 50% -> 52%,
        // split, then 3150 at 50% derives 6300.
        val lowLater = listOf(
            s(t0, 50, true, true, 2500),
            s(t0 + 10 * 60000, 51, true, true, 2550),
            s(t0 + 20 * 60000, 52, true, true, 2600),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 50, true, true, 3150),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(lowLater, 50, 70, 1500f))
        assertNull(gain(lowLater, 50, 70, 1000f))

        // segmentSlopesTo band prior: genuine low 1%
        // (2500 at 50% -> 2550 at 51%), a band sample
        // 3629 at 61% derives 5950 (below the 6124
        // midpoint, assigned to the low side only), then
        // the high cluster's stuck segment 59% -> 60%
        // slopes to 5000. The prior 61% peak was invisible
        // to the high side, so the stuck segment blocked
        // the genuine low (sane 1500 accepted). Assigned
        // to both it caps the segment: low stands.
        val segment = listOf(
            s(t0, 50, true, true, 2500),
            s(t0 + 10 * 60000, 51, true, true, 2550),
            s(t0 + 20 * 60000, 61, true, false, 3629),
            s(t0 + 30 * 60000, 59, true, false, 4400),
            s(t0 + 40 * 60000, 60, true, false, 4500),
            s(t0 + 50 * 60000, 51, true, true, 2550),
            s(t0 + 60 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(segment, 50, 70, 1500f))
        assertEquals(1000f, gain(segment, 50, 70, 1000f)!!, 1f)
    }

    @Test
    fun midpointBandOverridePeakAndDischarge() {
        val t0 = 1_000_000L
        // Override majority peak in the band: 3629 at 61%
        // derives 5950, below the 6124 midpoint of the
        // 7500 majority and 5000 candidate, so it was
        // assigned to the candidate only and the majority
        // recovery 60% -> 62% read as 2% of new territory
        // (glitch 1000). Assigned to both it caps the
        // recovery at 1%: the majority stands.
        val override = listOf(
            s(t0, 60, true, false, 4500),
            s(t0 + 10 * 60000, 61, true, false, 3629),
            s(t0 + 20 * 60000, 58, true, false, 4400),
            s(t0 + 30 * 60000, 59, true, true, 2950),
            s(t0 + 40 * 60000, 60, true, false, 4500),
            s(t0 + 50 * 60000, 61, true, false, 4550),
            s(t0 + 60 * 60000, 62, true, false, 4600)
        )
        assertEquals(1500f, gain(override, 60, 80, 1500f)!!, 1f)
        assertNull(gain(override, 60, 80, 1000f))

        // Discharge mirror: prior 4896 at 48% derives
        // 10200, in the band below the 10607 midpoint,
        // then the glitch cluster discharges 52% -> 48%
        // against sane flat repeats. Assigned to the
        // sane side only the prior position was invisible
        // and Used read 4.0% (600 mAh). Assigned to both
        // the recovery reaches no new territory: mAh
        // honestly null.
        val samples = mutableListOf(
            s(0, 48, false, false, 4896),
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
    fun midpointBandCleanTiePriorLater() {
        val t0 = 1_000_000L
        // Clean tie, prior in the band: 5304 at 52%
        // derives 10200, below the midpoint, assigned to
        // the opposing sane cluster only, so the recovery
        // 50% -> 52% won (glitch 3000). Assigned to both
        // it caps the recovery: honestly null.
        val prior = listOf(
            s(t0, 52, true, true, 5304),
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

        // Clean tie, later undo in the band: run
        // 50% -> 52%, split, then 5100 at 50% derives
        // 10200 and undoes it, invisible on 0.4.28.
        val later = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 52, true, true, 7800),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 50, true, true, 5100),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 60, true, false, 4500),
            s(t0 + 70 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(later, 50, 70, 1500f))
        assertNull(gain(later, 50, 70, 3000f))
    }

    @Test
    fun midpointBandDipRecoverAndFullUndo() {
        val t0 = 1_000_000L
        // Genuine dip+recover where the recovery sample
        // is in the band: high 50% -> 52%, sane split,
        // dip to 51%, recovery to 52% derived 10200
        // (5304 at 52%). Assigned to the sane side only,
        // the later trough at 51% destroyed the retained
        // territory (null both). Assigned to both, the
        // level recovers to the run end and the genuine
        // high slope stands.
        val dipRecover = mutableListOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 52, true, true, 7800),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 51, true, true, 7650),
            s(t0 + 50 * 60000, 52, true, true, 5304)
        )
        for (i in 6..8)
            dipRecover += s(
                t0 + i * 10L * 60000, 60, true, false, 4500)
        assertNull(gain(dipRecover, 50, 70, 1500f))
        assertEquals(
            3000f, gain(dipRecover, 50, 70, 3000f)!!, 1f)

        // Dip sample itself in the band (5202 at 51%
        // derives 10200), recovery to 52% in the high
        // cluster: partial dip, never reaches the run
        // start, recovers — genuine, stands (preserve).
        val dipBand = mutableListOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 52, true, true, 7800),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 51, true, true, 5202),
            s(t0 + 50 * 60000, 52, true, true, 7800)
        )
        for (i in 6..8)
            dipBand += s(
                t0 + i * 10L * 60000, 60, true, false, 4500)
        assertNull(gain(dipBand, 50, 70, 1500f))
        assertEquals(3000f, gain(dipBand, 50, 70, 3000f)!!, 1f)

        // Full undo in the band, split: 50% -> 52%,
        // split, back to 50% derived 10200, then
        // 51% -> 52% again. The undo trough was assigned
        // to the sane side only, so the dip read as
        // partial and the oscillation won (glitch 3000).
        // Assigned to both the dip reaches the run start:
        // full undo, no credit, honestly null both.
        val fullUndoSplit = mutableListOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 52, true, true, 7800),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 50, true, true, 5100),
            s(t0 + 50 * 60000, 51, true, true, 7650),
            s(t0 + 60 * 60000, 52, true, true, 7800)
        )
        for (i in 7..11)
            fullUndoSplit += s(
                t0 + i * 10L * 60000, 60, true, false, 4500)
        assertNull(gain(fullUndoSplit, 50, 70, 1500f))
        assertNull(gain(fullUndoSplit, 50, 70, 3000f))

        // Full undo in the band inside one block:
        // 50% -> 52% -> 51% -> 50% (derived 10200)
        // -> 51% -> 52% won the tie on 0.4.28.
        val fullUndoBlock = mutableListOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 52, true, true, 7800),
            s(t0 + 30 * 60000, 51, true, true, 7650),
            s(t0 + 40 * 60000, 50, true, true, 5100),
            s(t0 + 50 * 60000, 51, true, true, 7650),
            s(t0 + 60 * 60000, 52, true, true, 7800)
        )
        for (i in 7..12)
            fullUndoBlock += s(
                t0 + i * 10L * 60000, 60, true, false, 4500)
        assertNull(gain(fullUndoBlock, 50, 70, 1500f))
        assertNull(gain(fullUndoBlock, 50, 70, 3000f))
    }

    @Test
    fun genuineOutsideBandAndNearClusterStillStand() {
        val t0 = 1_000_000L
        // Outside the band on the sane side: prior peak
        // at 52% derived 9500 (4940 at 52%) is clearly
        // nearer the sane centre, so it does not cap the
        // genuine high run. The band is tight 5% of the
        // midpoint, not the whole space between clusters.
        val outsideBand = listOf(
            s(t0, 52, true, true, 4940),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 50, true, true, 7500),
            s(t0 + 30 * 60000, 51, true, true, 7650),
            s(t0 + 40 * 60000, 52, true, true, 7800),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(outsideBand, 50, 70, 1500f))
        assertEquals(
            3000f, gain(outsideBand, 50, 70, 3000f)!!, 1f)

        // Just outside the band below the midpoint:
        // prior peak derived 10000 (5200 at 52%) is more
        // than tight 5% from the 10607 midpoint, clearly
        // the sane side's sample, genuine high stands.
        // Just outside above it, derived 11250
        // (5850 at 52%) is clearly the high side's and
        // caps the recovery: null both. The band width
        // is the tight tolerance, no wider.
        val justOutsideBelow = listOf(
            s(t0, 52, true, true, 5200),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 50, true, true, 7500),
            s(t0 + 30 * 60000, 51, true, true, 7650),
            s(t0 + 40 * 60000, 52, true, true, 7800),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(justOutsideBelow, 50, 70, 1500f))
        assertEquals(
            3000f, gain(justOutsideBelow, 50, 70, 3000f)!!, 1f)
        val justOutsideAbove = listOf(
            s(t0, 52, true, true, 5850),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 50, true, true, 7500),
            s(t0 + 30 * 60000, 51, true, true, 7650),
            s(t0 + 40 * 60000, 52, true, true, 7800),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(justOutsideAbove, 50, 70, 1500f))
        assertNull(gain(justOutsideAbove, 50, 70, 3000f))

        // Low mirror outside the band: prior peak at 52%
        // derived 7000 (3640 at 52%) is clearly nearer
        // the sane centre than the 5000 cluster, so the
        // genuine low run still stands.
        val lowOutside = listOf(
            s(t0, 52, true, true, 3640),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 50, true, true, 2500),
            s(t0 + 30 * 60000, 51, true, true, 2550),
            s(t0 + 40 * 60000, 52, true, true, 2600),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(lowOutside, 50, 70, 1500f))
        assertEquals(1000f, gain(lowOutside, 50, 70, 1000f)!!, 1f)

        // Preserve v0.4.28 genuine 14038: prior near
        // sample at the run start level, run reaches new
        // territory and retains it. High still wins.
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

        // Preserve v0.4.28 clean-tie 12500 prior: nearer
        // the 15000 target, caps the recovery, null both.
        val clean12500 = listOf(
            s(t0, 52, true, true, 6500),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 50, true, true, 7500),
            s(t0 + 30 * 60000, 51, true, true, 7650),
            s(t0 + 40 * 60000, 52, true, true, 7800),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 60, true, false, 4500),
            s(t0 + 70 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(clean12500, 50, 70, 1500f))
        assertNull(gain(clean12500, 50, 70, 3000f))

        // Preserve v0.4.28 override 8790 majority peak:
        // caps the majority recovery, majority stands.
        val override8790 = listOf(
            s(t0, 60, true, false, 4500),
            s(t0 + 10 * 60000, 61, true, false, 5362),
            s(t0 + 20 * 60000, 58, true, false, 4400),
            s(t0 + 30 * 60000, 59, true, true, 2950),
            s(t0 + 40 * 60000, 60, true, false, 4500),
            s(t0 + 50 * 60000, 61, true, false, 4550),
            s(t0 + 60 * 60000, 62, true, false, 4600)
        )
        assertEquals(
            1500f, gain(override8790, 60, 80, 1500f)!!, 1f)
        assertNull(gain(override8790, 60, 80, 1000f))
    }
}
