package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v0.3.6: header insets + app display names (Dravion screenshot). */
class V036Test {

    @Test fun appNameUsesRealLabel() {
        assertEquals("Free Fire MAX",
            Logic.displayAppName("Free Fire MAX", "com.dts.freefiremax"))
        assertEquals("WhatsApp",
            Logic.displayAppName("  WhatsApp ", "com.whatsapp"))
    }

    @Test fun appNameFallsBackToPackage() {
        assertEquals("com.example.app", Logic.displayAppName(null, "com.example.app"))
        assertEquals("com.example.app", Logic.displayAppName("", "com.example.app"))
        assertEquals("com.example.app", Logic.displayAppName("   ", "com.example.app"))
    }

    @Test fun headerSitsBelowStatusBar() {
        // 80px status bar + 42px base gap: header starts under the bar.
        assertEquals(122, Logic.headerTopMargin(80, 42))
        assertEquals(42, Logic.headerTopMargin(0, 42))
        assertEquals(42, Logic.headerTopMargin(-5, 42))
    }

    @Test fun contentClearsDockAndNavBar() {
        assertEquals(372 + 60, Logic.contentBottomPadding(60, 372))
        assertEquals(372, Logic.contentBottomPadding(0, 372))
        assertEquals(372, Logic.contentBottomPadding(-1, 372))
    }

    @Test fun sharePercentMathIsSafe() {
        assertEquals(50, Logic.sharePercent(1800000L, 3600000L))
        assertEquals(100, Logic.sharePercent(3600000L, 3600000L))
        assertEquals(33, Logic.sharePercent(1L, 3L))
        assertEquals(0, Logic.sharePercent(1000L, 0L)) // zero total
        assertEquals(0, Logic.sharePercent(0L, 3600000L))
        assertEquals(0, Logic.sharePercent(-5L, -10L))
        assertEquals(100, Logic.sharePercent(7200000L, 3600000L)) // clamped
    }

    @Test fun serviceSwitchLogic() {
        // Default ON, existing users unchanged.
        assertTrue(Logic.serviceShouldRun(true, true, isBootEvent = false))
        assertTrue(Logic.serviceShouldRun(true, true, isBootEvent = true))
        // ON but start-after-boot off: boot does not start, plug does.
        assertFalse(Logic.serviceShouldRun(true, false, isBootEvent = true))
        assertTrue(Logic.serviceShouldRun(true, false, isBootEvent = false))
        // OFF stops everything, boot included.
        assertFalse(Logic.serviceShouldRun(false, true, isBootEvent = true))
        assertFalse(Logic.serviceShouldRun(false, true, isBootEvent = false))
        assertFalse(Logic.serviceShouldRun(false, false, isBootEvent = true))
    }

    @Test fun serviceKeyInBackupValidation() {
        assertTrue(Logic.isValidSettingValue("monitoring", true))
        assertTrue(Logic.isValidSettingValue("monitoring", false))
        assertFalse(Logic.isValidSettingValue("monitoring", "yes"))
        assertTrue(Logic.isExportableSettingKey("monitoring"))
    }
}
