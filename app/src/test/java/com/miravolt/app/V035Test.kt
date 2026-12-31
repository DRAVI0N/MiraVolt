package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v0.3.5: notification comparison fixes (Dravion screenshot). */
class V035Test {

    private val min = 60000L
    private val hour = 3600000L

    private fun period(
        durationMs: Long, onMs: Long, totalPct: Float? = 9.2f
    ) = Logic.PeriodStats(
        durationMs, onMs, durationMs - onMs,
        686f, 2f, 9.1f, 0.0f, 688f, totalPct
    )

    private fun notif(
        period: Logic.PeriodStats, idle: Float?, idleEst: Boolean = false,
        sleep: Logic.SleepSplit?
    ) = Logic.richNotification(
        charging = false, level = 72, precisePct = null,
        currentMa = 852, watts = 3.4f, voltageApprox = true, tempC = 35.2f,
        period = period, activePerHour = 7.3f, idlePerHour = idle,
        sleep = sleep, idleEstimated = idleEst
    )

    @Test
    fun usedHasNoDoubleSign() {
        // Screenshot bug: "Used: -9.2% (688 mAh)".
        val n = notif(period(65 * min, 65 * min - 10_000), null,
            sleep = Logic.SleepSplit(0, 10_000))
        assertTrue(n.lines.any { it == "Used: 9.2% (688 mAh) in 1h 5m since unplug" })
        assertTrue(n.lines.none { it.contains("-9.2") })
    }

    @Test
    fun idleEstimateIsLabelledEst() {
        val n = notif(period(65 * min, 65 * min), 5.3f, idleEst = true,
            sleep = Logic.SleepSplit(0, 0))
        assertTrue(n.lines.any {
            it == "Active drain: 7.3%/h • Idle drain: 5.3%/h est."
        })
        // A measured idle rate gets no est. label.
        val m = notif(period(65 * min, 65 * min), 5.3f,
            sleep = Logic.SleepSplit(0, 0))
        assertTrue(m.lines.any { it.endsWith("Idle drain: 5.3%/h") })
    }

    @Test
    fun sleepPercentIsShareOfScreenOff() {
        // 1h period, 51m screen-on, 9m screen-off all awake (other app:
        // "Awake (screen off): 9m 1s • 100.0%").
        val p = period(hour, 51 * min)
        val n = notif(p, 5.3f, sleep = Logic.SleepSplit(0, 9 * min))
        assertTrue(n.lines.any { it == "Deep sleep: 0s • 0.0%" })
        assertTrue(n.lines.any { it == "Awake (screen off): 9m • 100.0%" })
        // Half deep, half awake.
        val n2 = notif(p, 5.3f, sleep = Logic.SleepSplit(4 * min + 30_000, 4 * min + 30_000))
        assertTrue(n2.lines.any { it == "Deep sleep: 4m • 50.0%" })
        assertTrue(n2.lines.any { it == "Awake (screen off): 4m • 50.0%" })
    }

    @Test
    fun tinyScreenOffShowsTimeOnlyNoPercent() {
        // Screenshot: screen-off 10s showed "Awake: 10s • 0.3%" (share of
        // whole period) — misleading. Under 5m screen-off: time only.
        val p = period(65 * min, 65 * min - 10_000)
        val n = notif(p, null, sleep = Logic.SleepSplit(0, 10_000))
        assertTrue(n.lines.any { it == "Deep sleep: 0s" })
        assertTrue(n.lines.any { it == "Awake (screen off): 10s" })
    }

    @Test
    fun idleEstimateFromLast24hScreenOffSegments() {
        val now = 100 * hour
        // Screen-off discharging 2h ago: 80% -> 78% over 1h = 2.0%/h.
        // Current period (last hour) is all screen-on, so period idle is
        // unknown — the 24h estimate must fill in.
        fun s(t: Long, level: Int, on: Boolean, charging: Boolean = false) =
            Logic.Sample(t, level, charging, 34f, on, null)
        val samples = listOf(
            s(now - 3 * hour, 80, on = false),
            s(now - 3 * hour + 30 * min, 79, on = false),
            s(now - 2 * hour, 78, on = false),
            s(now - hour, 78, on = true),
            s(now, 70, on = true)
        )
        assertEquals(2.0f, Logic.idleDrainEstimate24h(samples, now, 7500)!!, 0.01f)
    }

