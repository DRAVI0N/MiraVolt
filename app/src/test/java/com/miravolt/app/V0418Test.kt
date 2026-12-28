package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * v0.4.18 Chowkidar round-4 FAIL fix probes. Each test failed
 * on the 0.4.17 logic first. Design capacity 7500 unless stated
 * (design/capacity 0 = unknown, reference must be derived).
 */
class V0418Test {

    private val hour = 3600000L
    private fun s(
        t: Long, level: Int, charging: Boolean, screen: Boolean,
        mah: Int? = null
    ) = Logic.Sample(t, level, charging, 30f, screen, mah)

    @Test
    fun glitchPairCandidateDoesNotDefeatSaneMajority() {
        // Hole 1, discharge: a consistent glitch pair
        // (2000 at 80% -> 1975 at 79%) is the ONLY segment
        // with a level move, so its slope candidate
        // (25 mAh / 1% = 2500) was the lone candidate and
        // beat the sane majority (5925/5850/5775 at 79%,
        // derived ~7500). Level dropped 1% and the counter
        // segments sum 175 mAh, so Used read "7.0% (175 mAh)"
        // against the 2500 reference. The sane majority
        // reference (~7310 median) must win: ~2.4% (175 mAh).
        val discharge = Logic.periodStats(
            listOf(
                s(0, 80, false, false, 2000),
                s(60000, 79, false, false, 1975),
                s(120000, 79, false, false, 5925),
                s(120000 + hour, 79, false, false, 5850),
                s(120000 + 2 * hour, 79, false, false, 5775)
            ), 0, 120000 + 2 * hour, false, 0
        )
        assertEquals(2.4f, discharge.totalPercent!!, 0.15f)
        assertEquals(175f, discharge.totalMah!!, 1f)

        // Hole 1, charging: same glitch pair (1250 at 50% ->
        // 1275 at 51%, candidate 2500) before a sane majority
        // (~7500 derived, flat 75 mAh segments). The lone
        // candidate set the reference to 2500 and a sane
        // direct gain of 1500 mAh for +20% was rejected.
        val t0 = 1_000_000L
        val charging = Logic.chargingDetail(
            listOf(
                s(t0, 50, true, true, 1250),
                s(t0 + 10 * 60000, 51, true, true, 1275),
                s(t0 + 20 * 60000, 51, true, true, 3825),
                s(t0 + 30 * 60000, 51, true, false, 3900),
                s(t0 + 40 * 60000, 51, true, false, 3975)
            ), t0, t0 + hour, 50, 70, 0, 1500f
        )
        assertEquals(1500f, charging.gainedMah!!, 1f)

        // Variant: sane majority is static (5250 at 70% three
        // times, no segment delta to vote with). Majority
        // count alone must still beat the lone glitch-pair
        // candidate; the sane 1500 mAh gain counts.
        val staticSane = Logic.chargingDetail(
            listOf(
                s(t0, 50, true, true, 1250),
                s(t0 + 10 * 60000, 51, true, true, 1275),
                s(t0 + 30 * 60000, 70, true, false, 5250),
                s(t0 + 40 * 60000, 70, true, false, 5250),
                s(t0 + 50 * 60000, 70, true, false, 5250)
            ), t0, t0 + hour, 50, 70, 0, 1500f
        )
        assertEquals(1500f, staticSane.gainedMah!!, 1f)
    }

    @Test
    fun twoDisagreeingSamplesGiveHonestNull() {
        // Hole 2: only two charging counter samples and they
        // disagree — 3750 at 50% (derived 7500) and 14000 at
        // 70% (derived 20000). The upper median picked 20000,
        // so a glitch direct gain of 4000 mAh for +20% was
        // accepted. Two disagreeing samples have no majority:
        // the reference is honestly null and the gain, which
        // cannot be guarded, reads null too.
        val t0 = 1_000_000L
        val glitch = Logic.chargingDetail(
            listOf(
                s(t0, 50, true, true, 3750),
                s(t0 + hour, 70, true, false, 14000)
            ), t0, t0 + hour, 50, 70, 0, 4000f
        )
        assertNull(glitch.gainedMah)
        assertNull(glitch.screenOnMah)
        assertNull(glitch.screenOffMah)

        // Opposite disagreement (1250 at 50% = 2500 vs 5250
        // at 70% = 7500): from the data alone neither sample
        // is provably the sane one, so even a gain that would
        // be sane against 7500 cannot be guarded — honest
        // null, never a coin-flip reference.
        val ambiguous = Logic.chargingDetail(
            listOf(
                s(t0, 50, true, true, 1250),
                s(t0 + hour, 70, true, false, 5250)
            ), t0, t0 + hour, 50, 70, 0, 1500f
        )
        assertNull(ambiguous.gainedMah)
        assertNull(ambiguous.screenOnMah)
        assertNull(ambiguous.screenOffMah)
    }
}
