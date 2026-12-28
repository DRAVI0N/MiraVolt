package com.miravolt.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * v0.4.31 header revert (2026-12-28 16:58 MYT screenshot):
 * the v0.4.30 header overlap fix (opaque top scrim +
 * dockSurface header + measured padding) clipped the header
 * title to "MiraV" on the phone. User: the previous header
 * was fine. Header must stay exactly as v0.4.29: no scrim
 * over the header zone, Ui.surface header, fixed content
 * padding, full "MiraVolt" title with per-tab subtitle.
 */
class V0431Test {

    private fun mainActivity(): String {
        val root = listOf(
            File("app/src/main/java/com/miravolt/app"),
            File("src/main/java/com/miravolt/app")
        ).firstOrNull { it.isDirectory }
            ?: fail("source tree not found")
        return File(root as File, "MainActivity.kt").readText()
    }

    @Test
    fun noScrimOverHeader() {
        val src = mainActivity()
        assertFalse("top scrim must stay reverted", src.contains("topScrim"))
        assertFalse("scrim params must stay reverted", src.contains("scrimParams"))
    }

    @Test
    fun headerIsPre0430Surface() {
        val src = mainActivity()
        assertTrue(
            "header background back to v0.4.29 Ui.surface",
            src.contains("baseColor = pal.dock")
        )
        assertTrue(
            "fixed v0.4.29 content padding",
            src.contains("content.setPadding(left + dp(20), top + dp(104)")
        )
    }

    @Test
    fun fullTitleAndEveryTabSubtitle() {
        val src = mainActivity()
        assertTrue(
            "full MiraVolt title, never clipped short",
            src.contains("Ui.text(this, \"MiraVolt\", 20f")
        )
        // One shared header for every tab; each subtitle present.
        for (sub in listOf(
            "Battery companion", "History & health",
            "Charging sessions", "App usage today",
            "Smart battery", "Settings"
        )) {
            assertTrue("subtitle missing: $sub", src.contains("\"$sub\""))
        }
    }
}