    @Test
    fun idleEstimateNullWithoutScreenOffHistory() {
        val now = 100 * hour
        fun s(t: Long, level: Int, on: Boolean, charging: Boolean = false) =
            Logic.Sample(t, level, charging, 34f, on, null)
        // All screen-on.
        assertNull(Logic.idleDrainEstimate24h(
            listOf(s(now - hour, 80, true), s(now, 72, true)), now, 7500))
        // Screen-off only while charging does not count.
        assertNull(Logic.idleDrainEstimate24h(
            listOf(s(now - 2 * hour, 60, false, true),
                s(now - hour, 80, false, true)), now, 7500))
        // Screen-off older than 24h does not count.
        assertNull(Logic.idleDrainEstimate24h(
            listOf(s(now - 30 * hour, 80, false),
                s(now - 29 * hour, 78, false)), now, 7500))
        // A few seconds of screen-off is not an estimate.
        assertNull(Logic.idleDrainEstimate24h(
            listOf(s(now - min, 80, false), s(now, 80, true)), now, 7500))
        assertNull(Logic.idleDrainEstimate24h(emptyList(), now, 7500))
    }

    @Test
    fun idleEstimateUsesChargeCounterFraction() {
        val now = 100 * hour
        // Level flat at 80 but counter drops 75 mAh in 30m screen-off:
        // 75/7500 = 1% per 0.5h = 2.0%/h.
        val samples = listOf(
            Logic.Sample(now - hour, 80, false, 34f, false, 6000),
            Logic.Sample(now - 30 * min, 80, false, 34f, false, 5925)
        )
        assertEquals(2.0f, Logic.idleDrainEstimate24h(samples, now, 7500)!!, 0.01f)
    }

    @Test
    fun notificationLineTogglesGateLines() {
        val p = period(hour, 51 * min)
        fun n(drain: Boolean, screen: Boolean, sleep: Boolean) =
            Logic.richNotification(
                charging = false, level = 72, precisePct = null,
                currentMa = 852, watts = 3.4f, voltageApprox = true,
                tempC = 35.2f, period = p, activePerHour = 7.3f,
                idlePerHour = 5.3f, sleep = Logic.SleepSplit(0, 9 * min),
                showDrain = drain, showScreen = screen, showSleep = sleep
            )
        val all = n(true, true, true).lines
        assertTrue(all.any { it.startsWith("Active drain") })
        assertTrue(all.any { it.startsWith("Screen on") })
        assertTrue(all.any { it.startsWith("Deep sleep") })
        val none = n(false, false, false).lines
        assertTrue(none.none { it.startsWith("Active drain") })
        assertTrue(none.none { it.startsWith("Screen") })
        assertTrue(none.none { it.startsWith("Deep sleep") })
        assertTrue(none.none { it.startsWith("Awake") })
        // Used line always stays.
        assertTrue(none.any { it.startsWith("Used:") })
        // Charging: screen split gated too, Charged line stays.
        val chg = Logic.richNotification(
            charging = true, level = 72, precisePct = null,
            currentMa = 2000, watts = 10f, voltageApprox = false,
            tempC = 35f, period = p, activePerHour = null,
            idlePerHour = null, sleep = null, showScreen = false
        ).lines
        assertTrue(chg.any { it.startsWith("Charged:") })
        assertTrue(chg.none { it.startsWith("Screen") })
    }

    @Test
    fun notificationSettingKeysBackupValidation() {
        // Every new key exports and imports back (own backup restores).
        val valid = mapOf<String, Any>(
            "notif_icon_type" to 0, "notif_refresh_sec" to 30,
            "notif_lockscreen" to true, "notif_appearance" to 1,
            "notif_keep_top" to false, "notif_no_update_screen_off" to true,
            "notif_show_drain" to true, "notif_show_screen" to true,
            "notif_show_sleep" to true
        )
        for ((k, v) in valid) {
            assertTrue(k, Logic.isExportableSettingKey(k))
            assertTrue(k, Logic.isValidSettingValue(k, v))
        }
        // Out-of-range / wrong type rejected.
        assertTrue(!Logic.isValidSettingValue("notif_icon_type", 4))
        assertTrue(!Logic.isValidSettingValue("notif_icon_type", -1))
        assertTrue(!Logic.isValidSettingValue("notif_refresh_sec", 45))
        assertTrue(!Logic.isValidSettingValue("notif_refresh_sec", 0))
        assertTrue(!Logic.isValidSettingValue("notif_appearance", 3))
        assertTrue(!Logic.isValidSettingValue("notif_lockscreen", 1))
        assertTrue(!Logic.isValidSettingValue("notif_show_drain", "yes"))
        // All refresh choices accepted.
        for (s in listOf(5, 15, 30, 60))
            assertTrue(Logic.isValidSettingValue("notif_refresh_sec", s))
    }

