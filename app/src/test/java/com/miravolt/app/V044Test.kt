package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v0.4.4: real charge cycles, source chain system > Shizuku > estimate. */
class V044Test {
    @Test
    fun systemWins() {
        val c = Logic.resolveCycles(329, 300, 12.5f)
        assertEquals("329", c.text); assertEquals("System", c.source)
        assertTrue(c.real)
    }

    @Test
    fun shizukuFallback() {
        val c = Logic.resolveCycles(null, 329, 12.5f)
        assertEquals("329", c.text); assertEquals("Shizuku", c.source)
        val bad = Logic.resolveCycles(-1, 0, 12.5f)
        assertEquals("Estimated", bad.source); assertFalse(bad.real)
    }

    @Test
    fun estimateAndNone() {
        assertEquals("12.5", Logic.resolveCycles(null, null, 12.5f).text)
        val none = Logic.resolveCycles(null, null, null)
        assertEquals("—", none.text); assertFalse(none.real)
    }

    @Test
    fun dumpsysParse() {
        val fields = Logic.parseDumpsysBattery(
            "  level: 76\n  cycle count: 329\n  voltage: 4100\n")
        assertEquals(329, Logic.cycleFromDumpsys(fields))
        assertNull(Logic.cycleFromDumpsys(mapOf("level" to "76")))
        assertNull(Logic.cycleFromDumpsys(mapOf("cycle count" to "abc")))
        assertNull(Logic.cycleFromDumpsys(mapOf("cycle count" to "-5")))
    }
}
