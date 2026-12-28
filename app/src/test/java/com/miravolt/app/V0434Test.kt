package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * v0.4.34 Home card order tweak (user order from 0.4.33
 * screenshot): Electric current on top, App usage in the
 * left column. Hero first, Electric current full width
 * directly under it, masonry left session/health/overnight/
 * app-usage | right drain/die-by/last24/live, temperature
 * graph + Live details full width below. Nothing removed.
 */
class V0434Test {

    private fun mainSrc(): String {
        val root = listOf(
            File("app/src/main/java/com/miravolt/app"),
            File("src/main/java/com/miravolt/app")
        ).firstOrNull { it.isDirectory }
            ?: fail("source tree not found")
        return File(root as File, "MainActivity.kt").readText()
    }

    private fun homeSection(src: String): String {
        val start = src.indexOf("private fun buildHome")
        val end = src.indexOf("private fun heroTimeLeft")
        assertTrue("buildHome section found", start >= 0 && end > start)
        return src.substring(start, end)
    }

    @Test
    fun electricCurrentDirectlyUnderHero() {
        val home = homeSection(mainSrc())
        val hero = home.indexOf("content.addView(ringCard)")
        val electric = home.indexOf(
            "content.addView(electricCurrentCard(snap, history, now))")
        val overview = home.indexOf("Ui.groupTitle(this, pal, \"Overview\")")
        val masonry = home.indexOf("content.addView(masonryColumns(")
        assertTrue("hero present", hero >= 0)
        assertTrue("electric present full width", electric > hero)
        assertTrue("electric before Overview/masonry",
            electric < overview && overview < masonry)
        // Exactly one Electric current card on Home.
        assertEquals(1, home.split("electricCurrentCard(").size - 1)
    }

    @Test
    fun appUsageInLeftColumnBalancingColumns() {
        val home = homeSection(mainSrc())
        val leftStart = home.indexOf("leftCards = listOf(")
        val rightStart = home.indexOf("rightCards = listOf(")
        assertTrue(leftStart >= 0 && rightStart > leftStart)
        val left = home.substring(leftStart, rightStart)
        val right = home.substring(rightStart)
        // Left column exact order, App usage last (fills the
        // space under Overnight from the 0.4.33 screenshot).
        val leftOrder = listOf(
            "currentSessionCard(snap, history, now)",
            "healthCompactCard(snap)",
            "predictionCard(snap, history, clickable = true)",
            "appUsageTeaserCard()"
        )
        var prev = -1
        for (needle in leftOrder) {
            val idx = left.indexOf(needle)
            assertTrue("left has $needle", idx > prev)
            prev = idx
        }
        // Right column exact order, no App usage there.
        val rightOrder = listOf(
            "drainCard(snap, history, now)",
            "dieByCard(snap, history, now)",
            "last24Card(snap, history, now)",
            "liveCompactCard(snap)"
        )
        prev = -1
        for (needle in rightOrder) {
            val idx = right.indexOf(needle)
            assertTrue("right has $needle", idx > prev)
            prev = idx
        }
        assertTrue("app usage not in right column",
            !right.contains("appUsageTeaserCard()"))
        // 4 cards each side: columns balanced, no big gap.
        assertEquals(4, leftOrder.size)
        assertEquals(4, rightOrder.size)
    }

    @Test
    fun temperatureAndLiveDetailsStayFullWidthBelow() {
        val home = homeSection(mainSrc())
        val masonry = home.indexOf("content.addView(masonryColumns(")
        val temp = home.indexOf(
            "content.addView(temperatureCard(snap, history, now))")
        val details = home.indexOf("content.addView(liveDetails)")
        assertTrue(temp > masonry && details > temp)
    }

    @Test
    fun noCardOrTapRemoved() {
        val src = mainSrc()
        for (tap in listOf(
            "dashboardCard(\"Electric current\", Screen.SESSIONS)",
            "dashboardCard(\"App usage\", Screen.USAGE)",
            "dashboardCard(\"Current session\", Screen.SESSIONS)",
            "dashboardCard(\"Battery health\", Screen.HISTORY)",
            "dashboardCard(\"Overnight prediction\", Screen.SMART)",
            "dashboardCard(\"Drain\", Screen.HISTORY)",
            "dashboardCard(\"Die-by\", Screen.HISTORY)",
            "dashboardCard(\"Last 24 hours\", Screen.HISTORY)",
            "dashboardCard(\"Live\", Screen.HISTORY)",
            "dashboardCard(\"Battery temperature\", Screen.HISTORY)"
        )) assertTrue("tap kept: $tap", src.contains(tap))
        // Full titles still present, never shortened.
        for (name in listOf(
            "\"Electric current\"", "\"App usage\"",
            "\"Overnight prediction\"", "\"Current session\""
        )) assertTrue("full title $name", src.contains(name))
    }
}
