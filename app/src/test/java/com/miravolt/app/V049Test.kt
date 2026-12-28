package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.4.9: health bina Shizuku (discharge + full-charge counter +
 * voltage cross-check, weighted, single source never sets health),
 * MiraSoft font swap (source-level), MiraHz reference dock glow.
 * Design 7500 mAh unless stated.
 */
class V049Test {

    private val hour = 3600000L
    private fun sess(end: Long, gained: Int, mah: Float) =
        Logic.Session(end - hour, end, 20, 20 + gained, 10f, 35f, mah)

    /** Discharge run: level 100 -> 50 in 5 steps, counter drops with it. */
    private fun dischargeRun(
        startT: Long, startLevel: Int, startMah: Int,
        levelStep: Int, mahStep: Int, steps: Int,
        voltageMv: Int = 0, coarse: Boolean = false, screenOn: Boolean = true
    ): List<Logic.Sample> = (0..steps).map { i ->
        Logic.Sample(
            startT + i * hour, startLevel - i * levelStep, false, 34f,
            screenOn, startMah - i * mahStep, 0f, voltageMv, coarse
        )
    }

    @Test fun counterGlitchGuardShared() {
        // Counter drop implying 40% while level dropped 5%: glitch.
        assertTrue(Logic.isCounterGlitch(3000f, 5, 7500))
        assertNull(Logic.guardedCounterDropPct(3000, 5, 7500))
        // Sane: 375 mAh = 5% of 7500, level dropped 5.
        assertFalse(Logic.isCounterGlitch(375f, 5, 7500))
        assertEquals(5f, Logic.guardedCounterDropPct(375, 5, 7500)!!, 0.01f)
        // Tolerance edge: level+3 exactly passes, just over fails.
        assertFalse(Logic.isCounterGlitch(600f, 5, 7500)) // 8% = 5+3
        assertTrue(Logic.isCounterGlitch(675f, 5, 7500)) // 9% > 5+3
        // Bad reference capacity: guard refuses.
        assertTrue(Logic.isCounterGlitch(100f, 5, 0))
        assertNull(Logic.guardedCounterDropPct(100, 5, 0))
    }

    @Test fun flatLevelSaneCounterStillCounts() {
        // Level flat at 80, counter drops 75 mAh (1%): fractional % kept.
        assertEquals(1f, Logic.guardedCounterDropPct(75, 0, 7500)!!, 0.01f)
        val samples = listOf(
            Logic.Sample(100 * hour, 80, false, 34f, true, 6000),
            Logic.Sample(100 * hour + 600000, 80, false, 34f, true, 5925)
        )
        assertEquals(6f, Logic.drainStats(samples, 7500).activePerHour!!, 0.01f)
    }

    @Test fun dischargeRunCapacityCandidate() {
        // 100->50%, counter 7000->3500: capacity 7000 (93% health).
        val samples = dischargeRun(0, 100, 7000, 10, 700, 5)
        val cands = Logic.dischargeHealthCandidates(samples, 7500)
        assertEquals(1, cands.size)
        assertEquals(7000f, cands[0].capacityMah, 1f)
        assertEquals("Discharge", cands[0].source)
        assertEquals(50, cands[0].spanPercent)
        // Small span (<20%) is not a health source.
        val small = dischargeRun(0, 100, 7000, 5, 350, 2)
        assertTrue(Logic.dischargeHealthCandidates(small, 7500).isEmpty())
    }

    @Test fun dischargeGlitchSegmentDropped() {
        // Counter reset mid-run: 7000 -> 6300 -> 100 (glitch) -> 4900...
        // Clean segments: 100->90 (700) and 70->50 (1400) = 2100/30% = 7000.
        val samples = listOf(
            Logic.Sample(0, 100, false, 34f, true, 7000),
            Logic.Sample(hour, 90, false, 34f, true, 6300),
            Logic.Sample(2 * hour, 80, false, 34f, true, 100),
            Logic.Sample(3 * hour, 70, false, 34f, true, 6300),
            Logic.Sample(4 * hour, 60, false, 34f, true, 5600),
            Logic.Sample(5 * hour, 50, false, 34f, true, 4900)
        )
        val cands = Logic.dischargeHealthCandidates(samples, 7500)
        assertEquals(1, cands.size)
        assertEquals(7000f, cands[0].capacityMah, 1f)
    }

