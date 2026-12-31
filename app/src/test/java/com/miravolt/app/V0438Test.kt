package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * v0.4.38 (2026-12-31 11:16 screenshot): lockscreen MiraVolt
 * notification 40 minutes old, Used 1.1% in 12m recorded,
 * MiraHz 6 minutes old. Audit: inexact watchdog at exactly
 * the 15m bound (one deferral breaks it), one-off job 15/20m
 * stale by design with a chain that could die, silent skip
 * decisions, wake/start refresh subject to the screen-off
 * gate, no install-over lane, exact-alarm guidance hidden in
 * Diagnostics, standby bucket invisible.
 */
class V0438Test {

    private val min = 60_000L
    private val t0 = 1_700_000_000_000L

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

    private fun decision(
        screenOn: Boolean = false, gateOn: Boolean = true,
        plugFlip: Boolean = false, levelChanged: Boolean = false,
        ageMs: Long = 5 * min, force: Boolean = true,
        bypassGate: Boolean = false, significant: Boolean = false,
        refreshMs: Long = 30_000L
    ) = Logic.refreshDecision(
        screenOn, gateOn, plugFlip, levelChanged, ageMs,
        force, bypassGate, significant, refreshMs
    )

    @Test
    fun screenOffGateBoundedAt15Minutes() {
        // Screenshot shape: dark, gate ON, same level/plug.
        assertEquals(
            Logic.RefreshDecision.SKIP_SCREEN_OFF_GATE,
            decision(ageMs = 14 * min))
        assertEquals(
            Logic.RefreshDecision.POST,
            decision(ageMs = 15 * min))
        assertEquals(
            Logic.RefreshDecision.POST,
            decision(ageMs = 40 * min))
        // Level/plug change and gate OFF always post.
        assertEquals(Logic.RefreshDecision.POST,
            decision(levelChanged = true, ageMs = min))
        assertEquals(Logic.RefreshDecision.POST,
            decision(plugFlip = true, ageMs = min))
        assertEquals(Logic.RefreshDecision.POST,
            decision(gateOn = false, ageMs = min))
        assertEquals(Logic.RefreshDecision.POST,
            decision(screenOn = true, ageMs = min))
    }

    @Test
    fun wakeAndStartBypassGate() {
        // SCREEN_ON race: snapshot still reads screen-off,
        // same level, young age — wake must still post.
        assertEquals(Logic.RefreshDecision.POST,
            decision(ageMs = 2 * min, bypassGate = true))
        // Service restart dark at same level: rich copy must
        // replace the basic startForeground copy.
        assertEquals(Logic.RefreshDecision.POST,
            decision(ageMs = 0, bypassGate = true))
        // Plain ticker force still respects the gate.
        assertEquals(
            Logic.RefreshDecision.SKIP_SCREEN_OFF_GATE,
            decision(ageMs = 2 * min, bypassGate = false))
    }

    @Test
    fun throttleAndMinIntervalReasons() {
        assertEquals(Logic.RefreshDecision.SKIP_THROTTLE,
            decision(screenOn = true, force = false,
                ageMs = 10_000L, refreshMs = 30_000L))
        assertEquals(Logic.RefreshDecision.POST,
            decision(screenOn = true, force = false,
                significant = true, ageMs = 20_000L,
                refreshMs = 30_000L))
        assertEquals(Logic.RefreshDecision.SKIP_MIN_INTERVAL,
            decision(screenOn = true, force = false,
                significant = true, ageMs = 5_000L,
                refreshMs = 30_000L))
        // Plug flip beats the minimum interval.
        assertEquals(Logic.RefreshDecision.POST,
            decision(screenOn = true, force = false,
                plugFlip = true, significant = true,
                ageMs = 5_000L, refreshMs = 30_000L))
        // Force beats throttle/min-interval (not the gate).
        assertEquals(Logic.RefreshDecision.POST,
            decision(screenOn = true, force = true,
                ageMs = 1_000L, refreshMs = 30_000L))
    }

