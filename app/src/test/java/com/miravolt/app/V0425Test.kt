package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * v0.4.25 Chowkidar round-9 FAIL fix probes. Each hole test
 * failed on the 0.4.24 logic first. Design capacity 0 =
 * unknown, so the guard reference must be derived from the
 * samples. Sane battery is 7500 mAh throughout: sane direct
 * gain 1500 mAh for +20%.
 */
class V0425Test {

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
    fun driftDoesNotManufactureTieSlopeSpan() {
        // Hole 1 tie: glitch cluster derived 15000 x4 by
        // drifting 7500 at 50% -> 7650 at 51% -> 7350 at
        // 49% -> 7500 at 50%, against sane 4500 at 60% x4
        // flat (derived 7500 x4). The two directional
        // segments cover distinct intervals 50 and 49, so
        // the v0.4.24 distinct-interval span read 2% and
        // picked the glitch cluster: sane 1500 null,
        // glitch 3000 accepted. But the movement is not a
        // contiguous monotonic run and nets to zero —
        // honestly null both.
        val t0 = 1_000_000L
        val tie = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 49, true, true, 7350),
            s(t0 + 30 * 60000, 50, true, true, 7500),
            s(t0 + 40 * 60000, 60, true, false, 4500),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 60, true, false, 4500),
            s(t0 + 70 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(tie, 50, 70, 1500f))
        assertNull(gain(tie, 50, 70, 3000f))

        // Counter-varying drift: counters wobble around
        // the glitch derived value, segments slope
        // ~16000/16500 (within 15% of 15000) over the
        // same two distinct intervals, net zero.
        val varying = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7660),
            s(t0 + 20 * 60000, 49, true, true, 7340),
            s(t0 + 30 * 60000, 50, true, true, 7505),
            s(t0 + 40 * 60000, 60, true, false, 4500),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 60, true, false, 4500),
            s(t0 + 70 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(varying, 50, 70, 1500f))
        assertNull(gain(varying, 50, 70, 3000f))

        // 3-interval drift: 50% -> 51% -> 48% -> 49% ->
        // 50% covers distinct intervals 50, 48, 49 and
        // the recovery 48% -> 50% is even a contiguous
        // monotonic 2% run — but it only recovers the
        // drop, net movement zero. Null both.
        val drift3 = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 48, true, true, 7200),
            s(t0 + 30 * 60000, 49, true, true, 7350),
            s(t0 + 40 * 60000, 50, true, true, 7500)
        ) + (5 until 10).map { i ->
            s(t0 + i * 10 * 60000, 60, true, false, 4500)
        }
        assertNull(gain(drift3, 50, 70, 1500f))
        assertNull(gain(drift3, 50, 70, 3000f))

        // Discharge mirror: glitch drifts 7500 at 50% ->
        // 7350 at 49% -> 7650 at 51% -> 7500 at 50%
        // against sane flat repeats. No honest
        // reference, so Used is the level drops
        // (1 + 1 = 2%) with mAh null, not 2.0% (300 mAh)
        // against the manufactured 15000 reference.
        val discharge = Logic.periodStats(
            listOf(
                s(0, 50, false, false, 7500),
                s(10 * 60000, 49, false, false, 7350),
                s(20 * 60000, 51, false, false, 7650),
                s(30 * 60000, 50, false, false, 7500),
                s(40 * 60000, 60, false, false, 4500),
                s(50 * 60000, 60, false, false, 4500),
                s(60 * 60000, 60, false, false, 4500),
                s(70 * 60000, 60, false, false, 4500)
            ), 0, 70 * 60000, false, 0
        )
        assertEquals(2f, discharge.totalPercent!!, 0.15f)
        assertNull(discharge.totalMah)

        // Drift ending net +1: the recovery run
        // 49% -> 50% -> 51% is contiguous monotonic 2%,
        // but the cluster only nets +1% from its start,
        // so the span is 1% on the high side — null.
        val netOne = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 49, true, true, 7350),
            s(t0 + 30 * 60000, 50, true, true, 7500),
            s(t0 + 40 * 60000, 51, true, true, 7650)
        ) + (5 until 10).map { i ->
            s(t0 + i * 10 * 60000, 60, true, false, 4500)
        }
        assertNull(gain(netOne, 50, 70, 1500f))
        assertNull(gain(netOne, 50, 70, 3000f))

        // Drifting high cluster whose stuck segments
        // slope to the low value (7500 at 50% -> 7575
        // at 51% -> 7425 at 49% -> 7500 at 50%, derived
        // ~15000, segment slope 7500) nets to zero, so
        // it does not corroborate the high cluster
        // either: null both, not the high reference.
        val slopesTo = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7575),
            s(t0 + 20 * 60000, 49, true, true, 7425),
            s(t0 + 30 * 60000, 50, true, true, 7500),
            s(t0 + 40 * 60000, 60, true, false, 4500),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 60, true, false, 4500),
            s(t0 + 70 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(slopesTo, 50, 70, 1500f))
        assertNull(gain(slopesTo, 50, 70, 3000f))

        // Must-keep partial overlap: a genuine 50% ->
        // 52% segment, a dip to 51%, then 51% -> 52%
        // again. The segments partially overlap on
        // interval 51, but a real contiguous monotonic
        // 2% run exists and the cluster ends net +2% —
        // still slope evidence for that cluster.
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
    }

    @Test
    fun driftDoesNotManufactureOverrideSpan() {
        // Hole 1 override: stuck witness 3000 at 60%
        // (derived 5000), sane majority drifting 4500 at
        // 60% -> 4550 at 61% -> 4450 at 59% -> 4500 at
        // 60% (derived ~7500 x4, two stuck 50 mAh
        // segments over distinct intervals 60 and 59).
        // Distinct-interval span read as the 2% majority
        // slope the override requires: sane 1500 null,
        // glitch 1000 accepted on 0.4.24. The segments
        // are not a contiguous monotonic run and the
        // majority nets to zero: the majority stands,
        // sane counts, glitch null.
        val t0 = 1_000_000L
        val stuck = listOf(
            s(t0, 60, true, true, 3000),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 61, true, false, 4550),
            s(t0 + 30 * 60000, 59, true, false, 4450),
            s(t0 + 40 * 60000, 60, true, false, 4500)
        )
        assertEquals(1500f, gain(stuck, 60, 80, 1500f)!!, 1f)
        assertNull(gain(stuck, 60, 80, 1000f))

        // Counter-varying majority: counters wobble,
        // stuck segments slope 5200/5300 over intervals
        // 60 and 59, net zero. Majority stands.
        val varying = listOf(
            s(t0, 60, true, true, 3000),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 61, true, false, 4552),
            s(t0 + 30 * 60000, 59, true, false, 4448),
            s(t0 + 40 * 60000, 60, true, false, 4501)
        )
        assertEquals(1500f, gain(varying, 60, 80, 1500f)!!, 1f)
        assertNull(gain(varying, 60, 80, 1000f))

        // 3-interval drift majority: 60% -> 61% -> 58%
        // -> 59% -> 60%, stuck segments over distinct
        // intervals 60, 58, 59 with a contiguous
        // monotonic recovery run 58% -> 60%. Net zero,
        // so the recovery is not slope evidence.
        val drift3 = listOf(
            s(t0, 60, true, true, 3000),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 61, true, false, 4550),
            s(t0 + 30 * 60000, 58, true, false, 4400),
            s(t0 + 40 * 60000, 59, true, false, 4450),
            s(t0 + 50 * 60000, 60, true, false, 4500)
        )
        assertEquals(1500f, gain(drift3, 60, 80, 1500f)!!, 1f)
        assertNull(gain(drift3, 60, 80, 1000f))

        // Drift ending net +1: majority 60% -> 61% ->
        // 59% -> 60% -> 61% has a contiguous stuck
        // recovery run 59% -> 61%, but nets only +1%,
        // so the agreeing span is 1% and the majority
        // stands.
        val netOne = listOf(
            s(t0, 60, true, true, 3000),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 61, true, false, 4550),
            s(t0 + 30 * 60000, 59, true, false, 4450),
            s(t0 + 40 * 60000, 60, true, false, 4500),
            s(t0 + 50 * 60000, 61, true, false, 4550)
        )
        assertEquals(1500f, gain(netOne, 60, 80, 1500f)!!, 1f)
        assertNull(gain(netOne, 60, 80, 1000f))

        // Discharge mirror: witness 3000 at 60%,
        // majority drifting 4500 at 60% -> 4450 at 59%
        // -> 4550 at 61% -> 4500 at 60%. Against the
        // sane ~7500 median the two 50 mAh drops read
        // ~1.33% (100 mAh); against the manufactured
        // 5000 override they read 2.0%.
        val discharge = Logic.periodStats(
            listOf(
                s(0, 60, false, false, 3000),
                s(10 * 60000, 60, false, false, 4500),
                s(20 * 60000, 59, false, false, 4450),
                s(30 * 60000, 61, false, false, 4550),
                s(40 * 60000, 60, false, false, 4500)
            ), 0, 40 * 60000, false, 0
        )
        assertEquals(1.33f, discharge.totalPercent!!, 0.15f)
        assertEquals(100f, discharge.totalMah!!, 1f)

        // Must-keep genuine monotonic majority slope:
        // majority really moves 60% -> 61% -> 62%
        // sloping to the 5000 candidate over a
        // contiguous net +2% run — the override the
        // 2% rule exists to allow still stands.
        val genuine = listOf(
            s(t0, 60, true, true, 3000),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 61, true, false, 4550),
            s(t0 + 30 * 60000, 62, true, false, 4600)
        )
        assertNull(gain(genuine, 60, 80, 1500f))
        assertEquals(1000f, gain(genuine, 60, 80, 1000f)!!, 1f)

        // Must-keep partial overlap: majority 60% ->
        // 62% in one stuck segment, dip to 61%, back to
        // 62%. A contiguous monotonic 2% run exists and
        // the majority ends net +2%: override stands.
        val overlap = listOf(
            s(t0, 60, true, true, 3000),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 62, true, false, 4600),
            s(t0 + 30 * 60000, 61, true, false, 4550),
            s(t0 + 40 * 60000, 62, true, false, 4600)
        )
        assertNull(gain(overlap, 60, 80, 1500f))
        assertEquals(1000f, gain(overlap, 60, 80, 1000f)!!, 1f)

        // Must-keep counter reset: witness 5925 at 79%,
        // offset cluster 4000 at 79% -> 3925 at 78%
        // duplicated still overrides on its single
        // net 1% slope segment (majority of 2 shape).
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

    @Test
    fun netZeroAfterMonotonicUpTwoIsNotSlopeEvidence() {
        // Same family, decided the same way: a genuine
        // contiguous monotonic up-2 run that is then
        // fully undone (level returns to the run start)
        // nets to zero and is not slope evidence. Tie
        // shape: glitch 7500 at 50% -> 7650 at 51% ->
        // 7800 at 52% -> back to 7500 at 50% against
        // sane flat repeats read glitch 3000 accepted
        // on 0.4.24; honestly null both.
        val t0 = 1_000_000L
        val tie = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 52, true, true, 7800),
            s(t0 + 30 * 60000, 50, true, true, 7500),
            s(t0 + 40 * 60000, 60, true, false, 4500),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 60, true, false, 4500),
            s(t0 + 70 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(tie, 50, 70, 1500f))
        assertNull(gain(tie, 50, 70, 3000f))

        // Override shape: witness 3000 at 60%, majority
        // 4500 at 60% -> 4550 at 61% -> 4600 at 62% ->
        // back to 4500 at 60%. The monotonic stuck run
        // is undone, net zero: majority stands, sane
        // counts, glitch null.
        val stuck = listOf(
            s(t0, 60, true, true, 3000),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 61, true, false, 4550),
            s(t0 + 30 * 60000, 62, true, false, 4600),
            s(t0 + 40 * 60000, 60, true, false, 4500)
        )
        assertEquals(1500f, gain(stuck, 60, 80, 1500f)!!, 1f)
        assertNull(gain(stuck, 60, 80, 1000f))

        // Discharge mirror of the tie: glitch drops
        // 7800 at 52% -> 7650 at 51% -> 7500 at 50% ->
        // back up to 7800 at 52% against sane flat
        // repeats. Used is the level drops (1 + 1 =
        // 2%) with mAh null, not 2.0% (300 mAh) against
        // the manufactured 15000 reference.
        val discharge = Logic.periodStats(
            listOf(
                s(0, 52, false, false, 7800),
                s(10 * 60000, 51, false, false, 7650),
                s(20 * 60000, 50, false, false, 7500),
                s(30 * 60000, 52, false, false, 7800),
                s(40 * 60000, 60, false, false, 4500),
                s(50 * 60000, 60, false, false, 4500),
                s(60 * 60000, 60, false, false, 4500),
                s(70 * 60000, 60, false, false, 4500)
            ), 0, 70 * 60000, false, 0
        )
        assertEquals(2f, discharge.totalPercent!!, 0.15f)
        assertNull(discharge.totalMah)
    }
}
