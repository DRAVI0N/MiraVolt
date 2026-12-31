package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v0.3.0: power stats, heat status, deep sleep, report, on-accent contrast. */
class V030Test {

    private fun s(
        tMin: Long, level: Int = 50, charging: Boolean = false,
        screen: Boolean = true, watts: Float = 0f, temp: Float = 30f
    ) = Logic.Sample(tMin * 60000, level, charging, temp, screen, null, watts)

    @Test
    fun powerStatsPeakAndAvgSplitByCharging() {
        val samples = listOf(
            s(0, charging = true, watts = 10f),
            s(10, charging = true, watts = 20f),
            s(20, charging = false, watts = 2f),
            s(30, charging = false, watts = 4f),
            s(40, charging = false, watts = 0f) // no reading: ignored
        )
        val p = Logic.powerStats(samples)
        assertEquals(20f, p.peakChargingW!!, 0.01f)
        assertEquals(15f, p.avgChargingW!!, 0.01f)
        assertEquals(4f, p.peakDischargingW!!, 0.01f)
        assertEquals(3f, p.avgDischargingW!!, 0.01f)
        assertEquals(4, p.readings)
    }

    @Test
    fun powerStatsEmptyIsHonestNull() {
        val p = Logic.powerStats(listOf(s(0), s(10)))
        assertNull(p.peakChargingW)
        assertNull(p.avgDischargingW)
        assertEquals(0, p.readings)
    }

    @Test
    fun heatStatusThresholds() {
        assertEquals("Normal", Logic.heatStatus(34.9f).label)
        assertEquals("Warm", Logic.heatStatus(35f).label)
        assertEquals("Warm", Logic.heatStatus(39.9f).label)
        assertEquals("Hot", Logic.heatStatus(40f).label)
        assertEquals("Overheating", Logic.heatStatus(45f).label)
        assertTrue(Logic.heatStatus(46f).advice.isNotEmpty())
        assertEquals(0, Logic.heatStatus(30f).level)
        assertEquals(3, Logic.heatStatus(50f).level)
    }

    @Test
    fun deepSleepRatioAndLongestStretch() {
        // Discharging: 1h screen on, then 3h screen off (10-min samples).
        val samples = mutableListOf<Logic.Sample>()
        for (m in 0..60 step 10) samples.add(s(m.toLong(), screen = true))
        for (m in 70..240 step 10) samples.add(s(m.toLong(), screen = false))
        val d = Logic.deepSleep(samples, nowMs = 240 * 60000L)
        assertTrue(d.observedMs > 0)
        assertEquals(70, d.screenOffPercent) // 170 of 240 min (60-70 segment is screen-on)
        assertEquals(170 * 60000L, d.longestStretchMs)
        assertTrue(d.verdict.isNotEmpty())
    }

    @Test
    fun deepSleepIgnoresChargingAndOldSamples() {
        val now = 48L * 3600 * 1000
        val samples = listOf(
            s(0, screen = false), // older than 24h window
            Logic.Sample(now - 3600000, 50, true, 30f, false, null, 10f),
            Logic.Sample(now - 1800000, 55, true, 30f, false, null, 10f)
        )
        val d = Logic.deepSleep(samples, nowMs = now)
        assertEquals(0L, d.observedMs)
        assertEquals(0, d.screenOffPercent)
    }

    @Test
    fun reportTextContainsKeyFactsAndHonestGaps() {
        val text = Logic.reportText(
            level = 73, stateLabel = "Discharging", tempC = 36.5f,
            watts = 3.2f, healthPercent = 93f, designMah = 7500,
            estimatedMah = 7011f, cycles = 42.5f,
            activePerHour = 9.1f, idlePerHour = 0.8f,
            deepSleepPercent = 68, versionName = "0.3.0"
        )
        assertTrue(text.contains("73%"))
        assertTrue(text.contains("93"))
        assertTrue(text.contains("7,500") || text.contains("7500"))
        assertTrue(text.contains("MiraVolt"))
        val sparse = Logic.reportText(
            level = 20, stateLabel = "Charging", tempC = 30f, watts = 0f,
            healthPercent = null, designMah = 0, estimatedMah = null,
            cycles = null, activePerHour = null, idlePerHour = null,
            deepSleepPercent = null, versionName = "0.3.0"
        )
        assertTrue(sparse.contains("not enough data", ignoreCase = true))
        assertFalse(sparse.contains("null"))
    }

    @Test
    fun onAccentPicksReadableText() {
        // Amber accent: white text fails contrast, dark text must be chosen.
        assertEquals(0xFF1B1B1B.toInt(), Logic.onAccentFor(0xFFF9A825.toInt()))
        // Violet accent: white text.
        assertEquals(0xFFFFFFFF.toInt(), Logic.onAccentFor(0xFF7C00E6.toInt()))
        assertEquals(0xFFFFFFFF.toInt(), Logic.onAccentFor(0xFF1B5E20.toInt()))
    }

    @Test
    fun historySampleWattsValidation() {
        val now = 100000000L
        assertTrue(Logic.isValidHistorySample(now, 50, 30.0, null, now, 12.5))
        assertTrue(Logic.isValidHistorySample(now, 50, 30.0, null, now, null))
        assertFalse(Logic.isValidHistorySample(now, 50, 30.0, null, now, -1.0))
        assertFalse(Logic.isValidHistorySample(now, 50, 30.0, null, now, 999.0))
        assertFalse(Logic.isValidHistorySample(now, 50, 30.0, null, now, Double.NaN))
    }
}
