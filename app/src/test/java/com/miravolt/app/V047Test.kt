package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * v0.4.7 MiraHz UI parity (M1-M30): pure colour/motion/recent/
 * fresh-default logic plus source-value guards for the geometry
 * that only exists in view code (dock, header, switch, slider,
 * sheets, AMOLED surfaces).
 */
class V047Test {

    @Test fun motionDurationsByIntensity() {
        assertEquals(320L, Logic.switchDurationMs(0, true))
        assertEquals(450L, Logic.switchDurationMs(1, true))
        assertEquals(550L, Logic.switchDurationMs(2, true))
        assertEquals(0L, Logic.switchDurationMs(2, false))
        assertEquals(160L, Logic.dockDurationMs(0, true))
        assertEquals(270L, Logic.dockDurationMs(1, true))
        assertEquals(380L, Logic.dockDurationMs(2, true))
        assertEquals(0L, Logic.dockDurationMs(1, false))
        // Corrupt intensity clamps, never crashes.
        assertEquals(320L, Logic.switchDurationMs(-5, true))
        assertEquals(550L, Logic.switchDurationMs(99, true))
    }

    @Test fun rippleIsAccentAt18Percent() {
        val c = Logic.rippleColour(0xFFABFF19.toInt())
        assertEquals(46, c ushr 24)
        assertEquals(0xABFF19, c and 0xFFFFFF)
    }

    @Test fun freshInstallDetection() {
        assertTrue(Logic.isFreshInstall(1000, 1000, false))
        assertTrue(Logic.isFreshInstall(0, 0, true))
        // Updated existing install: not fresh, defaults must not reset.
        assertFalse(Logic.isFreshInstall(1000, 2000, false))
        assertFalse(Logic.isFreshInstall(0, 0, false))
    }

    @Test fun hexParseGoodAndBad() {
        assertEquals(0xFFABFF19.toInt(), Logic.parseHexColour("#ABFF19"))
        assertEquals(0xFF0042FF.toInt(), Logic.parseHexColour("0042ff"))
        assertEquals(0xFFFF0000.toInt(), Logic.parseHexColour("#F00"))
        for (bad in listOf("", "#", "#12345", "#1234567", "#GGGGGG",
            "red", "#AB FF19", "0xABFF19", "#-12345")) {
            assertNull("bad hex accepted: $bad", Logic.parseHexColour(bad))
        }
        assertEquals("#ABFF19", Logic.formatHexColour(0xFFABFF19.toInt()))
    }

    @Test fun rgbParseGoodAndBad() {
        assertEquals(0xFFABFF19.toInt(), Logic.parseRgbColour("171, 255, 25"))
        assertEquals(0xFF0042FF.toInt(), Logic.parseRgbColour("0 66 255"))
        for (bad in listOf("", "1,2", "1,2,3,4", "256,0,0", "-1,0,0",
            "1.5,0,0", "a,b,c", "NaN,0,0", "Infinity,0,0")) {
            assertNull("bad rgb accepted: $bad", Logic.parseRgbColour(bad))
        }
        assertEquals("171, 255, 25",
            Logic.formatRgbColour(0xFFABFF19.toInt()))
    }

    @Test fun hsbParseFormatRoundTrip() {
        val lime = 0xFFABFF19.toInt()
        val text = Logic.formatHsbColour(lime)
        val back = Logic.parseHsbColour(text)!!
        // HSB integer rounding may shift a channel by a few steps.
        for (shift in listOf(16, 8, 0)) {
            val diff = kotlin.math.abs(
                (back shr shift and 0xFF) - (lime shr shift and 0xFF)
            )
            assertTrue("channel shift $shift diff $diff", diff <= 4)
        }
        assertEquals(0xFFFF0000.toInt(), Logic.parseHsbColour("0, 100, 100"))
        assertEquals(0xFF000000.toInt(), Logic.parseHsbColour("200, 50, 0"))
        for (bad in listOf("", "361,0,0", "-1,0,0", "0,101,0",
            "0,0,101", "x,y,z", "0,0")) {
            assertNull("bad hsb accepted: $bad", Logic.parseHsbColour(bad))
        }
    }

