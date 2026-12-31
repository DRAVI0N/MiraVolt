package com.miravolt.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * v0.4.35 background update fix (2026-12-29 screenshots:
 * lockscreen notification 3 hours old, Screen on 34m beside
 * Screen-on since unplug 4m, period shorter than the system
 * last-charged time). One-shot setAndAllowWhileIdle watchdog
 * chain (idempotent schedule) + persisted JobScheduler lane,
 * heartbeat/lane timestamps, Diagnostics Background health,
 * and one shared current-period screen-on source.
 */
class V0435Test {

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

    // ---- watchdog schedule decision (pure) ----

    @Test
    fun watchdogSchedulesWhenNothingPendingOrDue() {
        val now = 1_000_000_000L
        assertTrue(Logic.watchdogShouldSchedule(0L, now))
        assertTrue(Logic.watchdogShouldSchedule(now - 1, now))
        assertTrue(Logic.watchdogShouldSchedule(now, now))
    }

    @Test
    fun watchdogDoesNotResetSaneFutureTrigger() {
        val now = 1_000_000_000L
        val min = 60_000L
        // The old bug: every ensureService/onCreate pushed the
        // trigger another interval out. A pending trigger
        // inside the interval (10m since v0.4.38, plus small
        // grace) must stay put.
        assertFalse(Logic.watchdogShouldSchedule(now + 1, now))
        assertFalse(Logic.watchdogShouldSchedule(now + 9 * min, now))
        assertFalse(Logic.watchdogShouldSchedule(now + 10 * min, now))
        assertFalse(Logic.watchdogShouldSchedule(now + 11 * min, now))
    }

    @Test
    fun watchdogReschedulesAbsurdFutureTrigger() {
        val now = 1_000_000_000L
        // Clock moved backwards / stale stored value: a trigger
        // hours ahead would silence the chain, so re-arm.
        assertTrue(Logic.watchdogShouldSchedule(
            now + 16 * 60_000L + 1, now))
        assertTrue(Logic.watchdogShouldSchedule(
            now + 3 * 3600_000L, now))
    }

    // ---- age / background health text (pure) ----

    @Test
    fun ageTextReadsHonestly() {
        val now = 10L * 24 * 3600_000L
        assertEquals("never", Logic.ageText(0L, now))
        assertEquals("just now", Logic.ageText(now - 30_000L, now))
        // Clock change: future stamp never reads negative.
        assertEquals("just now", Logic.ageText(now + 3600_000L, now))
        assertEquals("4m ago", Logic.ageText(now - 4 * 60_000L, now))
        assertEquals("3h 12m ago",
            Logic.ageText(now - (3 * 60 + 12) * 60_000L, now))
        assertEquals("2d 3h ago",
            Logic.ageText(now - (2 * 24 + 3) * 3600_000L, now))
    }

    @Test
    fun backgroundHealthRowsShowStaleReason() {
        val now = 10L * 24 * 3600_000L
        val rows = Logic.backgroundHealthRows(
            serviceOn = true,
            lastNotifMs = now - 3 * 3600_000L,
            lastWatchdogMs = 0L,
            lastJobMs = now - 10 * 60_000L,
            lastServiceMs = now - 3 * 3600_000L,
            batteryExempt = false,
            nowMs = now,
            formatTime = { "T$it" }
        )
        assertEquals(
            listOf(
                "Service", "Last notification update", "Last sample",
                "Last watchdog", "Last background job",
                "Service heartbeat", "Exact alarm", "Next watchdog",
                "Battery optimization",
                // v0.4.38: silent-stale causes made visible.
                "App standby bucket", "Notifications"
            ),
            rows.map { it.first }
        )
        assertEquals("On", rows[0].second)
        assertTrue(rows[1].second.endsWith("(3h 0m ago)"))
        assertEquals("Never", rows[3].second)
        assertTrue(rows[4].second.endsWith("(10m ago)"))
        assertTrue(rows[5].second.endsWith("(3h 0m ago)"))
        assertEquals("Not exempt", rows[8].second)
    }

    @Test
    fun backgroundHealthRowsOffAndExempt() {
        val now = 5_000_000L
        val rows = Logic.backgroundHealthRows(
            serviceOn = false,
            lastNotifMs = now - 20_000L,
            lastWatchdogMs = now - 20_000L,
            lastJobMs = now - 20_000L,
            lastServiceMs = now - 20_000L,
            batteryExempt = true,
            nowMs = now,
            formatTime = { "now-ish" }
        )
        assertEquals("Off", rows[0].second)
        assertEquals("now-ish (just now)", rows[1].second)
        assertEquals("Exempt", rows[8].second)
    }

