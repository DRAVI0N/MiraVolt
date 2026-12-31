package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v0.3.2: rich notification (charging/discharging), precise %, sleep split. */
class V032Test {

    private fun sample(t: Long, level: Int, charging: Boolean, screenOn: Boolean, mah: Int?) =
        Logic.Sample(t, level, charging, 34f, screenOn, mah)

    @Test
    fun precisePercentFromCounter() {
        // 4810 / 7500 = 64.13%
        assertEquals(64.13f, Logic.precisePercent(4810, 7500, 64)!!, 0.01f)
        assertNull(Logic.precisePercent(null, 7500, 64))
        assertNull(Logic.precisePercent(0, 7500, 64))
        assertNull(Logic.precisePercent(4810, 0, 64))
        // Wild disagreement with system level: refuse fake precision.
        assertNull(Logic.precisePercent(1000, 7500, 64))
        assertNull(Logic.precisePercent(9000, 7500, 64))
    }

    @Test
    fun periodStatsChargingSplit() {
        val start = 1_000_000L
        val samples = listOf(
            sample(start, 64, true, true, 4800),
            sample(start + 600_000, 68, true, true, 5100),   // +300 mAh screen on
            sample(start + 1_200_000, 72, true, false, 5400) // +300 mAh screen off... attributed to on? no: segment2 starts screenOn=true
        )
        val p = Logic.periodStats(samples, start, start + 1_200_000, true, 7500)
        assertEquals(1_200_000L, p.durationMs)
        assertEquals(600f, p.totalMah!!, 0.1f)
        assertEquals(8f, p.totalPercent!!, 0.1f)
        assertTrue(p.screenOnMs > 0)
        assertEquals(p.durationMs, p.screenOnMs + p.screenOffMs + p.unknownMs)
    }

    @Test
    fun periodStatsDischargingSplit() {
        val start = 0L
        val samples = listOf(
            sample(start, 80, false, true, 6000),
            sample(start + 3_600_000, 70, false, false, 5250),
            sample(start + 7_200_000, 68, false, false, 5100)
        )
        val p = Logic.periodStats(samples, start, start + 7_200_000, false, 7500)
        assertEquals(900f, p.totalMah!!, 0.1f)
        // v0.4.11: drain splits with the same 30m cap as screen-on
        // time. Segment 1 is a 1h gap after a screen-on sample:
        // half its 750 mAh is screen-on, half screen-off/unobserved,
        // plus segment 2's 150 mAh screen-off.
        // v0.4.36: both 1h segments are not observed.
        assertEquals(0f, p.screenOnMah!!, 0.1f)
        assertEquals(0f, p.screenOffMah!!, 0.1f)
        assertEquals(900f, p.unknownMah!!, 0.1f)
        assertEquals(0L, p.screenOnMs)
        assertEquals(7_200_000L, p.unknownMs)
    }

    @Test
    fun sleepSplitFromClocks() {
        // 2h period, 30m screen on, elapsed 2h, uptime 45m -> deep 1h15m, awake 15m.
        val s = Logic.sleepSplit(7_200_000, 1_800_000, 7_200_000, 2_700_000)!!
        assertEquals(4_500_000L, s.deepSleepMs)
        assertEquals(900_000L, s.awakeMs)
        // Reboot / invalid baselines.
        assertNull(Logic.sleepSplit(1000, 0, -5, 0))
        assertNull(Logic.sleepSplit(1000, 0, 1000, 999_999))
        // Deep never exceeds screen-off time.
        val capped = Logic.sleepSplit(3_600_000, 3_600_000, 3_600_000, 0)!!
        assertEquals(0L, capped.deepSleepMs)
        assertEquals(0L, capped.awakeMs)
    }

