package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import kotlin.math.abs

/**
 * v0.4.40 (user orders 2027-01-01):
 * 1. Glass had transparency but no blur anywhere. Real
 *    backdrop blur now: capture + box-blur the backdrop
 *    behind cards/header/dock/pill, system cross-window
 *    blur behind sheets, lockscreen-card strength.
 * 2. Unplugged at 100%, phone at 94%, Used read 8.4%
 *    (585 mAh) in 1h23m. Counter total now reconciles to
 *    the net level movement; percent and mAh scale
 *    together, screen split keeps its share.
 */
class V0440Test {

    private val min = 60_000L
    private val t0 = 1_700_000_000_000L

    private fun s(
        t: Long, level: Int, charging: Boolean,
        screenOn: Boolean = true, mah: Int? = null,
        plugged: Int = -1
    ) = Logic.Sample(
        t, level, charging, 35f, screenOn, mah, plugged = plugged
    )

    private fun srcFile(name: String): String {
        val root = listOf(
            File("app/src/main/java/com/miravolt/app"),
            File("src/main/java/com/miravolt/app")
        ).firstOrNull { it.isDirectory }
            ?: fail("source tree not found")
        return File(root as File, name).readText()
    }

    /** Screenshot shape: 100 -> 94 in 83m, counter drop
     *  585 mAh against a 6975 health capacity = raw 8.4%. */
    private fun screenshotSamples(): List<Logic.Sample> {
        val times = listOf(0, 10, 20, 30, 40, 50, 60, 70, 83)
        val levels = listOf(100, 99, 98, 97, 96, 95, 95, 94, 94)
        val counters = listOf(
            6975, 6905, 6835, 6765, 6695, 6625, 6555, 6460, 6390)
        return times.indices.map { i ->
            s(t0 + times[i] * min, levels[i], false,
                screenOn = times[i] < 40, mah = counters[i],
                plugged = 0)
        }
    }

    @Test
    fun usedReconcilesToLevelDropScreenshot() {
        val samples = screenshotSamples()
        val period = Logic.periodStats(
            samples, t0, t0 + 83 * min, false, 6975)
        // Was 8.4% (585 mAh); level drop is 6 points.
        assertEquals(6.0f, period.totalPercent!!, 0.05f)
        // mAh scales with percent on the same basis:
        // 585 * 6/8.39 = ~418 mAh, and pairs with 6.0%.
        assertEquals(418f, period.totalMah!!, 3f)
        assertEquals(period.totalPercent!!,
            period.totalMah!! * 100f / 6975f, 0.05f)
        // Screen split keeps its counter share, sums to total.
        val splitSum = period.screenOnPercent!! +
            period.screenOffPercent!! +
            (period.unknownPercent ?: 0f)
        assertEquals(period.totalPercent!!, splitSum, 0.01f)
        assertTrue(period.screenOnPercent!! > 2f)
        assertTrue(period.screenOffPercent!! > 2f)
        val mahSum = period.screenOnMah!! + period.screenOffMah!! +
            (period.unknownMah ?: 0f)
        assertEquals(period.totalMah!!, mahSum, 0.5f)
        // Notification line reads the reconciled number.
        val n = Logic.richNotification(
            charging = false, level = 94, precisePct = null,
            currentMa = -221, watts = 0.9f, voltageApprox = true,
            tempC = 35.2f, period = period,
            activePerHour = 4.3f, idlePerHour = 4.4f, sleep = null
        )
        val used = n.lines.first { it.startsWith("Used:") }
        assertTrue(used, used.contains("Used: 6.0%"))
        assertFalse(used, used.contains("8.4%"))
    }

