package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * v0.4.32 header title + collapse (2026-12-28 18:06 MYT
 * screenshots): title clipped to the subtitle width —
 * "MiraV" over SETTINGS, "MiraVol" over APPEARANCE, "Mira"
 * over ALERTS. User: full "MiraVolt" one string on every
 * screen; header collapses on scroll down and returns on
 * scroll up, with a smooth animated transition that can
 * reverse mid-animation.
 */
class V0432Test {

    private fun mainActivity(): String {
        val root = listOf(
            File("app/src/main/java/com/miravolt/app"),
            File("src/main/java/com/miravolt/app")
        ).firstOrNull { it.isDirectory }
            ?: fail("source tree not found")
        return File(root as File, "MainActivity.kt").readText()
    }

    @Test
    fun titleWidthIndependentOfSubtitle() {
        val src = mainActivity()
        // Titles column fills remaining header width (weight 1),
        // never wrap_content measured to the subtitle.
        assertTrue(
            "titles column weight 1, not wrap width",
            src.contains(
                "layoutParams = LinearLayout.LayoutParams(0, -2, 1f)")
        )
        assertFalse(
            "old wrap-width titles column must be gone",
            src.contains(
                "val titles = LinearLayout(this).apply {\n" +
                    "            orientation = LinearLayout.VERTICAL\n" +
                    "            layoutParams = " +
                    "LinearLayout.LayoutParams(-2, -2)")
        )
        // One full string, single line, full column width.
        assertTrue(src.contains("Ui.text(this, \"MiraVolt\", 20f"))
        assertTrue(src.contains("isSingleLine = true"))
    }

    @Test
    fun headerCollapseWiring() {
        val src = mainActivity()
        assertTrue(
            "scroll listener drives header",
            src.contains("sv.setOnScrollChangeListener"))
        assertTrue(
            "direction decision via tested Logic helper",
            src.contains("Logic.headerScrollDecision("))
        assertTrue(
            "animated transition, not a snap",
            src.contains("header.animate()") &&
                src.contains(".translationY(targetTy)") &&
                src.contains(".alpha(targetAlpha)"))
        assertTrue(
            "mid-animation reverse: cancel + re-aim from current",
            src.contains("header.animate().cancel()") &&
                src.contains("Logic.headerAnimDurationMs("))
        // Motion off = instant: caller must not add +60 to a
        // zero base duration (Chowkidar round 1 FAIL).
        assertTrue(
            "Motion off instant at the caller, not just helper",
            src.contains("animScaleNow == 0f || baseDur <= 0L"))
        // The rejected 0.4.30 opaque/scrim header stays out.
        assertFalse(src.contains("topScrim"))
    }

    @Test
    fun scrollDecisionDirections() {
        val t = 84 // 28dp at density 3
        // Near the top the header always shows.
        assertEquals(-1, Logic.headerScrollDecision(500, 0, t))
        assertEquals(-1, Logic.headerScrollDecision(500, t, t))
        // Down past threshold hides, up past it shows.
        assertEquals(1, Logic.headerScrollDecision(t, 900, t))
        assertEquals(1, Logic.headerScrollDecision(400, 900, t))
        assertEquals(-1, Logic.headerScrollDecision(-t, 900, t))
        assertEquals(-1, Logic.headerScrollDecision(-400, 900, t))
        // Small travel keeps current state (no jitter).
        assertEquals(0, Logic.headerScrollDecision(t - 1, 900, t))
        assertEquals(0, Logic.headerScrollDecision(-(t - 1), 900, t))
        assertEquals(0, Logic.headerScrollDecision(0, 900, t))
    }

    @Test
    fun percentPerHourFirstPreviewOrder() {
        // User-approved preview shape:
        // "Screen on: 6.7%/h • 2h 47m • 18.8% (1336 mAh)"
        assertEquals(
            "6.7%/h • 2h 47m • 18.6% (1336 mAh)",
            Logic.screenSplitValue(167 * 60000L, 18.6f, 1336f))
        assertEquals(
            "5.8%/h • 1h 29m • 8.6% (609 mAh)",
            Logic.screenSplitValue(89 * 60000L, 8.6f, 609f))
        // No honest rate: starts with time, no gap/double separator.
        assertEquals(
            "30s • 0.5% (4 mAh)",
            Logic.screenSplitValue(30000L, 0.5f, 4f))
        assertEquals(
            "2h 0m • —%",
            Logic.screenSplitValue(2 * 3600000L, null, null))
    }

    @Test
    fun chargingLineRateFirst() {
        val period = Logic.PeriodStats(
            durationMs = 660_000, screenOnMs = 660_000, screenOffMs = 0,
            screenOnMah = 339f, screenOffMah = 0f,
            screenOnPercent = 4.5f, screenOffPercent = 0f,
            totalMah = 339f, totalPercent = 4.5f
        )
        val c = Logic.richNotification(
            charging = true, level = 64, precisePct = null,
            currentMa = 2574, watts = 10.4f, voltageApprox = false,
            tempC = 34.8f, period = period,
            activePerHour = null, idlePerHour = null, sleep = null
        )
        assertEquals(
            "Charged: 24.5%/h • +4.5% (339 mAh) in 11m since plug-in",
            c.lines[0])
        // Screen lines in the same notification: rate first too.
        assertTrue(c.lines.any {
            it.startsWith("Screen on: 24.5%/h • ") })
    }

    @Test
    fun animDurationScalesWithRemainingTravel() {
        // Full travel = full duration; half travel (mid-animation
        // reverse) = about half, never a snap, never a restart.
        assertEquals(330L, Logic.headerAnimDurationMs(330L, 1f))
        assertEquals(165L, Logic.headerAnimDurationMs(330L, 0.5f))
        assertTrue(Logic.headerAnimDurationMs(330L, 0.1f) >= 60L)
        assertEquals(0L, Logic.headerAnimDurationMs(330L, 0f))
        // Motion off stays instant at any distance.
        assertEquals(0L, Logic.headerAnimDurationMs(0L, 1f))
        assertEquals(0L, Logic.headerAnimDurationMs(0L, 0.5f))
    }
}
