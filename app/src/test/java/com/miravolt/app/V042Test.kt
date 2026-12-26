package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** v0.4.2 screenshot fix: chip accent tint contrast, white switch thumb. */
class V042Test {

    @Test fun chipTintFollowsAccentAndTextReadable() {
        // Green accent on light card / dark card: tint differs from the
        // old fixed purple cardAlt and chip text reaches 4.5:1.
        val green = 0xFF22C55E.toInt()
        val lightCard = 0xFFFFFFFF.toInt()
        val darkCard = 0xFF1B1426.toInt()
        for ((card, dark, text) in listOf(
            Triple(lightCard, false, 0xFF211631.toInt()),
            Triple(darkCard, true, 0xFFF3EEFC.toInt())
        )) {
            val tint = Logic.chipTint(green, card, dark)
            assertTrue(tint != card)
            val fg = Logic.accentTextOn(green, tint, text)
            assertTrue("contrast ${Logic.contrastRatio(fg, tint)}",
                Logic.contrastRatio(fg, tint) >= 4.5)
        }
        // Different accent -> different tint (follows accent, not fixed).
        assertTrue(Logic.chipTint(0xFF7C3AED.toInt(), lightCard, false) !=
            Logic.chipTint(green, lightCard, false))
    }

    @Test fun switchThumbOnIsWhite() {
        assertEquals(0xFFFFFFFF.toInt(), Logic.switchThumbOn())
    }
}