    @Test
    fun watchdogCadenceInsideStaleBound() {
        assertEquals(15 * min, Logic.NOTIF_MAX_STALE_MS)
        assertEquals(10 * min, Logic.WATCHDOG_INTERVAL_MS)
        assertTrue(Logic.WATCHDOG_INTERVAL_MS <
            Logic.NOTIF_MAX_STALE_MS)
        // Idempotent schedule: sane future trigger kept,
        // due/absurd trigger rescheduled.
        assertFalse(Logic.watchdogShouldSchedule(t0 + 9 * min, t0))
        assertTrue(Logic.watchdogShouldSchedule(t0, t0))
        assertTrue(Logic.watchdogShouldSchedule(t0 + 30 * min, t0))
    }

    @Test
    fun exactAlarmBannerNagLimit() {
        // Missing + monitoring + not snoozed: every open.
        assertTrue(Logic.exactAlarmBannerVisible(
            false, true, 0L, t0))
        // Snoozed until tomorrow: hidden, then back.
        val until = t0 + Logic.EXACT_ALARM_SNOOZE_MS
        assertFalse(Logic.exactAlarmBannerVisible(
            false, true, until, t0 + 60 * min))
        assertTrue(Logic.exactAlarmBannerVisible(
            false, true, until, until))
        // Allowed / not needed / service OFF: never.
        assertFalse(Logic.exactAlarmBannerVisible(
            true, true, 0L, t0))
        assertFalse(Logic.exactAlarmBannerVisible(
            null, true, 0L, t0))
        assertFalse(Logic.exactAlarmBannerVisible(
            false, false, 0L, t0))
        assertEquals(24 * 60 * min, Logic.EXACT_ALARM_SNOOZE_MS)
    }

    @Test
    fun standbyBucketLabelsAndRisk() {
        assertEquals("Unknown", Logic.standbyBucketLabel(0))
        assertEquals("Exempted", Logic.standbyBucketLabel(5))
        assertEquals("Active", Logic.standbyBucketLabel(10))
        assertEquals("Working set", Logic.standbyBucketLabel(20))
        assertEquals("Frequent", Logic.standbyBucketLabel(30))
        assertTrue(Logic.standbyBucketLabel(40).startsWith("Rare"))
        assertTrue(
            Logic.standbyBucketLabel(45).startsWith("Restricted"))
        assertFalse(Logic.standbyBucketRisky(30))
        assertTrue(Logic.standbyBucketRisky(40))
        assertTrue(Logic.standbyBucketRisky(45))
    }

    @Test
    fun watchdogLatenessAndStaleRecovery() {
        assertEquals(0L, Logic.watchdogLatenessMs(0L, 999L))
        assertEquals(0L, Logic.watchdogLatenessMs(1000L, 900L))
        // 40m-old copy from a 10m chain: ~30m deferred.
        assertEquals(30 * min, Logic.watchdogLatenessMs(
            t0, t0 + 30 * min))
        assertTrue(30 * min > Logic.WATCHDOG_DEFERRED_MS)
        assertTrue(Logic.staleRecoveryDue(0L, t0))
        assertFalse(Logic.staleRecoveryDue(t0, t0 + 14 * min))
        assertTrue(Logic.staleRecoveryDue(t0, t0 + 15 * min))
        assertTrue(Logic.staleRecoveryDue(t0, t0 + 40 * min))
    }

    @Test
    fun backgroundHealthShowsBucketAndNotifications() {
        val rows = Logic.backgroundHealthRows(
            serviceOn = true,
            lastNotifMs = t0, lastWatchdogMs = t0,
            lastJobMs = t0, lastServiceMs = t0,
            batteryExempt = true, nowMs = t0 + 40 * min,
            formatTime = { "T$it" },
            lastSampleMs = t0,
            exactAlarmGranted = false,
            nextWatchdogMs = t0 + 10 * min,
            standbyBucket = 45,
            notificationsEnabled = false
        ).toMap()
        assertTrue(rows["Exact alarm"]!!.startsWith("Not allowed"))
        assertTrue(rows["App standby bucket"]!!
            .startsWith("Restricted"))
        assertTrue(rows["Notifications"]!!
            .startsWith("Not allowed"))
        // Defaults stay honest for old callers.
        val plain = Logic.backgroundHealthRows(
            true, t0, t0, t0, t0, true, t0, { "T$it" }
        ).toMap()
        assertEquals("Unknown", plain["App standby bucket"])
        assertEquals("Unknown", plain["Notifications"])
    }