    // ---- screen-on single source (pure) ----

    @Test
    fun currentPeriodScreenOnCountsLongGapCapped() {
        // Screenshot shape: screen-on, then a >2h unobserved
        // gap (service dead), then 4 more screen-on minutes.
        // drainStats skipped the long segment (4m/0m row);
        // periodStats caps it at 30m, so the shared value is
        // 34m — exactly what Current session already showed.
        val t0 = 1_000_000L
        val history = listOf(
            Logic.Sample(t0, 80, false, 30f, true),
            Logic.Sample(t0 + 3 * 3600_000L, 74, false, 30f, true)
        )
        val current = Logic.Sample(
            t0 + 3 * 3600_000L + 4 * 60_000L, 74, false, 30f, true
        )
        val period = Logic.currentPeriodStats(history, current, t0, 5000)
        // v0.4.36: the 3h gap is not observed, only the
        // sampled 4m counts as screen-on.
        assertEquals(4 * 60_000L, period.screenOnMs)
        assertEquals(3 * 3600_000L, period.unknownMs)
        // Old Drain-row source disagreed on the same data.
        assertEquals(0L, Logic.drainStats(history, 5000).screenOnMs)
    }

    @Test
    fun currentPeriodScreenOnChargingPeriod() {
        val t0 = 2_000_000L
        val history = listOf(
            Logic.Sample(t0, 40, true, 32f, true),
            Logic.Sample(t0 + 10 * 60_000L, 45, true, 32f, false)
        )
        val current = Logic.Sample(
            t0 + 25 * 60_000L, 52, true, 32f, false
        )
        val period = Logic.currentPeriodStats(history, current, t0, 5000)
        assertEquals(10 * 60_000L, period.screenOnMs)
        assertEquals(25 * 60_000L, period.durationMs)
        assertEquals(
            period.durationMs,
            period.screenOnMs + period.screenOffMs + period.unknownMs
        )
    }

    @Test
    fun currentPeriodIgnoresSamplesBeforeStart() {
        val t0 = 3_000_000L
        val history = listOf(
            Logic.Sample(t0 - 3600_000L, 90, false, 30f, true),
            Logic.Sample(t0, 80, false, 30f, false)
        )
        val current = Logic.Sample(
            t0 + 5 * 60_000L, 79, false, 30f, false
        )
        val period = Logic.currentPeriodStats(history, current, t0, 5000)
        assertEquals(0L, period.screenOnMs)
        assertEquals(5 * 60_000L, period.durationMs)
    }

    // ---- transient background prefs stay out of backup ----

    @Test
    fun backgroundTimestampsNotExported() {
        for (key in listOf(
            "last_watchdog_t", "last_job_t", "last_service_t",
            "next_watchdog_t", "last_notif_t", "boot_blocked"
        )) {
            assertFalse("$key not exportable",
                Logic.isExportableSettingKey(key))
            assertFalse("$key not importable",
                Logic.isValidSettingValue(key, 123L))
        }
    }

    // ---- wiring (source checks) ----

    @Test
    fun watchdogIsOneShotAllowWhileIdleChain() {
        val monitor = srcFile("Monitor.kt")
        assertTrue(monitor.contains("setAndAllowWhileIdle"))
        assertFalse("inexact repeating gone",
            monitor.contains(".setInexactRepeating("))
        assertTrue(monitor.contains("next_watchdog_t"))
        assertTrue(monitor.contains("watchdogShouldSchedule"))
        // Receiver records the fire and re-arms the chain.
        assertTrue(monitor.contains("last_watchdog_t"))
        assertTrue(monitor.contains("Watchdog.schedule(context, force = true)"))
        // v0.4.36: optional exact-alarm lane added.
        assertTrue(monitor.contains("setExactAndAllowWhileIdle"))
        assertTrue(manifest().contains("SCHEDULE_EXACT_ALARM"))
        assertFalse(manifest().contains("USE_EXACT_ALARM"))
    }

    @Test
    fun jobLanePersistedPeriodicIdempotent() {
        val monitor = srcFile("Monitor.kt")
        assertTrue(monitor.contains("class MonitorJobService"))
        assertTrue(monitor.contains("setPeriodic(PERIOD_MS, FLEX_MS)"))
        assertTrue(monitor.contains("setPersisted(true)"))
        assertTrue(monitor.contains("getPendingJob(JOB_ID)"))
        assertTrue(monitor.contains("last_job_t"))
        assertTrue(manifest().contains(".MonitorJobService"))
        assertTrue(manifest().contains(
            "android.permission.BIND_JOB_SERVICE"))
    }