    @Test fun singleSourceNeverSetsHealth() {
        val one = Logic.healthEstimate(
            listOf(sess(hour, 50, 3500f)), designMah = 7500)
        assertNull(one.estimatedMah)
        assertEquals(1, one.sourceCount)
        assertEquals("Learning", one.confidenceLabel)
        // One discharge source alone also stays Learning.
        // Start below 100 so no full-charge candidate joins in.
        val dis = Logic.healthEstimate(
            emptyList(), 7500, dischargeRun(0, 90, 6300, 10, 700, 5))
        assertNull(dis.estimatedMah)
        assertEquals(1, dis.dischargeSources)
        // Two sources: number appears, labelled Estimated.
        val two = Logic.healthEstimate(
            listOf(sess(hour, 50, 3500f), sess(2 * hour, 50, 3400f)),
            designMah = 7500)
        assertEquals(6900f, two.estimatedMah!!, 1f)
        assertEquals("Estimated", two.confidenceLabel)
        assertEquals(2, two.sourceCount)
    }

    @Test fun suspectBothSidesNeedThreeAgreeing() {
        // Low suspect (<60%): 2 sources excluded, 3 agreeing accepted.
        val low2 = Logic.healthEstimate(
            listOf(sess(hour, 50, 1600f), sess(2 * hour, 50, 1650f)),
            designMah = 7500)
        assertNull(low2.estimatedMah)
        val low3 = Logic.healthEstimate(
            listOf(
                sess(hour, 50, 1600f), sess(2 * hour, 50, 1650f),
                sess(3 * hour, 50, 1550f)
            ), designMah = 7500)
        assertTrue(low3.estimatedMah != null)
        assertTrue(low3.estimatedMah!! < 4500f)
        // High suspect (>110% = 8250): same rule.
        val high2 = Logic.healthEstimate(
            listOf(sess(hour, 50, 4300f), sess(2 * hour, 50, 4350f)),
            designMah = 7500)
        assertNull(high2.estimatedMah)
        val high3 = Logic.healthEstimate(
            listOf(
                sess(hour, 50, 4300f), sess(2 * hour, 50, 4350f),
                sess(3 * hour, 50, 4250f)
            ), designMah = 7500)
        assertTrue(high3.estimatedMah != null)
        // Bounds: >130% rejected outright even with 3 agreeing.
        val absurd = Logic.healthEstimate(
            listOf(
                sess(hour, 50, 5500f), sess(2 * hour, 50, 5500f),
                sess(3 * hour, 50, 5500f)
            ), designMah = 7500)
        assertNull(absurd.estimatedMah)
        assertEquals(0, absurd.sourceCount)
    }

    @Test fun biggerSpanWeighsMore() {
        // 80% span implying 7000 vs 20% span implying 6000:
        // weighted median follows the big span, not the plain average.
        val est = Logic.healthEstimate(
            listOf(sess(hour, 80, 5600f), sess(2 * hour, 20, 1200f)),
            designMah = 7500)
        assertEquals(7000f, est.estimatedMah!!, 1f)
        // Equal spans: median of the two.
        val eq = Logic.healthEstimate(
            listOf(sess(hour, 50, 3500f), sess(2 * hour, 50, 3000f)),
            designMah = 7500)
        assertEquals(6500f, eq.estimatedMah!!, 1f)
    }

    @Test fun fullChargeCounterCandidateHighWeight() {
        // At 100% counter reads 6900: capacity candidate 6900, weight 150.
        val samples = listOf(
            Logic.Sample(0, 100, true, 34f, false, 6880),
            Logic.Sample(hour / 2, 100, true, 34f, false, 6900),
            Logic.Sample(hour, 100, false, 34f, false, 6920)
        )
        val cands = Logic.fullChargeCandidates(samples, 7500)
        assertEquals(1, cands.size)
        assertEquals(6900f, cands[0].capacityMah, 1f)
        assertEquals(150f, cands[0].weight, 0.01f)
        // Full counter + one charging session = 2 sources, health sets,
        // weighted toward the full-charge counter.
        val est = Logic.healthEstimate(
            listOf(sess(10 * hour, 50, 3000f)), 7500, samples)
        assertEquals(1, est.fullChargeSources)
        assertEquals(6900f, est.estimatedMah!!, 1f)
        // Absurd full counter (>130% design) is not a candidate.
        val bad = listOf(Logic.Sample(0, 100, true, 34f, false, 12000))
        assertTrue(Logic.fullChargeCandidates(bad, 7500).isEmpty())
    }

