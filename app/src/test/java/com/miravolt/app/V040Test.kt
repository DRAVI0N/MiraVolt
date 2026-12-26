package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.4.0 MiraHz-style restyle: colour-wheel math, Inside-Circle slider
 * clamping, custom accent backup key. Existing options/keys unchanged.
 */
class V040Test {

    @Test fun hsvPrimaryColours() {
        assertEquals(0xFFFF0000.toInt(), Logic.hsvToArgb(0f, 1f, 1f))
        assertEquals(0xFF00FF00.toInt(), Logic.hsvToArgb(120f, 1f, 1f))
        assertEquals(0xFF0000FF.toInt(), Logic.hsvToArgb(240f, 1f, 1f))
        assertEquals(0xFFFFFFFF.toInt(), Logic.hsvToArgb(200f, 0f, 1f))
        assertEquals(0xFF000000.toInt(), Logic.hsvToArgb(200f, 1f, 0f))
    }

    @Test fun hsvHueWrapsAndClamps() {
        assertEquals(
            Logic.hsvToArgb(10f, 0.5f, 0.5f),
            Logic.hsvToArgb(370f, 0.5f, 0.5f)
        )
        assertEquals(
            Logic.hsvToArgb(350f, 0.5f, 0.5f),
            Logic.hsvToArgb(-10f, 0.5f, 0.5f)
        )
        // Out-of-range sat/val clamp instead of producing junk channels.
        assertEquals(0xFFFF0000.toInt(), Logic.hsvToArgb(0f, 5f, 5f))
    }

    @Test fun clamp01GuardsSlider() {
        assertEquals(0f, Logic.clamp01(-0.5f), 0f)
        assertEquals(1f, Logic.clamp01(1.5f), 0f)
        assertEquals(0.25f, Logic.clamp01(0.25f), 0f)
        assertEquals(0f, Logic.clamp01(Float.NaN), 0f)
    }

    @Test fun customAccentBackupKey() {
        val violet = 0xFF7C00E6.toInt()
        assertTrue(Logic.validCustomAccent(violet))
        assertFalse(Logic.validCustomAccent(0x007C00E6))
        assertTrue(Logic.isValidSettingValue("accent_custom", violet))
        assertTrue(Logic.isValidSettingValue("accent_custom", violet.toLong()))
        assertFalse(Logic.isValidSettingValue("accent_custom", 0x007C00E6))
        assertFalse(Logic.isValidSettingValue("accent_custom", "violet"))
        // Long in backup normalizes to Int for getInt readers.
        val normalized = Logic.normalizeImportedSetting(
            "accent_custom", violet.toLong()
        )
        assertTrue(normalized is Int)
        assertEquals(violet, normalized)
        // Exportable (not transient), and accent index 9 = custom clamps.
        assertTrue(Logic.isExportableSettingKey("accent_custom"))
        assertEquals(9, Logic.clampAccentIndex(9, 10))
        assertEquals(9, Logic.clampAccentIndex(99, 10))
        assertEquals(8, Logic.clampAccentIndex(8, 10))
    }

    @Test fun oldBackupKeysStillValid() {
        // Spot-check pre-v0.4.0 keys still pass validation unchanged.
        assertTrue(Logic.isValidSettingValue("theme", "amoled"))
        assertTrue(Logic.isValidSettingValue("accent", 8))
        assertTrue(Logic.isValidSettingValue("glass_style", false))
        assertTrue(Logic.isValidSettingValue("monitoring", true))
        assertTrue(Logic.isValidSettingValue("notif_refresh_sec", 30))
        assertTrue(Logic.isValidSettingValue("battery_replaced_on", 0))
    }
}
