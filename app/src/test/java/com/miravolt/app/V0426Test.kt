package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * v0.4.26 Chowkidar round-10 FAIL fix probes. Each hole test
 * failed on the 0.4.25 logic first. Design capacity 0 =
 * unknown. Sane battery is 7500 mAh throughout: sane direct
 * gain 1500 mAh for +20%.
 */
class V0426Test {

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
    fun distantOrInterleavedSameClusterDoesNotInflateNetCap() {
        val t0 = 1_000_000L
        // Hole 1 tie: glitch cluster derived 15000 drifts
        // 7500 at 50% -> 7650 at 51% -> 7200 at 48% ->
        // 7350 at 49% -> 7500 at 50% (recovery run span 2,
        // block net 0), sane 4500 at 60% flat, then a
        // distant same-cluster 7800 at 52%. The net cap
        // over ALL glitch samples read 52 - 50 = 2 and
        // picked the glitch cluster. The run's own block
        // nets to zero: honestly null both.
        val tie = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 48, true, true, 7200),
            s(t0 + 30 * 60000, 49, true, true, 7350),
            s(t0 + 40 * 60000, 50, true, true, 7500)
        ) + (5 until 11).map { i ->
            s(t0 + i * 10 * 60000, 60, true, false, 4500)
        } + listOf(s(t0 + 110 * 60000, 52, true, true, 7800))
        assertNull(gain(tie, 50, 70, 1500f))
        assertNull(gain(tie, 50, 70, 3000f))

        // Interleaved variant: glitch drift samples
        // interleaved with sane flat repeats, distant
        // 7800 at 52% at the end. No contiguous glitch
        // block nets anything: null both.
        val interleaved = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 51, true, true, 7650),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 48, true, true, 7200),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 49, true, true, 7350),
            s(t0 + 70 * 60000, 60, true, false, 4500),
            s(t0 + 80 * 60000, 50, true, true, 7500),
            s(t0 + 90 * 60000, 60, true, false, 4500),
            s(t0 + 100 * 60000, 60, true, false, 4500),
            s(t0 + 110 * 60000, 52, true, true, 7800)
        )
        assertNull(gain(interleaved, 50, 70, 1500f))
        assertNull(gain(interleaved, 50, 70, 3000f))

        // Hole 1 override: earlier majority sample
        // 4350 at 58%, stuck witness 2950 at 59%
        // (derived 5000), then majority drifting
        // 4500 at 60% -> 4550 at 61% -> 4400 at 58% ->
        // 4450 at 59% -> 4500 at 60% (stuck recovery run
        // span 2, its block net 0). Net over all majority
        // samples read 60 - 58 = 2 and flipped the
        // majority. Majority stands: sane counts.
        val override = listOf(
            s(t0, 58, true, false, 4350),
            s(t0 + 10 * 60000, 59, true, true, 2950),
            s(t0 + 20 * 60000, 60, true, false, 4500),
            s(t0 + 30 * 60000, 61, true, false, 4550),
            s(t0 + 40 * 60000, 58, true, false, 4400),
            s(t0 + 50 * 60000, 59, true, false, 4450),
            s(t0 + 60 * 60000, 60, true, false, 4500)
        )
        assertEquals(1500f, gain(override, 60, 80, 1500f)!!, 1f)
        assertNull(gain(override, 60, 80, 1000f))

        // Discharge mirror of the tie: glitch drifts
        // 7800 at 52% -> 7650 at 51% -> 7950 at 53% ->
        // 7800 at 52% -> 7650 at 51% against sane flat,
        // then distant 7500 at 50%. Used is the level
        // drops with mAh null, not against 15000.
        val discharge = Logic.periodStats(
            listOf(
                s(0, 52, false, false, 7800),
                s(10 * 60000, 51, false, false, 7650),
                s(20 * 60000, 53, false, false, 7950),
                s(30 * 60000, 52, false, false, 7800),
                s(40 * 60000, 51, false, false, 7650),
                s(50 * 60000, 60, false, false, 4500),
                s(60 * 60000, 60, false, false, 4500),
                s(70 * 60000, 60, false, false, 4500),
                s(80 * 60000, 60, false, false, 4500),
                s(90 * 60000, 60, false, false, 4500),
                s(100 * 60000, 60, false, false, 4500),
                s(110 * 60000, 50, false, false, 7500)
            ), 0, 110 * 60000, false, 0
        )
        assertNull(discharge.totalMah)
    }

    @Test
    fun runAcrossGapOrInterleaveIsNotContiguousSpan() {
        val t0 = 1_000_000L
        // Hole 2 tie: glitch segments over noncontiguous
        // intervals {50, 53} (7500 at 50% -> 7650 at 51%,
        // sane flat repeats, 7950 at 53% -> 8100 at 54%)
        // read as one run of span 2 and picked the glitch
        // cluster. Adjacent segments with contiguous
        // intervals only: span 1 on the high side is
        // honestly null both.
        val tie = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 60, true, false, 4500),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 60, true, false, 4500),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 53, true, true, 7950),
            s(t0 + 70 * 60000, 54, true, true, 8100)
        )
        assertNull(gain(tie, 50, 70, 1500f))
        assertNull(gain(tie, 50, 70, 3000f))

        // Gap without interleave: glitch block jumps
        // 51% -> 53% on a non-agreeing segment, then
        // 53% -> 54%. Intervals {50, 53} still do not
        // form a contiguous run: null both.
        val gap = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 53, true, true, 7900),
            s(t0 + 30 * 60000, 54, true, true, 8050),
            s(t0 + 40 * 60000, 60, true, false, 4500),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 60, true, false, 4500),
            s(t0 + 70 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(gap, 50, 70, 1500f))
        assertNull(gain(gap, 50, 70, 3000f))

        // Hole 2 override: stuck witness 3000 at 60%,
        // majority stuck segments over intervals
        // {60, 63} (4500 at 60% -> 4550 at 61%, jump to
        // 4725 at 63% -> 4775 at 64%) read as the 2%
        // majority slope and flipped it. Majority stands.
        val override = listOf(
            s(t0, 60, true, true, 3000),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 61, true, false, 4550),
            s(t0 + 30 * 60000, 63, true, false, 4725),
            s(t0 + 40 * 60000, 64, true, false, 4775)
        )
        assertEquals(1500f, gain(override, 60, 80, 1500f)!!, 1f)
        assertNull(gain(override, 60, 80, 1000f))

        // Interleaved override segments: majority stuck
        // segment, witness-side sample, majority stuck
        // segment over the next interval. Segments that
        // are not adjacent in one block are not one run.
        val interleaved = listOf(
            s(t0, 60, true, true, 3000),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 61, true, false, 4550),
            s(t0 + 30 * 60000, 61, true, true, 3050),
            s(t0 + 40 * 60000, 61, true, false, 4575),
            s(t0 + 50 * 60000, 62, true, false, 4625)
        )
        assertEquals(
            1500f, gain(interleaved, 60, 80, 1500f)!!, 1f)
        assertNull(gain(interleaved, 60, 80, 1000f))
    }

    @Test
    fun driftNetOneIsNotGenuineOne() {
        val t0 = 1_000_000L
        // Hole 3 low side: low glitch cluster derived
        // 5000 drifts 2500 at 50% -> 2550 at 51% ->
        // 2450 at 49% -> 2500 at 50% -> 2550 at 51%
        // against sane 4500 at 60% flat. Recovery run
        // span 2 capped by net +1 read as the decisive
        // genuine 1% low slope and picked 5000. A run
        // whose net is below its span counts for
        // nothing: honestly null both.
        val lowDrift = listOf(
            s(t0, 50, true, true, 2500),
            s(t0 + 10 * 60000, 51, true, true, 2550),
            s(t0 + 20 * 60000, 49, true, true, 2450),
            s(t0 + 30 * 60000, 50, true, true, 2500),
            s(t0 + 40 * 60000, 51, true, true, 2550)
        ) + (5 until 10).map { i ->
            s(t0 + i * 10 * 60000, 60, true, false, 4500)
        }
        assertNull(gain(lowDrift, 50, 70, 1500f))
        assertNull(gain(lowDrift, 50, 70, 1000f))

        // Hole 3 segmentSlopesTo: low cluster has a
        // genuine monotonic 1% slope (2500 at 50% ->
        // 2550 at 51%, then flat repeats); the high
        // cluster's stuck segments slope to the low
        // value only by drifting net +1 (4500 at 60% ->
        // 4550 at 61% -> 4450 at 59% -> 4500 at 60% ->
        // 4550 at 61%). That drift must not block the
        // genuine low 1%: the low reference stands.
        val highDrift = listOf(
            s(t0, 50, true, true, 2500),
            s(t0 + 10 * 60000, 51, true, true, 2550),
            s(t0 + 20 * 60000, 51, true, true, 2550),
            s(t0 + 30 * 60000, 51, true, true, 2550),
            s(t0 + 40 * 60000, 51, true, true, 2550),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 61, true, false, 4550),
            s(t0 + 70 * 60000, 59, true, false, 4450),
            s(t0 + 80 * 60000, 60, true, false, 4500),
            s(t0 + 90 * 60000, 61, true, false, 4550)
        )
        assertNull(gain(highDrift, 50, 70, 1500f))
        assertEquals(1000f, gain(highDrift, 50, 70, 1000f)!!, 1f)

        // Monotonic up 2 then partly undone to net +1
        // on the low side is the same family: not a
        // genuine 1%. Null both.
        val partlyUndone = listOf(
            s(t0, 50, true, true, 2500),
            s(t0 + 10 * 60000, 51, true, true, 2550),
            s(t0 + 20 * 60000, 52, true, true, 2600),
            s(t0 + 30 * 60000, 51, true, true, 2550),
            s(t0 + 40 * 60000, 51, true, true, 2550)
        ) + (5 until 10).map { i ->
            s(t0 + i * 10 * 60000, 60, true, false, 4500)
        }
        assertNull(gain(partlyUndone, 50, 70, 1500f))
        assertNull(gain(partlyUndone, 50, 70, 1000f))
    }

    @Test
    fun genuinePauseOverlapAndResetStillStand() {
        val t0 = 1_000_000L
        // Genuine monotonic 1% on the low side still
        // overturns the arbitrary upper median.
        val genuineOne = listOf(
            s(t0, 50, true, true, 2500),
            s(t0 + 10 * 60000, 51, true, true, 2550),
            s(t0 + 20 * 60000, 51, true, true, 2550),
            s(t0 + 30 * 60000, 51, true, true, 2550),
            s(t0 + 40 * 60000, 60, true, false, 4500),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 60, true, false, 4500),
            s(t0 + 70 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(genuineOne, 50, 70, 1500f))
        assertEquals(1000f, gain(genuineOne, 50, 70, 1000f)!!, 1f)

        // Genuine monotonic 2% with a flat pause in the
        // middle (50% -> 51% -> 51% -> 52%) on the high
        // side still picks that cluster in a tie.
        val pause = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 51, true, true, 7650),
            s(t0 + 30 * 60000, 52, true, true, 7800),
            s(t0 + 40 * 60000, 60, true, false, 4500),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 60, true, false, 4500),
            s(t0 + 70 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(pause, 50, 70, 1500f))
        assertEquals(3000f, gain(pause, 50, 70, 3000f)!!, 1f)

        // Partial overlap ending net +2 (50% -> 52%,
        // dip to 51%, back to 52%) still stands.
        val overlap = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 52, true, true, 7800),
            s(t0 + 20 * 60000, 51, true, true, 7650),
            s(t0 + 30 * 60000, 52, true, true, 7800),
            s(t0 + 40 * 60000, 60, true, false, 4500),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 60, true, false, 4500),
            s(t0 + 70 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(overlap, 50, 70, 1500f))
        assertEquals(3000f, gain(overlap, 50, 70, 3000f)!!, 1f)

        // Counter reset net 1% segment still overrides
        // a majority of 2 (discharge).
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