    @Test fun voltageCrossCheckCoarseSkipped() {
        // Whole-volts (OPPO): never a fake precise check.
        assertNull(Logic.restVoltagePercent(4000, coarse = true))
        assertNull(Logic.restVoltagePercent(4000, coarse = false))
        assertNull(Logic.restVoltagePercent(0, coarse = false))
        val coarseSamples = dischargeRun(
            0, 100, 7000, 10, 700, 5,
            voltageMv = 4000, coarse = true, screenOn = false)
        val check = Logic.voltageCrossCheck(coarseSamples)
        assertEquals(1f, check.weightFactor, 0.01f)
        assertTrue(check.label.contains("whole volts"))
        // Discharge candidate still counts (check skipped, not failed).
        assertEquals(
            1, Logic.dischargeHealthCandidates(coarseSamples, 7500).size)
    }

    @Test fun voltageMismatchDownweightsAndRejects() {
        // Rest voltage 3850mV ~= 50% but level says 90%: large mismatch.
        assertEquals(50f, Logic.restVoltagePercent(3850, false)!!, 0.1f)
        assertEquals(100f, Logic.restVoltagePercent(4200, false)!!, 0.1f)
        val badRest = (0..4).map { i ->
            Logic.Sample(i * hour, 90 - i, false, 34f, false, 6000, 0f, 3850)
        }
        val check = Logic.voltageCrossCheck(badRest)
        assertEquals(0f, check.weightFactor, 0.01f)
        assertTrue(check.label.contains("rejected"))
        // Matching rest voltage passes at full weight.
        val goodRest = listOf(
            Logic.Sample(0, 50, false, 34f, false, 3500, 0f, 3850),
            Logic.Sample(hour, 80, false, 34f, false, 5600, 0f, 4000)
        )
        val good = Logic.voltageCrossCheck(goodRest)
        assertEquals(1f, good.weightFactor, 0.01f)
        assertTrue(good.label.contains("passed"))
    }

    @Test fun confidenceRangeAndSourcesText() {
        // 5 agreeing big sources, tight spread: Verified + tight range.
        val sessions = (1..5).map { sess(it * hour, 80, 5600f) }
        val est = Logic.healthEstimate(sessions, designMah = 7500)
        assertEquals("Verified", est.confidenceLabel)
        assertEquals(7000f, est.estimatedMah!!, 1f)
        val range = Logic.healthRangeText(est, 7500)!!
        assertTrue(range.contains("est. range"))
        assertTrue(range.contains("5 sources"))
        assertTrue(est.rangeHighPercent!! - est.rangeLowPercent!! <= 4f)
        assertTrue(est.sourcesText.contains("5 charging"))
        // Learning state has no range number to fake.
        val learning = Logic.healthEstimate(emptyList(), 7500)
        assertNull(learning.estimatedMah)
        assertNull(Logic.healthRangeText(learning, 7500))
        assertEquals("Learning", learning.confidenceLabel)
    }

    @Test fun historyRowVoltageRoundTrip() {
        val rows = listOf(
            mapOf<String, Any?>(
                "t" to 1000L, "l" to 80, "c" to false, "temp" to 34.0,
                "s" to false, "mah" to 6000, "mv" to 4000, "vc" to true
            ),
            // Old row without voltage fields still parses.
            mapOf<String, Any?>(
                "t" to 2000L, "l" to 79, "c" to false, "temp" to 34.0
            ),
            // Bad voltage type: row skipped, others kept.
            mapOf<String, Any?>(
                "t" to 3000L, "l" to 78, "c" to false, "temp" to 34.0,
                "mv" to "high"
            )
        )
        val parsed = Logic.parseHistoryRows(rows)
        assertEquals(2, parsed.items.size)
        assertEquals(1, parsed.badRows)
        assertEquals(4000, parsed.items[0].voltageMv)
        assertTrue(parsed.items[0].voltageCoarse)
        assertEquals(0, parsed.items[1].voltageMv)
        assertFalse(parsed.items[1].voltageCoarse)
        assertFalse(Logic.isValidHistorySample(
            1000, 80, 34.0, 6000, 2000, null, 99999))
    }

