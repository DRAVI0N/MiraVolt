package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.3.1 crash regression: UnknownFormatConversionException (Conversion = '→')
 * from an unescaped literal % in the charging-detail Battery wear format
 * string ("%.3f cycles ($startLevel% → ..."). Every format-producing Logic
 * helper is exercised here so a bad conversion fails the test run, not the app.
 */
class V031Test {

    @Test
    fun wearTextDoesNotCrashAndEscapesPercent() {
        // Exact crash scenario: charging, wear known, levels with literal %.
        assertEquals("0.045 cycles (28% \u2192 33%)", Logic.wearText(0.045f, 28, 33))
        assertEquals("0.000 cycles (0% \u2192 0%)", Logic.wearText(0f, 0, 0))
        assertEquals("1.000 cycles (12% \u2192 100%)", Logic.wearText(1f, 12, 100))
    }

    @Test
    fun allLogicFormatHelpersRun() {
        assertEquals("7:05 AM", Logic.formatWakeTime(7, 5))
        assertEquals("12:00 PM", Logic.formatWakeTime(12, 0))
        assertEquals("12:30 AM", Logic.formatWakeTime(0, 30))
        val report = Logic.reportText(
            level = 33, stateLabel = "Charging", tempC = 36.5f, watts = 12.3f,
            healthPercent = 93f, designMah = 7500, estimatedMah = 7011f,
            cycles = 12.4f, activePerHour = 9.1f, idlePerHour = 0.8f,
            deepSleepPercent = 68, versionName = "0.3.1"
        )
        assertTrue(report.contains("93%"))
        assertTrue(report.contains("%/h"))
        assertFalse(report.contains("%%"))
        val sparse = Logic.reportText(
            level = 20, stateLabel = "Charging", tempC = 30f, watts = 0f,
            healthPercent = null, designMah = 0, estimatedMah = null,
            cycles = null, activePerHour = null, idlePerHour = null,
            deepSleepPercent = null, versionName = "0.3.1"
        )
        assertFalse(sparse.contains("%%"))
    }
}