    @Test
    fun serviceOffCancelsBothLanes() {
        val monitor = srcFile("Monitor.kt")
        val stop = monitor.substring(
            monitor.indexOf("fun stopService"),
            monitor.indexOf("class MonitorService")
        )
        assertTrue(stop.contains("Watchdog.cancel(ctx)"))
        assertTrue(stop.contains("BackgroundJob.cancel(ctx)"))
        // Job fire checks monitoring before doing any work.
        val job = monitor.substring(
            monitor.indexOf("class MonitorJobService")
        )
        assertTrue(job.contains("if (!Store.monitoring(this))"))
    }

    @Test
    fun heartbeatAndTaskRemoved() {
        val monitor = srcFile("Monitor.kt")
        assertTrue(monitor.contains("last_service_t"))
        assertTrue(monitor.contains("override fun onTaskRemoved"))
        val removed = monitor.substring(
            monitor.indexOf("override fun onTaskRemoved"),
            monitor.indexOf("override fun onDestroy")
        )
        assertTrue(removed.contains("delayMs = 60_000L, force = true"))
        assertTrue(removed.contains("Store.monitoring(this)"))
        assertTrue(monitor.contains("START_STICKY"))
    }

    @Test
    fun bothHomeCardsSharePeriodStats() {
        val main = srcFile("MainActivity.kt")
        assertTrue(main.contains("private fun currentPeriodStats("))
        // Drain row + Current session card both use the helper.
        assertTrue(main.split("currentPeriodStats(snap, history, now)")
            .size - 1 >= 2)
        assertTrue(main.contains(
            "Logic.formatDuration(period.screenOnMs)"))
        assertFalse("old mismatched source gone",
            main.contains("drainUnplug.screenOnMs"))
        // Row kept in both states, honest label while charging
        // and when the unplug moment is not recorded (v0.4.37).
        assertTrue(main.contains("\"Screen-on \$window\""))
        assertTrue(main.contains("windowLabel(periodSide)"))
        assertTrue(main.contains("\"Screen-on this charge\""))
    }

    @Test
    fun diagnosticsBackgroundHealthCard() {
        val main = srcFile("MainActivity.kt")
        assertTrue(main.contains("\"Background health\""))
        assertTrue(main.contains("backgroundHealthRowsNow()"))
        assertTrue(main.contains("\"Open battery settings\""))
        assertTrue(main.contains(
            "ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS"))
        assertTrue(main.contains(
            "ACTION_APPLICATION_DETAILS_SETTINGS"))
        assertTrue(main.contains("isIgnoringBatteryOptimizations"))
        // Copy text carries the same rows.
        assertTrue(main.contains("appendLine(\"Background health:\")"))
        // No permission request for exemption, ever.
        assertFalse(main.contains("REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"))
        assertFalse(manifest().contains(
            "REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"))
        assertFalse(manifest().contains("android.permission.INTERNET"))
    }

    // ---- boot-blocked lanes (Chowkidar FAIL fix) ----

    @Test
    fun backgroundLaneAllowedTruthTable() {
        assertTrue(Logic.backgroundLaneAllowed(
            monitoringOn = true, bootBlocked = false))
        // Service ON + start-after-boot OFF after a reboot:
        // the persisted job must not bypass the setting.
        assertFalse(Logic.backgroundLaneAllowed(
            monitoringOn = true, bootBlocked = true))
        assertFalse(Logic.backgroundLaneAllowed(
            monitoringOn = false, bootBlocked = false))
        assertFalse(Logic.backgroundLaneAllowed(
            monitoringOn = false, bootBlocked = true))
    }

    @Test
    fun bootSetsFlagAndClearsWatchdogBeforeEarlyReturn() {
        val monitor = srcFile("Monitor.kt")
        val power = monitor.substring(
            monitor.indexOf("class PowerReceiver"))
        // Boot handling runs before the serviceShouldRun
        // early return, so next_watchdog_t is always cleared
        // and the flag is set even when start-after-boot OFF.
        val bootAt = power.indexOf("Store.setBootBlocked(")
        val clearAt = power.indexOf(".remove(\"next_watchdog_t\")")
        val returnAt = power.indexOf("if (!Logic.serviceShouldRun(")
        assertTrue(bootAt in 0 until returnAt)
        assertTrue(clearAt in 0 until returnAt)
        assertTrue(power.contains(
            "Store.monitoring(context) &&"))
        assertTrue(power.contains(
            "!Store.startAfterBoot(context)"))
        // Plug/unplug clears the flag; battery low/okay while
        // blocked returns without sampling or re-arming.
        assertTrue(power.contains("Store.clearBootBlocked(context)"))
        assertTrue(power.contains(
            "} else if (Store.bootBlocked(context)) {"))
    }