    @Test
    fun mixedHeadGapDrainNotScaledAway() {
        // Chowkidar round 1: a missed-unplug period starts AT
        // the last opposite-side sample, gap drain counts in
        // the unknown bucket. Net span must include that
        // mixed head segment or reconciliation erases it.
        // Long gap: 100 (plugged) -> 92 -> 90, counter total
        // 700/7000 = 10.0% must stay 10.0%, not scale to the
        // own-side net of 2.
        val gap = listOf(
            s(t0, 100, true, screenOn = false, mah = 7000,
                plugged = 1),
            s(t0 + 60 * min, 92, false, screenOn = false,
                mah = 6440, plugged = 0),
            s(t0 + 90 * min, 90, false, screenOn = true,
                mah = 6300, plugged = 0)
        )
        val gapPeriod = Logic.periodStats(
            gap, t0, t0 + 90 * min, false, 7000)
        assertEquals(10.0f, gapPeriod.totalPercent!!, 0.05f)
        assertEquals(700f, gapPeriod.totalMah!!, 3f)
        assertTrue(gapPeriod.unknownPercent!! > 7f)
        // Mixed-head screenshot shape: opposite 100 -> own
        // 98 -> 94, counter 585/6975 reconciles to the full
        // 100->94 span = 6.0%, not the own-side 98->94 = 4.0%.
        val mixed = listOf(
            s(t0, 100, true, screenOn = false, mah = 6975,
                plugged = 1),
            s(t0 + 10 * min, 98, false, screenOn = false,
                mah = 6780, plugged = 0),
            s(t0 + 40 * min, 96, false, screenOn = true,
                mah = 6585, plugged = 0),
            s(t0 + 70 * min, 94, false, screenOn = true,
                mah = 6390, plugged = 0)
        )
        val mixedPeriod = Logic.periodStats(
            mixed, t0, t0 + 70 * min, false, 6975)
        assertEquals(6.0f, mixedPeriod.totalPercent!!, 0.05f)
        assertEquals(418f, mixedPeriod.totalMah!!, 3f)
        // Chowkidar round 2: exactly ONE own-side sample
        // beside an opposite one (missed-unplug wake: stored
        // opposite start + live own sample) still reconciles
        // to the span. Counter raw 630/7000 = 9.0%, span
        // 100->94 = 6.0% (420 mAh).
        val singleHead = listOf(
            s(t0, 100, true, screenOn = false, mah = 7000,
                plugged = 1),
            s(t0 + 60 * min, 94, false, screenOn = false,
                mah = 6370, plugged = 0)
        )
        val singleHeadPeriod = Logic.periodStats(
            singleHead, t0, t0 + 60 * min, false, 7000)
        assertEquals(6.0f, singleHeadPeriod.totalPercent!!, 0.05f)
        assertEquals(420f, singleHeadPeriod.totalMah!!, 3f)
        // Single own + opposite tail mirrors it.
        val singleTail = listOf(
            s(t0, 100, false, screenOn = true, mah = 7000,
                plugged = 0),
            s(t0 + 60 * min, 94, true, screenOn = false,
                mah = 6370, plugged = 1)
        )
        val singleTailPeriod = Logic.periodStats(
            singleTail, t0, t0 + 60 * min, false, 7000)
        assertEquals(6.0f, singleTailPeriod.totalPercent!!, 0.05f)
        // A lone own sample alone spans nothing: 0.0%, no mAh
        // invented.
        val lone = listOf(
            s(t0, 94, false, screenOn = true, mah = 6370,
                plugged = 0)
        )
        val lonePeriod = Logic.periodStats(
            lone, t0, t0, false, 7000)
        assertEquals(0.0f, lonePeriod.totalPercent!!, 0.01f)
        assertTrue(lonePeriod.totalMah == null)
    }

    @Test
    fun drainRatesReconcileOnSameBasis() {
        val drain = Logic.drainStats(screenshotSamples(), 6975)
        assertEquals(6, drain.totalDrop)
        // Active 40m + idle 43m at the reconciled rates must
        // add back up to the 6% level drop (was 6.1/5.9 %/h
        // implying 8.4%).
        val implied = drain.activePerHour!! * (40f / 60f) +
            drain.idlePerHour!! * (43f / 60f)
        assertEquals(6.0f, implied, 0.1f)
        assertTrue(drain.activePerHour!! < 5.5f)
        assertTrue(drain.idlePerHour!! < 5.5f)
    }

