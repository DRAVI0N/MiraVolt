package com.miravolt.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * v0.4.33 Home reorganize (user-approved preview): hero with
 * time left, two-column masonry in importance order, compact
 * health/live, graphs + Live details below, titles never cut,
 * no info or tap destination removed.
 */
class V0433Test {

    private fun srcFile(name: String): String {
        val root = listOf(
            File("app/src/main/java/com/miravolt/app"),
            File("src/main/java/com/miravolt/app")
        ).firstOrNull { it.isDirectory }
            ?: fail("source tree not found")
        return File(root as File, name).readText()
    }

    private fun homeSection(src: String): String {
        val start = src.indexOf("private fun buildHome")
        val end = src.indexOf("private fun heroTimeLeft")
        assertTrue("buildHome section found", start >= 0 && end > start)
        return src.substring(start, end)
    }

    @Test
    fun heroCarriesTimeLeftRemainingCardGone() {
        val src = srcFile("MainActivity.kt")
        assertFalse("Remaining card removed", src.contains("remainingCard"))
        assertFalse("old paired rows removed", src.contains("bentoRow"))
        val home = homeSection(src)
        assertTrue("hero time left inside hero",
            home.contains("ringCard.addView(heroTimeLeft(snap, history, now))"))
        assertTrue("hero keeps Remaining tap destination",
            home.contains("ringCard.setOnClickListener { show(Screen.HISTORY) }"))
        assertTrue("hero chips kept",
            home.contains("chipState") && home.contains("chipTemp") &&
                home.contains("chipPlug"))
        // Time-left info itself: both halves + charging case.
        assertTrue(src.contains("\"Time left, screen on\""))
        assertTrue(src.contains("\"Time left, screen off\""))
        assertTrue(src.contains("\"Time to full\""))
        assertTrue(src.contains("Logic.timeLeftText("))
    }

    @Test
    fun masonryOrderMatchesApprovedLayout() {
        val home = homeSection(srcFile("MainActivity.kt"))
        // v0.4.34 tweak: Electric current right under hero,
        // App usage moved into the left column.
        val order = listOf(
            "electricCurrentCard(snap, history, now)",
            "currentSessionCard(snap, history, now)",
            "healthCompactCard(snap)",
            "predictionCard(snap, history, clickable = true)",
            "appUsageTeaserCard()",
            "drainCard(snap, history, now)",
            "dieByCard(snap, history, now)",
            "last24Card(snap, history, now)",
            "liveCompactCard(snap)",
            "temperatureCard(snap, history, now)",
            "content.addView(liveDetails)"
        )
        var prev = -1
        for (needle in order) {
            val idx = home.indexOf(needle)
            assertTrue("present in Home: $needle", idx >= 0)
            assertTrue("order after previous: $needle", idx > prev)
            prev = idx
        }
        // Left column = session/health/overnight/app usage,
        // right = drain/die-by/last24/live (v0.4.34).
        assertTrue(home.contains("leftCards = listOf("))
        assertTrue(home.contains("rightCards = listOf("))
        assertTrue(
            home.indexOf("leftCards") < home.indexOf("rightCards"))
    }

    @Test
    fun masonryPackingNoStretchNoEmptySpace() {
        val src = srcFile("MainActivity.kt")
        val start = src.indexOf("private fun masonryColumns")
        val end = src.indexOf("private fun buildHome")
        val masonry = src.substring(start, end)
        // Columns weight 1 wide, wrap height; cards keep their
        // own content height inside a column.
        assertTrue(masonry.contains("LinearLayout.LayoutParams(0, -2, 1f)"))
        assertTrue(masonry.contains("clipChildren = false"))
        assertFalse("no fixed/stretched card height",
            masonry.contains("MATCH_PARENT, dp("))
    }

