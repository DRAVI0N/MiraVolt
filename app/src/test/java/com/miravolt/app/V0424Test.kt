package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * v0.4.24 Chowkidar round-8 FAIL fix probes. Each hole test
 * failed on the 0.4.23 logic first. Design capacity 0 =
 * unknown, so the guard reference must be derived from the
 * samples. Sane battery is 7500 mAh throughout: sane direct
 * gain 1500 mAh for +20%.
 */
class V0424Test {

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
    fun oscillationDoesNotManufactureTieSlopeSpan() {
        // Hole 1 tie: glitch cluster derived 15000 x4 by
        // oscillating 7500 at 50% -> 7650 at 51% -> 7500
        // at 50% -> 7650 at 51%, against sane 4500 at 60%
        // x4 flat (derived 7500 x4). Summing the two
        // traversals of the same 50-51% interval read as
        // a 2% slope span and picked the glitch cluster:
        // sane 1500 null, glitch 3000 accepted on 0.4.23.
        // Distinct level intervals are the span — this is
        // 1%, a high-side 1% slope in a tie, honestly
        // null both. More oscillation cycles change
        // nothing.
        val t0 = 1_000_000L
        val tie = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 50, true, true, 7500),
            s(t0 + 30 * 60000, 51, true, true, 7650),
            s(t0 + 40 * 60000, 60, true, false, 4500),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 60, true, false, 4500),
            s(t0 + 70 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(tie, 50, 70, 1500f))
        assertNull(gain(tie, 50, 70, 3000f))

        val tie6 = (0 until 6).map { i ->
            if (i % 2 == 0) s(t0 + i * 10 * 60000, 50, true, true, 7500)
            else s(t0 + i * 10 * 60000, 51, true, true, 7650)
        } + (6 until 12).map { i ->
            s(t0 + i * 10 * 60000, 60, true, false, 4500)
        }
        assertNull(gain(tie6, 50, 70, 1500f))
        assertNull(gain(tie6, 50, 70, 3000f))

        // Both clusters oscillating over one distinct
        // interval each: slope evidence on both sides,
        // honestly null both.
        val both = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 50, true, true, 7500),
            s(t0 + 30 * 60000, 51, true, true, 7650),
            s(t0 + 40 * 60000, 60, true, false, 4500),
            s(t0 + 50 * 60000, 61, true, false, 4575),
            s(t0 + 60 * 60000, 60, true, false, 4500),
            s(t0 + 70 * 60000, 61, true, false, 4575)
        )
        assertNull(gain(both, 50, 70, 1500f))
        assertNull(gain(both, 50, 70, 3000f))

        // Discharge mirror: glitch oscillates 7650 at 51%
        // -> 7500 at 50% twice against sane flat repeats.
        // No honest reference, so Used is the level drops
        // (1 + 1 = 2%) with mAh null, not 2.0% (300 mAh)
        // against the manufactured 15000 reference.
        val discharge = Logic.periodStats(
            listOf(
                s(0, 51, false, false, 7650),
                s(10 * 60000, 50, false, false, 7500),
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

        // Must-keep: a genuine distinct 2% span (50% ->
        // 51% -> 52%, then flat) against flat repeats is
        // still slope evidence for that cluster — the
        // distinct-interval rule must not blanket-null
        // real slope spans.
        val genuine = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 52, true, true, 7800),
            s(t0 + 30 * 60000, 52, true, true, 7800),
            s(t0 + 40 * 60000, 60, true, false, 4500),
            s(t0 + 50 * 60000, 60, true, false, 4500),
            s(t0 + 60 * 60000, 60, true, false, 4500),
            s(t0 + 70 * 60000, 60, true, false, 4500)
        )
        assertNull(gain(genuine, 50, 70, 1500f))
        assertEquals(3000f, gain(genuine, 50, 70, 3000f)!!, 1f)
    }

    @Test
    fun oscillationDoesNotManufactureOverrideSpan() {
        // Hole 1 override: stuck witness 3000 at 60%
        // (derived 5000), sane majority oscillating
        // 4500 at 60% -> 4550 at 61% -> 4500 at 60% ->
        // 4550 at 61% (derived ~7500 x4, one stuck 50 mAh
        // segment over the same 60-61% interval twice).
        // Summing the repeats read as the 2% majority
        // slope the override requires: sane 1500 null,
        // glitch 1000 accepted on 0.4.23. Distinct span
        // is 1%, the majority stands: sane counts,
        // glitch null. More cycles change nothing.
        val t0 = 1_000_000L
        val stuck = listOf(
            s(t0, 60, true, true, 3000),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 61, true, false, 4550),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 61, true, false, 4550)
        )
        assertEquals(1500f, gain(stuck, 60, 80, 1500f)!!, 1f)
        assertNull(gain(stuck, 60, 80, 1000f))

        val stuck3 = listOf(s(t0, 60, true, true, 3000)) +
            (0 until 6).map { i ->
                if (i % 2 == 0)
                    s(t0 + (i + 1) * 10 * 60000, 60, true, false, 4500)
                else
                    s(t0 + (i + 1) * 10 * 60000, 61, true, false, 4550)
            }
        assertEquals(1500f, gain(stuck3, 60, 80, 1500f)!!, 1f)
        assertNull(gain(stuck3, 60, 80, 1000f))

        // Repeat-weighted aggregate/target variant: the
        // stuck interval traversed 3x, then one genuine
        // sane segment 4550 at 61% -> 4625 at 62% (slope
        // 7500). Repeat counting made the candidate
        // target and the majority aggregate both read
        // ~5000 and the override stood on 0.4.23.
        val weighted = stuck3 +
            s(t0 + 70 * 60000, 62, true, false, 4625)
        assertEquals(1500f, gain(weighted, 60, 80, 1500f)!!, 1f)
        assertNull(gain(weighted, 60, 80, 1000f))

        // Discharge mirror: witness 3000 at 60%, majority
        // oscillating 4550 at 61% -> 4500 at 60% twice.
        // Against the sane ~7459 median the two 50 mAh
        // drops read ~1.34% (100 mAh); against the
        // manufactured 5000 override they read 2.0%.
        val discharge = Logic.periodStats(
            listOf(
                s(0, 60, false, false, 3000),
                s(10 * 60000, 61, false, false, 4550),
                s(20 * 60000, 60, false, false, 4500),
                s(30 * 60000, 61, false, false, 4550),
                s(40 * 60000, 60, false, false, 4500)
            ), 0, 40 * 60000, false, 0
        )
        assertEquals(1.34f, discharge.totalPercent!!, 0.15f)
        assertEquals(100f, discharge.totalMah!!, 1f)
    }

    @Test
    fun wideSpreadTightPairFarFromMedianIsFake() {
        // Hole 2: derived votes 7500, 7500, 9600, 9800,
        // 11000, 12000, 15000, 15000 (flat 60% counters).
        // The upper median 11000 had a "tight pair" near
        // it only under the loose 15% window — 9600/9800
        // corroborate each other but sit ~13% below the
        // median, so the fake consensus stood: sane 1500
        // null, glitch 2200 accepted on 0.4.23. A tight
        // pair must sit tight to the median itself
        // (within 5%): honestly null both.
        val t0 = 1_000_000L
        val counters = listOf(
            4500, 4500, 5760, 5880, 6600, 7200, 9000, 9000
        )
        val wide = counters.mapIndexed { i, mah ->
            s(t0 + i * 10 * 60000, 60, true, i % 2 == 0, mah)
        }
        assertNull(gain(wide, 60, 80, 1500f))
        assertNull(gain(wide, 60, 80, 2200f))

        // Mirror: votes 5000, 5000, 6000, 7000, 7500,
        // 8200, 8600, 8800 — median 7500, nearest votes
        // 7000/8200 are >5% away, tight pairs sit far on
        // both sides. No tight support at the median.
        val mirror = listOf(
            3000, 3000, 3600, 4200, 4500, 4920, 5160, 5280
        ).mapIndexed { i, mah ->
            s(t0 + i * 10 * 60000, 60, true, i % 2 == 0, mah)
        }
        assertNull(gain(mirror, 60, 80, 1500f))
        assertNull(gain(mirror, 60, 80, 1000f))

        // Must-keep: spread votes around a tight pair AT
        // the median still stand (v0.4.21 shape) — votes
        // 5625, 7500, 7500, 9375, 11718 with median 7500
        // corroborated tightly at the median itself.
        val supported = listOf(
            3375, 4500, 4500, 5625, 7031
        ).mapIndexed { i, mah ->
            s(t0 + i * 10 * 60000, 60, true, i % 2 == 0, mah)
        }
        assertEquals(1500f, gain(supported, 60, 80, 1500f)!!, 1f)
        assertNull(gain(supported, 60, 80, 3000f))
    }
}