    @Test
    fun smallDropsKeepFractionalCounterPrecision() {
        // Flat level, sane 75 mAh counter drop on 7500: the
        // fractional 1.0% is real and must survive.
        val flat = (0..6).map { i ->
            s(t0 + i * 10 * min, 80, false,
                mah = 6000 - i * 12 - if (i == 6) 3 else 0,
                plugged = 0)
        }
        val flatPeriod = Logic.periodStats(
            flat, t0, t0 + 60 * min, false, 7500)
        assertEquals(1.0f, flatPeriod.totalPercent!!, 0.05f)
        // 1-point drop, counter implies 2.0%: net < 2, integer
        // rounding dominates, no reconciliation.
        val one = listOf(
            s(t0, 100, false, mah = 7500, plugged = 0),
            s(t0 + 30 * min, 99, false, mah = 7350, plugged = 0)
        )
        assertEquals(2.0f, Logic.periodStats(
            one, t0, t0 + 30 * min, false, 7500
        ).totalPercent!!, 0.05f)
        // Within tolerance (6.9 vs net 6): counter stands.
        val near = screenshotSamples().mapIndexed { i, sample ->
            sample.copy(chargeMah = 6975 - i * 60 -
                if (i == 8) 3 else 0)
        }
        val nearPeriod = Logic.periodStats(
            near, t0, t0 + 83 * min, false, 7000)
        assertEquals(6.9f, nearPeriod.totalPercent!!, 0.1f)
    }

    @Test
    fun chargingAndUnderReadMirror() {
        // Charging 90 -> 96, counter gain implies 8.4%:
        // Charged reconciles to +6.0% the same way.
        val charging = screenshotSamples().mapIndexed { i, sample ->
            sample.copy(
                level = 90 + (100 - sample.level),
                charging = true, plugged = 1,
                chargeMah = 6390 + (6975 - (sample.chargeMah ?: 6390))
            )
        }
        val chargePeriod = Logic.periodStats(
            charging, t0, t0 + 83 * min, true, 6975)
        assertEquals(6.0f, chargePeriod.totalPercent!!, 0.05f)
        // Counter under-reads (stuck/slow): 100 -> 94 with
        // only 210 mAh on 7000 (raw 3.0%) scales up to 6.0%.
        val under = screenshotSamples().mapIndexed { i, sample ->
            sample.copy(chargeMah = 7000 - i * 26 -
                if (i == 8) 2 else 0)
        }
        val underPeriod = Logic.periodStats(
            under, t0, t0 + 83 * min, false, 7000)
        assertEquals(6.0f, underPeriod.totalPercent!!, 0.05f)
        assertEquals(420f, underPeriod.totalMah!!, 3f)
    }

    @Test
    fun reconcileScaleBoundaries() {
        assertEquals(1f, Logic.levelReconcileScale(8.4f, 1), 0f)
        assertEquals(1f, Logic.levelReconcileScale(0f, 6), 0f)
        assertEquals(1f, Logic.levelReconcileScale(6.9f, 6), 0f)
        assertEquals(1f, Logic.levelReconcileScale(7.0f, 6), 0f)
        assertEquals(6f / 8.4f,
            Logic.levelReconcileScale(8.4f, 6), 0.001f)
        assertEquals(2f, Logic.levelReconcileScale(3f, 6), 0.001f)
        // Large net: 15% tolerance band.
        assertEquals(1f, Logic.levelReconcileScale(22f, 20), 0f)
        assertTrue(Logic.levelReconcileScale(24f, 20) < 1f)
    }

    @Test
    fun blurStrengthAndPerfParams() {
        // Lockscreen strength, not a hint of blur.
        assertTrue(Logic.glassBlurSigmaDp() >= 18f)
        assertTrue(Logic.glassSheetBlurRadiusDp() >= 24)
        // Capture downscale keeps scroll capture cheap.
        assertTrue(Logic.glassBlurDownscale() >= 3)
        // Tint alpha low enough for the blur to show through
        // (was 202/206, blur invisible), sheet blur alpha
        // below the no-blur fallback.
        assertTrue(Logic.glassCardAlpha(true) in 120..190)
        assertTrue(Logic.glassCardAlpha(false) in 120..190)
        assertTrue(Logic.glassSheetAlpha(true) <
            Logic.glassSheetFallbackAlpha())
        assertTrue(Logic.glassSheetAlpha(false) <
            Logic.glassSheetFallbackAlpha())
        assertTrue(Logic.glassBlurSaturation() > 1f)
    }

