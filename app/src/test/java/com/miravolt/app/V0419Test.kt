package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * v0.4.19 Chowkidar FAIL fix probes. Each hole test failed on
 * the 0.4.18 logic first. Design capacity 0 = unknown, so the
 * guard reference must be derived from the samples.
 */
class V0419Test {

    private val hour = 3600000L
    private fun s(
        t: Long, level: Int, charging: Boolean, screen: Boolean,
        mah: Int? = null
    ) = Logic.Sample(t, level, charging, 30f, screen, mah)

    // Glitch trio derived 2500 x3, then sane majority derived
    // ~7500/7418 x5 whose only level move is one stuck segment
    // (4500 at 60% -> 4525 at 61%, slope 2500). On 0.4.18 the
    // duplicate glitch sample corroborated the 2500 candidate,
    // the stuck segment satisfied majority-own-slope and the
    // level-fit tied, so reference 2500 beat the strict sane
    // majority 5 vs 3: sane gain 1500 read null, glitch 500
    // was accepted.
    private fun stuckMajorityCharging(t0: Long) = listOf(
        s(t0, 50, true, true, 1250),
        s(t0 + 10 * 60000, 51, true, true, 1275),
        s(t0 + 20 * 60000, 51, true, true, 1275),
        s(t0 + 30 * 60000, 60, true, false, 4500),
        s(t0 + 40 * 60000, 61, true, false, 4525),
        s(t0 + 50 * 60000, 61, true, false, 4525),
        s(t0 + 60 * 60000, 61, true, false, 4525),
        s(t0 + 70 * 60000, 61, true, false, 4525)
    )

    @Test
    fun stuckSegmentDoesNotDefeatStrictSaneMajority() {
        val t0 = 1_000_000L
        val sane = Logic.chargingDetail(
            stuckMajorityCharging(t0),
            t0, t0 + 70 * 60000, 50, 70, 0, 1500f
        )
        assertEquals(1500f, sane.gainedMah!!, 1f)
        // 500 mAh for +20% against a ~7418 reference is a
        // stuck/glitch gain, not evidence.
        val glitch = Logic.chargingDetail(
            stuckMajorityCharging(t0),
            t0, t0 + 70 * 60000, 50, 70, 0, 500f
        )
        assertNull(glitch.gainedMah)

        // Tie 3 vs 3 is wrong the same way: the median vote
        // is the sane side, one stuck segment must not flip it.
        val tie = stuckMajorityCharging(t0).take(6)
        val tieSane = Logic.chargingDetail(
            tie, t0, t0 + 50 * 60000, 50, 70, 0, 1500f
        )
        assertEquals(1500f, tieSane.gainedMah!!, 1f)
        val tieGlitch = Logic.chargingDetail(
            tie, t0, t0 + 50 * 60000, 50, 70, 0, 500f
        )
        assertNull(tieGlitch.gainedMah)
    }

    @Test
    fun dischargeStuckSegmentDoesNotDefeatSaneMajority() {
        // Discharge mirror: sane majority first (4525 at 61%,
        // then 4500 at 60% x4, one stuck 25 mAh / 1% segment),
        // then a glitch trio derived 2500. Net level drop is
        // 1% and counter segments sum 50 mAh, so against the
        // sane ~7418 reference Used is ~0.7% (50 mAh), not
        // the 2.0% (50 mAh) the 2500 reference read on 0.4.18.
        val discharge = Logic.periodStats(
            listOf(
                s(0, 61, false, false, 4525),
                s(10 * 60000, 60, false, false, 4500),
                s(20 * 60000, 60, false, false, 4500),
                s(30 * 60000, 60, false, false, 4500),
                s(40 * 60000, 60, false, false, 4500),
                s(50 * 60000, 61, false, false, 1525),
                s(60 * 60000, 60, false, false, 1500),
                s(70 * 60000, 60, false, false, 1500)
            ), 0, 70 * 60000, false, 0
        )
        assertEquals(0.67f, discharge.totalPercent!!, 0.1f)
        assertEquals(50f, discharge.totalMah!!, 1f)
    }

    @Test
    fun jumpSegmentAndDuplicateTrioDoNotDefeatMajority() {
        // Mirror image, candidate above the median: glitch
        // trio derived 15000 x3 (duplicate corroborator), sane
        // majority ~7500/7622 x5 whose only level move is one
        // jump segment (4500 at 60% -> 4650 at 61%, slope
        // 15000). The duplicate is part of the glitch trio,
        // not an independent witness: a glitch gain of
        // 3000 mAh for +20% must not be accepted.
        val t0 = 1_000_000L
        val samples = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 51, true, true, 7650),
            s(t0 + 20 * 60000, 51, true, true, 7650),
            s(t0 + 30 * 60000, 60, true, false, 4500),
            s(t0 + 40 * 60000, 61, true, false, 4650),
            s(t0 + 50 * 60000, 61, true, false, 4650),
            s(t0 + 60 * 60000, 61, true, false, 4650),
            s(t0 + 70 * 60000, 61, true, false, 4650)
        )
        val glitch = Logic.chargingDetail(
            samples, t0, t0 + 70 * 60000, 50, 70, 0, 3000f
        )
        assertNull(glitch.gainedMah)
        val sane = Logic.chargingDetail(
            samples, t0, t0 + 70 * 60000, 50, 70, 0, 1500f
        )
        assertEquals(1500f, sane.gainedMah!!, 1f)
    }

    @Test
    fun majoritySlopeMustBeConsistentNotOneSegment() {
        // Independent corroborator (7500 at 50% = 15000) and a
        // majority jump segment sloping to 15000, but the
        // majority's next segment slopes normally to 7500:
        // aggregate majority slope is 11250, not the
        // candidate. One segment must not satisfy
        // majority-own-slope while the rest contradict it.
        val t0 = 1_000_000L
        val samples = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 61, true, false, 4650),
            s(t0 + 30 * 60000, 62, true, false, 4725),
            s(t0 + 40 * 60000, 62, true, false, 4725),
            s(t0 + 50 * 60000, 62, true, false, 4725)
        )
        val glitch = Logic.chargingDetail(
            samples, t0, t0 + 50 * 60000, 50, 70, 0, 3000f
        )
        assertNull(glitch.gainedMah)
    }

    @Test
    fun counterResetStillReadsTwoPercentMahNull() {
        // Must-keep reset case: 6000 at 80% -> 4000 at 79% ->
        // 3925 at 78%. Post-reset slope is the true 7500
        // (candidate above the 5063 median), corroborated by
        // the independent pre-reset sample. Used stays
        // 2.0% with mAh honestly null.
        val reset = Logic.periodStats(
            listOf(
                s(0, 80, false, true, 6000),
                s(hour, 79, false, true, 4000),
                s(2 * hour, 78, false, true, 3925)
            ), 0, 2 * hour, false, 0
        )
        assertEquals(2f, reset.totalPercent!!, 0.15f)
        assertNull(reset.totalMah)

        // Lone-witness counter jump-up (v0.4.14 shape) also
        // stays: candidate 7500 below the offset ~11200
        // median, one independent witness, majority counters
        // fit inside 7500. Reads 2.0%, mAh null.
        val jumpUp = Logic.periodStats(
            listOf(
                s(0, 50, true, true, 3750),
                s(hour, 51, true, true, 5750),
                s(2 * hour, 52, true, false, 5825)
            ), 0, 2 * hour, true, 0
        )
        assertEquals(2f, jumpUp.totalPercent!!, 0.15f)
        assertNull(jumpUp.totalMah)
    }
}