    @Test
    fun sourceGuardsLanesAndLogs() {
        val monitor = srcFile("Monitor.kt")
        val main = srcFile("MainActivity.kt")
        val store = srcFile("Store.kt")
        // 10m lanes, force job-chain re-arm, result checks.
        assertTrue(monitor.contains(
            "delayMs: Long = Logic.WATCHDOG_INTERVAL_MS"))
        assertTrue(monitor.contains(
            "BackgroundJob.scheduleSoon(this, force = true)"))
        assertTrue(monitor.contains("JobScheduler.RESULT_SUCCESS"))
        // Skip/deferral reasons reach the log.
        for (needle in listOf(
            "Refresh skipped: screen-off gate",
            "Refresh skipped: throttle",
            "Refresh skipped: minimum interval",
            "Update skipped: background lane blocked",
            "alarm was deferred",
            "Exact alarm not allowed: inexact lane",
            "Stale copy recovered directly",
            "over the 5s target",
            "Basic fallback also failed"
        )) assertTrue(needle, monitor.contains(needle))
        // Wake/start bypass + onDestroy guarded re-arm.
        assertTrue(monitor.contains("bypassGate = true"))
        val destroy = monitor.substring(
            monitor.indexOf("override fun onDestroy"))
        assertTrue(destroy.contains("backgroundLaneAllowed"))
        assertTrue(destroy.contains(
            "Watchdog.schedule(this, delayMs = 60_000L, force = true)"))
        // Install-over lane in code + manifest, no INTERNET.
        assertTrue(monitor.contains("ACTION_MY_PACKAGE_REPLACED"))
        assertTrue(manifest().contains("MY_PACKAGE_REPLACED"))
        assertFalse(manifest().contains("android.permission.INTERNET"))
        // Banner + permanent rows + snooze store.
        assertTrue(main.contains("Exact alarm not allowed"))
        assertTrue(main.contains("Remind me tomorrow"))
        assertTrue(main.contains(
            "Exact alarm (Alarms and reminders)"))
        assertTrue(main.contains("exactAlarmBanner(content)"))
        assertTrue(store.contains("exact_alarm_snooze_until"))
        // Honest screen-off subtitle, option kept.
        assertTrue(main.contains("Don't update when screen is off"))
        assertTrue(main.contains("at least every"))
        // Transient snooze key must not enter backups.
        val logic = srcFile("Logic.kt")
        assertFalse(logic.contains("\"exact_alarm_snooze_until\""))
    }

    @Test
    fun notificationsOffCheckOnEveryPostPath() {
        // Chowkidar round 1 FAIL: the check lived only in
        // postMonitor; the ticker/wake/start refresh wrote a
        // fresh last_notif_t for posts the system dropped.
        val monitor = srcFile("Monitor.kt")
        val main = srcFile("MainActivity.kt")
        assertTrue(monitor.contains(
            "fun monitorShowBlockReason"))
        val postMonitor = monitor.substring(
            monitor.indexOf("fun postMonitor"),
            monitor.indexOf("fun periodResolution"))
        assertTrue(postMonitor.contains(
            "monitorShowBlockReason(ctx)"))
        val refresh = monitor.substring(
            monitor.indexOf("private fun refreshNotification"),
            monitor.indexOf("override fun onStartCommand"))
        assertTrue(refresh.contains(
            "Notify.monitorShowBlockReason(this)"))
        // Blocked refresh returns before any fresh-time write.
        assertTrue(
            refresh.indexOf("monitorShowBlockReason") <
                refresh.indexOf("putLong(\"last_notif_t\""))
        // Health/Permissions row counts channel-None as off.
        val allowed = main.substring(
            main.indexOf("private fun notificationsAllowed"),
            main.indexOf("private fun ignoringBatteryOptimization"))
        assertTrue(allowed.contains("monitorShowBlockReason"))
    }

    @Test
    fun versionBumped() {
        val gradle = listOf(
            File("app/build.gradle"), File("build.gradle")
        ).firstOrNull { it.isFile } ?: fail("build.gradle missing")
        val text = (gradle as File).readText()
        assertTrue(text.contains("versionCode 50"))
        assertTrue(text.contains("versionName \"0.4.38\""))
    }
}
