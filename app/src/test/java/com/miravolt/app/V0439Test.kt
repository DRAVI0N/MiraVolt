package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * v0.4.39 save animation everywhere (user order 2027-01-01,
 * reference video): sheet option select with accent border +
 * Save button text change, pill shrinks to a circle, green
 * tick only on real success, red X on error, destructive red
 * (never green), pill toast "saved • View". Motion OFF /
 * animator scale 0 = instant. Double-tap safe.
 */
class V0439Test {

    private fun srcFile(name: String): String {
        val root = listOf(
            File("app/src/main/java/com/miravolt/app"),
            File("src/main/java/com/miravolt/app")
        ).firstOrNull { it.isDirectory }
            ?: fail("source tree not found")
        return File(root as File, name).readText()
    }

    private fun manifest(): String {
        val f = listOf(
            File("app/src/main/AndroidManifest.xml"),
            File("src/main/AndroidManifest.xml")
        ).firstOrNull { it.isFile }
            ?: fail("manifest not found")
        return (f as File).readText()
    }

    @Test
    fun successOnlyOnRealSuccess() {
        assertEquals(Logic.SaveAnimPhase.SUCCESS,
            Logic.saveAnimResultPhase(true, destructive = false))
        assertEquals(Logic.SaveAnimPhase.ERROR,
            Logic.saveAnimResultPhase(false, destructive = false))
        assertEquals(Logic.SaveAnimPhase.ERROR,
            Logic.saveAnimResultPhase(false, destructive = true))
    }

    @Test
    fun destructiveNeverGreenTick() {
        val phase = Logic.saveAnimResultPhase(true, destructive = true)
        assertEquals(Logic.SaveAnimPhase.DESTRUCTIVE_DONE, phase)
        assertFalse(Logic.saveAnimShowsGreenTick(phase))
        assertTrue(Logic.saveAnimShowsGreenTick(
            Logic.SaveAnimPhase.SUCCESS))
        assertFalse(Logic.saveAnimShowsGreenTick(
            Logic.SaveAnimPhase.ERROR))
        assertFalse(Logic.saveAnimShowsGreenTick(
            Logic.SaveAnimPhase.WORKING))
        assertFalse(Logic.saveAnimShowsGreenTick(
            Logic.SaveAnimPhase.IDLE))
    }

    @Test
    fun doubleTapGuard() {
        assertTrue(Logic.saveAnimAcceptsTap(Logic.SaveAnimPhase.IDLE))
        for (phase in listOf(
            Logic.SaveAnimPhase.WORKING, Logic.SaveAnimPhase.SUCCESS,
            Logic.SaveAnimPhase.ERROR,
            Logic.SaveAnimPhase.DESTRUCTIVE_DONE
        )) assertFalse(Logic.saveAnimAcceptsTap(phase))
    }

    @Test
    fun motionOffAndZeroScaleAreInstant() {
        for (intensity in 0..2) {
            assertEquals(0L, Logic.saveAnimMorphMs(intensity, false, 1f))
            assertEquals(0L, Logic.saveAnimHoldMs(intensity, false, 1f))
            assertEquals(0L, Logic.pillToastAnimMs(intensity, false, 1f))
            assertEquals(0L, Logic.saveAnimMorphMs(intensity, true, 0f))
            assertEquals(0L, Logic.saveAnimHoldMs(intensity, true, 0f))
            assertEquals(0L, Logic.pillToastAnimMs(intensity, true, 0f))
        }
    }

    @Test
    fun durationsGrowWithIntensity() {
        assertTrue(Logic.saveAnimMorphMs(0, true, 1f) <
            Logic.saveAnimMorphMs(1, true, 1f))
        assertTrue(Logic.saveAnimMorphMs(1, true, 1f) <
            Logic.saveAnimMorphMs(2, true, 1f))
        assertTrue(Logic.saveAnimHoldMs(1, true, 1f) > 0L)
        assertTrue(Logic.pillToastAnimMs(1, true, 1f) > 0L)
        // Out-of-range intensity clamps, never crashes.
        assertEquals(Logic.saveAnimMorphMs(0, true, 1f),
            Logic.saveAnimMorphMs(-5, true, 1f))
        assertEquals(Logic.saveAnimMorphMs(2, true, 1f),
            Logic.saveAnimMorphMs(99, true, 1f))
    }

    @Test
    fun noSystemToastLeftInUi() {
        for (name in listOf(
            "MainActivity.kt", "ClockPicker.kt", "DatePicker.kt",
            "SaveAnim.kt", "Views.kt", "MiraStyle.kt"
        )) {
            val text = srcFile(name)
            assertFalse("$name still uses Toast.makeText",
                text.contains("Toast.makeText"))
            assertFalse("$name still imports Toast",
                text.contains("import android.widget.Toast"))
        }
    }

