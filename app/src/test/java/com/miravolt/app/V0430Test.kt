package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.4.30 screenshot mismatch (2026-12-28 16:10 MYT): system
 * last charged 2h20m ago, level 81%; MiraVolt notification
 * timestamp 2:50 PM (80m stale) showed Used 6.0% in 1h,
 * Screen on 30m 2.9% 5.7%/h, Screen off 30m 3.1% 6.2%/h,
 * Active drain Measuring, Idle drain 8.1%/h. Settings:
 * "Don't update when screen is off" ON.
 */
class V0430Test {
    private val min = 60_000L
    private fun sample(
        tMin: Long, level: Int, screenOn: Boolean, counter: Int?
    ) = Logic.Sample(tMin * min, level, false, 32f, screenOn, counter)

    @Test
    fun longSegmentDrainMatchesScreenSplit() {
        // One 60m segment starting screen-on, counter drop
        // 424 mAh on 7070 capacity = 6.0%: periodStats splits
        // 30m/30m, drainStats must not discard it (old code
        // skipped dt>30m, Active stayed Measuring).
        val samples = listOf(
            sample(0, 87, true, 6150),
            sample(60, 81, false, 5726)
        )
        val period = Logic.periodStats(samples, 0, 60 * min, false, 7070)
        assertEquals(30 * min, period.screenOnMs)
        assertEquals(3.0f, period.screenOnPercent!!, 0.15f)
        val drain = Logic.drainStats(samples, 7070)
        assertNotNull("active must not stay Measuring", drain.activePerHour)
        assertNotNull(drain.idlePerHour)
        // Same fraction both sides: rates agree within rounding.
        assertEquals(drain.activePerHour!!, drain.idlePerHour!!, 0.3f)
        assertEquals(6.0f, drain.activePerHour!!, 0.4f)
    }

    @Test
    fun periodFallbackRateFromSplit() {
        val period = Logic.PeriodStats(
            durationMs = 60 * min, screenOnMs = 30 * min,
            screenOffMs = 30 * min, screenOnMah = 203f,
            screenOffMah = 221f, screenOnPercent = 2.9f,
            screenOffPercent = 3.1f, totalMah = 424f, totalPercent = 6.0f
        )
        assertEquals(5.8f, Logic.periodDrainFallback(period, true)!!, 0.05f)
        assertEquals(6.2f, Logic.periodDrainFallback(period, false)!!, 0.05f)
        // Thin data stays honest null.
        val thin = period.copy(screenOnMs = 2 * min)
        assertNull(Logic.periodDrainFallback(thin, true))
    }

    @Test
    fun screenOffGateNeverStalePast15Min() {
        // Setting ON, screen off, same level, young: skip.
        assertFalse(Logic.shouldRefreshNotification(
            screenOn = false, noUpdateScreenOff = true,
            plugFlip = false, levelChanged = false, ageMs = 5 * min))
        // 80m old (screenshot): must refresh.
        assertTrue(Logic.shouldRefreshNotification(
            screenOn = false, noUpdateScreenOff = true,
            plugFlip = false, levelChanged = false, ageMs = 80 * min))
        // Level changed while dark: lockscreen must show it.
        assertTrue(Logic.shouldRefreshNotification(
            screenOn = false, noUpdateScreenOff = true,
            plugFlip = false, levelChanged = true, ageMs = 1 * min))
        // Plug flip and screen-on always refresh.
        assertTrue(Logic.shouldRefreshNotification(
            screenOn = false, noUpdateScreenOff = true,
            plugFlip = true, levelChanged = false, ageMs = 0))
        assertTrue(Logic.shouldRefreshNotification(
            screenOn = true, noUpdateScreenOff = true,
            plugFlip = false, levelChanged = false, ageMs = 0))
        // Setting OFF: always refresh.
        assertTrue(Logic.shouldRefreshNotification(
            screenOn = false, noUpdateScreenOff = false,
            plugFlip = false, levelChanged = false, ageMs = 0))
    }

    @Test
    fun usedLineNamesSinceUnplugWindow() {
        val period = Logic.PeriodStats(
            durationMs = 60 * min, screenOnMs = 30 * min,
            screenOffMs = 30 * min, screenOnMah = 203f,
            screenOffMah = 221f, screenOnPercent = 2.9f,
            screenOffPercent = 3.1f, totalMah = 424f, totalPercent = 6.0f
        )
        val c = Logic.richNotification(
            charging = false, level = 81, precisePct = null,
            currentMa = 579, watts = 2.3f, voltageApprox = true,
            tempC = 32.8f, period = period,
            activePerHour = 5.8f, idlePerHour = 6.2f, sleep = null,
            activeEstimated = true, idleEstimated = true
        )
        assertTrue(c.lines.any {
            it == "Used: 6.0% (424 mAh) in 1h 0m since unplug"
        })
        assertTrue(c.lines.any {
            it == "Active drain: 5.8%/h est. • Idle drain: 6.2%/h est."
        })
        assertFalse(c.lines.any { it.contains("drain: Measuring") })
    }

    @Test
    fun veryLongGapStillUnobserved() {
        // 8h gap (service dead overnight): drain must not
        // invent a rate from unobserved time.
        val samples = listOf(
            sample(0, 90, true, 6300),
            sample(480, 82, false, 5736)
        )
        val drain = Logic.drainStats(samples, 7070)
        assertNull(drain.activePerHour)
        assertNull(drain.idlePerHour)
    }
}
