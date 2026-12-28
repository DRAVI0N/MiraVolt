package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LogicTest {

    private fun sample(tMin: Long, level: Int, charging: Boolean = false, screen: Boolean = true) =
        Logic.Sample(tMin * 60000, level, charging, 30f, screen)

    @Test
    fun activeAndIdleDrainSeparated() {
        // Screen on: 100 -> 90 in 1h (10%/h). Screen off: 90 -> 88 in 2h (1%/h).
        val samples = listOf(
            sample(0, 100, screen = true),
            sample(30, 95, screen = true),
            sample(60, 90, screen = false),
            sample(90, 89, screen = false),
            sample(120, 88, screen = false),
            sample(150, 88, screen = false)
        )
        val stats = Logic.drainStats(samples)
        assertEquals(10f, stats.activePerHour!!, 0.6f)
        assertTrue(stats.idlePerHour!! in 0.5f..1.6f)
        assertEquals(12, stats.totalDrop)
    }

    @Test
    fun chargingSegmentsIgnoredForDrain() {
        val samples = listOf(
            sample(0, 50, charging = true),
            sample(30, 80, charging = true),
            sample(60, 80)
        )
        val stats = Logic.drainStats(samples)
        assertNull(stats.activePerHour)
        assertEquals(0, stats.totalDrop)
    }

    @Test
    fun minutesToTargetDirections() {
        assertEquals(60L, Logic.minutesToTarget(50, 100, 50f))
        assertEquals(120L, Logic.minutesToTarget(60, 0, -30f))
        assertNull(Logic.minutesToTarget(50, 100, -10f))
        assertNull(Logic.minutesToTarget(50, 0, null))
    }

    @Test
    fun chargeScoreBounds() {
        val good = Logic.Session(0, 2 * 3600000, 20, 90, 15f, 33f, 3500f)
        val bad = Logic.Session(0, 30 * 60000, 10, 60, 60f, 49f, 2500f)
        assertTrue(Logic.chargeScore(good) in 85..100)
        assertTrue(Logic.chargeScore(bad) in 0..45)
    }

    @Test
    fun sessionCapacityEstimateNeedsBigSession() {
        val small = Logic.Session(0, 3600000, 80, 90, 10f, 30f, 500f)
        assertNull(small.estimatedCapacityMah)
        val big = Logic.Session(0, 3600000, 20, 80, 10f, 30f, 3000f)
        assertEquals(5000f, big.estimatedCapacityMah!!, 1f)
    }

    @Test
    fun healthAndCycles() {
        assertEquals(90f, Logic.healthPercent(4500f, 5000), 0.1f)
        assertEquals(2f, Logic.cycleCount(10000f, 5000), 0.01f)
        assertEquals(0f, Logic.cycleCount(10000f, 0), 0.01f)
    }

    @Test
    fun backupValidation() {
        assertTrue(Logic.isValidBackup("""{"app":"MiraVolt","version":1}"""))
        assertFalse(Logic.isValidBackup("""{"app":"Other","version":1}"""))
        assertFalse(Logic.isValidBackup("not json"))
        assertFalse(Logic.isValidBackup(""))
    }

    @Test
    fun wattsAndSpeedLabel() {
        assertEquals(10f, Logic.watts(2000, 5000), 0.01f)
        assertEquals(0f, Logic.watts(0, 5000), 0.01f)
        assertEquals("Slow", Logic.chargingSpeedLabel(5f))
        assertEquals("Fast", Logic.chargingSpeedLabel(25f))
    }

    @Test
    fun pruneKeepsRecent() {
        val now = 100L * 24 * 3600 * 1000
        val old = Logic.Sample(0, 50, false, 30f, true)
        val fresh = Logic.Sample(now, 60, false, 30f, true)
        val pruned = Logic.pruneSamples(listOf(old, fresh), now)
        assertEquals(1, pruned.size)
        assertEquals(60, pruned[0].level)
    }

    @Test
    fun dumpsysParsing() {
        val battery = """
            Current Battery Service state:
              AC powered: false
              Max charging current: 5000000
              Charge counter: 2500000
              level: 55
              cycle count: 212
        """.trimIndent()
        val fields = Logic.parseDumpsysBattery(battery)
        assertEquals("5000000", fields["Max charging current"])
        assertEquals("212", fields["cycle count"])

        val stats = """
            Statistics since last charge:
              Time on battery: 5h 0m (100.0%) realtime
              Screen on: 2h 0m (40.0%)
            Estimated power use (mAh):
              Capacity: 5000, Computed drain: 900, actual drain: 1000
              Screen: 400
              com.example.app: 250 ( fg: 10m )
              Wifi: 50
        """.trimIndent()
        val power = Logic.parsePowerUse(stats)
        assertEquals(3, power.size)
        assertEquals("Screen", power[0].first)
        assertEquals(400f, power[0].second, 0.1f)
        val times = Logic.parseBatterystatsTimes(stats)
        assertTrue(times.containsKey("Screen on"))
    }

    @Test
    fun alertPredicates() {
        assertTrue(Logic.boundedChargeAlert(90, 90, charging = true))
        assertFalse(Logic.boundedChargeAlert(90, 90, charging = false))
        assertTrue(Logic.boundedLowAlert(20, 20, charging = false))
        assertFalse(Logic.boundedLowAlert(20, 20, charging = true))
        assertTrue(Logic.boundedTempAlert(45f, 45))
    }

    @Test
    fun currentNormalizationUnitsAndSign() {
        // Documented uA reporting.
        assertEquals(2500, Logic.normalizeCurrentMa(2500000, charging = true))
        assertEquals(-850, Logic.normalizeCurrentMa(-850000, charging = false))
        // ColorOS-style mA reporting (old code divided by 1000 -> 0).
        assertEquals(2500, Logic.normalizeCurrentMa(2500, charging = true))
        assertEquals(-850, Logic.normalizeCurrentMa(850, charging = false))
        assertEquals(1200, Logic.normalizeCurrentMa(-1200, charging = true))
        // Unsupported values.
        assertEquals(null, Logic.normalizeCurrentMa(0, charging = true))
        assertEquals(null, Logic.normalizeCurrentMa(Int.MIN_VALUE, charging = true))
        assertEquals(null, Logic.normalizeCurrentMa(null, charging = false))
        // Voltage units: mV, V, uV.
        assertEquals(4100, Logic.normalizeVoltageMv(4100))
        assertEquals(4000, Logic.normalizeVoltageMv(4))
        assertEquals(4100, Logic.normalizeVoltageMv(4100000))
        assertEquals(0, Logic.normalizeVoltageMv(0))
        // Exact OPPO PLG110 diagnostics: raw voltage 3, current -1000.
        assertEquals(3000, Logic.normalizeVoltageMv(3))
        // +/-1000 alone is accepted (genuine 1000 mA must not be rejected)…
        assertEquals(1000, Logic.normalizeCurrentMa(-1000, charging = true))
        assertEquals(-1000, Logic.normalizeCurrentMa(1000, charging = false))
        // …but when the charge counter contradicts it (~1800 mA), it is the
        // OPPO unavailable sentinel and the fallback chain takes over.
        assertEquals(null, Logic.normalizeCurrentMa(-1000, true, counterDeltaMa = 1800))
        assertEquals(1000, Logic.normalizeCurrentMa(-1000, true, counterDeltaMa = 1100))
        assertEquals(
            "device average",
            Logic.pickCurrent(-1000, 1800000, 1800, null, null, true).source
        )
        // Unit boundary: 15000 uA = 15 mA (not 15000 mA), 10000 stays mA.
        assertEquals(15, Logic.normalizeCurrentMa(15000, charging = true))
        assertEquals(-15, Logic.normalizeCurrentMa(-15000, charging = false))
        assertEquals(10000, Logic.normalizeCurrentMa(10000, charging = true))
        assertEquals(10, Logic.normalizeCurrentMa(10001, charging = true))
    }

    @Test
    fun currentFallbackChain() {
        // CURRENT_NOW wins.
        assertEquals(1000, Logic.pickCurrent(1000000, 500000, 300, 200, 100, true).ma)
        // Average when now is 0 (ColorOS).
        val avg = Logic.pickCurrent(0, -600, null, null, null, false)
        assertEquals(-600, avg.ma); assertEquals("device average", avg.source)
        // Charge-counter delta: +10000 uAh in 36s = 1000 mA.
        val delta = Logic.estimateCurrentMaFromChargeDelta(2000000, 2010000, 36000, true)
        assertEquals(1000, delta)
        assertEquals(delta, Logic.pickCurrent(0, null, delta, null, null, true).ma)
        // Energy delta: 40,000,000 nWh in 36s = 4 W; at 4 V = 1000 mA.
        assertEquals(
            1000,
            Logic.estimateCurrentMaFromEnergyDelta(0L, 40000000L, 36000, 4000, true)
        )
        // Shizuku last, then honest null.
        assertEquals("Shizuku", Logic.pickCurrent(null, null, null, null, 700, true).source)
        assertEquals(null, Logic.pickCurrent(0, 0, null, null, null, true).ma)
        // Too-short delta windows rejected.
        assertEquals(null, Logic.estimateCurrentMaFromChargeDelta(1, 999999, 1000, true))
    }

    @Test
    fun batteryPropertiesParsingAndWakeFormat() {
        val text = "BatteryProperties [batteryCurrentNow=-850000, batteryVoltage=4100]"
        val (ma, mv) = Logic.parseBatteryProperties(text, charging = false)
        assertEquals(-850, ma); assertEquals(4100, mv)
        val text2 = "current now: 2500\nvoltage: 4200"
        val (ma2, mv2) = Logic.parseBatteryProperties(text2, charging = true)
        assertEquals(2500, ma2); assertEquals(4200, mv2)
        assertEquals("7:00 AM", Logic.formatWakeTime(7, 0))
        assertEquals("7:30 PM", Logic.formatWakeTime(19, 30))
        assertEquals("12:05 AM", Logic.formatWakeTime(0, 5))
        assertEquals("12:00 PM", Logic.formatWakeTime(12, 0))
    }

    @Test
    fun chargingDetailSplitsWearEfficiency() {
        // 28% -> 33% in 11 min screen-on, counter +339 mAh, design 7500.
        val t0 = 1_000_000L
        val samples = listOf(
            Logic.Sample(t0, 28, true, 36f, true, 2100),
            Logic.Sample(t0 + 11 * 60000, 33, true, 36f, false, 2439),
            Logic.Sample(t0 + 21 * 60000, 35, true, 36f, false, 2574)
        )
        val d = Logic.chargingDetail(samples, t0, t0 + 21 * 60000, 28, 35, 7500, 474f)
        assertEquals(7, d.gainedPercent)
        assertEquals(474f, d.gainedMah!!, 0.1f)
        assertEquals(5, d.screenOnPercent); assertEquals(2, d.screenOffPercent)
        assertEquals(339f, d.screenOnMah!!, 0.1f)
        assertEquals(135f, d.screenOffMah!!, 0.1f)
        assertEquals(474f / 7500f, d.wearCycles!!, 0.001f)
        // 474 / (7% of 7500=525) = 90.3% efficiency, sane.
        assertEquals(90.3f, d.efficiencyPercent!!, 0.5f)
        assertTrue(d.screenOnSpeedPerHour!! > 20f)
        assertTrue(d.avgMa!! > 1000f)
        // No counter data: honest nulls, wear from percent.
        val bare = Logic.chargingDetail(
            listOf(Logic.Sample(t0, 28, true, 36f, true)),
            t0, t0 + 600000, 28, 33, 7500, null
        )
        assertEquals(null, bare.gainedMah)
        assertEquals(null, bare.efficiencyPercent)
        assertEquals(0.05f, bare.wearCycles!!, 0.001f)
    }

    @Test
    fun dischargePeriodsDerived() {
        val h = 3600000L
        val samples = listOf(
            Logic.Sample(0, 90, false, 30f, true, 6000),
            Logic.Sample(h, 80, false, 30f, false, 5300),
            Logic.Sample(3 * h, 70, false, 30f, false, 4600),
            Logic.Sample(4 * h, 75, true, 32f, false, 4900),
            Logic.Sample(5 * h, 85, true, 32f, false, 5600),
            Logic.Sample(6 * h, 84, false, 30f, true, 5500),
            Logic.Sample(7 * h, 74, false, 30f, false, 4800)
        )
        val periods = Logic.dischargePeriods(samples)
        assertEquals(2, periods.size)
        assertEquals(20, periods[0].dropped)
        assertEquals(1400f, periods[0].lostMah!!, 0.1f)
        // 1h screen-on gap is capped at 30 min (long unobserved gaps must
        // not count fully as screen-on).
        assertEquals(30 * 60000L, periods[0].screenOnMs)
        assertEquals(10, periods[1].dropped)
    }

    @Test
    fun healthMovingAverageLastFive() {
        fun sess(end: Long, gained: Int, mah: Float) =
            Logic.Session(end - 3600000, end, 20, 20 + gained, 10f, 35f, mah)
        val sessions = listOf(
            sess(1, 10, 700f),          // invalid: <20%
            sess(2, 50, 3500f),         // 7000
            sess(3, 50, 3400f),         // 6800
            sess(4, 50, 3300f),         // 6600
            sess(5, 50, 3200f),         // 6400
            sess(6, 50, 3100f),         // 6200
            sess(7, 50, 3000f)          // 6000; weighted median = 6500 (v0.4.9)
        )
        val est = Logic.healthEstimate(sessions)
        assertEquals(6, est.validSessions)
        assertEquals(6500f, est.estimatedMah!!, 0.1f)
        assertEquals(300, est.totalPercentCharged)
        assertTrue(Logic.trendLine(est.points)!!.first < 0)
        assertEquals(7L, Logic.lastFullChargeMs(
            listOf(Logic.Session(0, 7, 20, 100, 10f, 35f, 5000f)), emptyList()))
    }

    @Test
    fun designCapacityOverridePriority() {
        // User-set value wins over device PowerProfile.
        assertEquals(7500 to "entered by you",
            Logic.resolveDesignCapacity(7500, 5000))
        // Cleared (0) or invalid user value falls back to device.
        assertEquals(5000 to "read from device",
            Logic.resolveDesignCapacity(0, 5000))
        assertEquals(5000 to "read from device",
            Logic.resolveDesignCapacity(99999, 5000))
        assertEquals(0, Logic.resolveDesignCapacity(0, 0).first)
        // Dialog parsing: empty clears, huge/invalid rejected (null),
        // so a typo can never wipe the saved value.
        assertEquals(0, Logic.parseDesignCapacityInput(""))
        assertEquals(0, Logic.parseDesignCapacityInput("  "))
        assertEquals(7500, Logic.parseDesignCapacityInput("7500"))
        assertEquals(null, Logic.parseDesignCapacityInput("999999999999"))
        assertEquals(null, Logic.parseDesignCapacityInput("499"))
        assertEquals(null, Logic.parseDesignCapacityInput("20001"))
        assertEquals(null, Logic.parseDesignCapacityInput("abc"))
    }

    @Test
    fun corruptBackupValidationRules() {
        val now = 1_800_000_000_000L
        assertTrue(Logic.isValidBackupVersion(1))
        assertTrue(Logic.isValidBackupVersion(2))
        assertFalse(Logic.isValidBackupVersion(3))
        assertFalse(Logic.isValidBackupVersion(-1))
        // Settings: known keys, right type, in range only.
        assertTrue(Logic.isValidSettingValue("theme", "dark"))
        assertFalse(Logic.isValidSettingValue("theme", "rainbow"))
        assertFalse(Logic.isValidSettingValue("theme", 42))
        assertTrue(Logic.isValidSettingValue("monitoring", true))
        assertFalse(Logic.isValidSettingValue("monitoring", "yes"))
        assertTrue(Logic.isValidSettingValue("alert_charge_at", 90))
        assertFalse(Logic.isValidSettingValue("alert_charge_at", 900))
        assertFalse(Logic.isValidSettingValue("wake_hour", 24))
        assertTrue(Logic.isValidSettingValue("design_capacity", 0))
        assertTrue(Logic.isValidSettingValue("design_capacity", 7500))
        assertFalse(Logic.isValidSettingValue("design_capacity", 100))
        assertFalse(Logic.isValidSettingValue("evil_key", 1))
        assertFalse(Logic.isValidSettingValue("total_charged_mah", -5.0))
        assertFalse(Logic.isValidSettingValue("total_charged_mah", Double.NaN))
        // Accent clamps instead of crashing.
        assertEquals(8, Logic.clampAccentIndex(999, 9))
        assertEquals(0, Logic.clampAccentIndex(-3, 9))
        assertEquals(8, Logic.clampAccentIndex(8, 9))
        // History rows.
        assertTrue(Logic.isValidHistorySample(now - 1000, 55, 31.5, 3000, now))
        assertFalse(Logic.isValidHistorySample(-1, 55, 31.5, 3000, now))
        assertFalse(Logic.isValidHistorySample(now, 155, 31.5, 3000, now))
        assertFalse(Logic.isValidHistorySample(now, 55, 500.0, 3000, now))
        assertFalse(Logic.isValidHistorySample(now, 55, 31.5, -10, now))
        assertFalse(Logic.isValidHistorySample(now + 7L * 86400000, 55, 31.5, null, now))
        // Session rows.
        assertTrue(Logic.isValidSessionRow(
            now - 3600000, now, 20, 90, 25.0, 36.0, 5000.0, "c1", 1, now))
        assertFalse(Logic.isValidSessionRow(
            now, now - 3600000, 20, 90, 25.0, 36.0, 5000.0, "c1", 1, now))
        assertFalse(Logic.isValidSessionRow(
            now - 3600000, now, 20, 190, 25.0, 36.0, 5000.0, "c1", 1, now))
        assertFalse(Logic.isValidSessionRow(
            now - 3600000, now, 20, 90, 9999.0, 36.0, 5000.0, "c1", 1, now))
        // Charger rows.
        assertTrue(Logic.isValidChargerRow(
            "1-5000-25", "Home", 1, 5000, 25.0, now - 1000, now, "Fast", ""))
        assertFalse(Logic.isValidChargerRow(
            "", "Home", 1, 5000, 25.0, 0, 0, "", ""))
        assertFalse(Logic.isValidChargerRow(
            "x", "Home", 99, 5000, 25.0, 0, 0, "", ""))
    }

    @Test
    fun importedTotalsAlwaysStoredAsFloat() {
        // B1 regression: integer totals in a backup must normalize to
        // Float (getFloat readers), never stay Int/Long (putInt crash loop).
        for (key in listOf("total_charged_mah", "total_discharged_mah")) {
            val fromInt = Logic.normalizeImportedSetting(key, 5000)
            assertTrue("$key Int -> Float", fromInt is Float)
            assertEquals(5000f, fromInt as Float, 0.001f)
            val fromLong = Logic.normalizeImportedSetting(key, 5000L)
            assertTrue("$key Long -> Float", fromLong is Float)
            val fromDouble = Logic.normalizeImportedSetting(key, 5000.5)
            assertTrue("$key Double -> Float", fromDouble is Float)
            assertEquals(5000.5f, fromDouble as Float, 0.001f)
            assertTrue(Logic.isValidSettingValue(key, 5000))
        }
        // Int-read keys arriving as Long normalize to Int.
        val wake = Logic.normalizeImportedSetting("wake_hour", 7L)
        assertTrue(wake is Int); assertEquals(7, wake)
        // Other types pass through untouched.
        assertEquals("dark", Logic.normalizeImportedSetting("theme", "dark"))
        assertEquals(true, Logic.normalizeImportedSetting("monitoring", true))
        // Strict version: exact int 1/2 only, no coercion.
        assertEquals(1, Logic.parseBackupVersion(1))
        assertEquals(2, Logic.parseBackupVersion(2))
        assertNull(Logic.parseBackupVersion("2"))
        assertNull(Logic.parseBackupVersion(2.0))
        assertNull(Logic.parseBackupVersion(2.9))
        assertNull(Logic.parseBackupVersion(3))
        assertNull(Logic.parseBackupVersion(null))
        // Integral-number strictness for history/session/charger fields.
        assertTrue(Logic.isIntegralNumber(123))
        assertTrue(Logic.isIntegralNumber(123L))
        assertTrue(Logic.isIntegralNumber(123.0))
        assertFalse(Logic.isIntegralNumber(12.5))
        assertFalse(Logic.isIntegralNumber("123"))
        assertFalse(Logic.isIntegralNumber(true))
        assertFalse(Logic.isIntegralNumber(null))
        assertFalse(Logic.isIntegralNumber(Double.NaN))
    }

    @Test
    fun efficiencyCapAndShortSession() {
        // Under 5% gained: not reliable yet (the 887% case), never a number.
        assertNull(Logic.efficiencyPercent(339f, 5 - 1, 7500))
        assertNull(Logic.efficiencyPercent(339f, 0, 7500))
        // Absurd raw value at >=5% is capped, not shown as-is.
        val capped = Logic.efficiencyPercent(5000f, 5, 7500)!!
        assertEquals(Logic.EFFICIENCY_CAP, capped, 0.1f)
        // Sane value passes through: 474/(7% of 7500)=90.3%.
        assertEquals(90.3f, Logic.efficiencyPercent(474f, 7, 7500)!!, 0.5f)
        assertNull(Logic.efficiencyPercent(null, 50, 7500))
        assertNull(Logic.efficiencyPercent(3000f, 50, 0))
        // chargingDetail surfaces the honest state for a short session.
        val t0 = 1_000_000L
        val d = Logic.chargingDetail(
            listOf(Logic.Sample(t0, 28, true, 36f, true, 2100)),
            t0, t0 + 11 * 60000, 28, 31, 7500, 339f
        )
        assertNull(d.efficiencyPercent)
        assertTrue(d.efficiencyNote.contains("not reliable yet"))
    }

    @Test
    fun healthFilterExcludesAbsurdSessions() {
        fun sess(end: Long, gained: Int, mah: Float) =
            Logic.Session(end - 3600000, end, 20, 20 + gained, 10f, 35f, mah)
        val sessions = listOf(
            sess(1, 50, 3500f),    // implies 7000 (93% of 7500 design) ok
            sess(2, 50, 3400f),    // implies 6800 ok
            sess(3, 50, 20000f),   // implies 40000: absurd, excluded
            sess(4, 50, 500f)      // implies 1000 (<30% design): excluded
        )
        val est = Logic.healthEstimate(sessions, designMah = 7500)
        assertEquals(2, est.validSessions)
        assertEquals(6900f, est.estimatedMah!!, 0.1f)
        assertEquals(2, est.points.size)
        // estimatedCapacity applies the same filter.
        val (cap, count) = Logic.estimatedCapacity(sessions, designMah = 7500)
        assertEquals(2, count)
        assertEquals(6900f, cap!!, 0.1f)
        assertTrue(Logic.isSaneCapacity(7000f, 7500))
        assertFalse(Logic.isSaneCapacity(20000f, 7500))
        assertFalse(Logic.isSaneCapacity(1000f, 7500))
        assertFalse(Logic.isSaneCapacity(Float.NaN, 7500))
    }
}