    @Test fun recentColoursDedupeCapCorrupt() {
        var list = emptyList<Int>()
        for (i in 1..12) {
            list = Logic.recentColoursUpdate(list, (0xFF shl 24) or i)
        }
        assertEquals(8, list.size)
        assertEquals((0xFF shl 24) or 12, list.first())
        list = Logic.recentColoursUpdate(list, (0xFF shl 24) or 5)
        assertEquals((0xFF shl 24) or 5, list.first())
        assertEquals(8, list.size)
        assertEquals(list, Logic.parseRecentColours(
            Logic.encodeRecentColours(list)))
        // Corrupt entries dropped, good ones kept, no crash.
        assertEquals(listOf(0xFFABFF19.toInt()),
            Logic.parseRecentColours("junk,FFABFF19,123,ZZZZZZZZ,00ABFF19"))
        assertEquals(emptyList<Int>(), Logic.parseRecentColours(""))
    }

    @Test fun newSettingsBackupValidation() {
        assertTrue(Logic.isValidSettingValue("dynamic_colours", true))
        assertTrue(Logic.isValidSettingValue("motion_on", false))
        assertTrue(Logic.isValidSettingValue("vibration_on", true))
        assertTrue(Logic.isValidSettingValue("animation_intensity", 2))
        assertFalse(Logic.isValidSettingValue("animation_intensity", 3))
        assertFalse(Logic.isValidSettingValue("dynamic_colours", "yes"))
        assertTrue(Logic.isValidSettingValue("recent_colours", "FFABFF19"))
        assertTrue(Logic.isValidSettingValue("recent_colours", ""))
        assertFalse(Logic.isValidSettingValue("recent_colours", "junkjunk"))
        assertTrue(Logic.isExportableSettingKey("dynamic_colours"))
        assertTrue(Logic.isExportableSettingKey("recent_colours"))
    }

    @Test fun backupRestoreKeepsCustomAccentIndex9() {
        // Chowkidar D1: custom/quick-pick/fresh-default accent index is
        // 9; importBackup clamped with count 9 (0..8), silently turning
        // it into 8 Violet on restore. Restore path must keep 9.
        val v = Logic.normalizeImportedSetting("accent", 9)
        assertEquals(9, Logic.clampAccentIndex((v as Number).toInt(), 10))
        assertEquals(9, Logic.clampAccentIndex(9L.toInt(), 10))
        // Source guard: Store import must clamp with 10 accents, not 9.
        val store = source("Store.kt")
        assertTrue(store.contains("(v as Number).toInt(), 10))"))
        assertFalse(store.contains("(v as Number).toInt(), 9))"))
    }

    @Test fun animationIntensityLongNormalizesToInt() {
        // Chowkidar D2: isValidSettingValue accepts Long for
        // animation_intensity, but normalizeImportedSetting missed the
        // key, so a Long would be stored via putLong and crash the
        // getInt reader with ClassCastException.
        assertTrue(Logic.isValidSettingValue("animation_intensity", 2L))
        val v = Logic.normalizeImportedSetting("animation_intensity", 2L)
        assertTrue("expected Int, got ${v.javaClass}", v is Int)
        assertEquals(2, v)
        assertEquals(0, Logic.normalizeImportedSetting(
            "animation_intensity", 0L))
    }

    @Test fun amoledContrastOnNewSurfaces() {
        val text = 0xFFEDEDED.toInt(); val muted = 0xFFA6A6A6.toInt()
        for (bg in listOf(0xFF000000.toInt(), 0xFF050505.toInt(),
            0xFF0C0C0C.toInt(), 0xFF101010.toInt(), 0xFF171717.toInt())) {
            assertTrue("text contrast", Logic.contrastRatio(text, bg) >= 4.5)
            assertTrue("muted contrast", Logic.contrastRatio(muted, bg) >= 4.5)
        }
    }