    @Test
    fun bothLanesSkipWhileBootBlocked() {
        val monitor = srcFile("Monitor.kt")
        val watchdog = monitor.substring(
            monitor.indexOf("class WatchdogReceiver"),
            monitor.indexOf("object BackgroundJob"))
        val blockedAt = watchdog.indexOf(
            "if (Store.bootBlocked(context)) {")
        val rearmAt = watchdog.indexOf(
            "Watchdog.schedule(context, force = true)")
        // Blocked check (with chain re-arm skipped and the
        // stale trigger cleared) comes before any re-arm.
        assertTrue(blockedAt in 0 until rearmAt)
        assertTrue(watchdog.contains(".remove(\"next_watchdog_t\")"))
        assertTrue(watchdog.contains("backgroundLaneAllowed("))
        val job = monitor.substring(
            monitor.indexOf("class MonitorJobService"),
            monitor.indexOf("class PowerReceiver"))
        val jobBlockedAt = job.indexOf(
            "if (Store.bootBlocked(this)) {")
        val jobStampAt = job.indexOf("\"last_job_t\"")
        assertTrue(jobBlockedAt in 0 until jobStampAt)
        assertTrue(job.contains("backgroundLaneAllowed("))
        // ensureService itself never arms lanes/starts the
        // service while blocked.
        val ensure = monitor.substring(
            monitor.indexOf("fun ensureService"),
            monitor.indexOf("fun stopService"))
        assertTrue(ensure.contains("backgroundLaneAllowed("))
        assertTrue(ensure.indexOf("backgroundLaneAllowed(") <
            ensure.indexOf("Watchdog.schedule(ctx)"))
    }

    @Test
    fun flagClearsOnAppOpenPlugAndServiceToggle() {
        val main = srcFile("MainActivity.kt")
        // onCreate + onResume clear before ensureService.
        assertTrue(main.split("Store.clearBootBlocked(this)")
            .size - 1 >= 3)
        val resume = main.substring(
            main.indexOf("override fun onResume()"),
            main.indexOf("override fun onPause()"))
        assertTrue(resume.indexOf("Store.clearBootBlocked(this)") <
            resume.indexOf("Engine.ensureService(this)"))
        val toggle = main.substring(
            main.indexOf("private fun setService(on: Boolean)"),
            main.indexOf("private fun dialogInput"))
        assertTrue(toggle.contains("Store.clearBootBlocked(this)"))
        // Store flag is the transient boot_blocked pref.
        val store = srcFile("Store.kt")
        assertTrue(store.contains("\"boot_blocked\""))
        assertTrue(store.contains("fun bootBlocked("))
        assertTrue(store.contains("fun clearBootBlocked("))
    }

    // ---- boot-blocked service leak (Chowkidar round 2) ----

    @Test
    fun onCreateGuardChecksBootBlockedBeforeReceiverAndSample() {
        val monitor = srcFile("Monitor.kt")
        val create = monitor.substring(
            monitor.indexOf("override fun onCreate()"),
            monitor.indexOf("private fun refreshNotification")
        )
        // Guard is the full lane check, not monitoring alone:
        // the persisted job can start the service before
        // BOOT_COMPLETED sets the flag.
        assertTrue(create.contains("backgroundLaneAllowed("))
        assertFalse(create.contains("if (!Store.monitoring(this)) {"))
        val guardAt = create.indexOf("backgroundLaneAllowed(")
        // startForeground satisfies the FGS deadline first,
        // then the guard removes it and stops — before any
        // receiver registration or sample.
        assertTrue(create.indexOf("startForeground(") < guardAt)
        assertTrue(guardAt <
            create.indexOf("registerReceiver(r, filter)"))
        assertTrue(guardAt <
            create.indexOf("Engine.processAsync(this, snap)"))
        val guardBlock = create.substring(
            guardAt, create.indexOf("registerReceiver(r, filter)"))
        assertTrue(guardBlock.contains(
            "stopForeground(STOP_FOREGROUND_REMOVE)"))
        assertTrue(guardBlock.contains("Notify.cancelAll(this)"))
        assertTrue(guardBlock.contains("stopSelf()"))
    }

