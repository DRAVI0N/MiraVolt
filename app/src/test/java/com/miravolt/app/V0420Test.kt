package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * v0.4.20 Chowkidar FAIL fix probes (count variant of the
 * v0.4.19 hole). The 0.4.19 guard keyed the 2%-slope
 * requirement on how many samples backed the candidate
 * (3+), so a glitch pair or a single witness plus a strict
 * sane majority (5-6 derived votes) whose only level move
 * was one 1% stuck/jump segment still overrode the
 * majority. Each hole test failed on the 0.4.19 logic
 * first. Design capacity 0 = unknown, so the guard
 * reference must be derived from the samples.
 */
class V0420Test {

    private val hour = 3600000L
    private fun s(
        t: Long, level: Int, charging: Boolean, screen: Boolean,
        mah: Int? = null
    ) = Logic.Sample(t, level, charging, 30f, screen, mah)

    @Test
    fun abovePairJumpSegmentDoesNotDefeatStrictMajority() {
        // Glitch pair derived 15000 x2 (7500 at 50% twice),
        // sane majority derived ~7500/7622 x5 whose only
        // level move is one jump segment (4500 at 60% ->
        // 4650 at 61%, slope 15000). Median 7622. On 0.4.19
        // the pair corroborated the candidate and the 1%
        // jump segment satisfied majority-own-slope because
        // the 2% requirement only applied with 3+ candidate
        // samples: glitch gain 3000 mAh for +20% was
        // accepted against the strict majority.
        val t0 = 1_000_000L
        val samples = listOf(
            s(t0, 50, true, true, 7500),
            s(t0 + 10 * 60000, 50, true, true, 7500),
            s(t0 + 20 * 60000, 60, true, false, 4500),
            s(t0 + 30 * 60000, 61, true, false, 4650),
            s(t0 + 40 * 60000, 61, true, false, 4650),
            s(t0 + 50 * 60000, 61, true, false, 4650),
            s(t0 + 60 * 60000, 61, true, false, 4650)
        )
        assertNull(
            Logic.chargingDetail(
                samples, t0, t0 + 60 * 60000, 50, 70, 0, 3000f
            ).gainedMah
        )
        assertEquals(
            1500f,
            Logic.chargingDetail(
                samples, t0, t0 + 60 * 60000, 50, 70, 0, 1500f
            ).gainedMah!!, 1f
        )
        // Majority of 6 (one more duplicate) is the same.
        val majority6 = samples +
            s(t0 + 70 * 60000, 61, true, false, 4650)
        assertNull(
            Logic.chargingDetail(
                majority6, t0, t0 + 70 * 60000, 50, 70, 0, 3000f
            ).gainedMah
        )
        assertEquals(
            1500f,
            Logic.chargingDetail(
                majority6, t0, t0 + 70 * 60000, 50, 70, 0, 1500f
            ).gainedMah!!, 1f
        )

        // Discharge mirror: glitch pair first, then the sane
        // majority with one jump drop (4650 at 61% -> 4500
        // at 60%). Against the sane ~7500 reference the
        // 150 mAh drop reads 2.0%, not the 1.0% the 15000
        // candidate read on 0.4.19.
        val discharge = Logic.periodStats(
            listOf(
                s(0, 50, false, false, 7500),
                s(10 * 60000, 50, false, false, 7500),
                s(20 * 60000, 61, false, false, 4650),
                s(30 * 60000, 60, false, false, 4500),
                s(40 * 60000, 60, false, false, 4500),
                s(50 * 60000, 60, false, false, 4500),
                s(60 * 60000, 60, false, false, 4500)
            ), 0, 60 * 60000, false, 0
        )
        assertEquals(2f, discharge.totalPercent!!, 0.1f)
        assertEquals(150f, discharge.totalMah!!, 1f)
    }

    @Test
    fun belowPairStuckSegmentDoesNotDefeatStrictMajority() {
        // Sane majority derived ~7500/7261 x5 at low level
        // (1500 at 20% -> 1525 at 21%, one stuck segment
        // sloping to 2500), then a stale glitch pair derived
        // 2500 x2 (1250 at 50% twice). Median 7261, and the
        // majority counters (1500/1525) fit inside the 2500
        // candidate, so the physics check cannot save it.
        // On 0.4.19 the pair corroborated the candidate,
        // the 1% stuck segment satisfied majority-own-slope
        // (2% rule needed 3+ candidate samples), sane gain
        // 1500 read null and glitch 500 was accepted.
        val t0 = 1_000_000L
        val samples = listOf(
            s(t0, 20, true, false, 1500),
            s(t0 + 10 * 60000, 21, true, false, 1525),
            s(t0 + 20 * 60000, 21, true, false, 1525),
            s(t0 + 30 * 60000, 21, true, false, 1525),
            s(t0 + 40 * 60000, 21, true, false, 1525),
            s(t0 + 50 * 60000, 50, true, true, 1250),
            s(t0 + 60 * 60000, 50, true, true, 1250)
        )
        assertEquals(
            1500f,
            Logic.chargingDetail(
                samples, t0, t0 + 60 * 60000, 20, 40, 0, 1500f
            ).gainedMah!!, 1f
        )
        assertNull(
            Logic.chargingDetail(
                samples, t0, t0 + 60 * 60000, 20, 40, 0, 500f
            ).gainedMah
        )

        // Discharge mirror: sane majority first (1525 at
        // 21% -> 1500 at 20%, one stuck 25 mAh / 1%
        // segment), then a glitch pair derived 2500 (525 at
        // 21% twice). Against the sane ~7500 reference Used
        // is ~0.33% (25 mAh), not the 1.0% the 2500
        // candidate read on 0.4.19.
        val discharge = Logic.periodStats(
            listOf(
                s(0, 21, false, false, 1525),
                s(10 * 60000, 20, false, false, 1500),
                s(20 * 60000, 20, false, false, 1500),
                s(30 * 60000, 20, false, false, 1500),
                s(40 * 60000, 20, false, false, 1500),
                s(50 * 60000, 21, false, false, 525),
                s(60 * 60000, 21, false, false, 525)
            ), 0, 60 * 60000, false, 0
        )
        assertEquals(0.33f, discharge.totalPercent!!, 0.1f)
        assertEquals(25f, discharge.totalMah!!, 1f)
    }

