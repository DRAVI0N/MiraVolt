package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * v0.4.17 Chowkidar round-2 FAIL fix probes. Each test failed
 * on the 0.4.16 logic first. Design capacity 7500 unless stated.
 */
class V0417Test {

    private val hour = 3600000L
    private fun s(
        t: Long, level: Int, charging: Boolean, screen: Boolean,
        mah: Int? = null
    ) = Logic.Sample(t, level, charging, 30f, screen, mah)

    @Test
    fun chargingDetailDirectReferenceIgnoresStaleSample() {
        // Hole 1: directReference scanned every sample. A stale
        // discharging sample 1250 mAh at 50% derived a 2500
        // reference and a sane direct gain 1500 for +20% was
        // rejected (gained null). Without the stale sample the
        // same data gains 1500 split 750/750.
        val t0 = 1_000_000L
        val sane = Logic.chargingDetail(
            listOf(
                s(t0, 50, false, true, 1250),
                s(t0 + 60000, 50, true, true, null),
                s(t0 + 30 * 60000, 60, true, false, null),
                s(t0 + hour, 70, true, false, null)
            ), t0, t0 + hour, 50, 70, 0, 1500f
        )
        assertEquals(1500f, sane.gainedMah!!, 1f)
        assertEquals(750f, sane.screenOnMah!!, 1f)
        assertEquals(750f, sane.screenOffMah!!, 1f)
        // Opposite poison: stale 10000 at 50% derived 20000 and
        // a glitch direct gain 4000 for +20% was accepted.
        // True reference 7500 must reject it.
        val glitch = Logic.chargingDetail(
            listOf(
                s(t0, 50, false, true, 10000),
                s(t0 + 60000, 50, true, true, 3750),
                s(t0 + 30 * 60000, 60, true, false, null),
                s(t0 + hour, 70, true, false, 5250)
            ), t0, t0 + hour, 50, 70, 0, 4000f
        )
        assertNull(glitch.gainedMah)
        assertNull(glitch.screenOnMah)
        assertNull(glitch.screenOffMah)
    }

    @Test
    fun periodStatsReferenceSurvivesOwnFirstGlitchSample() {
        // Hole 2: earliest own-state sample set the reference
        // even when it was itself the glitch. 2000 at 80% then
        // sane 6000 -> 5925 flat read 3.0% (75 mAh); the sane
        // samples imply a 7500 battery, so 1.0% (75 mAh).
        val discharge = Logic.periodStats(
            listOf(
                s(0, 80, false, false, 2000),
                s(60000, 80, false, false, 6000),
                s(60000 + hour, 80, false, false, 5925)
            ), 0, 60000 + hour, false, 0
        )
        assertEquals(1f, discharge.totalPercent!!, 0.15f)
        assertEquals(75f, discharge.totalMah!!, 1f)
        // Charging direction, same shape.
        val charging = Logic.periodStats(
            listOf(
                s(0, 50, true, false, 1250),
                s(60000, 50, true, false, 3750),
                s(60000 + hour, 50, true, false, 3825)
            ), 0, 60000 + hour, true, 0
        )
        assertEquals(1f, charging.totalPercent!!, 0.15f)
        assertEquals(75f, charging.totalMah!!, 1f)
        // Big-reference glitch first: 16000 at 80% must not
        // shrink a 2% / 150 mAh drop to 0.75%.
        val big = Logic.periodStats(
            listOf(
                s(0, 80, false, false, 16000),
                s(60000, 80, false, false, 6000),
                s(60000 + hour, 78, false, false, 5850)
            ), 0, 60000 + hour, false, 0
        )
        assertEquals(2f, big.totalPercent!!, 0.15f)
        assertEquals(150f, big.totalMah!!, 1f)
        // Counter reset mid-period still reads 2.0% with mAh
        // null (fallback side), reference stays 7500 not 5063.
        val reset = Logic.periodStats(
            listOf(
                s(0, 80, false, true, 6000),
                s(hour, 79, false, true, 4000),
                s(2 * hour, 78, false, true, 3925)
            ), 0, 2 * hour, false, 0
        )
        assertEquals(2f, reset.totalPercent!!, 0.15f)
        assertNull(reset.totalMah)
    }
}
