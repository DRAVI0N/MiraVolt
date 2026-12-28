package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * v0.4.23 Chowkidar round-7 FAIL fix probes. Each hole test
 * failed on the 0.4.22 logic first. Design capacity 0 =
 * unknown, so the guard reference must be derived from the
 * samples. Sane battery is 7500 mAh throughout: sane direct
 * gain 1500 mAh for +20%.
 */
class V0423Test {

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
    fun bothSidesSlopeTieIsHonestNull() {
        // Hole 1: derived votes tie 3 vs 3 and BOTH clusters
        // slope self-consistently — glitch 15000 over 2%
        // (7500 at 50% -> 7650 at 51% -> 7800 at 52%), sane
        // 7500 over 1% (4500 at 60% -> 4575 at 61% twice).
        // The v0.4.22 span contest (2% beats 1%) picked the
        // glitch cluster: sane 1500 null, glitch 3000
        // accepted. Slope evidence on both sides is no
        // evidence either way, whatever the span difference:
        // honestly null both. 4 vs 4 and a 3%-vs-1% span
        // contest were the same.
        val t0 = 1_000_000L
        val tie3 = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 52, true, true, 7800),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 61, true, false, 4575),
            s(t0 + 50 * 60000, 61, true, false, 4575)
        )
        val tie4 = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 52, true, true, 7800),
            s(t0 + 30 * 60000, 52, true, true, 7800),
            s(t0 + 40 * 60000, 60, true, false, 4500),
            s(t0 + 50 * 60000, 61, true, false, 4575),
            s(t0 + 60 * 60000, 61, true, false, 4575),
            s(t0 + 70 * 60000, 61, true, false, 4575)
        )
        // Glitch slopes over 3%, sane over 1%: still both
        // sides slope, still honestly null.
        val span3 = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 52, true, true, 7800),
            s(t0 + 30 * 60000, 53, true, true, 7950),
            s(t0 + 40 * 60000, 60, true, false, 4500),
            s(t0 + 50 * 60000, 61, true, false, 4575),
            s(t0 + 60 * 60000, 61, true, false, 4575),
            s(t0 + 70 * 60000, 61, true, false, 4575)
        )
        // Sane slopes over 2%, glitch over 1%: the mirror
        // span contest is honestly null too, not a sane win.
        val saneSpan2 = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 51, true, true, 7650),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 61, true, false, 4575),
            s(t0 + 50 * 60000, 62, true, false, 4650)
        )
        for (samples in listOf(tie3, tie4, span3, saneSpan2)) {
            assertNull(gain(samples, 50, 70, 1500f))
            assertNull(gain(samples, 50, 70, 3000f))
        }

        // Discharge mirror: glitch cluster slopes down over
        // 2% (7800 at 52% -> 7500 at 50%), sane over 1%
        // (4575 at 61% -> 4500 at 60%). No honest reference,
        // so Used falls back to level %: 1 + 1 + 0 + 1 = 3%
        // with mAh null, not the 2.5% the 15000 reference
        // read on 0.4.22.
        val discharge = Logic.periodStats(
            listOf(
                s(0, 52, false, false, 7800),
                s(10 * 60000, 51, false, false, 7650),
                s(20 * 60000, 50, false, false, 7500),
                s(30 * 60000, 61, false, false, 4575),
                s(40 * 60000, 60, false, false, 4500),
                s(50 * 60000, 60, false, false, 4500)
            ), 0, 50 * 60000, false, 0
        )
        assertEquals(3f, discharge.totalPercent!!, 0.15f)
        assertNull(discharge.totalMah)
    }

    @Test
    fun equalClustersWithin15SlopeOrTieNull() {
        // Hole 2: equal tight clusters only 12% apart —
        // glitch derived 8400 x3 (5040 at 60% flat repeats),
        // sane 7500 x3 sloping over 2% (4500 at 60% ->
        // 4650 at 62%). Within the old 15% cluster tolerance
        // they merged into one cluster and the upper median
        // 8400 stood: sane 1500 null, glitch 1680 accepted
        // on 0.4.22. Equal clusters are a tie at any
        // separation; slope evidence picks the sane side.
        val t0 = 1_000_000L
        val slope2 = listOf(
            s(t0, 60, true, true, 5040),
            s(t0 + 10 * 60000, 60, true, true, 5040),
            s(t0 + 20 * 60000, 60, true, true, 5040),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 61, true, false, 4575),
            s(t0 + 50 * 60000, 62, true, false, 4650)
        )
        assertEquals(1500f, gain(slope2, 60, 80, 1500f)!!, 1f)
        assertNull(gain(slope2, 60, 80, 1680f))

        // Sane slope over only 1% (4500 -> 4575 twice) is
        // still the only slope evidence against flat
        // repeats: sane counts, glitch null.
        val slope1 = listOf(
            s(t0, 60, true, true, 5040),
            s(t0 + 10 * 60000, 60, true, true, 5040),
            s(t0 + 20 * 60000, 60, true, true, 5040),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 61, true, false, 4575),
            s(t0 + 50 * 60000, 61, true, false, 4575)
        )
        assertEquals(1500f, gain(slope1, 60, 80, 1500f)!!, 1f)
        assertNull(gain(slope1, 60, 80, 1680f))

        // Exact-15% separation: glitch derived 8625 x3
        // (5175 at 60%), sane sloping to 7500. Glitch gain
        // 1725 was accepted and sane 1500 null on 0.4.22.
        val exact15 = listOf(
            s(t0, 60, true, true, 5175),
            s(t0 + 10 * 60000, 60, true, true, 5175),
            s(t0 + 20 * 60000, 60, true, true, 5175),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 61, true, false, 4575),
            s(t0 + 50 * 60000, 62, true, false, 4650)
        )
        assertEquals(1500f, gain(exact15, 60, 80, 1500f)!!, 1f)
        assertNull(gain(exact15, 60, 80, 1725f))

        // Both clusters flat within 15%: a tie with no slope
        // evidence is honestly null, neither gain guarded.
        val flat = listOf(
            s(t0, 60, true, true, 5040),
            s(t0 + 10 * 60000, 60, true, true, 5040),
            s(t0 + 20 * 60000, 60, true, true, 5040),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 60, true, false, 4500),
            s(t0 + 50 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(flat, 60, 80, 1500f))
        assertNull(gain(flat, 60, 80, 1680f))

        // Two samples 12% and exactly 15% apart: no majority
        // at all, honestly null both (the upper median
        // accepted the glitch gain on 0.4.22).
        val two12 = listOf(
            s(t0, 60, true, true, 5040),
            s(t0 + 10 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(two12, 60, 80, 1500f))
        assertNull(gain(two12, 60, 80, 1680f))
        val two15 = listOf(
            s(t0, 60, true, true, 5175),
            s(t0 + 10 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(two15, 60, 80, 1500f))
        assertNull(gain(two15, 60, 80, 1725f))

        // Discharge mirror: glitch flat repeats first, then
        // sane 4650 at 62% -> 4500 at 60% (150 mAh over a
        // 2% drop). Against the 8400 upper median Used read
        // ~1.79% on 0.4.22; slope evidence picks 7500.
        val discharge = Logic.periodStats(
            listOf(
                s(0, 60, false, false, 5040),
                s(10 * 60000, 60, false, false, 5040),
                s(20 * 60000, 60, false, false, 5040),
                s(30 * 60000, 62, false, false, 4650),
                s(40 * 60000, 61, false, false, 4575),
                s(50 * 60000, 60, false, false, 4500)
            ), 0, 50 * 60000, false, 0
        )
        assertEquals(2f, discharge.totalPercent!!, 0.15f)
        assertEquals(150f, discharge.totalMah!!, 1f)
    }

    @Test
    fun sameLevelAndGapWitnessDuplicateResetJumpUp() {
        // Hole 3 same-level reset: witness 5925 at 79%
        // (derived 7500), offset cluster 4000 at 79% ->
        // 3925 at 78% duplicated. The witness is not
        // level-adjacent in progression (same level as the
        // offset start), so the v0.4.22 duplicate discount
        // did not apply, the offset majority read 3, the
        // 2% rule blocked the override and Used read 1.48%
        // instead of 1.0% (75 mAh).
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

        // Same-level jump-up mirror: witness 3825 at 51%,
        // offset 5750 at 51% -> 5825 at 52% duplicated.
        // Read 0.67% instead of 1.0% (75 mAh) on 0.4.22.
        val jumpUp = Logic.periodStats(
            listOf(
                s(0, 51, true, true, 3825),
                s(hour, 51, true, true, 5750),
                s(2 * hour, 52, true, false, 5825),
                s(3 * hour, 52, true, false, 5825)
            ), 0, 3 * hour, true, 0
        )
        assertEquals(1f, jumpUp.totalPercent!!, 0.15f)
        assertEquals(75f, jumpUp.totalMah!!, 1f)

        // Gap-2 reset: witness 6075 at 81%, offset cluster
        // starts at 79% (level gap 2, duplicated last
        // sample). The witness was not level-adjacent, so
        // it corroborated nothing and Used read 3.48% for
        // a 3% drop on 0.4.22.
        val gapReset = Logic.periodStats(
            listOf(
                s(0, 81, false, true, 6075),
                s(hour, 79, false, true, 4000),
                s(2 * hour, 78, false, true, 3925),
                s(3 * hour, 78, false, true, 3925)
            ), 0, 3 * hour, false, 0
        )
        assertEquals(3f, gapReset.totalPercent!!, 0.15f)
        assertNull(gapReset.totalMah)

        // Gap-2 jump-up mirror: witness 3675 at 49%,
        // offset starts at 51%. Read 2.67% for 3% on 0.4.22.
        val gapJump = Logic.periodStats(
            listOf(
                s(0, 49, true, true, 3675),
                s(hour, 51, true, true, 5750),
                s(2 * hour, 52, true, false, 5825),
                s(3 * hour, 52, true, false, 5825)
            ), 0, 3 * hour, true, 0
        )
        assertEquals(3f, gapJump.totalPercent!!, 0.15f)
        assertNull(gapJump.totalMah)
    }

    @Test
    fun wideSpreadNoTightMajorityMedianIsFake() {
        // Hole 4: derived votes spread wide with no tight
        // majority — 7500, 7500, 9000, 10000, 11000, 12000,
        // 15000, 15000 (flat 60% counters). The upper median
        // 11000 is a vote nobody corroborates tightly: sane
        // 1500 read null and glitch 2200 was accepted on
        // 0.4.22. A median with no tight support near it is
        // not a consensus: honestly null both.
        val t0 = 1_000_000L
        val counters = listOf(
            4500, 4500, 5400, 6000, 6600, 7200, 9000, 9000
        )
        val wide = counters.mapIndexed { i, mah ->
            s(t0 + i * 10 * 60000, 60, true, i % 2 == 0, mah)
        }
        assertNull(gain(wide, 60, 80, 1500f))
        assertNull(gain(wide, 60, 80, 2200f))

        // Six-vote variant: 7500, 9000, 10000, 11000, 12000,
        // 15000 — median 11000 again isolated from every
        // other vote by more than a tight cluster width.
        val wide6 = listOf(4500, 5400, 6000, 6600, 7200, 9000)
            .mapIndexed { i, mah ->
                s(t0 + i * 10 * 60000, 60, true, i % 2 == 0, mah)
            }
        assertNull(gain(wide6, 60, 80, 1500f))
        assertNull(gain(wide6, 60, 80, 2200f))
    }
}