    private fun source(name: String): String {
        val root = listOf(
            File("app/src/main/java/com/miravolt/app"),
            File("src/main/java/com/miravolt/app")
        ).firstOrNull { it.isDirectory }
            ?: fail("source tree not found")
        return File(root as File, name).readText()
    }

    @Test fun parityGeometryInSource() {
        val main = source("MainActivity.kt")
        val views = source("Views.kt")
        val style = source("MiraStyle.kt")
        val store = source("Store.kt")
        // Dock/header M1-M6
        // v0.4.9 new reference: 88dp container, 72dp dock bottom.
        assertTrue(main.contains("FrameLayout.LayoutParams(-1, dp(88))"))
        assertTrue(main.contains("dp(72), Gravity.BOTTOM"))
        assertTrue(main.contains("setMargins(dp(20), 0, dp(20), dp(16))"))
        assertTrue(main.contains("setMargins(dp(20), dp(6), dp(20), 0)"))
        assertTrue(main.contains("dp(38), dp(38)"))
        assertTrue(main.contains("letterSpacing = 0.08f"))
        // Switch M7/M8: 30dp thumb, no big hero switch
        assertTrue(style.contains("val thumbD = 30f * d"))
        assertFalse(main.contains("big = true"))
        // Slider M10/M11
        assertTrue(style.contains("setMeasuredDimension(MeasureSpec.getSize(w), context.dp(56))"))
        assertTrue(style.contains("if (pressed) 2f else 1f"))
        // Colour picker M12-M17
        assertTrue(main.contains("VerticalColorSlider"))
        assertTrue(main.contains("listOf(\"HEX\", \"RGB\", \"HSB\")"))
        assertTrue(main.contains("0xFFABFF19.toInt()"))
        assertTrue(main.contains("0xFF0042FF.toInt()"))
        assertTrue(main.contains("setStroke(dp(2), 0x33000000)"))
        assertFalse(style.contains("centre preview dot"))
        // Rows/group/card M18-M20
        assertTrue(main.contains("leftMargin = dp(14)"))
        assertTrue(main.contains("topMargin = dp(3)"))
        assertTrue(views.contains("topMargin = ctx.dp(24)"))
        assertTrue(views.contains("text(ctx, title, 18f"))
        // Sheets M21-M25
        assertTrue(views.contains("ctx.dp(40), ctx.dp(4)"))
        assertTrue(views.contains("bottomMargin = ctx.dp(14)"))
        assertTrue(views.contains("setDimAmount(0.45f)"))
        assertTrue(main.contains("minimumHeight = dp(56)"))
        assertTrue(main.contains("Ui.rippleCard(this@MainActivity, pal.cardAlt, 20f)"))
        // Themes M26-M30
        assertTrue(store.contains("v047_defaults_done"))
        assertTrue(store.contains("getString(\"theme\", \"light\")"))
        assertTrue(main.contains("\"Dynamic colours\""))
        assertTrue(main.contains("dynamic_colours\", false"))
        // v0.4.36: AMOLED surfaces live in Logic.surfacesFor.
        val logicSrc = java.io.File(
            "app/src/main/java/com/miravolt/app/Logic.kt").readText()
        assertTrue(logicSrc.contains("0xFF050505"))
        assertTrue(logicSrc.contains("0xFF0C0C0C"))
        assertTrue(logicSrc.contains("0xFF101010"))
        assertTrue(main.contains("\"Animation intensity\""))
        assertTrue(main.contains("\"Vibration\""))
        assertTrue(views.contains("Logic.rippleColour"))
        assertFalse(views.contains("0x33000000), base"))
        // No stale version text
        assertFalse(main.contains("0.4.1 (13)"))
        assertFalse(main.contains("Version 0.4.6"))
    }
}
