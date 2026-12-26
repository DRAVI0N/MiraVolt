package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v0.4.5: article improvements — range, calibration, sag, predictions. */
class V045Test {
    private val day = 86400000L

    @Test fun healthRangeAndTrend() {
        val pts = (0..4).map { it * 10L * day to (7000f - it * 50f) }
        val range = Logic.healthRangeText(pts, 7500)!!
        assertTrue(range.contains("est. range"))
        assertTrue(range.contains("5 sessions"))
        assertNull(Logic.healthRangeText(emptyList(), 7500))
        assertTrue(Logic.healthTrendText(pts, 7500)!!.contains("Falling"))
        // Too short a span: no trend claim.
        assertNull(Logic.healthTrendText(listOf(0L to 7000f, day to 6900f), 7500))
    }

    @Test fun calibrationDueAndGuide() {
        val now = 1000L * day
        assertTrue(Logic.calibrationDue(0L, now))
        assertTrue(Logic.calibrationDue(now - 91 * day, now))
        assertFalse(Logic.calibrationDue(now - 10 * day, now))
        assertTrue(Logic.calibrationGuide(50, false, 0L, now)
            .contains("does not restore"))
        assertTrue(Logic.calibrationGuide(3, false, now, now)
            .contains("plug in"))
    }

    @Test fun voltageSagMathAndGuards() {
        val r = Logic.voltageSag(3900, 3750, -1500)!!
        assertEquals(150, r.sagMv)
        assertEquals(100f, r.resistanceMohm!!, 0.1f)
        assertNull(Logic.voltageSag(0, 3750, -1500))
        assertNull(Logic.voltageSag(3700, 3900, -1500)) // negative sag
        assertNull(Logic.voltageSag(3900, 3750, -1500).let {
            Logic.voltageSag(9000, 3750, -1500) })
    }

    @Test fun partialCyclesAndAgeAnd80() {
        fun sess(gained: Int) = Logic.Session(0, 3600000, 40, 40 + gained,
            10f, 35f, gained * 70f)
        assertEquals(0.6f, Logic.partialCycles(listOf(sess(30), sess(30))), 0.001f)
        assertTrue(Logic.batteryAgeEstimateText(329f, 92f)!!.contains("est."))
        assertNull(Logic.batteryAgeEstimateText(null, 92f))
        val months = Logic.monthsTo80Health(92f, emptyList(), 7500, 329f)!!
        assertTrue(months in 10f..40f)
        assertNull(Logic.monthsTo80Health(79f, emptyList(), 7500, 329f))
        assertNull(Logic.monthsTo80Health(null, emptyList(), 7500, 329f))
    }

    @Test fun tempCorrectionOnlyExtremes() {
        assertEquals(7000f, Logic.tempCorrectedCapacity(7000f, 35f), 0.1f)
        assertTrue(Logic.tempCorrectedCapacity(7000f, 5f) > 7000f)
        assertTrue(Logic.tempCorrectedCapacity(7000f, 48f) < 7000f)
        assertEquals(7000f, Logic.tempCorrectedCapacity(7000f, Float.NaN), 0.1f)
    }

    @Test fun warningsShutdownHeatSelfDischarge() {
        val w = Logic.warningSigns(75f, 46f, 2f, 2, 900f)
        assertEquals(5, w.size)
        assertTrue(Logic.warningSigns(95f, 35f, 0.5f, 0, 100f).isEmpty())
        assertTrue(Logic.possibleSuddenShutdown(60, 0L + 1, 60 * 60000L, 40))
        assertFalse(Logic.possibleSuddenShutdown(60, 1L, 5 * 60000L, 40))
        assertFalse(Logic.possibleSuddenShutdown(10, 1L, 60 * 60000L, 2))
        assertTrue(Logic.chargerHeatLabel(46f).contains("very hot"))
        assertTrue(Logic.chargerHeatLabel(null).contains("learning"))
        assertNull(Logic.selfDischargePerNight(emptyList(), 1000L * day, 7500))
    }

    @Test fun newKeysBackupSafe() {
        assertTrue(Logic.isValidSettingValue("alert_limit80_on", true))
        assertTrue(Logic.isValidSettingValue("calibration_reminder_on", false))
        assertTrue(Logic.isValidSettingValue("calibration_last_ms", 0))
        assertEquals(0L, Logic.normalizeImportedSetting("calibration_last_ms", 0))
        assertTrue(Logic.isValidSettingValue("shutdown_log", "1,60,40"))
        assertFalse(Logic.isValidSettingValue("shutdown_log", "x".repeat(20001)))
        // Sag readings are transient (last_ prefix): never exported.
        assertFalse(Logic.isExportableSettingKey("last_sag_rest_mv"))
        val cats = Logic.settingsCategories.flatMap { it.second }
        assertTrue("alert_limit80_on" in cats)
        assertTrue("calibration_reminder_on" in cats)
        assertEquals(cats.size, cats.toSet().size)
    }

    @Test fun passportExtraLines() {
        val text = Logic.passportText(92f, 6900f, 7500, 329f, "", null,
            "25 Dec 2026", listOf("Health range: 90-94% (est. range, 5 sessions)"))
        assertTrue(text.contains("Health range"))
        assertTrue(text.contains("not a lab measurement"))
    }
}