    @Test
    fun realBlurWiredEverywhere() {
        val blur = srcFile("GlassBlur.kt")
        // Capture of the real backdrop + box blur + slice at
        // the surface's real window position.
        assertTrue(blur.contains("class GlassBackdropEngine"))
        assertTrue(blur.contains("boxBlurHorizontal"))
        assertTrue(blur.contains("boxBlurVertical"))
        assertTrue(blur.contains("getLocationInWindow"))
        assertTrue(blur.contains("GlassBackdrop.capturing"))
        assertTrue(blur.contains("class GlassSurfaceDrawable"))
        // Scroll re-captures; blob drift re-captures lazily.
        assertTrue(blur.contains("requestCapture"))
        val views = srcFile("Views.kt")
        assertTrue(views.contains("GlassSurfaceDrawable(tint"))
        // Sheets: system cross-window blur + honest fallback.
        assertTrue(views.contains("FLAG_BLUR_BEHIND"))
        assertTrue(views.contains("blurBehindRadius"))
        assertTrue(views.contains("isCrossWindowBlurEnabled"))
        assertTrue(views.contains("glassSheetFallbackAlpha"))
        val main = srcFile("MainActivity.kt")
        assertTrue(main.contains("GlassBackdropEngine("))
        assertTrue(main.contains("bgSource = glassBg"))
        // In-content surfaces slice the background-only layer
        // (no blurred ghost of their own text).
        assertTrue(blur.contains("isInContent"))
        assertTrue(blur.contains("bgBitmap"))
        assertTrue(main.contains("requestCapture(urgent = true)"))
        assertTrue(main.contains("requestCapture(urgent = false)"))
        // Pill toast is a glass surface too.
        assertTrue(srcFile("SaveAnim.kt")
            .contains("if (pal.glass) Ui.surface"))
        // Glass stays opt-in, default off.
        assertTrue(srcFile("Store.kt")
            .contains("getBoolean(\"glass_style\", false)"))
        // No fake-blur wording left in the surface doc.
        assertFalse(views.contains("no blur, performance-safe"))
    }

    @Test
    fun glassTextContrastExtremeBackdrop() {
        // Text over a glass fill even when the blurred
        // backdrop is pure white (dark themes) or pure black
        // (light): the lower alpha must not break 4.5:1.
        val accents = listOf(
            0xFFABFF19.toInt(), 0xFF7C00E6.toInt(),
            0xFFFFFFFF.toInt(), 0xFF000000.toInt(),
            0xFFFFC400.toInt(), 0xFF00C853.toInt(),
            0xFFFF00FF.toInt(), 0xFF00FFFF.toInt()
        )
        for (mode in listOf("light", "dark", "amoled")) {
            val dark = mode != "light"
            val extreme = if (dark) 0xFFFFFFFF.toInt()
                else 0xFF000000.toInt()
            for (acc in accents) {
                val surf = Logic.surfacesFor(acc, mode)
                for (base in listOf(surf.card, surf.dock, surf.sheet)) {
                    val fill = Logic.glassFillColor(base, acc, dark)
                    val alpha = if (base == surf.sheet)
                        Logic.glassSheetAlpha(dark)
                    else Logic.glassCardAlpha(dark)
                    // Sheets always sit over the 0.45 dim, so
                    // their worst backdrop is dimmed extreme.
                    val backdrop = if (base == surf.sheet)
                        Logic.blendArgb(
                            0xFF000000.toInt(), extreme, 0.55)
                    else extreme
                    val eff = Logic.effectiveOver(fill, alpha, backdrop)
                    assertTrue(
                        "$mode accent %08X text %.2f".format(
                            acc, Logic.contrastRatio(surf.text, eff)),
                        Logic.contrastRatio(surf.text, eff) >= 4.5)
                }
            }
        }
    }

    @Test
    fun versionAndNoInternet() {
        val gradle = listOf(
            File("app/build.gradle"), File("build.gradle")
        ).firstOrNull { it.isFile }?.readText()
            ?: fail("build.gradle not found")
        assertTrue((gradle as String).contains("versionCode 52"))
        assertTrue(gradle.contains("versionName \"0.4.40\""))
        val manifest = listOf(
            File("app/src/main/AndroidManifest.xml"),
            File("src/main/AndroidManifest.xml")
        ).firstOrNull { it.isFile }?.readText()
            ?: fail("manifest not found")
        assertFalse((manifest as String)
            .contains("android.permission.INTERNET"))
        assertTrue(abs(Logic.glassBlurSigmaDp() - 20f) < 0.01f)
    }
}