    @Test
    fun engineProcessAndAsyncRecheckBootBlocked() {
        val monitor = srcFile("Monitor.kt")
        val engine = monitor.substring(
            monitor.indexOf("object Engine"),
            monitor.indexOf("class MonitorService")
        )
        // No monitoring-only guard left in Engine: a task
        // queued before the flag was set must not sample.
        assertFalse(engine.contains("if (!Store.monitoring(ctx))"))
        assertFalse(engine.contains(
            "if (Store.monitoring(app)) process"))
        // process entry + pre-store re-check + alerts gate +
        // processAsync + reset + ensureService.
        assertTrue(engine.split("backgroundLaneAllowed(")
            .size - 1 >= 6)
        val async = engine.substring(
            engine.indexOf("fun processAsync"),
            engine.indexOf("private fun trackPeriod")
        )
        assertTrue(async.indexOf("backgroundLaneAllowed(") <
            async.indexOf("process(app, snap)"))
        val process = engine.substring(
            engine.indexOf("fun process("),
            engine.indexOf("fun processAsync")
        )
        assertTrue(process.indexOf("backgroundLaneAllowed(") <
            process.indexOf("Store.addSample("))
    }

    @Test
    fun tickerReceiverAndRefreshRecheckBootBlocked() {
        val monitor = srcFile("Monitor.kt")
        val ticker = monitor.substring(
            monitor.indexOf("private val ticker"),
            monitor.indexOf("override fun onBind")
        )
        // Blocked while running: stop, never sample/post,
        // and the guard returns before any reschedule.
        val tickerGuard = ticker.indexOf("backgroundLaneAllowed(")
        assertTrue(tickerGuard >= 0)
        assertTrue(tickerGuard <
            ticker.indexOf("Engine.processAsync(this@MonitorService"))
        assertTrue(tickerGuard <
            ticker.indexOf("handler.postDelayed(this, refreshMs())"))
        assertTrue(ticker.contains("stopSelf()"))
        assertTrue(ticker.contains(
            "Service.STOP_FOREGROUND_REMOVE"))
        val receiver = monitor.substring(
            monitor.indexOf("val r = object : BroadcastReceiver()"),
            monitor.indexOf("registerReceiver(r, filter)")
        )
        assertTrue(receiver.indexOf("backgroundLaneAllowed(") in
            0 until receiver.indexOf("Engine.processAsync(context, s)"))
        val refresh = monitor.substring(
            monitor.indexOf("private fun refreshNotification"),
            monitor.indexOf("override fun onStartCommand")
        )
        assertFalse(refresh.contains("if (!Store.monitoring(this))"))
        // Entry + pre-post + post-post re-checks.
        assertTrue(refresh.split("backgroundLaneAllowed(")
            .size - 1 >= 3)
    }

    @Test
    fun notifyPostPathsRecheckBootBlocked() {
        val monitor = srcFile("Monitor.kt")
        val notify = monitor.substring(
            monitor.indexOf("object Notify"),
            monitor.indexOf("object Engine")
        )
        // Alerts + monitor post: no monitoring-only check
        // left, so nothing posts while boot-blocked.
        assertFalse(notify.contains("!Store.monitoring(ctx)"))
        assertTrue(notify.split("backgroundLaneAllowed(")
            .size - 1 >= 8)
    }

    @Test
    fun bootReceiverStopsRunningServiceLightly() {
        val monitor = srcFile("Monitor.kt")
        val power = monitor.substring(
            monitor.indexOf("class PowerReceiver"))
        // Flag set first, then the already-running service
        // (job fired before this receiver) is stopped —
        // before the serviceShouldRun early return.
        val setAt = power.indexOf("Store.setBootBlocked(")
        val stopAt = power.indexOf(
            "Engine.stopForBootBlock(context)")
        val returnAt = power.indexOf("if (!Logic.serviceShouldRun(")
        assertTrue(setAt in 0 until stopAt)
        assertTrue(stopAt < returnAt)
        // Light stop: service + monitor notification only.
        // The periodic job/watchdog lanes are kept so
        // measuring resumes once the flag clears; the
        // Service-OFF stopService (which cancels lanes and
        // clears the flag) must not be reused here.
        val light = monitor.substring(
            monitor.indexOf("fun stopForBootBlock"),
            monitor.indexOf("class MonitorService")
        )
        assertTrue(light.contains(
            "ctx.stopService(Intent(ctx, MonitorService::class.java))"))
        assertTrue(light.contains("nm.cancel(Notify.ID_MONITOR)"))
        assertFalse(light.contains("Watchdog.cancel"))
        assertFalse(light.contains("BackgroundJob.cancel"))
        assertFalse(light.contains("clearBootBlocked"))
        assertFalse(light.contains("cancelAll"))
    }
}