    @Test
    fun newSessionModeLogic() {
        // 0 = after every charge, 1 = only full charge, 2 = never.
        assertTrue(Logic.shouldSaveSession(0, 80, 30 * min, 20))
        assertTrue(!Logic.shouldSaveSession(1, 80, 30 * min, 20))
        assertTrue(Logic.shouldSaveSession(1, 100, 30 * min, 20))
        assertTrue(Logic.shouldSaveSession(1, 99, 30 * min, 20))
        assertTrue(!Logic.shouldSaveSession(2, 100, 30 * min, 20))
        // Plug blips never save in any mode.
        assertTrue(!Logic.shouldSaveSession(0, 80, 30_000, 0))
        assertTrue(Logic.shouldSaveSession(0, 81, 30_000, 1))
    }

    @Test
    fun dualCellAndSeriesAdjustments() {
        assertEquals(1704, Logic.adjustCurrentMa(852, dualCell = true))
        assertEquals(852, Logic.adjustCurrentMa(852, dualCell = false))
        assertEquals(11222, Logic.adjustCapacityMah(5611, dualCell = true))
        assertEquals(5611, Logic.adjustCapacityMah(5611, dualCell = false))
        // Series: only halve implausible >7V readings.
        assertEquals(3900, Logic.adjustVoltageMv(7800, cellsInSeries = true))
        assertEquals(3900, Logic.adjustVoltageMv(3900, cellsInSeries = true))
        assertEquals(7800, Logic.adjustVoltageMv(7800, cellsInSeries = false))
    }

    @Test
    fun batteryAgeLabel() {
        val day = 86400000L
        val now = 2000 * day
        assertEquals("Not set", Logic.batteryAgeLabel(0, now))
        assertTrue(Logic.batteryAgeLabel(now - 10 * day, now).contains("10 days"))
        assertTrue(Logic.batteryAgeLabel(now - 400 * day, now).contains("1 year"))
        assertTrue(Logic.batteryAgeLabel(now - 90 * day, now).contains("3 months"))
        // Future date is nonsense, not negative age.
        assertEquals("Not set", Logic.batteryAgeLabel(now + day, now))
    }

    @Test
    fun runningPercent24hFromSamples() {
        val now = 100 * hour
        fun s(t: Long) = Logic.Sample(t, 80, false, 34f, true, null)
        // Samples every 30m for 12h, then nothing: ~50% coverage.
        val samples = (0..24).map { s(now - 12 * hour + it * 30 * min) }
        val pct = Logic.runningPercent24h(samples, now)
        assertTrue(pct in 45f..55f)
        assertEquals(0f, Logic.runningPercent24h(emptyList(), now), 0.01f)
        // One sample only: no observed span.
        assertEquals(0f, Logic.runningPercent24h(listOf(s(now)), now), 0.01f)
        // Full day every 30m: ~100%, never over.
        val full = (0..48).map { s(now - 24 * hour + it * 30 * min) }
        assertTrue(Logic.runningPercent24h(full, now) in 95f..100f)
    }

    @Test
    fun batteryGeneralSettingKeysBackupValidation() {
        val valid = mapOf<String, Any>(
            "battery_replaced_on" to 1766534400000L,
            "new_session_mode" to 0, "dual_cell" to false,
            "cells_series" to false, "close_inactivity" to false,
            "exclude_recents" to false, "start_after_boot" to true
        )
        for ((k, v) in valid) {
            assertTrue(k, Logic.isExportableSettingKey(k))
            assertTrue(k, Logic.isValidSettingValue(k, v))
        }
        assertTrue(Logic.isValidSettingValue("battery_replaced_on", 0))
        assertTrue(!Logic.isValidSettingValue("battery_replaced_on", -5))
        assertTrue(!Logic.isValidSettingValue("battery_replaced_on", "2026"))
        assertTrue(!Logic.isValidSettingValue("new_session_mode", 3))
        assertTrue(!Logic.isValidSettingValue("dual_cell", 1))
        assertTrue(!Logic.isValidSettingValue("start_after_boot", "yes"))
    }