    @Test
    fun noStockDialogButtonsLeft() {
        for (name in listOf(
            "MainActivity.kt", "ClockPicker.kt", "DatePicker.kt"
        )) {
            val text = srcFile(name)
            assertFalse("$name stock positive button",
                text.contains("setPositiveButton"))
            assertFalse("$name stock negative button",
                text.contains("setNegativeButton"))
            assertFalse("$name stock neutral button",
                text.contains("setNeutralButton"))
        }
    }

    @Test
    fun sharedComponentUsedEverywhere() {
        val main = srcFile("MainActivity.kt")
        val save = srcFile("SaveAnim.kt")
        assertTrue(save.contains("class MorphSaveButton"))
        assertTrue(save.contains("object PillToast"))
        assertTrue(main.contains("MorphSaveButton"))
        assertTrue(main.contains("PillToast"))
        assertTrue(srcFile("ClockPicker.kt").contains("MorphSaveButton"))
        assertTrue(srcFile("DatePicker.kt").contains("MorphSaveButton"))
        // Option sheet: border + Save text change + pill toast.
        assertTrue(main.contains("\"Save \${options[selected]}\""))
        assertTrue(main.contains("saved: \${options[chosen]}"))
        // SAF cancel claims nothing; success after real write.
        assertTrue(main.contains("Cancelled — nothing was saved"))
        assertTrue(main.contains("Backup exported"))
        assertTrue(main.contains("Backup restored"))
        // Destructive places are red.
        assertTrue(main.contains("destructive = true"))
        assertTrue(srcFile("DatePicker.kt")
            .contains("destructive = true"))
    }

    @Test
    fun glassBlobDriftSlowAndBounded() {
        for (i in 0 until Logic.GLASS_BLOB_COUNT) {
            val period = Logic.glassBlobPeriodMs(i)
            assertTrue(period in 14_000L..18_000L)
            var prev = Logic.glassBlobCenter(i, 0)
            for (t in 0L..36_000L step 500L) {
                val c = Logic.glassBlobCenter(i, t)
                assertTrue(c.first in -0.05f..1.05f)
                assertTrue(c.second in -0.05f..1.05f)
                // Slow premium drift: under 2% of screen / 0.5s.
                assertTrue(kotlin.math.abs(c.first - prev.first) < 0.02f)
                assertTrue(kotlin.math.abs(c.second - prev.second) < 0.02f)
                prev = c
            }
            // X path loops with its period (Y runs at 0.83x
            // for a non-repeating premium wander).
            val a = Logic.glassBlobCenter(i, 0)
            val b = Logic.glassBlobCenter(i, period)
            assertTrue(kotlin.math.abs(a.first - b.first) < 0.01f)
        }
    }

    @Test
    fun glassContrastAllThemesAccentsAndBlobs() {
        // Real paint order: gradient-top base, then blobs
        // (single and all four stacked), then glass card /
        // card-top-light fill; muted is glass-strengthened.
        val accents = listOf(
            0xFF4A5D23.toInt(), 0xFF1B5E20.toInt(), 0xFF00695C.toInt(),
            0xFF3949AB.toInt(), 0xFF6A1B9A.toInt(), 0xFFBF360C.toInt(),
            0xFFF9A825.toInt(), 0xFF455A64.toInt(), 0xFF7C00E6.toInt(),
            0xFFABFF19.toInt(), 0xFF0042FF.toInt(),
            0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFFFF0000.toInt(),
            0xFF00FF00.toInt(), 0xFF0000FF.toInt(), 0xFFFFFF00.toInt(),
            0xFFFF00FF.toInt(), 0xFF00FFFF.toInt()
        )
        for (mode in listOf("light", "dark", "amoled")) {
            val dark = mode != "light"
            for (acc in accents) {
                val surf = Logic.surfacesFor(acc, mode)
                val muted = Logic.glassMuted(surf.muted, surf.text)
                val fill = Logic.glassFillColor(surf.card, acc, dark)
                val fillTop = Logic.blendArgb(
                    fill, 0xFFFFFFFF.toInt(), if (dark) 0.04 else 0.35)
                val gradient = Logic.glassGradientTop(surf.bg, acc, dark)
                val backgrounds = mutableListOf(gradient)
                for (i in 0 until Logic.GLASS_BLOB_COUNT) {
                    backgrounds.add(Logic.effectiveOver(
                        Logic.glassBlobColor(acc, i, dark),
                        Logic.glassBlobAlpha(dark), gradient))
                }
                var stack = gradient
                for (i in 0 until Logic.GLASS_BLOB_COUNT) {
                    stack = Logic.effectiveOver(
                        Logic.glassBlobColor(acc, i, dark),
                        Logic.glassBlobAlpha(dark), stack)
                }
                backgrounds.add(stack)
                for ((bi, bg) in backgrounds.withIndex()) {
                    val checks = mutableListOf(
                        Triple("text/bg", surf.text, bg),
                        Triple("muted/bg", muted, bg)
                    )
                    for ((cname, colour) in listOf(
                        "card" to fill, "cardTop" to fillTop
                    )) {
                        val eff = Logic.effectiveOver(
                            colour, Logic.glassCardAlpha(dark), bg)
                        checks.add(Triple("text/$cname", surf.text, eff))
                        checks.add(Triple("muted/$cname", muted, eff))
                    }
                    // Accent text (group titles on bg, accents
                    // on glass card) must also stay >= 4.5.
                    checks.add(Triple("accent/bg",
                        Logic.accentTextOnGlass(
                            acc, surf.bg, dark, surf.text), bg))
                    checks.add(Triple("accent/cardTop",
                        Logic.accentTextOnGlassSurface(
                            acc, surf.card, surf.bg, dark, surf.text),
                        Logic.effectiveOver(
                            fillTop, Logic.glassCardAlpha(dark), bg)))
                    for ((name, fg, back) in checks) assertTrue(
                        "$mode accent %08X bg$bi $name %.2f".format(
                            acc, Logic.contrastRatio(fg, back)),
                        Logic.contrastRatio(fg, back) >= 4.5)
                }
            }
        }
    }