    @Test
    fun richNotificationCharging() {
        val period = Logic.PeriodStats(
            durationMs = 660_000, screenOnMs = 660_000, screenOffMs = 0,
            screenOnMah = 339f, screenOffMah = 0f,
            screenOnPercent = 4.5f, screenOffPercent = 0f,
            totalMah = 339f, totalPercent = 4.5f
        )
        val c = Logic.richNotification(
            charging = true, level = 64, precisePct = 64.14f,
            currentMa = 2574, watts = 10.4f, voltageApprox = false, tempC = 34.8f,
            period = period, activePerHour = null, idlePerHour = null, sleep = null
        )
        assertEquals("Now: 2574 mA (10.4 W) • 34.8°C", c.title)
        assertTrue(c.collapsed.contains("64%"))
        assertFalse(c.collapsed.contains("est."))
        assertTrue(c.collapsed.contains("Charging"))
        assertTrue(c.lines[0].startsWith("Charged: 24.5%/h • +4.5% (339 mAh)"))
        assertTrue(c.lines[0].contains("%/h"))
        assertTrue(c.lines.any { it.startsWith("Screen on:") })
        assertTrue(c.lines.any { it.startsWith("Screen off:") })
        assertFalse(c.lines.any { it.contains("Deep sleep") })
        assertFalse(c.lines.any { it.contains("drain") })
    }

    @Test
    fun richNotificationDischargingMeasuring() {
        val period = Logic.PeriodStats(
            durationMs = 9000, screenOnMs = 9000, screenOffMs = 0,
            screenOnMah = 2f, screenOffMah = 0f,
            screenOnPercent = 0.03f, screenOffPercent = 0f,
            totalMah = 2f, totalPercent = 0.03f
        )
        val c = Logic.richNotification(
            charging = false, level = 64, precisePct = null,
            currentMa = -843, watts = 3.6f, voltageApprox = true, tempC = 34.8f,
            period = period, activePerHour = null, idlePerHour = null,
            sleep = Logic.SleepSplit(0, 0)
        )
        assertEquals("Now: 843 mA (~3.6 W) • 34.8°C", c.title)
        assertTrue(c.lines[0].contains("Active drain: Measuring"))
        assertTrue(c.lines[0].contains("Idle drain: Measuring"))
        assertTrue(c.lines.any { it.startsWith("Used:") })
        assertTrue(c.lines.any { it.startsWith("Deep sleep: 0s") })
        assertTrue(c.lines.any { it.startsWith("Awake (screen off): 0s") })
        // No current reported: honest measuring title, no fake mA.
        val noCurrent = Logic.richNotification(
            false, 50, null, null, 0f, false, 30f, period, 9.1f, 0.8f, null
        )
        assertTrue(noCurrent.title.startsWith("Now: measuring current"))
        assertTrue(noCurrent.lines[0].contains("Active drain: 9.1%/h"))
        assertTrue(noCurrent.lines.any { it == "Deep sleep: Measuring" })
    }

    @Test
    fun exportedKeysStayWithinImportAllowlist() {
        // Every transient pref key the app writes must be skipped on
        // export; import rejects unknown keys, so exporting one would
        // make our own backup unrestorable (period_* regression).
        val transient = listOf(
            "alert_fired_charge", "alert_fired_low", "alert_fired_temp",
            "active_session_start", "active_session_sl", "active_session_mah",
            "active_session_pw", "active_session_pt", "active_session_plugged",
            "active_session_charger", "active_session_start_counter",
            "last_level", "last_charging", "last_process_t",
            "last_cable_verdict", "last_cable_note", "last_cable_charger",
            "active_cable_samples",
            "hz_test_active_start", "hz_test_active_level", "hz_test_active_hz",
            "period_charging", "period_start_t", "period_start_elapsed",
            "period_start_uptime", "period_start_level",
            "period_start_screen", "period_start_counter"
        )
        for (k in transient) assertFalse(k, Logic.isExportableSettingKey(k))
        // Everything exportable the app writes must pass import validation.
        val exportable = mapOf<String, Any>(
            "theme" to "dark", "accent" to 8, "monitoring" to true,
            "monitor_notif" to true, "rich_notif" to true,
            "unplug_summary" to true, "alert_charge_on" to true,
            "alert_low_on" to true, "alert_temp_on" to true,
            "streak_notif" to false, "alert_charge_at" to 90,
            "alert_low_at" to 20, "alert_temp_at" to 45,
            "design_capacity" to 7500, "wake_hour" to 7, "wake_minute" to 30,
            "streak_target" to 85, "total_charged_mah" to 123.5f,
            "total_discharged_mah" to 100f,
            "hz_segments" to "[]", "streak_days" to "[]"
        )
        for ((k, v) in exportable) {
            assertTrue(k, Logic.isExportableSettingKey(k))
            assertTrue(k, Logic.isValidSettingValue(k, v))
        }
    }
}
