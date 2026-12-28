package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v0.4.1: MiraHz dock glow math, jelly geometry, settings categories, 24h idle time-left. */
class V041Test {

    @Test fun dockGlowMiraHzMath() {
        // v0.4.9 NEW MiraHz reference (MainScreen MiraDock):
        // radiusX 74dp, tilt -8, scaleY 0.58, alpha 0.34 light /
        // 0.42 dark, stops 0/0.55/1, glow spills outside the dock.
        val (hx, hy) = Logic.dockGlowHalfExtents(67f, 72f)
        assertTrue("hx=$hx", hx in 73f..74f)
        assertTrue("hy=$hy", hy > 36f)
        assertTrue(Logic.dockGlowAlphas(false).contentEquals(intArrayOf(87, 39, 0)))
        assertTrue(Logic.dockGlowAlphas(true).contentEquals(intArrayOf(107, 48, 0)))
    }

    @Test fun jellySwitchGeometry() {
        assertEquals(1f, Logic.jellyStretch(0f), 0.001f)
        assertEquals(1.55f, Logic.jellyStretch(0.5f), 0.001f)
        assertEquals(1f, Logic.jellyStretch(1f), 0.001f)
        assertEquals(0.78f, Logic.jellySqueeze(0.5f), 0.001f)
        assertEquals(320L, Logic.jellyDurationMs(0.9f, 1f))
        assertEquals(450L, Logic.jellyDurationMs(0.4f, 1f))
        assertEquals(550L, Logic.jellyDurationMs(0f, 1f))
    }

    @Test fun settingsCategoriesCoverEveryOptionOnce() {
        val cats = Logic.settingsCategories
        assertEquals(
            listOf("Appearance", "Notifications", "Alerts", "Battery",
                "General", "Permissions", "Data", "Diagnostics", "About"),
            cats.map { it.first }
        )
        val ids = cats.flatMap { it.second }
        assertEquals("duplicate option ids", ids.size, ids.toSet().size)
        assertTrue(ids.size >= 40)
        for ((_, opts) in cats) assertTrue(opts.isNotEmpty())
    }

    @Test fun screenOffLeftUsesIdleEstimate() {
        // No idle rate today -> 24h estimate, labelled as estimate.
        assertEquals(
            "3d 2h (est. from last 24h)",
            Logic.timeLeftText(99, null, 1.35f)
        )
        // Today's measured idle wins over the estimate, plain est. label.
        assertEquals("1d 16h (est.)", Logic.timeLeftText(99, 2.5f, 1.35f))
        // Neither -> Measuring.
        assertEquals("Measuring", Logic.timeLeftText(99, null, null))
        // Absurd/zero rates never produce absurd times.
        assertEquals("Measuring", Logic.timeLeftText(99, 0f, 0f))
        assertEquals("Measuring", Logic.timeLeftText(99, -1f, Float.NaN))
    }

    @Test fun timeLeftMinutesSanity() {
        assertEquals(5940L, Logic.timeLeftMinutes(99, 1f))
        assertNull(Logic.timeLeftMinutes(99, null))
        assertNull(Logic.timeLeftMinutes(99, 0.01f))
    }

    @Test fun heatmapAggregation() {
        val day = 86400000L
        val start = 1704067200000L // fixed month start (UTC midnight)
        fun s(t: Long, level: Int, charging: Boolean = false, screen: Boolean = true) =
            Logic.Sample(t, level, charging, 30f, screen)
        val samples = listOf(
            s(start + 3600000, 90), s(start + 2 * 3600000, 80), // day1 used 10
            s(start + 3 * 3600000, 85, charging = true),        // day1 charged 5
            s(start + day + 3600000, 85), s(start + day + 2 * 3600000, 60) // day2 used 25
        )
        val days = Logic.heatmapDays(samples, start, 31, 0L)
        assertEquals(31, days.size)
        assertEquals(10, days[0].usedPercent)
        assertEquals(5, days[0].chargedPercent)
        assertTrue(days[0].hasData)
        assertEquals(25, days[1].usedPercent)
        assertTrue(!days[5].hasData)
        assertEquals(0, Logic.heatLevel(days[5]))
        assertTrue(Logic.heatLevel(days[1]) >= Logic.heatLevel(days[0]))
    }

    @Test fun perAppMahSumsToTotal() {
        val shares = Logic.perAppMahShares(listOf(3600000L, 1800000L, 600000L), 600f)
        assertEquals(600f, shares.sum(), 0.01f)
        assertTrue(shares[0] > shares[1] && shares[1] > shares[2])
        assertEquals(listOf(0f, 0f), Logic.perAppMahShares(listOf(0L, 0L), 100f))
        assertEquals(0f, Logic.perAppMahShares(listOf(1000L), 0f).sum(), 0.01f)
        // Screen mAh estimate guards.
        assertNull(Logic.screenMahEstimate(null, 5000, 3600000L))
        assertNull(Logic.screenMahEstimate(0f, 5000, 3600000L))
        assertNull(Logic.screenMahEstimate(10f, 0, 3600000L))
        assertEquals(500f, Logic.screenMahEstimate(10f, 5000, 3600000L)!!, 0.1f)
    }

    @Test fun dieByGuards() {
        val now = 1704067200000L
        assertEquals(now + 10 * 3600000L, Logic.dieByMs(now, 50, 5f, false))
        assertNull(Logic.dieByMs(now, 50, 0f, false))
        assertNull(Logic.dieByMs(now, 50, -3f, false))
        assertNull(Logic.dieByMs(now, 50, Float.NaN, false))
        assertNull(Logic.dieByMs(now, 50, 5f, true))
        assertNull(Logic.dieByMs(now, 50, null, false))
    }

    @Test fun passportGradeAndText() {
        assertEquals("A+", Logic.passportGrade(97f))
        assertEquals("A", Logic.passportGrade(92f))
        assertEquals("B", Logic.passportGrade(87f))
        assertEquals("C", Logic.passportGrade(82f))
        assertEquals("D", Logic.passportGrade(75f))
        assertEquals("E", Logic.passportGrade(60f))
        assertEquals("Learning", Logic.passportGrade(null))
        val text = Logic.passportText(92f, 4600f, 5000, 120.5f, "1 Jan 2026", 300L, "25 Dec 2026")
        assertTrue(text.contains("Grade: A"))
        assertTrue(text.contains("estimated"))
        // New die-by keys are backup-valid + normalized.
        assertTrue(Logic.isValidSettingValue("alert_die_by_on", true))
        assertTrue(Logic.isValidSettingValue("alert_die_by_hours", 2))
        assertTrue(!Logic.isValidSettingValue("alert_die_by_hours", 99))
        assertEquals(2, Logic.normalizeImportedSetting("alert_die_by_hours", 2L))
    }

    @Test fun chargerCurveMath() {
        fun session(gained: Int, mins: Long, peak: Float) = Logic.Session(
            0L, mins * 60000L, 20, 20 + gained, peak, 35f, gained * 50f, "a", 1)
        val curve = Logic.chargerCurve(listOf(session(60, 60, 25f), session(30, 60, 15f)))
        assertEquals(2, curve.sessions)
        assertEquals(25f, curve.peakWatts, 0.01f)
        // At 60 min average gain = (60+30)/2 = 45.
        assertEquals(45f, curve.points.first { it.first == 60f }.second, 0.01f)
        assertEquals(0, Logic.chargerCurve(emptyList()).sessions)
    }
}