    @Test
    fun glassTrialDefaultOffAndBatterySafe() {
        val store = srcFile("Store.kt")
        assertTrue(store.contains(
            "getBoolean(\"glass_style\", false)"))
        val views = srcFile("Views.kt")
        assertTrue(views.contains("class AnimatedGlassBackground"))
        assertTrue(views.contains("onWindowVisibilityChanged"))
        assertTrue(views.contains("onDetachedFromWindow"))
        // Dock is glass only when the trial is on.
        assertTrue(views.contains("if (pal.glass) surface"))
        val main = srcFile("MainActivity.kt")
        assertTrue(main.contains("glassBg?.stop()"))
        assertTrue(main.contains("AnimatedGlassBackground"))
        assertTrue(srcFile("ChargingActivity.kt")
            .contains("AnimatedGlassBackground"))
    }

    @Test
    fun versionAndNoInternet() {
        val gradle = listOf(
            File("app/build.gradle"), File("build.gradle")
        ).firstOrNull { it.isFile }?.readText()
            ?: fail("build.gradle not found")
        assertTrue((gradle as String).contains("versionCode 52"))
        assertTrue(gradle.contains("versionName \"0.4.40\""))
        assertFalse(manifest().contains("android.permission.INTERNET"))
    }

    @Test
    fun pillIconAndDockDashContrast() {
        for ((mode, dark) in listOf(
            "light" to false, "dark" to true, "amoled" to true)) {
            val surf = Logic.surfacesFor(0xFFABFF19.toInt(), mode)
            for (base in listOf(0xFFABFF19.toInt(), 0xFF000000.toInt(),
                0xFFFFFFFF.toInt(), 0xFFFFC400.toInt(),
                0xFF00C853.toInt(), 0xFFD50000.toInt())) {
                val (glyph, disc) = Logic.pillIconColors(
                    base, surf.card, dark, surf.text)
                assertTrue("pill %08X %.2f".format(base,
                    Logic.contrastRatio(glyph, disc)),
                    Logic.contrastRatio(glyph, disc) >= 4.5)
            }
        }
        for (mode in listOf("light", "dark", "amoled")) {
            val dark = mode != "light"
            for (acc in listOf(0xFFABFF19.toInt(), 0xFF2F69BF.toInt(),
                0xFFFFFFFF.toInt(), 0xFF000000.toInt(),
                0xFFD50000.toInt(), 0xFFFFC400.toInt())) {
                val surf = Logic.surfacesFor(acc, mode)
                val dash = Logic.accentTextOnGlassAll(
                    acc, surf.bg, surf.dock, dark, surf.text)
                for (back in Logic.glassBackgrounds(
                    surf.bg, acc, dark)) {
                    assertTrue("$mode dash/bg %.2f".format(
                        Logic.contrastRatio(dash, back)),
                        Logic.contrastRatio(dash, back) >= 4.5)
                    val effDock = Logic.effectiveOver(
                        Logic.glassFillColor(surf.dock, acc, dark),
                        Logic.glassCardAlpha(dark), back)
                    assertTrue("$mode dash/dock %.2f".format(
                        Logic.contrastRatio(dash, effDock)),
                        Logic.contrastRatio(dash, effDock) >= 4.5)
                }
            }
        }
    }
}