    @Test
    fun backupClearZeroRestoresAsLongNoCrash() {
        // Chowkidar FAIL regression: "Battery was replaced on" > Clear
        // stores 0L, export writes JSON 0, import parses it back as Int.
        // It must normalize to Long before putLong, or the getLong
        // reader throws ClassCastException on every open.
        val clearFromJson: Any = 0 // org.json parses 0 as Integer
        assertTrue(Logic.isValidSettingValue("battery_replaced_on", clearFromJson))
        val restored = Logic.normalizeImportedSetting(
            "battery_replaced_on", clearFromJson)
        assertTrue("Clear 0 -> Long", restored is Long)
        assertEquals(0L, restored)
        // A real date arrives as Long and stays Long.
        val date = Logic.normalizeImportedSetting(
            "battery_replaced_on", 1766534400000L)
        assertTrue(date is Long); assertEquals(1766534400000L, date)
        // New Int-read keys arriving as Long normalize to Int
        // (putLong would crash their getInt readers the same way).
        val intKeys = mapOf(
            "new_session_mode" to 2L, "notif_icon_type" to 3L,
            "notif_appearance" to 0L, "notif_refresh_sec" to 5L
        )
        for ((k, v) in intKeys) {
            assertTrue(k, Logic.isValidSettingValue(k, v))
            val n = Logic.normalizeImportedSetting(k, v)
            assertTrue("$k Long -> Int", n is Int)
            assertEquals(v.toInt(), n)
        }
        // Full numeric-key audit: every exportable numeric key
        // normalizes to its reader type from either JSON number type.
        val floatKeys = listOf("total_charged_mah", "total_discharged_mah")
        val allIntKeys = listOf(
            "accent", "alert_charge_at", "alert_low_at", "alert_temp_at",
            "design_capacity", "wake_hour", "wake_minute", "streak_target",
            "quiet_start", "quiet_end", "alert_volume",
            "new_session_mode", "notif_icon_type", "notif_appearance",
            "notif_refresh_sec"
        )
        for (k in floatKeys) {
            assertTrue(k, Logic.normalizeImportedSetting(k, 5) is Float)
            assertTrue(k, Logic.normalizeImportedSetting(k, 5L) is Float)
        }
        for (k in allIntKeys) {
            assertTrue(k, Logic.normalizeImportedSetting(k, 5) is Int)
            assertTrue(k, Logic.normalizeImportedSetting(k, 5L) is Int)
        }
        assertTrue(Logic.normalizeImportedSetting(
            "battery_replaced_on", 5) is Long)
    }

    @Test
    fun sleepSplitBaselineAudit() {
        // Screen on the whole period: deep sleep 0 is correct.
        assertEquals(Logic.SleepSplit(0, 0),
            Logic.sleepSplit(hour, hour, hour, hour))
        // 1h period, 9m screen-off, CPU awake the whole hour: awake 9m.
        assertEquals(Logic.SleepSplit(0, 9 * min),
            Logic.sleepSplit(hour, 51 * min, hour, hour))
        // 1h screen-off, uptime advanced only 6m: deep 54m, awake 6m.
        assertEquals(Logic.SleepSplit(54 * min, 6 * min),
            Logic.sleepSplit(hour, 0, hour, 6 * min))
        // Deep grows after a screen-off stretch (baseline deltas).
        val before = Logic.sleepSplit(30 * min, 30 * min, 30 * min, 30 * min)!!
        val after = Logic.sleepSplit(90 * min, 30 * min, 90 * min, 36 * min)!!
        assertTrue(after.deepSleepMs > before.deepSleepMs)
        // Reboot reset the clocks: negative delta -> Measuring (null).
        assertNull(Logic.sleepSplit(hour, 0, -5000, -5000))
        // Uptime ahead of elapsed is impossible -> null, never fake.
        assertNull(Logic.sleepSplit(hour, 0, 10 * min, 20 * min))
        // Deep is clamped to screen-off time.
        assertEquals(Logic.SleepSplit(10 * min, 0),
            Logic.sleepSplit(hour, 50 * min, hour, 0))
    }

    @Test
    fun counterGlitchDoesNotInflateDrain() {
        // Chowkidar probe: counter crashes 7000 -> 100 mAh in 1h while the
        // level only drops 80 -> 78. Counter drop (92% of 7500) is a glitch;
        // the level drop (2%/h) must win in both drain paths.
        val t0 = 1_700_000_000_000L
        val off = listOf(
            Logic.Sample(t0, 80, false, 34f, false, 7000),
            Logic.Sample(t0 + hour, 78, false, 34f, false, 100)
        )
        // v0.4.36: one 1h gap is not observed, no idle rate.
        assertNull(Logic.idleDrainEstimate24h(off, t0 + hour, 7500))
        // drainStats segments cap at 30m: two glitch segments, same drop.
        val on = listOf(
            Logic.Sample(t0, 80, false, 34f, true, 7000),
            Logic.Sample(t0 + 30 * min, 79, false, 34f, true, 3550),
            Logic.Sample(t0 + hour, 78, false, 34f, true, 100)
        )
        val stats = Logic.drainStats(on, 7500)
        assertEquals(2f, stats.activePerHour!!, 0.01f)
        // A sane counter drop still gives fractional precision: level flat,
        // counter -75 mAh in 10m screen-on = 6%/h (v0.3.3 behaviour kept).
        val sane = listOf(
            Logic.Sample(t0, 80, false, 34f, true, 6000),
            Logic.Sample(t0 + 10 * min, 80, false, 34f, true, 5925)
        )
        assertEquals(6f, Logic.drainStats(sane, 7500).activePerHour!!, 0.01f)
    }
}
