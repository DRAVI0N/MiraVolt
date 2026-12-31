package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * v0.4.36 (2026-12-30 phone test): notification 2h20m stale
 * after unplug, screen-off 10.3%/h invented over a sample gap,
 * App Usage 14h15m beside system 3h26m, lavender tiles beside
 * a lime accent, no diagnostics log. Exact-alarm lane, direct
 * plug/unplug post, wake-first refresh, unknown bucket,
 * event-interval usage, accent surfaces, MiraHz-style log.
 */
class V0436Test {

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
        ).firstOrNull { it.isFile } ?: fail("manifest not found")
        return (f as File).readText()
    }

    // ---- gap drain: unknown, never invented screen-off rate ----

    @Test
    fun screenshotGapGoesToUnknownNotScreenOff() {
        // 8:37 PM unplug sample, next sample 2h20m later at
        // wake, then 1m screen-on. Old code: Screen off
        // 1h49m 18.9% 10.3%/h. New: unknown bucket, no rate.
        val t0 = 1_000_000L
        val min = 60_000L
        val samples = listOf(
            Logic.Sample(t0, 91, false, 30f, true, 6400),
            Logic.Sample(t0 + 140 * min, 67, false, 30f, true, 4700),
            Logic.Sample(t0 + 141 * min, 67, false, 30f, true, 4695)
        )
        val period = Logic.periodStats(
            samples, t0, t0 + 141 * min, false, 7000)
        assertEquals(140 * min, period.unknownMs)
        assertEquals(1 * min, period.screenOnMs)
        assertEquals(0L, period.screenOffMs)
        assertEquals(0f, period.screenOffPercent!!, 0.01f)
        assertTrue(period.unknownPercent!! > 20f)
        // Parts reconcile with the whole.
        assertEquals(
            period.durationMs,
            period.screenOnMs + period.screenOffMs + period.unknownMs)
        assertEquals(
            period.totalPercent!!,
            period.screenOnPercent!! + period.screenOffPercent!! +
                period.unknownPercent!!, 0.01f)
        // No drain rate from the gap.
        val drain = Logic.drainStats(samples, 7000)
        assertNull(drain.idlePerHour)
        assertNull(Logic.periodDrainFallback(period, screenOn = false))
        // Notification labels it, with no %/h on the unknown line.
        val n = Logic.richNotification(
            charging = false, level = 67, precisePct = null,
            currentMa = -300, watts = 1.2f, voltageApprox = false,
            tempC = 30f, period = period,
            activePerHour = null, idlePerHour = null,
            sleep = Logic.sleepSplit(
                period.durationMs, period.screenOnMs,
                141 * min, 138 * min, period.unknownMs)
        )
        val unknownLine = n.lines.first { it.startsWith("Not observed") }
        assertFalse(unknownLine.contains("%/h"))
        assertTrue(unknownLine.contains("(est.)"))
        assertTrue(n.lines.any {
            it == "Awake (screen off): unknown (not observed)" })
        assertTrue(n.lines.any { it.startsWith("Deep sleep: 3m") })
    }

    @Test
    fun observedSegmentsStillSplitNormally() {
        val t0 = 5_000_000L
        val min = 60_000L
        val samples = (0..12).map { i ->
            Logic.Sample(
                t0 + i * 5 * min, 90 - i, false, 30f,
                screenOn = i < 6, chargeMah = 6300 - i * 70)
        }
        val period = Logic.periodStats(
            samples, t0, t0 + 60 * min, false, 7000)
        assertEquals(0L, period.unknownMs)
        assertEquals(30 * min, period.screenOnMs)
        assertEquals(30 * min, period.screenOffMs)
        val drain = Logic.drainStats(samples, 7000)
        assertTrue(drain.activePerHour!! > 0f)
        assertTrue(drain.idlePerHour!! > 0f)
    }

    @Test
    fun sleepSplitUnknownAwake() {
        val min = 60_000L
        val known = Logic.sleepSplit(60 * min, 10 * min, 60 * min, 20 * min)
        assertEquals(40 * min, known!!.deepSleepMs)
        assertEquals(10 * min, known.awakeMs)
        val unknown = Logic.sleepSplit(
            60 * min, 10 * min, 60 * min, 20 * min, 30 * min)
        assertEquals(40 * min, unknown!!.deepSleepMs)
        assertEquals(-1L, unknown.awakeMs)
    }

    @Test
    fun gapHistoryTextParsesAndCaps() {
        val raw = (1..8).joinToString(";") { "${it * 1000},${it * 3600000}" }
        val text = Logic.gapHistoryText(raw) { "T$it" }
        assertTrue(text.startsWith("T8000"))
        assertEquals(5, text.split(", ").size)
        assertEquals("", Logic.gapHistoryText("junk") { "T$it" })
    }

    @Test
    fun chargingDetailGapNoInventedSpeed() {
        // Chowkidar probe: 50%->80% over one 2h20m gap.
        val t0 = 1_000_000L
        val d = Logic.chargingDetail(
            listOf(
                Logic.Sample(t0, 50, true, 30f, false, 3500),
                Logic.Sample(t0 + 140 * 60_000L, 80, true, 30f, false, 5600)
            ), t0, t0 + 140 * 60_000L, 50, 80, 7000, null
        )
        assertEquals(0, d.screenOffPercent)
        assertEquals(30, d.unknownPercent)
        assertEquals(140 * 60_000L, d.unknownMs)
        assertNull(d.screenOffSpeedPerHour)
        assertEquals(2100f, d.gainedMah!!, 1f)
        assertEquals(2100f, d.unknownMah!!, 1f)
    }

    // ---- app usage: event intervals, union total ----

    @Test
    fun usageUnionNoDoubleCount() {
        val h = 3600_000L
        val begin = 10 * h
        val end = begin + 4 * h
        fun ev(pkg: String, atH: Double, type: Int, cls: String = "Main") =
            Logic.UsageEvent(pkg, begin + (atH * h).toLong(), type, cls)
        val events = listOf(
            // Muse 0-3h with a second activity overlapping 1-2h.
            ev("Muse", 0.0, 1), ev("Muse", 1.0, 1, "Chat"),
            ev("Muse", 2.0, 2, "Chat"), ev("Muse", 3.0, 2),
            // YouTube overlaps Muse 2-3.5h (split screen).
            ev("yt", 2.0, 1), ev("yt", 3.5, 2),
            // Game after screen-off close: 3.6-4h open at end.
            ev("game", 3.6, 1)
        )
        val totals = Logic.usageTotalsFromEvents(events, begin, end)
        assertEquals(3 * h, totals.perAppMs["Muse"])
        assertEquals((1.5 * h).toLong(), totals.perAppMs["yt"])
        // Union 0-3.5h + 3.6-4h, never the 4.9h sum.
        assertEquals((3.9 * h).toLong(), totals.totalMs)
        assertTrue(totals.totalMs <= end - begin)
        assertEquals(1, totals.launches["Muse"])
    }

    @Test
    fun usageClipsMidnightAndScreenOff() {
        val h = 3600_000L
        val begin = 24 * h
        val events = listOf(
            // Foreground before midnight, paused 1h after.
            Logic.UsageEvent("a", begin - h, 1),
            Logic.UsageEvent("a", begin + h, 2),
            // Screen off closes b at 2h even without pause.
            Logic.UsageEvent("b", begin + h, 1),
            Logic.UsageEvent("", begin + 2 * h, 16),
            // Own package excluded.
            Logic.UsageEvent("com.miravolt.app", begin, 1),
            Logic.UsageEvent("com.miravolt.app", begin + 3 * h, 2)
        )
        val totals = Logic.usageTotalsFromEvents(
            events, begin, begin + 4 * h, "com.miravolt.app")
        assertEquals(h, totals.perAppMs["a"])
        assertEquals(h, totals.perAppMs["b"])
        assertNull(totals.perAppMs["com.miravolt.app"])
        assertEquals(2 * h, totals.totalMs)
        // mAh shares on corrected times reconcile.
        val shares = Logic.perAppMahShares(
            totals.perAppMs.values.toList(), 100f)
        assertEquals(100f, shares.sum(), 0.01f)
    }

    @Test
    fun mergeIntervalsEdges() {
        assertEquals(
            listOf(0L to 10L, 20L to 30L),
            Logic.mergeIntervals(
                listOf(20L to 30L, 0L to 5L, 5L to 10L, 3L to 4L)))
        assertTrue(Logic.mergeIntervals(emptyList()).isEmpty())
        assertTrue(Logic.mergeIntervals(listOf(5L to 5L)).isEmpty())
    }

    // ---- accent surfaces ----

    @Test
    fun surfacesFollowAccentEveryTheme() {
        val lime = 0xFFABFF19.toInt()
        val violet = 0xFF7C00E6.toInt()
        for (mode in listOf("light", "dark", "amoled")) {
            val a = Logic.surfacesFor(lime, mode)
            val b = Logic.surfacesFor(violet, mode)
            // Tile colour (cardAlt) changes with the accent.
            assertTrue("$mode cardAlt follows accent", a.cardAlt != b.cardAlt)
            // Text/muted contrast on card and cardAlt.
            for (surf in listOf(a, b)) {
                assertTrue("$mode text on card",
                    Logic.contrastRatio(surf.text, surf.card) >= 4.5)
                assertTrue("$mode text on cardAlt",
                    Logic.contrastRatio(surf.text, surf.cardAlt) >= 4.5)
                assertTrue("$mode muted on card",
                    Logic.contrastRatio(surf.muted, surf.card) >= 4.5)
                assertTrue("$mode muted on bg",
                    Logic.contrastRatio(surf.muted, surf.bg) >= 4.5)
            }
        }
        // AMOLED stays true black.
        val amoled = Logic.surfacesFor(lime, "amoled")
        assertEquals(0xFF000000.toInt(), amoled.bg)
        assertEquals(0xFF050505.toInt(), amoled.sheet)
        // Every preset accent keeps contrast in every theme.
        val presets = listOf(
            0xFF4A5D23, 0xFF1B5E20, 0xFF00695C, 0xFF3949AB,
            0xFF6A1B9A, 0xFFBF360C, 0xFFF9A825, 0xFF455A64,
            0xFF7C00E6, 0xFFABFF19, 0xFF0042FF
        ).map { it.toInt() }
        for (accent in presets) for (mode in listOf("light", "dark", "amoled")) {
            val surf = Logic.surfacesFor(accent, mode)
            assertTrue(
                "accent $accent $mode text contrast",
                Logic.contrastRatio(surf.text, surf.cardAlt) >= 4.5)
            assertTrue(
                "accent $accent $mode muted contrast",
                Logic.contrastRatio(surf.muted, surf.card) >= 4.5)
        }
    }

    // ---- diagnostics log pure logic ----

    @Test
    fun logParseFilterGroup() {
        val raw = """
            2026-12-30 20:37:00 I Power Event ACTION_POWER_DISCONNECTED
            2026-12-30 20:37:01 I Notification Updated 91% Discharging
            2026-12-30 20:52:00 I Watchdog Fired (exact alarm true)
            2026-12-30 21:07:00 I Watchdog Fired (exact alarm true)
            2026-12-30 22:57:00 W Gap No samples for 2h 20m
            garbage line
        """.trimIndent()
        val entries = Logic.parseLog(raw)
        assertEquals(6, entries.size)
        assertEquals("Power", entries[0].tag)
        assertEquals("Log", entries[5].tag)
        assertEquals(1, Logic.filterLog(entries, setOf("W"), "").size)
        assertEquals(2, Logic.filterLog(
            entries, setOf("I", "W", "E"), "watchdog").size)
        // Search spaces kept in the field, trimmed only to match.
        assertEquals(1, Logic.filterLog(
            entries, setOf("I", "W", "E"), "  No samples ").size)
        val groups = Logic.groupLogNewestFirst(entries)
        assertEquals("Log", groups.first().first.tag)
        val watchdog = groups.first { it.first.tag == "Watchdog" }
        assertEquals(2, watchdog.times.size)
    }

    @Test
    fun logTrimKeepsNewestAtLineBoundary() {
        val lines = (1..2000).joinToString("\n") {
            "2026-12-30 20:00:00 I Tag entry $it"
        } + "\n"
        val bytes = lines.toByteArray(Charsets.UTF_8)
        val kept = Logic.trimLogBytes(bytes, 10_000)
        assertTrue(kept.size <= 10_000)
        val text = String(kept, Charsets.UTF_8)
        assertTrue(text.contains("entry 2000"))
        assertTrue(text.startsWith("2026-12-30"))
        // Small input untouched; corrupt giant line keeps tail.
        assertEquals(3, Logic.trimLogBytes(byteArrayOf(1, 2, 3), 10).size)
        val giant = ByteArray(50_000) { 'x'.code.toByte() }
        assertEquals(10_000, Logic.trimLogBytes(giant, 10_000).size)
    }

    // ---- wiring ----

    @Test
    fun exactAlarmLaneOptionalWithGuidance() {
        val monitor = srcFile("Monitor.kt")
        val main = srcFile("MainActivity.kt")
        assertTrue(manifest().contains("SCHEDULE_EXACT_ALARM"))
        assertFalse(manifest().contains("USE_EXACT_ALARM"))
        assertFalse(manifest().contains("android.permission.INTERNET"))
        assertTrue(monitor.contains("setExactAndAllowWhileIdle"))
        assertTrue(monitor.contains("canScheduleExactAlarms"))
        // Fallback lane stays for users who do not grant it.
        assertTrue(monitor.contains("setAndAllowWhileIdle"))
        assertTrue(main.contains("ACTION_REQUEST_SCHEDULE_EXACT_ALARM"))
        assertTrue(main.contains("Allow exact alarm"))
    }

    @Test
    fun plugUnplugPostsDirectlyWithoutAppOpen() {
        val monitor = srcFile("Monitor.kt")
        // Manifest receiver already; it now posts directly
        // before restarting the service.
        assertTrue(manifest().contains("ACTION_POWER_DISCONNECTED"))
        assertTrue(manifest().contains("ACTION_POWER_CONNECTED"))
        val power = monitor.substringAfter("class PowerReceiver")
        val postAt = power.indexOf("Notify.postMonitor(app, snap)")
        val ensureAt = power.indexOf("Engine.ensureService(app)", postAt)
        assertTrue("direct post before ensure", postAt in 0 until ensureAt)
        assertTrue(monitor.contains("DiagLog.log(context, \"I\", \"Power\""))
    }

    @Test
    fun wakeRefreshFirstAndLogged() {
        val monitor = srcFile("Monitor.kt")
        assertTrue(monitor.contains("ACTION_SCREEN_ON"))
        assertTrue(monitor.contains("ACTION_USER_PRESENT"))
        val wake = monitor.substringAfter("if (wake) {")
        val refreshAt = wake.indexOf("refreshNotification(s, force = true")
        val processAt = wake.indexOf("Engine.process(app, s)")
        assertTrue("refresh before sample", refreshAt in 0 until processAt)
        assertTrue(monitor.contains("ms after wake"))
    }

    @Test
    fun notificationNeverVanishesWhileServiceOn() {
        val monitor = srcFile("Monitor.kt")
        assertTrue(monitor.contains("setDeleteIntent"))
        assertTrue(monitor.contains("class NotifDismissReceiver"))
        assertTrue(manifest().contains(".NotifDismissReceiver"))
        assertTrue(monitor.contains("activeNotifications"))
        assertTrue(monitor.contains("onTaskRemoved"))
        assertTrue(monitor.contains("START_STICKY"))
        // Dismiss receiver respects Service OFF.
        val dismiss = monitor.substringAfter("class NotifDismissReceiver")
            .substringBefore("class PowerReceiver")
        assertTrue(dismiss.contains("backgroundLaneAllowed"))
    }

    @Test
    fun diagnosticsLogWiring() {
        val main = srcFile("MainActivity.kt")
        val log = srcFile("DiagLog.kt")
        assertTrue(main.contains("buildDiagLogCard"))
        assertTrue(main.contains("showDiagFilterPopup"))
        assertTrue(main.contains("Search log..."))
        assertTrue(main.contains("groupLogNewestFirst"))
        assertTrue(log.contains("2_000_000"))
        assertTrue(log.contains("trimLogBytes"))
        assertTrue(log.contains("installCrashHandler"))
        // Engine events are logged.
        val monitor = srcFile("Monitor.kt")
        for (tag in listOf(
            "\"Service\"", "\"Watchdog\"", "\"Job\"",
            "\"Notification\"", "\"Power\"", "\"Screen\"", "\"Gap\""
        )) assertTrue("log tag $tag", monitor.contains(tag))
    }

    @Test
    fun usageUsesEventsNotBucketSums() {
        val main = srcFile("MainActivity.kt")
        assertTrue(main.contains("usageTotalsFromEvents"))
        assertTrue(main.contains("totals.totalMs"))
        assertFalse(main.contains("sumOf { it.totalTimeInForeground }"))
    }

    @Test
    fun accentSurfacesWiring() {
        val views = srcFile("Views.kt")
        assertTrue(views.contains("Logic.surfacesFor"))
        assertFalse(views.contains("0xFFE9E0F7"))
        assertFalse(views.contains("0xFF2E2442"))
        val monitor = srcFile("Monitor.kt")
        assertTrue(monitor.contains("setColor(Theme.palette(ctx).accent)"))
        assertTrue(monitor.contains("styleWidget"))
    }

    @Test
    fun backgroundHealthShowsSampleExactAndGaps() {
        val rows = Logic.backgroundHealthRows(
            serviceOn = true,
            lastNotifMs = 1000, lastWatchdogMs = 1000,
            lastJobMs = 1000, lastServiceMs = 1000,
            batteryExempt = true, nowMs = 2000,
            formatTime = { "T$it" },
            lastSampleMs = 1500,
            exactAlarmGranted = false,
            nextWatchdogMs = 9999,
            gapHistory = "T1 (2h 20m)"
        )
        val byLabel = rows.toMap()
        assertEquals("T1500 (just now)", byLabel["Last sample"])
        assertTrue(byLabel["Exact alarm"]!!.startsWith("Not allowed"))
        assertEquals("T9999", byLabel["Next watchdog"])
        assertEquals("T1 (2h 20m)", byLabel["Recent sample gaps"])
    }
}
