package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** v0.3.4: session mAh from history charge-counter evidence. */
class V034Test {

    private val hour = 3600000L
    private fun s(t: Long, level: Int, mah: Int?) =
        Logic.Sample(t, level, true, 34f, true, mah, 10f)

    @Test
    fun historyCounterBeatsUndercountedIntegration() {
        // Real session 40% -> 80% (+40), design 7500. Integrated current
        // only saw 1141 mAh (app killed); history counter shows the truth.
        val start = 10 * hour; val end = 12 * hour
        val samples = listOf(
            s(start, 40, 2800), s(start + hour, 60, 4200), s(end, 80, 5600)
        )
        val mah = Logic.sessionChargeMah(start, end, 40, 7500, -1f, 1141f, samples)
        assertEquals(2800f, mah, 1f) // implied 7000 mAh, health can form
        val session = Logic.Session(start, end, 40, 80, 20f, 36f, mah)
        assertEquals(1, Logic.healthSessions(listOf(session), 7500).size)
    }

    @Test
    fun partialCoverageScalesUp() {
        // Samples only cover 50% -> 70% of a 40% -> 80% session.
        val start = 10 * hour; val end = 12 * hour
        val samples = listOf(s(start + hour / 2, 50, 3500), s(end - hour / 2, 70, 4900))
        val mah = Logic.sessionChargeMah(start, end, 40, 7500, -1f, 900f, samples)
        assertEquals(2800f, mah, 1f) // 1400 * 40/20
    }

    @Test
    fun absurdCounterRejectedFallsBack() {
        val start = 10 * hour; val end = 12 * hour
        val samples = listOf(s(start, 40, 1000), s(end, 80, 9000)) // implied 20000
        val mah = Logic.sessionChargeMah(start, end, 40, 7500, 8000f, 2500f, samples)
        assertEquals(2500f, mah, 1f)
    }

    @Test
    fun directDeltaStillPreferredWhenSane() {
        val mah = Logic.sessionChargeMah(0, hour, 36, 7500, 2520f, 1141f, emptyList())
        assertEquals(2520f, mah, 1f)
    }

    @Test
    fun sparseUndercountRejectedFallsBackToIntegrated() {
        // Chowkidar case: sparse samples show only 140 mAh for a 40% gain
        // (implied capacity 350 mAh = 4.7% of design) while integrated
        // current saw a sane 900 mAh. The tiny candidate must be rejected.
        val start = 10 * hour; val end = 12 * hour
        val samples = listOf(s(start, 40, 3000), s(end, 80, 3140))
        val mah = Logic.sessionChargeMah(start, end, 40, 7500, -1f, 900f, samples)
        assertEquals(900f, mah, 1f)
        // Same for a tiny direct counter delta.
        assertEquals(900f, Logic.sessionChargeMah(start, end, 40, 7500, 140f, 900f, emptyList()), 1f)
    }

    @Test
    fun accentTextOnMeetsContrastForAllAccentsAndCards() {
        // Every accent x Light/Dark/AMOLED card must reach 4.5:1 as text.
        val accents = listOf(
            0xFF4A5D23.toInt(), 0xFF1B5E20.toInt(), 0xFF00695C.toInt(),
            0xFF3949AB.toInt(), 0xFF6A1B9A.toInt(), 0xFFBF360C.toInt(),
            0xFFF9A825.toInt(), 0xFF455A64.toInt(), 0xFF7C00E6.toInt()
        )
        val cards = listOf(0xFFFFFFFF.toInt(), 0xFF211A30.toInt(), 0xFF120D1D.toInt())
        for (a in accents) for (card in cards) {
            val c = Logic.accentTextOn(a, card, 0xFF211631.toInt())
            assertTrue(
                "accent %08X on %08X -> %08X ratio %.2f".format(a, card, c, Logic.contrastRatio(c, card)),
                Logic.contrastRatio(c, card) >= 4.5
            )
        }
        // Already-readable accent stays untouched (Violet on white).
        assertEquals(0xFF7C00E6.toInt(),
            Logic.accentTextOn(0xFF7C00E6.toInt(), 0xFFFFFFFF.toInt(), 0))
    }

    @Test
    fun glassStyleContrastAllThemesAndAccents() {
        // (bg, card, text, muted, dark) for Light / Dark / AMOLED.
        val themes = listOf(
            listOf(0xFFF6F2FC.toInt(), 0xFFFFFFFF.toInt(), 0xFF211631.toInt(), 0xFF5C4E73.toInt(), 0),
            listOf(0xFF14101D.toInt(), 0xFF211A30.toInt(), 0xFFF3EEFC.toInt(), 0xFFC4B8DC.toInt(), 1),
            listOf(0xFF000000.toInt(), 0xFF120D1D.toInt(), 0xFFF3EEFC.toInt(), 0xFFB7A9D4.toInt(), 1)
        )
        val accents = listOf(
            0xFF4A5D23.toInt(), 0xFF1B5E20.toInt(), 0xFF00695C.toInt(),
            0xFF3949AB.toInt(), 0xFF6A1B9A.toInt(), 0xFFBF360C.toInt(),
            0xFFF9A825.toInt(), 0xFF455A64.toInt(), 0xFF7C00E6.toInt()
        )
        for (t in themes) {
            val dark = t[4] == 1
            for (acc in accents) {
                val stops = listOf(Logic.glassGradientTop(t[0], acc, dark), t[0])
                for (stop in stops) {
                    val eff = Logic.effectiveOver(t[1], Logic.glassCardAlpha(dark), stop)
                    assertTrue("text %.2f".format(Logic.contrastRatio(t[2], eff)),
                        Logic.contrastRatio(t[2], eff) >= 4.5)
                    assertTrue("muted %.2f".format(Logic.contrastRatio(t[3], eff)),
                        Logic.contrastRatio(t[3], eff) >= 4.5)
                    assertTrue("text on gradient %.2f".format(Logic.contrastRatio(t[2], stop)),
                        Logic.contrastRatio(t[2], stop) >= 4.5)
                }
            }
        }
    }

    @Test
    fun glassStyleBackupKeyConsistent() {
        assertTrue(Logic.isExportableSettingKey("glass_style"))
        assertTrue(Logic.isValidSettingValue("glass_style", true))
        assertTrue(Logic.isValidSettingValue("glass_style", false))
        assertTrue(!Logic.isValidSettingValue("glass_style", "yes"))
    }

    @Test
    fun noEvidenceUsesIntegration() {
        val mah = Logic.sessionChargeMah(0, hour, 36, 7500, -1f, 1141f, emptyList())
        assertEquals(1141f, mah, 1f)
        assertTrue(Logic.sessionChargeMah(0, hour, 36, 7500, -1f, -5f, emptyList()) >= 0f)
    }
}
