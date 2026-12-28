package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v0.4.3: notification collapsed shows Used, never precise estimate. */
class V043Test {
    @Test
    fun collapsedShowsUsedNotEstimate() {
        // Dravion screenshot case: phone 82%, precise 79.54, used 21.7%
        // over 7h. Rate 3.1%/h -> about 26h 27m left at period average.
        val period = Logic.PeriodStats(
            durationMs = 7L * 3600_000, screenOnMs = 3L * 3600_000,
            screenOffMs = 4L * 3600_000,
            screenOnMah = 1200f, screenOffMah = 428f,
            screenOnPercent = 16.0f, screenOffPercent = 5.7f,
            totalMah = 1628f, totalPercent = 21.7f
        )
        val c = Logic.richNotification(
            charging = false, level = 82, precisePct = 79.54f,
            currentMa = -267, watts = 1.1f, voltageApprox = true,
            tempC = 33.6f, period = period,
            activePerHour = 5.3f, idlePerHour = 1.4f, sleep = null
        )
        assertFalse(c.collapsed.contains("79.54"))
        assertFalse(c.collapsed.contains("est."))
        assertTrue(c.collapsed.startsWith("82% • Discharging"))
        assertTrue(c.collapsed.contains("left"))
        assertTrue(c.collapsed.contains("Used 21.7% (1628 mAh) in 7h 0m"))
        assertTrue(c.lines.any { it == "Used: 21.7% (1628 mAh) in 7h 0m since unplug" })
    }

    @Test
    fun collapsedChargingAndMeasuring() {
        val chargingPeriod = Logic.PeriodStats(
            durationMs = 3600_000, screenOnMs = 3600_000, screenOffMs = 0,
            screenOnMah = 750f, screenOffMah = 0f,
            screenOnPercent = 10f, screenOffPercent = 0f,
            totalMah = 750f, totalPercent = 10f
        )
        val chg = Logic.richNotification(
            true, 70, 68.2f, 2000, 8f, false, 35f,
            chargingPeriod, null, null, null
        )
        assertEquals("70% • Charging • Charged +10.0% in 1h 0m", chg.collapsed)

        val empty = Logic.PeriodStats(
            durationMs = 5000, screenOnMs = 5000, screenOffMs = 0,
            screenOnMah = null, screenOffMah = null,
            screenOnPercent = null, screenOffPercent = null,
            totalMah = null, totalPercent = null
        )
        val dis = Logic.richNotification(
            false, 50, null, null, 0f, false, 30f, empty, null, null, null
        )
        assertEquals("50% • Discharging • Used measuring", dis.collapsed)
    }
}