    @Test fun dockGlowReferenceValues() {
        // NEW MiraHz MainScreen MiraDock: alpha default branch
        // 0.34 light / 0.42 dark (+0.08 dark), shadow-intensity
        // branches 0 / 0.44 / 0.54, stops 0/0.55/1 (mid x0.45),
        // radiusX fixed 74dp, tilt -8, scaleY 0.58, spill outside.
        assertEquals(0.34f, Logic.dockGlowAlpha(), 0.0001f)
        assertEquals(0.42f, Logic.dockGlowAlpha(dark = true), 0.0001f)
        assertEquals(0f, Logic.dockGlowAlpha(0), 0.0001f)
        assertEquals(0f, Logic.dockGlowAlpha(0, dark = true), 0.0001f)
        assertEquals(0.44f, Logic.dockGlowAlpha(10), 0.0001f)
        assertEquals(0.52f, Logic.dockGlowAlpha(10, dark = true), 0.0001f)
        assertEquals(0.54f, Logic.dockGlowAlpha(16), 0.0001f)
        val light = Logic.dockGlowAlphas(false)
        assertEquals(87, light[0]) // 0.34*255
        assertEquals(39, light[1]) // x0.45
        assertEquals(0, light[2])
        val dark = Logic.dockGlowAlphas(true)
        assertEquals(107, dark[0]) // 0.42*255
        assertEquals(48, dark[1]) // x0.45
        assertEquals(0, dark[2])
        assertEquals(74f, Logic.dockGlowRadiusDp(), 0.01f)
        assertEquals(74f, Logic.dockGlowRadiusDp(67f), 0.01f)
        val (hx, hy) = Logic.dockGlowHalfExtents(67f, 72f)
        assertTrue("hx=$hx", hx in 73f..74f)
        // Spill: vertical half-extent beats half the 72dp dock,
        // so the fade finishes OUTSIDE the dock (no hard clip).
        assertTrue("hy=$hy", hy in 43f..44f)
        assertTrue("hy=$hy", hy > 36f)
        // Selected colour lerp(accentReadable, accent, .45/.25).
        val accent = 0xFF7C00E6.toInt()
        val readable = 0xFF000000.toInt()
        assertEquals(
            Logic.blendArgb(readable, accent, 0.45),
            Logic.dockSelectedColor(accent, readable, false))
        assertEquals(
            Logic.blendArgb(readable, accent, 0.25),
            Logic.dockSelectedColor(accent, readable, true))
    }

    @Test fun fullChargeTwoSampleClusterUsesMedianNotMax() {
        // 2 samples, one high glitch: median/average of the pair,
        // never the max (7600 would inflate capacity/health).
        val pair = listOf(
            Logic.Sample(0, 100, true, 34f, false, 6800),
            Logic.Sample(hour / 2, 100, true, 34f, false, 7600)
        )
        val cands = Logic.fullChargeCandidates(pair, 7500)
        assertEquals(1, cands.size)
        assertEquals(7200f, cands[0].capacityMah, 1f)
        // Single sample is itself; 4 samples average the middle two.
        val single = listOf(Logic.Sample(0, 100, true, 34f, false, 6900))
        assertEquals(
            6900f,
            Logic.fullChargeCandidates(single, 7500)[0].capacityMah, 1f)
        val four = listOf(6700, 6800, 7000, 7600).mapIndexed { i, mah ->
            Logic.Sample(i * hour / 2, 100, true, 34f, false, mah)
        }
        assertEquals(
            6900f,
            Logic.fullChargeCandidates(four, 7500)[0].capacityMah, 1f)
    }
}
