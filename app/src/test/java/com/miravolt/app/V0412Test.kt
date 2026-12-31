package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.4.12 deep re-audit probes. Each test was written against the
 * 0.4.11 logic first and failed there (see PLAN_v0.4.12.md).
 * Design capacity 7500 mAh unless stated.
 */
class V0412Test {

    private val hour = 3600000L
    private fun s(
        t: Long, level: Int, charging: Boolean, screen: Boolean,
        mah: Int? = null
    ) = Logic.Sample(t, level, charging, 30f, screen, mah)

    @Test
    fun periodStatsMixedCounterSegmentsKeepLevelDrop() {
        // Segment 1 has a sane counter (75 mAh = 1%), segment 2 has
        // NO counter reading (intermittent reporter / old sample)
        // and level fell 3%. Used must be ~4%, not 1%: a missing
        // counter must fall back to level % for that segment even
        // when other segments have counter data.
        val p = Logic.periodStats(
            listOf(
                s(0, 80, false, true, 6000),
                s(hour, 79, false, false, 5925),
                s(2 * hour, 76, false, false, null)
            ), 0, 2 * hour, false, 7500
        )
        assertEquals(4f, p.totalPercent!!, 0.15f)
        assertTrue(p.unknownPercent!! > 2f) // v0.4.36 gap bucket
    }

    @Test
    fun periodStatsCounterRisingWhileDischargingFallsBackToLevel() {
        // Counter reset UP while discharging (6000 -> 6500) while
        // level fell 3%: that segment is a glitch, its drain is the
        // level drop, not 0. Next sane segment 75 mAh = 1%.
        val p = Logic.periodStats(
            listOf(
                s(0, 80, false, true, 6000),
                s(hour, 77, false, true, 6500),
                s(2 * hour, 76, false, true, 6425)
            ), 0, 2 * hour, false, 7500
        )
        assertEquals(4f, p.totalPercent!!, 0.15f)
    }

    @Test
    fun chargingDetailSparseLongGapAndCounterReset() {
        // Sparse sampling while charging screen-off: one 2h gap,
        // level 50 -> 80, counter +2250. Screen split must not read
        // 0/0 just because the segment is longer than 30 minutes.
        val t0 = 1_000_000L
        val d = Logic.chargingDetail(
            listOf(
                s(t0, 50, true, false, 3750),
                s(t0 + 2 * hour, 80, true, false, 6000)
            ), t0, t0 + 2 * hour, 50, 80, 7500, null
        )
        assertEquals(0, d.screenOffPercent) // v0.4.36 gap unknown
        assertEquals(30, d.unknownPercent)
        assertEquals(2250f, d.gainedMah!!, 1f)
        // Counter reset DOWN while charging (3750 -> 3200, level
        // +3%) then sane +150: gained mAh must include the level
        // fallback for the reset segment, not just 150.
        val d2 = Logic.chargingDetail(
            listOf(
                s(t0, 50, true, false, 3750),
                s(t0 + 10 * 60000, 53, true, false, 3200),
                s(t0 + 20 * 60000, 55, true, false, 3350)
            ), t0, t0 + 20 * 60000, 50, 55, 7500, null
        )
        // 3% of 7500 = 225 (level fallback) + 150 sane = 375.
        assertEquals(375f, d2.gainedMah!!, 1f)
    }

    @Test
    fun sessionChargeMahPrefersDirectCounterOverClosestToDesign() {
        // Degraded battery (true ~6000): direct plug->unplug counter
        // delta is the full-coverage witness: 2400 mAh for +40%.
        // A scaled partial-coverage candidate implying 7000 (closer
        // to design 7500) must not beat it — picking closest to
        // design pushes every degraded battery toward 100% health.
        val samples = listOf(
            s(0, 20, true, false, 1200),
            s(hour, 30, true, false, 1900) // +700 over +10% -> scaled 2800
        )
        val mah = Logic.sessionChargeMah(
            0, 2 * hour, 40, 7500,
            directCounterDeltaMah = 2400f, integratedMah = 900f,
            samples = samples
        )
        assertEquals(2400f, mah, 1f)
    }

    @Test
    fun dischargeHealthWorksWithoutDesignCapacity() {
        // Design unknown (0): discharge run 60% -> 30%, counter
        // 4500 -> 2250 (true capacity 7500). The glitch-guard
        // reference must be the estimated full capacity
        // (counter/level), not the remaining counter, or every
        // sane low-level segment reads as a glitch.
        val samples = listOf(
            s(0, 60, false, true, 4500),
            s(hour, 50, false, true, 3750),
            s(2 * hour, 40, false, true, 3000),
            s(3 * hour, 30, false, true, 2250)
        )
        val cands = Logic.dischargeHealthCandidates(samples, 0)
        assertEquals(1, cands.size)
        assertEquals(7500f, cands[0].capacityMah, 50f)
    }