    @Test
    fun singleWitnessStuckSegmentDoesNotDefeatStrictMajority() {
        // Single glitch witness derived 5000 (3000 at 60%),
        // sane majority derived ~7500/7459 x5 whose only
        // level move is one stuck segment (4500 at 60% ->
        // 4550 at 61%, slope 5000). Median 7459, majority
        // counters fit inside the 5000 candidate. On 0.4.19
        // the lone witness corroborated the candidate and
        // the 1% stuck segment satisfied majority-own-slope:
        // sane gain 1500 read null, glitch 1000 accepted.
        val t0 = 1_000_000L
        val samples = listOf(
            s(t0, 60, true, true, 3000),
            s(t0 + 10 * 60000, 60, true, false, 4500),
            s(t0 + 20 * 60000, 61, true, false, 4550),
            s(t0 + 30 * 60000, 61, true, false, 4550),
            s(t0 + 40 * 60000, 61, true, false, 4550),
            s(t0 + 50 * 60000, 61, true, false, 4550)
        )
        assertEquals(
            1500f,
            Logic.chargingDetail(
                samples, t0, t0 + 50 * 60000, 60, 80, 0, 1500f
            ).gainedMah!!, 1f
        )
        assertNull(
            Logic.chargingDetail(
                samples, t0, t0 + 50 * 60000, 60, 80, 0, 1000f
            ).gainedMah
        )
        // A majority of 3 is already a majority: one 1%
        // stuck segment must not flip it either. Only the
        // majority-of-2 reset/jump-up shapes (below) may
        // override on a single 1% slope segment.
        val majority3 = samples.take(4)
        assertEquals(
            1500f,
            Logic.chargingDetail(
                majority3, t0, t0 + 30 * 60000, 60, 80, 0, 1500f
            ).gainedMah!!, 1f
        )
        assertNull(
            Logic.chargingDetail(
                majority3, t0, t0 + 30 * 60000, 60, 80, 0, 1000f
            ).gainedMah
        )

        // Discharge mirror: single witness first, then the
        // sane majority with one stuck drop (4550 at 61% ->
        // 4500 at 60%). Against the sane ~7500 reference the
        // 50 mAh drop reads ~0.67%, not the 1.0% the 5000
        // candidate read on 0.4.19.
        val discharge = Logic.periodStats(
            listOf(
                s(0, 60, false, false, 3000),
                s(10 * 60000, 61, false, false, 4550),
                s(20 * 60000, 60, false, false, 4500),
                s(30 * 60000, 60, false, false, 4500),
                s(40 * 60000, 60, false, false, 4500),
                s(50 * 60000, 60, false, false, 4500)
            ), 0, 50 * 60000, false, 0
        )
        assertEquals(0.67f, discharge.totalPercent!!, 0.1f)
        assertEquals(50f, discharge.totalMah!!, 1f)
    }

    @Test
    fun majorityOfTwoResetAndJumpUpStillOverride() {
        // Must-keep counter-reset case: 6000 at 80% -> 4000
        // at 79% -> 3925 at 78%. The post-reset majority is
        // only 2 derived votes (~5063) sloping to the true
        // 7500 over 1%, corroborated by the independent
        // pre-reset sample. Used stays 2.0%, mAh null.
        val reset = Logic.periodStats(
            listOf(
                s(0, 80, false, true, 6000),
                s(hour, 79, false, true, 4000),
                s(2 * hour, 78, false, true, 3925)
            ), 0, 2 * hour, false, 0
        )
        assertEquals(2f, reset.totalPercent!!, 0.15f)
        assertNull(reset.totalMah)

        // Must-keep lone-witness counter jump-up: 3750 at
        // 50% -> 5750 at 51% -> 5825 at 52%. The offset
        // majority is only 2 derived votes (~11200) sloping
        // to the true 7500 over 1%. Reads 2.0%, mAh null.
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
