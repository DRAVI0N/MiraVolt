package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.4.8: screen on/off lines also show %/h (short form, user request).
 * v0.4.32: rate first, user-approved preview order.
 * Screenshot case: on 3h42m 26.3% (1912 mAh) -> 7.1%/h,
 * off 2h55m 12.2% (885 mAh) -> 4.2%/h.
 */
class V048Test {

    private fun screenshotPeriod() = Logic.PeriodStats(
        durationMs = (6 * 60 + 38) * 60000L,
        screenOnMs = (3 * 60 + 42) * 60000L,
        screenOffMs = (2 * 60 + 55) * 60000L,
        screenOnMah = 1912f, screenOffMah = 885f,
        screenOnPercent = 26.3f, screenOffPercent = 12.2f,
        totalMah = 2797f, totalPercent = 38.4f
    )

    @Test fun notificationScreenLinesShowPercentPerHour() {
        val c = Logic.richNotification(
            charging = false, level = 47, precisePct = null,
            currentMa = 213, watts = 0.6f, voltageApprox = true, tempC = 34.4f,
            period = screenshotPeriod(),
            activePerHour = 7.1f, idlePerHour = 4.2f,
            sleep = Logic.SleepSplit(61 * 60000L, 114 * 60000L)
        )
        assertTrue(c.lines.contains(
            "Screen on: 7.1%/h • 3h 42m • 26.3% (1912 mAh)"))
        assertTrue(c.lines.contains(
            "Screen off: 4.2%/h • 2h 55m • 12.2% (885 mAh)"))
        // Short form only, never the long spelling.
        assertFalse(c.lines.any { it.contains("%/hour") })
    }

    @Test fun chargingScreenLinesAlsoShowPercentPerHour() {
        val c = Logic.richNotification(
            charging = true, level = 64, precisePct = null,
            currentMa = 2574, watts = 10.4f, voltageApprox = false, tempC = 34.8f,
            period = screenshotPeriod(),
            activePerHour = null, idlePerHour = null, sleep = null
        )
        assertTrue(c.lines.any { it == "Screen on: 7.1%/h • 3h 42m • 26.3% (1912 mAh)" })
        assertTrue(c.lines.any { it == "Screen off: 4.2%/h • 2h 55m • 12.2% (885 mAh)" })
    }

    @Test fun percentPerHourGuards() {
        // Zero / negative / too-short time: no rate, no explosion.
        assertNull(Logic.percentPerHour(26.3f, 0L))
        assertNull(Logic.percentPerHour(26.3f, -5000L))
        assertNull(Logic.percentPerHour(26.3f, 59999L))
        // Missing / invalid percent.
        assertNull(Logic.percentPerHour(null, 3600000L))
        assertNull(Logic.percentPerHour(Float.NaN, 3600000L))
        assertNull(Logic.percentPerHour(Float.POSITIVE_INFINITY, 3600000L))
        assertNull(Logic.percentPerHour(-1f, 3600000L))
        // Exactly one minute is allowed; zero percent is a real 0.0%/h.
        assertEquals(60f, Logic.percentPerHour(1f, 60000L)!!, 0.001f)
        assertEquals(0f, Logic.percentPerHour(0f, 3600000L)!!, 0.001f)
        assertEquals(7.108f,
            Logic.percentPerHour(26.3f, (3 * 60 + 42) * 60000L)!!, 0.001f)
    }

    @Test fun screenSplitValueWithoutRateStaysClean() {
        // Zero time: old shape, no %/h, no crash.
        assertEquals("0s • 0.0% (0 mAh)",
            Logic.screenSplitValue(0L, 0f, 0f))
        // Missing percent/mAh: dashes, no fake numbers.
        assertEquals("2h 0m • —%",
            Logic.screenSplitValue(2 * 3600000L, null, null))
        // Percent known but time too short: rate dropped.
        assertEquals("30s • 0.5% (4 mAh)",
            Logic.screenSplitValue(30000L, 0.5f, 4f))
    }
}