    @Test
    fun titlesNeverCut() {
        val views = srcFile("Views.kt")
        val start = views.indexOf("fun cardTitle")
        val title = views.substring(start, views.indexOf("fun chip", start))
        assertTrue("title wraps to 2 lines", title.contains("maxLines = 2"))
        assertTrue("title takes remaining width",
            title.contains("0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f"))
        assertFalse("no ellipsize on card titles",
            title.contains("ellipsize"))
        assertFalse("no single-line card titles",
            title.contains("maxLines = 1"))
        // Full names, not shortened labels.
        val src = srcFile("MainActivity.kt")
        for (name in listOf(
            "\"Current session\"", "\"Battery health\"",
            "\"Overnight prediction\"", "\"Last 24 hours\"",
            "\"Battery temperature\"", "\"Electric current\"",
            "\"App usage\"", "\"Die-by\"", "\"Drain\"",
            "\"Live\"", "\"Live details\""
        )) assertTrue("full title $name", src.contains(name))
    }

    @Test
    fun compactHealthAndLiveKeepDetailPath() {
        val src = srcFile("MainActivity.kt")
        // Health compact: %, quality, mAh of design, cycles+source,
        // tap to History full detail; cycles card lives there.
        assertTrue(src.contains(
            "dashboardCard(\"Battery health\", Screen.HISTORY)"))
        assertTrue(src.contains("Logic.healthQuality(health)"))
        assertTrue(src.contains("mAh of \$design mAh design"))
        assertTrue(src.contains("\"Charge cycles\""))
        assertTrue(src.contains("content.addView(cyclesCard(Battery.snapshot(this)))"))
        assertTrue(src.contains("content.addView(healthCard(compact = false))"))
        // Live compact: mA / W / temp, tap scrolls to details.
        assertTrue(src.contains("dashboardCard(\"Live\", Screen.HISTORY)"))
        assertTrue(src.contains("requestRectangleOnScreen"))
        assertTrue(src.contains("\"Live details\""))
    }

    @Test
    fun noInfoRemovedFromHome() {
        val src = srcFile("MainActivity.kt")
        // Every previous Home label/row still present somewhere.
        for (label in listOf(
            "Active drain (today)", "Idle drain (today)",
            // v0.4.37: rows kept, window label is honest
            // ("since unplug" only when known, else "recorded").
            "Active drain (\$window)", "Idle drain (\$window)",
            "Screen-on \$window", "Est. total screen-on / charge",
            "Used", "Charged", "Total time", "Screen on", "Screen off",
            "Charging speed", "Charger type", "Screen time today",
            "Idle drain used", "Health (system)", "Technology",
            "Charge remaining", "Counter level", "Plugged in",
            "Voltage", "Power", "Current", "Temperature",
            "charge cycles", "Partial charges tracked",
            "Last full charge", "Estimated capacity", "Confidence",
            "Sources", "Voltage check", "Warning signs"
        )) assertTrue("kept: $label", src.contains(label))
        // Tap destinations unchanged.
        for (tap in listOf(
            "dashboardCard(\"Current session\", Screen.SESSIONS)",
            "dashboardCard(\"Electric current\", Screen.SESSIONS)",
            "dashboardCard(\"Battery temperature\", Screen.HISTORY)",
            "dashboardCard(\"Last 24 hours\", Screen.HISTORY)",
            "dashboardCard(\"Die-by\", Screen.HISTORY)",
            "dashboardCard(\"App usage\", Screen.USAGE)",
            "dashboardCard(\"Drain\", Screen.HISTORY)",
            "dashboardCard(\"Overnight prediction\", Screen.SMART)"
        )) assertTrue("tap kept: $tap", src.contains(tap))
        // Rate-first session values (0.4.32) still via shared helper.
        assertTrue(src.contains("Logic.screenSplitValue(period.screenOnMs"))
    }

    @Test
    fun halfCardRowsStackedNotSqueezed() {
        val views = srcFile("Views.kt")
        assertTrue(views.contains("fun stackedLabelValue"))
        val src = srcFile("MainActivity.kt")
        // Session screen on/off + drain rows use stacked layout.
        assertTrue(src.contains(
            "Ui.stackedLabelValue(this, pal, \"Screen on\""))
        assertTrue(src.contains(
            "Ui.stackedLabelValue(this, pal, \"Active drain (today)\""))
    }
}