    @Test
    fun periodStartCumulativeRiseInOnePercentStepsResets() {
        // Missed charge sampled as 1%-steps with charging=false
        // (plugged not-charging / status lag): 64 -> 65 -> 66 -> 67
        // then discharge to 60. No single jump is 2%+, but the
        // cumulative rise is a charge event; the stale stored
        // period must not span it.
        val history = listOf(
            s(0, 90, false, true, 6750),
            s(5 * hour, 64, false, true, 4800),
            s(5 * hour + 600000, 65, false, false, 4875),
            s(5 * hour + 1200000, 66, false, false, 4950),
            s(5 * hour + 1800000, 67, false, false, 5025),
            s(6 * hour, 65, false, true, 4875),
            s(7 * hour, 60, false, true, 4500)
        )
        val start = Logic.currentPeriodStart(history, false, 7 * hour, 0)
        assertTrue("start=$start", start >= 5 * hour + 1200000)
        val p = Logic.periodStats(
            history.filter { it.t in start..7 * hour },
            start, 7 * hour, false, 7500
        )
        assertTrue("used=${p.totalPercent}", p.totalPercent!! in 4f..8f)
        // Screenshot regression still exact: charge to 69, now 65.
        val shot = listOf(
            s(0, 100, false, true, 7500),
            s(5 * hour, 40, false, true, 3000),
            s(5 * hour + 1800000, 55, true, false, 4125),
            s(6 * hour, 69, true, false, 5175),
            s(6 * hour + 600000, 68, false, true, 5100),
            s(7 * hour, 65, false, true, 4875)
        )
        assertEquals(
            6 * hour + 600000,
            Logic.currentPeriodStart(shot, false, 7 * hour, 0)
        )
    }

    @Test
    fun healthPercentDoesNotClampDegradedBatteryTo40() {
        // Suspect-agreeing health can be 35% (bounds allow 30%);
        // displaying 40% would be a wrong number, not a guard.
        assertEquals(35f, Logic.healthPercent(2625f, 7500), 0.1f)
        assertEquals(90f, Logic.healthPercent(6750f, 7500), 0.1f)
    }

    @Test
    fun drainStatsEstSotUsesActiveDropOnly() {
        // 1h screen-on drop 5% + 10h screen-off drop 5% (segments
        // <=30m). Est. total SOT at the active rate is ~20h; mixing
        // idle drop into the denominator reads ~10h.
        val samples = mutableListOf<Logic.Sample>()
        var t = 0L; var level = 100; var mah = 7500
        samples += s(t, level, false, true, mah)
        repeat(2) { // 2 x 30m screen-on, -2.5% each via counter
            t += 1800000; mah -= 188; level -= 2
            samples += s(t, level, false, true, mah)
        }
        // Screen-off flip sample (addSample stores screen changes).
        t += 60000
        samples += s(t, level, false, false, mah)
        // Screen-off: level/counter fall another ~5% over 10h.
        repeat(20) {
            t += 1800000; mah -= 19
            if (it % 4 == 3) level -= 1
            samples += s(t, level, false, false, mah)
        }
        val d = Logic.drainStats(samples, 7500)
        val sotH = d.estimatedTotalSotMs!! / 3600000f
        assertTrue("sotH=$sotH active=${d.activePerHour}", sotH in 16f..24f)
    }

    @Test
    fun counterToleranceEdgeAndFlatLevel() {
        // Exactly at tolerance (implied = levelDrop + 3) passes;
        // just above is a glitch. Flat level + sane counter keeps
        // fractional percent (not rounded away).
        // 7500 cap: 300 mAh = 4.0%; level drop 1 -> edge 1+3=4 pass.
        assertEquals(4f, Logic.guardedCounterDropPct(300, 1, 7500)!!, 0.01f)
        assertEquals(null, Logic.guardedCounterDropPct(308, 1, 7500))
        assertEquals(0.5f, Logic.guardedCounterDropPct(38, 0, 7500)!!, 0.02f)
    }

    @Test
    fun backupZeroClearedAndUnknownKeyRules() {
        // Cleared/zero values round-trip types; unknown key rejected.
        assertTrue(Logic.isValidSettingValue("battery_replaced_on", 0))
        assertEquals(0L, Logic.normalizeImportedSetting("battery_replaced_on", 0))
        assertTrue(Logic.isValidSettingValue("total_charged_mah", 0))
        assertEquals(0f, Logic.normalizeImportedSetting("total_charged_mah", 0))
        assertTrue(Logic.isValidSettingValue("design_capacity", 0))
        assertEquals(false, Logic.isValidSettingValue("unknown_future_key", 1))
        assertEquals(false, Logic.isExportableSettingKey("unknown_future_key"))
    }
}
