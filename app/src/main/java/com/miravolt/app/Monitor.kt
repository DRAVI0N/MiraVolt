package com.miravolt.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.AlarmManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.widget.RemoteViews
import kotlin.math.abs

object Notify {
    const val CHANNEL_ALERTS = "alerts"
    const val CHANNEL_ALERTS_QUIET = "alerts_quiet"
    const val CHANNEL_MONITOR = "monitor"
    const val CHANNEL_MONITOR_HIGH = "monitor_high"
    const val CHANNEL_MONITOR_DEFAULT = "monitor_default"
    const val CHANNEL_MONITOR_MIN = "monitor_min"
    const val ID_MONITOR = 1001
    const val ID_CHARGE = 1002
    const val ID_LOW = 1003
    const val ID_TEMP = 1004
    const val ID_UNPLUG = 1005
    const val ID_STREAK = 1006
    const val ID_DIE_BY = 1007
    const val ID_LIMIT80 = 1008
    const val ID_CALIBRATION = 1009

    /** Cancel every MiraVolt notification (monitor + all alerts). */
    fun cancelAll(ctx: Context) {
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE)
                as NotificationManager
            for (id in ID_MONITOR..ID_CALIBRATION) nm.cancel(id)
        } catch (_: Exception) {
        }
    }

    fun ensureChannels(ctx: Context) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERTS, "Battery alerts", NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = "Charge reached, low battery and temperature alerts" }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERTS_QUIET, "Battery alerts (quiet)",
                NotificationManager.IMPORTANCE_LOW)
                .apply { description = "Silent battery alerts for quiet hours / low volume"; setSound(null, null) }
        )
        // Monitor appearance (v0.3.5): channel importance is fixed at
        // creation, so each appearance gets its own channel. All silent,
        // no badge — appearance changes prominence, never sound.
        fun monitorChannel(id: String, name: String, importance: Int) =
            NotificationChannel(id, name, importance).apply {
                description = "Ongoing battery monitor notification"
                setShowBadge(false); setSound(null, null)
            }
        nm.createNotificationChannel(monitorChannel(
            CHANNEL_MONITOR, "Battery monitor", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(monitorChannel(
            CHANNEL_MONITOR_HIGH, "Battery monitor (high priority)",
            NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(monitorChannel(
            CHANNEL_MONITOR_DEFAULT, "Battery monitor (default)",
            NotificationManager.IMPORTANCE_DEFAULT))
        nm.createNotificationChannel(monitorChannel(
            CHANNEL_MONITOR_MIN, "Battery monitor (minimal)",
            NotificationManager.IMPORTANCE_MIN))
    }

    /** Channel id for the chosen notification appearance. */
    fun monitorChannelId(ctx: Context): String = when (Store.notifAppearance(ctx)) {
        0 -> CHANNEL_MONITOR_HIGH
        2 -> CHANNEL_MONITOR_MIN
        else -> CHANNEL_MONITOR_DEFAULT
    }

    /**
     * Drawn status-bar icon for the chosen type (white on transparent;
     * the system tints small icons). Null = use the app icon resource.
     * 0 = percentage inside a level ring, 1 = percentage only,
     * 2 = battery outline with level fill + number.
     */
    fun notifIcon(ctx: Context, level: Int): android.graphics.drawable.Icon? {
        val type = Store.notifIconType(ctx)
        if (type == 3) return null
        val size = 96
        val bmp = android.graphics.Bitmap.createBitmap(
            size, size, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            .apply { color = android.graphics.Color.WHITE }
        val text = level.coerceIn(0, 100).toString()
        fun drawNumber(cx: Float, cy: Float, textSize: Float, knockOut: Boolean = false) {
            paint.style = android.graphics.Paint.Style.FILL
            paint.textAlign = android.graphics.Paint.Align.CENTER
            paint.typeface = Fonts.body(ctx, true)
            paint.textSize = textSize
            paint.alpha = 255
            // Knock-out erases to transparent so the number stays readable
            // over the battery fill whatever the status-bar colour is.
            paint.xfermode = if (knockOut)
                android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR)
            else null
            val fm = paint.fontMetrics
            canvas.drawText(text, cx, cy - (fm.ascent + fm.descent) / 2f, paint)
            paint.xfermode = null
        }
        when (type) {
            0 -> {
                paint.style = android.graphics.Paint.Style.STROKE
                paint.strokeWidth = 9f
                paint.strokeCap = android.graphics.Paint.Cap.ROUND
                val inset = 8f
                val rect = android.graphics.RectF(inset, inset, size - inset, size - inset)
                paint.alpha = 90
                canvas.drawArc(rect, 0f, 360f, false, paint)
                paint.alpha = 255
                canvas.drawArc(rect, -90f, level.coerceIn(0, 100) * 3.6f, false, paint)
                drawNumber(size / 2f, size / 2f, if (text.length > 2) 34f else 42f)
            }
            1 -> drawNumber(size / 2f, size / 2f, if (text.length > 2) 44f else 58f)
            else -> {
                paint.style = android.graphics.Paint.Style.STROKE
                paint.strokeWidth = 7f
                val body = android.graphics.RectF(10f, 26f, 78f, 70f)
                canvas.drawRoundRect(body, 10f, 10f, paint)
                paint.style = android.graphics.Paint.Style.FILL
                canvas.drawRect(80f, 38f, 88f, 58f, paint) // battery cap
                val fillW = 60f * level.coerceIn(0, 100) / 100f
                paint.alpha = 110
                if (fillW > 0f) canvas.drawRect(14f, 30f, 14f + fillW, 66f, paint)
                paint.alpha = 255
                drawNumber(44f, 48f, if (text.length > 2) 26f else 32f, knockOut = true)
            }
        }
        return android.graphics.drawable.Icon.createWithBitmap(bmp)
    }

    fun openAppIntent(ctx: Context): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(
            ctx, 0, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun post(ctx: Context, id: Int, title: String, text: String) {
        // Service OFF / boot-blocked wins over in-flight work: an
        // alert task queued before OFF was tapped (or before
        // BOOT_COMPLETED set the boot-blocked flag) must not post
        // after everything was cancelled. Checked here (covers
        // every alert caller) and again just before notify().
        if (!Logic.backgroundLaneAllowed(
                Store.monitoring(ctx), Store.bootBlocked(ctx))) return
        ensureChannels(ctx)
        // Quiet hours or silent/low volume -> quiet channel, no sound.
        val hour = java.util.Calendar.getInstance()
            .get(java.util.Calendar.HOUR_OF_DAY)
        val quiet = Store.alertVolume(ctx) < 2 ||
            (Store.quietOn(ctx) && Logic.isQuietHour(
                hour, Store.quietStart(ctx), Store.quietEnd(ctx)))
        val n = Notification.Builder(
            ctx, if (quiet) CHANNEL_ALERTS_QUIET else CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openAppIntent(ctx))
            .setAutoCancel(true)
            .build()
        if (!Logic.backgroundLaneAllowed(
                Store.monitoring(ctx), Store.bootBlocked(ctx))) return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE)
            as NotificationManager
        nm.notify(id, n)
        // OFF/blocked in the tiny window above: cancel what we
        // just posted (the cancel may already have run).
        if (!Logic.backgroundLaneAllowed(
                Store.monitoring(ctx), Store.bootBlocked(ctx))) nm.cancel(id)
    }

    fun monitorNotification(
        ctx: Context, snap: Snapshot, basicOnly: Boolean = false
    ): Notification {
        ensureChannels(ctx)
        val builder = Notification.Builder(ctx, monitorChannelId(ctx))
            .setContentIntent(openAppIntent(ctx))
            .setOngoing(true)
            // Always show the post time (v0.4.30): a stale
            // notification must look stale, never fresh.
            .setShowWhen(true)
            .setWhen(System.currentTimeMillis())
            .setOnlyAlertOnce(true)
            .setAutoCancel(false)
            // Accent colour + dismiss re-post (v0.4.36): the
            // monitor notification must never silently vanish
            // while Service is ON; swiping it away re-posts it.
            .setColor(Theme.palette(ctx).accent)
            .setDeleteIntent(
                PendingIntent.getBroadcast(
                    ctx, 42,
                    Intent(ctx, NotifDismissReceiver::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or
                        PendingIntent.FLAG_IMMUTABLE
                )
            )
            .setVisibility(
                if (Store.notifLockscreen(ctx)) Notification.VISIBILITY_PUBLIC
                else Notification.VISIBILITY_PRIVATE
            )
            .setPriority(when (Store.notifAppearance(ctx)) {
                0 -> Notification.PRIORITY_HIGH
                2 -> Notification.PRIORITY_MIN
                else -> Notification.PRIORITY_DEFAULT
            })
        val drawnIcon = notifIcon(ctx, snap.level)
        if (drawnIcon != null) builder.setSmallIcon(drawnIcon)
        else builder.setSmallIcon(R.drawable.ic_launcher_foreground)
        if (basicOnly || !Store.monitorNotif(ctx)) {
            // Foreground-service minimum: quiet, no live details.
            // basicOnly is the instant startForeground notification
            // (no history load); the rich one replaces it async.
            return builder.setContentTitle("MiraVolt monitoring")
                .setContentText("${snap.level}% \u2022 ${snap.stateLabel}")
                .build()
        }
        val now = System.currentTimeMillis()
        val design = Battery.designCapacityMah(ctx)
        val estimated = Logic.healthEstimate(
            Store.loadSessions(ctx), design, Store.loadHistory(ctx)).estimatedMah
        val capacity = estimated?.toInt()?.takeIf { it in 500..20000 } ?: design
        val precise = Logic.precisePercent(snap.chargeCounterMah, capacity, snap.level, design)
        val approx = if (snap.voltageApprox) "~" else ""
        if (!Store.richNotif(ctx)) {
            val title = "${snap.level}%"
            val power = if (snap.watts > 0)
                "$approx${"%.1f".format(snap.watts)} W \u2022 " else ""
            return builder.setContentTitle("$title \u2022 ${snap.stateLabel}")
                .setContentText("$power${"%.1f".format(snap.tempC)}\u00B0C")
                .build()
        }
        // Rich expanded notification (v0.3.2): separate charging/discharging
        // content, built by the pure Logic.richNotification.
        val history = Store.loadHistory(ctx)
        val prefs = Store.prefs(ctx)
        // Period identity is the plug state, not the charging
        // status (v0.4.37): status flicker and plugged-not-
        // charging must not flip/reset the period.
        val periodSide = snap.plugged != 0
        val resolution = periodResolution(ctx, snap, history, now)
        val periodStart = resolution.startMs
        DiagLog.logThrottled(ctx, "I", "Period",
            "Start ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",
                java.util.Locale.US).format(java.util.Date(periodStart))} " +
                "source=${resolution.sourceLabel(periodSide)} " +
                "label=${resolution.windowLabel(periodSide)} " +
                "stored=${prefs.getLong("period_start_t", 0)} " +
                "history=${history.size}",
            "period-$periodStart-${resolution.source}", 3600_000L)
        val samples = mutableListOf<Logic.Sample>()
        if (prefs.getLong("period_start_t", 0) == periodStart &&
            history.none { it.t == periodStart }) {
            samples.add(Logic.Sample(
                periodStart, prefs.getInt("period_start_level", snap.level),
                snap.charging, snap.tempC,
                prefs.getBoolean("period_start_screen", snap.screenOn),
                prefs.getInt("period_start_counter", -1).takeIf { it > 0 },
                plugged = snap.plugged
            ))
        }
        samples.addAll(history.filter { it.t in periodStart..now })
        samples.add(Logic.Sample(now, snap.level, snap.charging, snap.tempC,
            snap.screenOn, snap.chargeCounterMah, snap.watts,
            snap.voltageMv, snap.voltageApprox,
            plugged = snap.plugged,
            elapsedMs = SystemClock.elapsedRealtime(),
            uptimeMs = SystemClock.uptimeMillis()))
        val period = Logic.periodStats(samples, periodStart, now, periodSide, capacity)
        val drain = if (periodSide) null else Logic.drainStats(samples, capacity)
        // Period-split fallbacks (v0.4.30): Active sat on
        // "Measuring" while the screen split already had
        // 30m/2.9% — estimate from the split, labelled est.
        val activeEstimate = if (!periodSide && drain?.activePerHour == null)
            Logic.periodDrainFallback(period, screenOn = true) else null
        val idlePeriodEstimate = if (!periodSide && drain?.idlePerHour == null)
            Logic.periodDrainFallback(period, screenOn = false) else null
        // No screen-off data this period: estimate idle from the last 24h
        // of history instead of sitting on "Measuring" (v0.3.5).
        val idleEstimate = if (!periodSide && drain?.idlePerHour == null &&
            idlePeriodEstimate == null)
            Logic.idleDrainEstimate24h(
                history + Logic.Sample(now, snap.level, snap.charging,
                    snap.tempC, snap.screenOn, snap.chargeCounterMah,
                    snap.watts, snap.voltageMv, snap.voltageApprox,
                    plugged = snap.plugged),
                now, capacity
            ) else null
        val sleep = if (periodSide) null else {
            // Clock bases from the stored period start, else from
            // the first period sample carrying clocks (v0.4.37:
            // survives restart/install-over). Unknown bases read
            // Measuring, never a fake Deep sleep 0s. A reboot
            // resets elapsedRealtime, so a base whose elapsed
            // delta is far below the period duration is invalid.
            val elapsedNow = SystemClock.elapsedRealtime()
            val uptimeNow = SystemClock.uptimeMillis()
            val storedElapsed = prefs.getLong("period_start_elapsed", -1)
            val storedUptime = prefs.getLong("period_start_uptime", -1)
            val clockSample = samples.firstOrNull {
                it.elapsedMs >= 0 && it.uptimeMs >= 0 && it.t < now }
            val bases = when {
                storedElapsed >= 0 && storedUptime >= 0 &&
                    prefs.getLong("period_start_t", 0) == periodStart &&
                    elapsedNow - storedElapsed >=
                        period.durationMs - 5 * 60 * 1000L ->
                    Triple(storedElapsed, storedUptime, 0L)
                clockSample != null &&
                    elapsedNow - clockSample.elapsedMs >=
                        (now - clockSample.t) - 5 * 60 * 1000L ->
                    Triple(clockSample.elapsedMs, clockSample.uptimeMs,
                        clockSample.t - periodStart)
                else -> null
            }
            if (bases != null) Logic.sleepSplit(
                period.durationMs, period.screenOnMs,
                elapsedNow - bases.first, uptimeNow - bases.second,
                period.unknownMs + maxOf(0L, bases.third))
            else null
        }
        val content = Logic.richNotification(
            charging = periodSide, level = snap.level, precisePct = precise,
            currentMa = snap.currentMa, watts = snap.watts,
            voltageApprox = snap.voltageApprox, tempC = snap.tempC,
            period = period,
            activePerHour = drain?.activePerHour ?: activeEstimate,
            idlePerHour = drain?.idlePerHour ?: idlePeriodEstimate ?: idleEstimate,
            sleep = sleep,
            idleEstimated = drain?.idlePerHour == null &&
                (idlePeriodEstimate != null || idleEstimate != null),
            activeEstimated = drain?.activePerHour == null &&
                activeEstimate != null,
            showDrain = Store.notifShowDrain(ctx),
            showScreen = Store.notifShowScreen(ctx),
            showSleep = Store.notifShowSleep(ctx),
            periodLabel = resolution.windowLabel(periodSide),
            stateLabel = snap.stateLabel
        )
        val style = Notification.InboxStyle()
        content.lines.forEach { style.addLine(it) }
        return builder.setContentTitle(content.title)
            .setContentText(content.collapsed)
            .setStyle(style)
            .build()
    }

    /**
     * Post the monitor notification directly (watchdog path,
     * v0.4.30): works even when ColorOS killed the service, so
     * the lockscreen copy is never hours old. Records the post
     * time so staleness is measurable. IO thread only.
     */
    /**
     * Why the monitor notification cannot show, or null when
     * it can (v0.4.38, Chowkidar fix): notifications off in
     * system settings or the monitor channel set to None
     * makes notify() silently show nothing. EVERY post path
     * (postMonitor and the service refresh) must check this
     * before writing last_notif_t, or the fresh time lies.
     */
    fun monitorShowBlockReason(ctx: Context): String? {
        return try {
            val nm = ctx.getSystemService(
                Context.NOTIFICATION_SERVICE) as NotificationManager
            ensureChannels(ctx)
            val channel = nm.getNotificationChannel(
                monitorChannelId(ctx))
            if (!nm.areNotificationsEnabled() ||
                channel?.importance ==
                NotificationManager.IMPORTANCE_NONE
            ) "notifications enabled=" +
                "${nm.areNotificationsEnabled()} " +
                "channelImportance=${channel?.importance}"
            else null
        } catch (_: Exception) {
            null
        }
    }

    fun postMonitor(ctx: Context, snap: Snapshot): Boolean {
        if (!Logic.backgroundLaneAllowed(
            Store.monitoring(ctx), Store.bootBlocked(ctx))) {
            // Skip reason in the log (v0.4.38): a stale copy
            // with no log line used to be undiagnosable.
            DiagLog.logThrottled(ctx, "W", "Notification",
                "Update skipped: background lane blocked " +
                    "(monitoring=${Store.monitoring(ctx)} " +
                    "bootBlocked=${Store.bootBlocked(ctx)})",
                "notif-skip-lane", 15 * 60_000L)
            return false
        }
        // Notifications off / channel None: notify() silently
        // shows nothing and last_notif_t would lie fresh.
        val blockReason = monitorShowBlockReason(ctx)
        if (blockReason != null) {
            DiagLog.logThrottled(ctx, "E", "Notification",
                "Update cannot show: $blockReason",
                "notif-blocked-system", 60 * 60_000L)
            return false
        }
        return try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE)
                as NotificationManager
            val notification = monitorNotification(ctx, snap)
            if (!Logic.backgroundLaneAllowed(
                Store.monitoring(ctx), Store.bootBlocked(ctx))) return false
            if (Store.notifKeepTop(ctx)) nm.cancel(ID_MONITOR)
            nm.notify(ID_MONITOR, notification)
            if (!Logic.backgroundLaneAllowed(
                Store.monitoring(ctx), Store.bootBlocked(ctx))) {
                nm.cancel(ID_MONITOR); return false
            }
            Store.prefs(ctx).edit()
                .putLong("last_notif_t", System.currentTimeMillis()).apply()
            DiagLog.log(ctx, "I", "Notification",
                "Updated ${snap.level}% ${snap.stateLabel}")
            true
        } catch (e: Exception) {
            DiagLog.log(ctx, "E", "Notification",
                "Rich update failed ${e.javaClass.simpleName}, basic fallback")
            // Rich build failed: basic level/state still beats
            // a silently stale notification.
            try {
                if (!Logic.backgroundLaneAllowed(
                Store.monitoring(ctx), Store.bootBlocked(ctx))) return false
                val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE)
                    as NotificationManager
                nm.notify(ID_MONITOR,
                    monitorNotification(ctx, snap, basicOnly = true))
                if (!Logic.backgroundLaneAllowed(
                Store.monitoring(ctx), Store.bootBlocked(ctx))) {
                    nm.cancel(ID_MONITOR); return false
                }
                Store.prefs(ctx).edit()
                    .putLong("last_notif_t", System.currentTimeMillis()).apply()
                true
            } catch (e2: Exception) {
                // Both builds failed (v0.4.38): log it and arm
                // a 2-minute watchdog retry instead of waiting
                // for the next regular lane with a stale copy.
                DiagLog.log(ctx, "E", "Notification",
                    "Basic fallback also failed " +
                        "${e2.javaClass.simpleName}, retry in 2m")
                if (Logic.backgroundLaneAllowed(
                        Store.monitoring(ctx), Store.bootBlocked(ctx))
                ) Watchdog.schedule(ctx, delayMs = 2 * 60_000L,
                    force = true)
                false
            }
        }
    }

    /**
     * Current period resolution (v0.4.37): plug-side identity,
     * stored start validated/derived against history by
     * Logic.resolvePeriod, with its source for the honest label
     * and the diagnostics log. Restart, process kill and
     * install-over keep prefs + history, so the resolved period
     * is the same after them; a missed unplug derives from the
     * plug-to-unplug transition in history instead of resetting
     * to the wake-up moment.
     */
    fun periodResolution(ctx: Context, snap: Snapshot,
                         history: List<Logic.Sample>, now: Long
    ): Logic.PeriodResolution {
        val prefs = Store.prefs(ctx)
        val side = snap.plugged != 0
        val storedMatches = prefs.contains("period_charging") &&
            prefs.getBoolean("period_charging", side) == side
        val stored = when {
            storedMatches -> prefs.getLong("period_start_t", 0)
            side -> prefs.getLong("active_session_start", 0)
                .takeIf { it in 1..now } ?: 0L
            else -> Store.loadSessions(ctx)
                .maxByOrNull { it.end }?.end
                ?.takeIf { it in 1..now } ?: 0L
        }
        val exact = storedMatches && stored > 0 &&
            prefs.getLong("period_exact_t", 0) == stored
        return Logic.resolvePeriod(history, side, now, stored, exact)
    }

    fun periodStartMs(ctx: Context, snap: Snapshot,
                      history: List<Logic.Sample>, now: Long): Long =
        periodResolution(ctx, snap, history, now).startMs

    fun startOfToday(): Long {
        val cal = java.util.Calendar.getInstance()
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
        cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }
}

/** Central battery-event processing: sampling, sessions, throughput, alerts, widget. */
object Engine {
    @Synchronized
    fun process(ctx: Context, snap: Snapshot, now: Long = System.currentTimeMillis()) {
        // Defence in depth: callers check, but a task queued
        // before Service OFF (or before BOOT_COMPLETED set the
        // boot-blocked flag) must not sample or alert once it
        // runs — the persisted job can queue work before the
        // boot receiver has set the flag.
        if (!Logic.backgroundLaneAllowed(
            Store.monitoring(ctx), Store.bootBlocked(ctx))) return
        val p = Store.prefs(ctx)
        trackPeriod(ctx, snap, now)
        val lastProcess = p.getLong("last_process_t", 0)
        // Sample gap evidence (v0.4.36): a >30m gap means the
        // engine was dead/deferred; record it for Background
        // health + log instead of guessing drain over it.
        if (lastProcess > 0 && now - lastProcess >
            Logic.OBSERVED_SEGMENT_MAX_MS
        ) {
            val entry = "$lastProcess,${now - lastProcess}"
            val old = p.getString("sample_gaps", "") ?: ""
            val entries = (if (old.isEmpty()) listOf(entry)
                else old.split(";") + entry).takeLast(20)
            p.edit().putString("sample_gaps", entries.joinToString(";"))
                .apply()
            DiagLog.log(ctx, "W", "Gap",
                "No samples for ${Logic.formatDuration(now - lastProcess)} " +
                    "before this sample (engine was stopped or deferred)")
        }
        // Guard against double-processing the same event from two receivers.
        if (now - lastProcess < 3000 && lastProcess != 0L) {
            updateWidget(ctx, snap)
            return
        }
        // Re-check just before storing: OFF may have been tapped
        // (or the boot-blocked flag set) while this task ran.
        if (!Logic.backgroundLaneAllowed(
            Store.monitoring(ctx), Store.bootBlocked(ctx))) return
        Store.addSample(
            ctx,
            Logic.Sample(now, snap.level, snap.charging, snap.tempC, snap.screenOn,
                snap.chargeCounterMah, snap.watts, snap.voltageMv,
                snap.voltageApprox, plugged = snap.plugged,
                elapsedMs = SystemClock.elapsedRealtime(),
                uptimeMs = SystemClock.uptimeMillis())
        )
        integrateThroughput(ctx, snap, now, lastProcess)
        trackSession(ctx, snap, now)
        // Alerts re-check inside Notify.post as well.
        if (Logic.backgroundLaneAllowed(
            Store.monitoring(ctx), Store.bootBlocked(ctx))) checkAlerts(ctx, snap)
        p.edit().putLong("last_process_t", now)
            .putLong("last_sample_t", now)
            .putInt("last_level", snap.level)
            .putBoolean("last_charging", snap.charging)
            .apply()
        updateWidget(ctx, snap)
    }

    /**
     * Process on Store's IO thread (v0.3.7): sampling loads/rewrites
     * history, which must never block the main thread. Queue order is
     * preserved, so a notification refresh queued after this sees the
     * sample this call stored. [after] also runs on the IO thread.
     */
    fun processAsync(ctx: Context, snap: Snapshot, after: (() -> Unit)? = null) {
        val app = ctx.applicationContext
        Store.runIo {
            // Runtime re-check: turning Service OFF (or the boot
            // receiver setting the boot-blocked flag) after this
            // task was queued must win — no sample/alert from a
            // stale task. The ON path writes the pref before
            // enqueueing, so it is safe.
            if (Logic.backgroundLaneAllowed(
                    Store.monitoring(app), Store.bootBlocked(app))
            ) process(app, snap)
            after?.invoke()
        }
    }

    /**
     * Remember when the current charge/discharge period began,
     * with clock baselines so deep sleep is measured, not guessed.
     *
     * v0.4.37: period identity is the plug state, and a flip
     * never blind-resets the start to now. The old code did
     * exactly that on any period_charging mismatch, so a missed
     * unplug while the service was dead (or a status flicker, or
     * the first wake after install-over) rewrote Used/screen/
     * sleep to 0s after hours of use. Now: same side = untouched
     * (restart/kill/install-over safe); a flip observed right
     * after a recent opposite sample is a genuine event at now;
     * anything else adopts the history-derived start from
     * Logic.resolvePeriod and logs its source.
     */
    private fun trackPeriod(ctx: Context, snap: Snapshot, now: Long,
                            forceEventNow: Boolean = false) {
        val p = Store.prefs(ctx)
        val side = snap.plugged != 0
        val known = p.contains("period_charging")
        val storedSide = p.getBoolean("period_charging", side)
        val storedStart = p.getLong("period_start_t", 0)
        val history = Store.loadHistory(ctx)
        val last = history.lastOrNull()
        val genuineFlipNow = forceEventNow || (known &&
            storedSide != side &&
            (last == null || (last.periodSide == storedSide &&
                now - last.t <= Logic.OBSERVED_SEGMENT_MAX_MS)))
        val resolution = if (genuineFlipNow) Logic.PeriodResolution(
            now, Logic.PeriodSource.EVENT, true
        ) else Logic.resolvePeriod(
            history, side, now,
            if (known && storedSide == side) storedStart else 0L,
            storedExactEvent = known && storedSide == side &&
                storedStart > 0 &&
                p.getLong("period_exact_t", 0) == storedStart
        )
        // Same side and the stored start already matches the
        // resolved period: untouched (restart/install-over).
        // A mismatch is a repaired reset: adopt it once below.
        if (!forceEventNow && known && storedSide == side &&
            storedStart in 1..now &&
            resolution.startMs == storedStart) return
        val start = resolution.startMs
        val startSample = history.firstOrNull {
            it.t >= start && it.periodSide == side }
        val e = p.edit()
            .putBoolean("period_charging", side)
            .putLong("period_start_t", start)
            .putString("period_source", resolution.source.name)
            .putInt("period_start_level",
                startSample?.level ?: snap.level)
            .putBoolean("period_start_screen",
                startSample?.screenOn ?: snap.screenOn)
            .putInt("period_start_counter",
                startSample?.chargeMah ?: snap.chargeCounterMah ?: -1)
        when {
            start >= now - 1000L -> e
                .putLong("period_start_elapsed",
                    SystemClock.elapsedRealtime())
                .putLong("period_start_uptime",
                    SystemClock.uptimeMillis())
            startSample != null && startSample.elapsedMs >= 0 &&
                startSample.uptimeMs >= 0 -> e
                .putLong("period_start_elapsed", startSample.elapsedMs)
                .putLong("period_start_uptime", startSample.uptimeMs)
            else -> e.putLong("period_start_elapsed", -1)
                .putLong("period_start_uptime", -1)
        }
        if (genuineFlipNow) e.putLong("period_exact_t", start)
        else if (p.getLong("period_exact_t", 0) != start)
            e.remove("period_exact_t")
        e.apply()
        DiagLog.log(ctx, "I", "Period",
            "Adopted start ${java.text.SimpleDateFormat(
                "yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                .format(java.util.Date(start))} " +
                "source=${resolution.sourceLabel(side)} " +
                "charging=$side previousStored=$storedStart " +
                "previousSide=${if (known) storedSide else "unknown"}")
    }

    private fun integrateThroughput(ctx: Context, snap: Snapshot, now: Long, lastProcess: Long) {
        val ma = snap.currentMa ?: return
        if (lastProcess == 0L) return
        val dtHours = (now - lastProcess) / 3600000f
        if (dtHours <= 0f || dtHours > 0.5f) return
        val mah = abs(ma) * dtHours
        val p = Store.prefs(ctx)
        if (snap.charging) {
            val total = p.getFloat("total_charged_mah", 0f) + mah
            p.edit().putFloat("total_charged_mah", total).apply()
            if (p.getLong("active_session_start", 0) > 0) {
                val sessionMah = p.getFloat("active_session_mah", 0f) + mah
                p.edit().putFloat("active_session_mah", sessionMah).apply()
            }
        } else {
            val total = p.getFloat("total_discharged_mah", 0f) + mah
            p.edit().putFloat("total_discharged_mah", total).apply()
        }
    }

    private fun trackSession(ctx: Context, snap: Snapshot, now: Long) {
        val p = Store.prefs(ctx)
        val activeStart = p.getLong("active_session_start", 0)
        if (snap.plugged != 0 && snap.charging) {
            if (activeStart == 0L) {
                val charger = identifyCharger(ctx, snap, now)
                p.edit()
                    .putLong("active_session_start", now)
                    .putInt("active_session_sl", snap.level)
                    .putFloat("active_session_pw", snap.watts)
                    .putFloat("active_session_pt", snap.tempC)
                    .putFloat("active_session_mah", 0f)
                    .putInt("active_session_start_counter", snap.chargeCounterMah ?: -1)
                    .putString("active_session_charger", charger.id)
                    .putInt("active_session_plugged", snap.plugged)
                    .putString("active_cable_samples", "")
                    .apply()
                addCableSample(ctx, snap)
            } else {
                addCableSample(ctx, snap)
                // Charger signature can sharpen once real power flows.
                if (snap.watts > 2f) {
                    val current = Store.loadChargers(ctx)
                        .firstOrNull { it.id == p.getString("active_session_charger", "") }
                    if (current != null && snap.watts > current.peakWatts) {
                        Store.upsertCharger(ctx, current.copy(
                            peakWatts = snap.watts, lastSeen = now,
                            typicalVoltageMv = if (snap.voltageMv > 0) snap.voltageMv
                            else current.typicalVoltageMv))
                    }
                }
                val pw = maxOf(p.getFloat("active_session_pw", 0f), snap.watts)
                val pt = maxOf(p.getFloat("active_session_pt", 0f), snap.tempC)
                p.edit().putFloat("active_session_pw", pw)
                    .putFloat("active_session_pt", pt).apply()
            }
        } else if (snap.plugged == 0 && activeStart > 0) {
            finishSession(ctx, snap, now)
        }
    }

    fun finishSession(ctx: Context, snap: Snapshot, now: Long,
                      exactEvent: Boolean = false) {
        val p = Store.prefs(ctx)
        val start = p.getLong("active_session_start", 0)
        if (start == 0L) return
        // Prefer the charge-counter delta (measured) over integrating
        // sampled current (estimate) when both counter readings exist.
        val startCounter = p.getInt("active_session_start_counter", -1)
        val counterDeltaMah = if (startCounter >= 0 && snap.chargeCounterMah != null)
            (snap.chargeCounterMah - startCounter).toFloat() else -1f
        val sessionMah = Logic.sessionChargeMah(
            startMs = start, endMs = now,
            gainedPercent = snap.level - p.getInt("active_session_sl", snap.level),
            designMah = Battery.designCapacityMah(ctx),
            directCounterDeltaMah = counterDeltaMah,
            integratedMah = p.getFloat("active_session_mah", 0f),
            samples = Store.loadHistory(ctx)
        )
        val session = Logic.Session(
            start = start,
            end = now,
            startLevel = p.getInt("active_session_sl", snap.level),
            endLevel = snap.level,
            peakWatts = p.getFloat("active_session_pw", 0f),
            peakTempC = p.getFloat("active_session_pt", snap.tempC),
            chargeMah = sessionMah,
            chargerId = p.getString("active_session_charger", "") ?: "",
            plugged = p.getInt("active_session_plugged", 0)
        )
        // Exact unplug event (v0.4.37): only when the plug
        // receiver saw the flip. A missed unplug found later by
        // trackSession must not mark the wake-up moment exact;
        // trackPeriod already adopted the derived start.
        if (exactEvent) p.edit().putBoolean("period_charging", false)
            .putLong("period_start_t", now)
            .putLong("period_exact_t", now)
            .putString("period_source", "EVENT")
            .putLong("period_start_elapsed",
                SystemClock.elapsedRealtime())
            .putLong("period_start_uptime", SystemClock.uptimeMillis())
            .putInt("period_start_level", snap.level)
            .putBoolean("period_start_screen", snap.screenOn)
            .putInt("period_start_counter", snap.chargeCounterMah ?: -1)
            .apply()
        if (exactEvent) DiagLog.log(ctx, "I", "Period",
            "Unplug event at ${snap.level}%, period start recorded")
        p.edit().remove("active_session_start").remove("active_session_sl")
            .remove("active_session_pw").remove("active_session_pt")
            .remove("active_session_mah").remove("active_session_charger")
            .remove("active_session_plugged").remove("active_session_start_counter").apply()
        // New-session mode (v0.3.5): every charge / only full / never.
        // Plug blips never save in any mode (inside shouldSaveSession).
        if (!Logic.shouldSaveSession(
                Store.newSessionMode(ctx), session.endLevel,
                session.durationMs, session.gained
            )
        ) return
        Store.addSession(ctx, session)
        finishChargerAndCable(ctx, session, now)
        checkStreak(ctx, session)
        if (Store.unplugSummary(ctx)) {
            Notify.post(
                ctx, Notify.ID_UNPLUG, "Charging session finished",
                "${Logic.formatDuration(session.durationMs)} • " +
                    "${session.startLevel}% → ${session.endLevel}% " +
                    "(+${session.gained}%) • peak ${"%.1f".format(session.peakWatts)} W • " +
                    "peak ${"%.1f".format(session.peakTempC)}°C • score ${Logic.chargeScore(session)}/100"
            )
        }
    }


    /**
     * Reset battery stats (v0.3.5): restart the current charge/discharge
     * period and any active charging session from now. History, saved
     * sessions and settings are kept.
     */
    fun resetCurrentSession(ctx: Context, snap: Snapshot, now: Long) {
        val p = Store.prefs(ctx)
        val e = p.edit()
        for (k in p.all.keys) {
            if (k.startsWith("active_session") || k.startsWith("period_") ||
                k.startsWith("alert_fired") || k == "active_cable_samples"
            ) e.remove(k)
        }
        e.apply()
        // Service OFF: reset only clears the saved period/session
        // state. No sample, alert or session tracking while OFF; the
        // fresh period starts when the service is turned back ON.
        if (!Logic.backgroundLaneAllowed(
            Store.monitoring(ctx), Store.bootBlocked(ctx))) return
        trackPeriod(ctx, snap, now, forceEventNow = true)
        if (snap.plugged != 0 && snap.charging) trackSession(ctx, snap, now)
        process(ctx, snap, now)
    }

    /** Match or create the charger profile for this plug-in (feature 1). */
    fun identifyCharger(ctx: Context, snap: Snapshot, now: Long): SmartLogic.ChargerProfile {
        val profiles = Store.loadChargers(ctx)
        val matched = SmartLogic.matchCharger(profiles, snap.plugged, snap.voltageMv, snap.watts)
        if (matched != null) {
            val updated = matched.copy(
                lastSeen = now,
                peakWatts = maxOf(matched.peakWatts, snap.watts)
            )
            Store.upsertCharger(ctx, updated)
            return updated
        }
        val id = SmartLogic.chargerSignature(snap.plugged, snap.voltageMv, snap.watts) +
            "-" + now.toString(36)
        val n = profiles.size + 1
        val profile = SmartLogic.ChargerProfile(
            id = id, name = "Charger $n", plugged = snap.plugged,
            typicalVoltageMv = if (snap.voltageMv > 0) snap.voltageMv else 5000,
            peakWatts = snap.watts, firstSeen = now, lastSeen = now
        )
        Store.upsertCharger(ctx, profile)
        return profile
    }

    private fun addCableSample(ctx: Context, snap: Snapshot) {
        val ma = snap.currentMa ?: return
        if (snap.watts <= 0f || snap.voltageMv <= 0) return
        val p = Store.prefs(ctx)
        val existing = p.getString("active_cable_samples", "") ?: ""
        val entries = if (existing.isEmpty()) mutableListOf()
        else existing.split(";").toMutableList()
        if (entries.size >= 60) return
        entries.add("${snap.voltageMv},$ma,${snap.watts}")
        p.edit().putString("active_cable_samples", entries.joinToString(";")).apply()
    }

    fun cableSamples(ctx: Context): List<SmartLogic.CableSample> {
        val raw = Store.prefs(ctx).getString("active_cable_samples", "") ?: ""
        if (raw.isEmpty()) return emptyList()
        return raw.split(";").mapNotNull { entry ->
            val parts = entry.split(",")
            if (parts.size != 3) null else try {
                SmartLogic.CableSample(parts[0].toInt(), parts[1].toInt(), parts[2].toFloat())
            } catch (_: Exception) { null }
        }
    }

    private fun finishChargerAndCable(ctx: Context, session: Logic.Session, now: Long) {
        if (session.chargerId.isEmpty()) return
        val profile = Store.loadChargers(ctx).firstOrNull { it.id == session.chargerId }
            ?: return
        val verdict = SmartLogic.cableVerdict(cableSamples(ctx))
        Store.upsertCharger(ctx, profile.copy(
            lastSeen = now,
            peakWatts = maxOf(profile.peakWatts, session.peakWatts),
            cableVerdict = if (verdict.label != "Unknown") verdict.label else profile.cableVerdict,
            cableNote = if (verdict.label != "Unknown")
                verdict.reasons.joinToString(" • ") else profile.cableNote
        ))
        Store.prefs(ctx).edit()
            .putString("last_cable_verdict", verdict.label)
            .putString("last_cable_note", verdict.reasons.joinToString(" • "))
            .putString("last_cable_charger", profile.name)
            .remove("active_cable_samples").apply()
    }

    private fun checkStreak(ctx: Context, session: Logic.Session) {
        val target = Store.streakTarget(ctx)
        if (!SmartLogic.streakSuccess(session.endLevel, target)) return
        val epochDay = java.time.LocalDate.now().toEpochDay()
        val before = SmartLogic.currentStreak(Store.streakDays(ctx), epochDay)
        Store.addStreakDay(ctx, epochDay)
        val after = SmartLogic.currentStreak(Store.streakDays(ctx), epochDay)
        if (Store.streakNotif(ctx) && after > before) {
            Notify.post(ctx, Notify.ID_STREAK, "Charge streak: $after day(s)",
                "Nice — unplugged at ${session.endLevel}% (target $target%). " +
                    "Battery-friendly charging, keep it going.")
        }
    }

    private fun checkAlerts(ctx: Context, snap: Snapshot) {
        val p = Store.prefs(ctx)
        // Charge reached: once per charge, reset after unplug or dropping below.
        if (Store.chargeAlertOn(ctx) &&
            Logic.boundedChargeAlert(snap.level, Store.chargeAlertAt(ctx), snap.charging)
        ) {
            if (!p.getBoolean("alert_fired_charge", false)) {
                Notify.post(
                    ctx, Notify.ID_CHARGE, "Charge reached ${snap.level}%",
                    "MiraVolt: battery is at ${snap.level}% " +
                        "(${snap.stateLabel.lowercase()}). You can unplug now."
                )
                p.edit().putBoolean("alert_fired_charge", true).apply()
            }
        } else if (!snap.charging || snap.level < Store.chargeAlertAt(ctx) - 2) {
            p.edit().putBoolean("alert_fired_charge", false).apply()
        }
        // Low battery.
        if (Store.lowAlertOn(ctx) &&
            Logic.boundedLowAlert(snap.level, Store.lowAlertAt(ctx), snap.charging)
        ) {
            if (!p.getBoolean("alert_fired_low", false)) {
                Notify.post(
                    ctx, Notify.ID_LOW, "Battery low: ${snap.level}%",
                    "MiraVolt: battery dropped to ${snap.level}%. Time to charge."
                )
                p.edit().putBoolean("alert_fired_low", true).apply()
            }
        } else if (snap.charging || snap.level > Store.lowAlertAt(ctx) + 2) {
            p.edit().putBoolean("alert_fired_low", false).apply()
        }
        // High temperature.
        if (Store.tempAlertOn(ctx) &&
            Logic.boundedTempAlert(snap.tempC, Store.tempAlertAt(ctx))
        ) {
            if (!p.getBoolean("alert_fired_temp", false)) {
                Notify.post(
                    ctx, Notify.ID_TEMP, "Battery hot: ${"%.1f".format(snap.tempC)}°C",
                    "MiraVolt: battery temperature reached ${"%.1f".format(snap.tempC)}°C. " +
                        "Let the phone cool down."
                )
                p.edit().putBoolean("alert_fired_temp", true).apply()
            }
        } else if (snap.tempC < Store.tempAlertAt(ctx) - 2) {
            p.edit().putBoolean("alert_fired_temp", false).apply()
        }
        // 80% charge-limit reminder (v0.4.5, default OFF): gentler
        // charging for battery life; once per charge past 80%.
        if (Store.limit80AlertOn(ctx) && snap.charging && snap.level >= 80) {
            if (!p.getBoolean("alert_fired_limit80", false)) {
                Notify.post(
                    ctx, Notify.ID_LIMIT80, "80% reached — unplug for battery life",
                    "MiraVolt: charging to 80% instead of 100% slows battery " +
                        "ageing. Unplug now, or keep charging if you need full."
                )
                p.edit().putBoolean("alert_fired_limit80", true).apply()
            }
        } else if (!snap.charging || snap.level < 78) {
            p.edit().putBoolean("alert_fired_limit80", false).apply()
        }
        // Calibration reminder (v0.4.5): at most once per 30 days,
        // only when due (~3 months since last recorded calibration).
        if (Store.calibrationReminderOn(ctx) &&
            Logic.calibrationDue(Store.calibrationLastMs(ctx), System.currentTimeMillis())
        ) {
            val lastNotif = p.getLong("last_calib_notif_ms", 0L)
            if (System.currentTimeMillis() - lastNotif >= 30L * 86400000L) {
                Notify.post(
                    ctx, Notify.ID_CALIBRATION, "Battery calibration due",
                    "MiraVolt: when convenient, run down to about 3-5% then " +
                        "charge uninterrupted to 100%. This only re-anchors " +
                        "the percentage estimate. Guide is in History & health."
                )
                p.edit().putLong("last_calib_notif_ms",
                    System.currentTimeMillis()).apply()
            }
        }
        // Die-by alert (v0.4.1, default OFF): warn once per discharge
        // when the predicted empty time is within the chosen hours.
        if (Store.dieByAlertOn(ctx) && !snap.charging) {
            val now = System.currentTimeMillis()
            val history = Store.loadHistory(ctx)
            val design = Battery.designCapacityMah(ctx)
            val est = Logic.healthEstimate(
                Store.loadSessions(ctx), design, history)
                .estimatedMah?.toInt()
            val capacity = if (est != null && est in 500..20000) est else design
            val recent = Logic.recentRatePerHour(history, now)
            val rate = when {
                recent != null && recent < -0.05f -> -recent
                else -> Logic.drainStats(
                    history.filter { it.t >= Notify.startOfToday() }, capacity
                ).let { if (snap.screenOn) it.activePerHour else it.idlePerHour }
                    ?: Logic.instantDrainPerHour(snap.currentMa, capacity)
            }
            val dieBy = Logic.dieByMs(now, snap.level, rate, snap.charging)
            val warnMs = Store.dieByAlertHours(ctx) * 3600000L
            if (dieBy != null && dieBy - now in 0..warnMs) {
                if (!p.getBoolean("alert_fired_die_by", false)) {
                    val fmt = java.text.SimpleDateFormat(
                        "h:mm a", java.util.Locale.US)
                    Notify.post(
                        ctx, Notify.ID_DIE_BY,
                        "Battery may die by ${fmt.format(java.util.Date(dieBy))} (est.)",
                        "MiraVolt: at the current drain (${snap.level}% left), " +
                            "the battery is predicted empty around " +
                            "${fmt.format(java.util.Date(dieBy))}. Estimate only."
                    )
                    p.edit().putBoolean("alert_fired_die_by", true).apply()
                }
            } else if (dieBy == null || dieBy - now > warnMs + 3600000L) {
                p.edit().putBoolean("alert_fired_die_by", false).apply()
            }
        } else if (snap.charging) {
            p.edit().putBoolean("alert_fired_die_by", false).apply()
        }
    }

    fun updateWidget(ctx: Context, snap: Snapshot) {
        try {
            val mgr = AppWidgetManager.getInstance(ctx)
            // Widget follows accent+theme (v0.4.36), not the
            // fixed violet gradient it shipped with.
            val pal = Theme.palette(ctx)
            // Dark rounded widget surface stays (shape in XML);
            // level takes the accent, labels stay readable.
            fun styleWidget(views: RemoteViews) {
                views.setTextColor(R.id.widget_level,
                    Logic.accentTextOn(pal.accent, 0xFF2A2A2A.toInt(),
                        0xFFFFFFFF.toInt()))
                views.setTextColor(R.id.widget_state, 0xFFD8D8D8.toInt())
                views.setTextColor(R.id.widget_temp, 0xFFBDBDBD.toInt())
            }
            val power = if (snap.watts > 0)
                "${"%.1f".format(snap.watts)} W" else "— W"
            val temp = "${"%.1f".format(snap.tempC)}°C • ${Logic.heatStatus(snap.tempC).label}"
            val compactIds = mgr.getAppWidgetIds(
                ComponentName(ctx, VoltWidgetProvider::class.java)
            )
            for (id in compactIds) {
                val views = RemoteViews(ctx.packageName, R.layout.widget_battery)
                styleWidget(views)
                views.setTextViewText(R.id.widget_level, "${snap.level}%")
                views.setTextViewText(R.id.widget_state, snap.stateLabel)
                views.setTextViewText(R.id.widget_temp, temp)
                views.setOnClickPendingIntent(R.id.widget_root, Notify.openAppIntent(ctx))
                mgr.updateAppWidget(id, views)
            }
            val wideIds = mgr.getAppWidgetIds(
                ComponentName(ctx, VoltWidgetWideProvider::class.java)
            )
            for (id in wideIds) {
                val views = RemoteViews(ctx.packageName, R.layout.widget_battery_wide)
                styleWidget(views)
                views.setTextViewText(R.id.widget_level, "${snap.level}%")
                views.setTextViewText(R.id.widget_state, snap.stateLabel)
                views.setTextViewText(R.id.widget_power, power)
                views.setTextViewText(R.id.widget_temp, temp)
                views.setOnClickPendingIntent(R.id.widget_root, Notify.openAppIntent(ctx))
                mgr.updateAppWidget(id, views)
            }
            val healthIds = mgr.getAppWidgetIds(
                ComponentName(ctx, VoltWidgetHealthProvider::class.java)
            )
            if (healthIds.isNotEmpty()) {
                val design = Battery.designCapacityMah(ctx)
                val est = Logic.healthEstimate(
                    Store.loadSessions(ctx), design, Store.loadHistory(ctx))
                val healthText = est.estimatedMah?.let {
                    "Health %.0f%%".format(Logic.healthPercent(it, design))
                } ?: "Health learning"
                for (id in healthIds) {
                    val views = RemoteViews(ctx.packageName, R.layout.widget_health)
                    styleWidget(views)
                    views.setTextViewText(R.id.widget_level, healthText)
                    views.setTextViewText(R.id.widget_state,
                        "${snap.level}% • ${snap.stateLabel}")
                    views.setTextViewText(R.id.widget_temp, temp)
                    views.setOnClickPendingIntent(
                        R.id.widget_root, Notify.openAppIntent(ctx))
                    mgr.updateAppWidget(id, views)
                }
            }
        } catch (_: Exception) {
        }
    }

    fun ensureService(ctx: Context) {
        // Boot-blocked (start-after-boot OFF, app not opened and
        // no plug event since boot): never arm lanes or start
        // the service. App-open/plug/toggle clear the flag
        // before calling this.
        if (!Logic.backgroundLaneAllowed(
                Store.monitoring(ctx), Store.bootBlocked(ctx))
        ) return
        // Both background lanes, idempotent (v0.4.35): calling
        // this on every app open / power event must not push
        // the next wake-up further out.
        DiagLog.installCrashHandler(ctx)
        Watchdog.schedule(ctx)
        BackgroundJob.schedule(ctx)
        BackgroundJob.scheduleSoon(ctx)
        recoverStaleNotification(ctx)
        try {
            val i = Intent(ctx, MonitorService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i)
            else ctx.startService(i)
            DiagLog.logThrottled(ctx, "I", "Service",
                "Start requested", "svc-start", 60_000L)
        } catch (e: Exception) {
            // Background FGS start blocked (Android 12+/ColorOS):
            // the notification is still posted directly by the
            // watchdog/job/power lanes, and the exact-alarm lane
            // is exempt from this restriction. Never crash.
            DiagLog.log(ctx, "W", "Service",
                "Start blocked ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /**
     * Stale recovery (v0.4.38): if the notification copy is
     * at/past the 15-minute bound (or never posted), post it
     * directly on the IO thread. ensureService runs on app
     * open/resume and at the end of every background lane, so
     * a blocked FGS restart can no longer leave the stale
     * copy up until the next lane happens to fire. Fresh
     * copies cost one prefs read.
     */
    fun recoverStaleNotification(ctx: Context) {
        val last = Store.prefs(ctx).getLong("last_notif_t", 0L)
        if (!Logic.staleRecoveryDue(
                last, System.currentTimeMillis())) return
        val app = ctx.applicationContext
        Store.runIo {
            if (!Logic.backgroundLaneAllowed(
                    Store.monitoring(app), Store.bootBlocked(app))
            ) return@runIo
            val lastNow = Store.prefs(app).getLong("last_notif_t", 0L)
            if (!Logic.staleRecoveryDue(
                    lastNow, System.currentTimeMillis())) return@runIo
            DiagLog.logThrottled(app, "W", "Notification",
                "Stale copy recovered directly (age " +
                    if (lastNow <= 0L) "never posted"
                    else Logic.formatDuration(
                        System.currentTimeMillis() - lastNow) + ")",
                "stale-recovery", 15 * 60_000L)
            Notify.postMonitor(app, Battery.snapshot(app))
        }
    }

    fun stopService(ctx: Context) {
        DiagLog.log(ctx, "I", "Service", "Stopped by user (Service OFF)")
        Store.clearBootBlocked(ctx)
        // Service OFF cancels both background lanes (v0.4.35).
        Watchdog.cancel(ctx)
        BackgroundJob.cancel(ctx)
        try {
            ctx.stopService(Intent(ctx, MonitorService::class.java))
        } catch (_: Exception) {
        }
        // Service OFF also clears already-posted alert notifications,
        // not just the ongoing monitor one.
        Notify.cancelAll(ctx)
    }

    /**
     * Boot-blocked stop (v0.4.35): the persisted job can fire
     * before BOOT_COMPLETED sets the flag and start the
     * service; when the boot receiver then blocks the lanes,
     * stop that already-running service and cancel the
     * monitor notification. Deliberately lighter than
     * stopService: the periodic job is kept (and the watchdog
     * chain state untouched), so measuring resumes by itself
     * once the flag clears on app open / plug / Service
     * toggle.
     */
    fun stopForBootBlock(ctx: Context) {
        try {
            ctx.stopService(Intent(ctx, MonitorService::class.java))
        } catch (_: Exception) {
        }
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE)
                as NotificationManager
            nm.cancel(Notify.ID_MONITOR)
        } catch (_: Exception) {
        }
    }
}

class MonitorService : Service() {
    private var receiver: BroadcastReceiver? = null
    // Rich notification refresh throttle: timer at the user's refresh
    // rate (5s/15s/30s/1m, v0.3.5), or sooner only on a significant
    // change (level, plug state, screen on, big current/temp move).
    private val handler = Handler(Looper.getMainLooper())
    // Refresh state is written on the IO thread (refreshNotification)
    // and seeded on main in onCreate, hence @Volatile.
    @Volatile private var lastNotifAt = 0L
    @Volatile private var lastLevel = -1
    @Volatile private var lastCharging: Boolean? = null
    @Volatile private var lastScreenOn: Boolean? = null
    @Volatile private var lastCurrentMa: Int? = null
    @Volatile private var lastTempC = -100f
    private fun refreshMs() = Store.notifRefreshSec(this) * 1000L
    @Volatile private var lastSampleAt = 0L
    @Volatile private var lastHeartbeatAt = 0L
    private val ticker = object : Runnable {
        override fun run() {
            // Boot-blocked (or OFF) while running — e.g. the
            // persisted job started us before BOOT_COMPLETED
            // set the flag: stop instead of sampling/posting,
            // and do not reschedule. The job/watchdog lanes
            // stay armed for when the flag clears.
            if (!Logic.backgroundLaneAllowed(
                    Store.monitoring(this@MonitorService),
                    Store.bootBlocked(this@MonitorService))
            ) {
                try {
                    this@MonitorService.stopForeground(
                        Service.STOP_FOREGROUND_REMOVE)
                } catch (_: Exception) {
                }
                Notify.cancelAll(this@MonitorService)
                this@MonitorService.stopSelf()
                return
            }
            // Building the rich notification loads history: IO thread.
            val snap = Battery.snapshot(this@MonitorService)
            val now = System.currentTimeMillis()
            // Heartbeat (v0.4.35): Diagnostics shows how long
            // ago the service last proved it was alive. At most
            // one prefs write per minute, however fast the
            // notification refresh rate is.
            if (now - lastHeartbeatAt >= 60_000L) {
                lastHeartbeatAt = now
                Store.prefs(this@MonitorService).edit()
                    .putLong("last_service_t", now).apply()
                // Keep both background lanes armed (idempotent):
                // if an alarm/job was lost (app update, OEM
                // cleanup) while the service stayed alive, the
                // chain re-arms here instead of staying dead.
                Watchdog.schedule(this@MonitorService)
                BackgroundJob.schedule(this@MonitorService)
                // One-off job chain too (v0.4.38): if it died
                // while the service stayed alive, re-arm here.
                BackgroundJob.scheduleSoon(this@MonitorService)
                // Notification must exist while Service is ON
                // (v0.4.36): dismissed/killed copy re-posts here.
                try {
                    val nm = getSystemService(
                        Context.NOTIFICATION_SERVICE)
                        as NotificationManager
                    if (nm.activeNotifications.none {
                            it.id == Notify.ID_MONITOR
                        }
                    ) {
                        DiagLog.log(this@MonitorService, "W",
                            "Notification",
                            "Missing while service running, re-posting")
                        lastNotifAt = 0L
                    }
                } catch (_: Exception) {
                }
            }
            if (now - lastSampleAt >= 5 * 60 * 1000L) {
                // Periodic sample (v0.4.30): history used to grow
                // only on battery/screen events, so long screen-on
                // stretches left >30m gaps and drain/split went
                // sparse. addSample dedupes; 5m cadence is enough.
                lastSampleAt = now
                Engine.processAsync(this@MonitorService, snap) {
                    refreshNotification(snap, force = true)
                }
            } else {
                Store.runIo { refreshNotification(snap, force = true) }
            }
            handler.postDelayed(this, refreshMs())
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        DiagLog.installCrashHandler(this)
        DiagLog.log(this, "I", "Service", "Service created")
        Notify.ensureChannels(this)
        val snap = Battery.snapshot(this)
        // Instant basic notification for the startForeground deadline;
        // the rich one (history load) replaces it from the IO thread.
        val notification = Notify.monitorNotification(this, snap, basicOnly = true)
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(
                    Notify.ID_MONITOR, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(Notify.ID_MONITOR, notification)
            }
        } catch (_: Exception) {
            stopSelf()
            return
        }
        // Service OFF / boot-blocked guard: started just before
        // OFF was tapped, by a stale intent, or by the persisted
        // job before BOOT_COMPLETED set the boot-blocked flag —
        // the startForeground above satisfies the FGS deadline,
        // now remove its notification and stop without
        // registering receivers or sampling anything.
        if (!Logic.backgroundLaneAllowed(
                Store.monitoring(this), Store.bootBlocked(this))
        ) {
            try {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } catch (_: Exception) {
            }
            Notify.cancelAll(this)
            stopSelf()
            return
        }
        Store.preloadAsync(this)
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                // Boot-blocked while running (job beat the boot
                // receiver): no sample/post from dynamic events.
                // Plug/unplug still clears the flag and resumes
                // via the manifest PowerReceiver.
                if (!Logic.backgroundLaneAllowed(
                        Store.monitoring(context),
                        Store.bootBlocked(context))
                ) return
                val s = Battery.snapshot(context, intent.takeIf {
                    it.action == Intent.ACTION_BATTERY_CHANGED
                })
                // Screen-on catch-up is forced (v0.4.30):
                // ACTION_SCREEN_ON fires at lockscreen wake,
                // before unlock, so the lockscreen copy must
                // refresh immediately, not after unlock/app open
                // and never behind the refresh throttle.
                val wake = intent.action == Intent.ACTION_SCREEN_ON ||
                    intent.action == Intent.ACTION_USER_PRESENT
                if (wake) {
                    // Screen on / unlock (v0.4.36): refresh the
                    // notification FIRST (target under 5s), then
                    // sample. Log carries the measured delta.
                    val wakeAt = SystemClock.elapsedRealtime()
                    DiagLog.log(context, "I", "Screen",
                        if (intent.action == Intent.ACTION_SCREEN_ON)
                            "Screen on" else "Unlocked (user present)")
                    val app = context.applicationContext
                    Store.runIo {
                        // bypassGate (v0.4.38): at SCREEN_ON the
                        // snapshot can still read screen-off;
                        // the gate must not skip the wake post.
                        refreshNotification(s, force = true,
                            wakeAt = wakeAt, bypassGate = true)
                        Engine.process(app, s)
                    }
                } else {
                    Engine.processAsync(context, s) {
                        refreshNotification(s, force = false)
                    }
                }
            }
        }
        receiver = r
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        registerReceiver(r, filter)
        Watchdog.schedule(this)
        BackgroundJob.schedule(this)
        BackgroundJob.scheduleSoon(this)
        // Heartbeat start (v0.4.35), then the ticker keeps it
        // fresh at most once a minute.
        lastHeartbeatAt = System.currentTimeMillis()
        Store.prefs(this).edit()
            .putLong("last_service_t", lastHeartbeatAt).apply()
        // Honest age: seed from the last real post, not now,
        // so a stale copy refreshes immediately (v0.4.36).
        lastNotifAt = Store.prefs(this).getLong("last_notif_t", 0L)
        lastLevel = snap.level; lastCharging = snap.plugged != 0
        lastScreenOn = snap.screenOn
        lastCurrentMa = snap.currentMa; lastTempC = snap.tempC
        Engine.processAsync(this, snap) {
            // bypassGate (v0.4.38): a (re)start must replace
            // the basic startForeground copy with the rich
            // one even screen-off at the same level.
            refreshNotification(snap, force = true, bypassGate = true)
        }
        handler.postDelayed(ticker, refreshMs())
    }

    /** IO thread only: builds the rich notification from history. */
    private fun refreshNotification(
        snap: Snapshot, force: Boolean = false, wakeAt: Long = 0L,
        bypassGate: Boolean = false
    ) {
        // Queued before Service OFF / boot-blocked? That wins:
        // never re-post the monitor notification after it was
        // cancelled.
        if (!Logic.backgroundLaneAllowed(
                Store.monitoring(this), Store.bootBlocked(this))
        ) {
            DiagLog.logThrottled(this, "W", "Notification",
                "Refresh skipped: background lane blocked " +
                    "(monitoring=${Store.monitoring(this)} " +
                    "bootBlocked=${Store.bootBlocked(this)})",
                "notif-skip-lane", 15 * 60_000L)
            return
        }
        val now = System.currentTimeMillis()
        val plugFlip = (snap.plugged != 0) != lastCharging
        val significant = snap.level != lastLevel || plugFlip ||
            (snap.screenOn && lastScreenOn == false) ||
            kotlin.math.abs(snap.tempC - lastTempC) >= 1f ||
            (snap.currentMa != null && lastCurrentMa != null &&
                kotlin.math.abs(snap.currentMa - lastCurrentMa!!) >= 200)
        // Don't update when screen is off (default on): same-level
        // ticks while dark are skipped to save battery, but a
        // plug flip, a level change or 15m of age always posts
        // (v0.4.30). Wake/start bypass the gate (v0.4.38).
        // Every skip logs its reason (throttled: the ticker
        // can hit this every refresh tick while dark).
        val ageMs = now - lastNotifAt
        when (Logic.refreshDecision(
            snap.screenOn, Store.notifNoUpdateScreenOff(this),
            plugFlip, snap.level != lastLevel, ageMs,
            force, bypassGate, significant, refreshMs()
        )) {
            Logic.RefreshDecision.SKIP_SCREEN_OFF_GATE -> {
                DiagLog.logThrottled(this, "I", "Notification",
                    "Refresh skipped: screen-off gate " +
                        "(Don't update when screen is off=on, " +
                        "level ${snap.level}% unchanged, " +
                        "age ${Logic.formatDuration(ageMs)}, " +
                        "posts at 15m or on wake)",
                    "notif-skip-gate", 15 * 60_000L)
                lastScreenOn = false
                return
            }
            Logic.RefreshDecision.SKIP_THROTTLE -> {
                DiagLog.logThrottled(this, "I", "Notification",
                    "Refresh skipped: throttle " +
                        "(age ${ageMs}ms < refresh " +
                        "${refreshMs()}ms, nothing significant)",
                    "notif-skip-throttle", 15 * 60_000L)
                return
            }
            Logic.RefreshDecision.SKIP_MIN_INTERVAL -> {
                DiagLog.logThrottled(this, "I", "Notification",
                    "Refresh skipped: minimum interval " +
                        "(age ${ageMs}ms, no plug flip)",
                    "notif-skip-min", 15 * 60_000L)
                return
            }
            Logic.RefreshDecision.POST -> Unit
        }
        // Notifications off / channel None (v0.4.38 Chowkidar
        // fix): this main ticker/wake/start path must check
        // too, or it writes a fresh last_notif_t for a post
        // the system dropped and stale recovery never fires.
        val blockReason = Notify.monitorShowBlockReason(this)
        if (blockReason != null) {
            DiagLog.logThrottled(this, "E", "Notification",
                "Refresh cannot show: $blockReason",
                "notif-blocked-system", 60 * 60_000L)
            return
        }
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            // Build first (history load), then re-check just
            // before posting: OFF tapped (or boot-blocked set)
            // while this task ran must win over the
            // notification, not be undone by it.
            val notification = Notify.monitorNotification(this, snap)
            if (!Logic.backgroundLaneAllowed(
                    Store.monitoring(this), Store.bootBlocked(this))
            ) return
            // Force keep on top: cancel + re-post with a fresh timestamp
            // so the shade re-sorts it above other notifications.
            if (Store.notifKeepTop(this)) nm.cancel(Notify.ID_MONITOR)
            nm.notify(Notify.ID_MONITOR, notification)
            // OFF/blocked in the tiny window above: cancel our
            // own post (the cancel may already have run).
            if (!Logic.backgroundLaneAllowed(
                    Store.monitoring(this), Store.bootBlocked(this))
            ) {
                nm.cancel(Notify.ID_MONITOR)
                return
            }
            if (wakeAt > 0L) {
                val wakeMs = SystemClock.elapsedRealtime() - wakeAt
                DiagLog.log(this,
                    if (wakeMs > 5000L) "W" else "I", "Screen",
                    "Notification updated ${wakeMs}ms after wake" +
                        if (wakeMs > 5000L)
                            " (over the 5s target)" else "")
            }
            DiagLog.logThrottled(this, "I", "Notification",
                "Updated ${snap.level}% ${snap.stateLabel}",
                "notif-refresh", 5 * 60_000L)
            lastNotifAt = now; lastLevel = snap.level
            lastCharging = snap.plugged != 0; lastScreenOn = snap.screenOn
            lastCurrentMa = snap.currentMa
            lastTempC = snap.tempC
            Store.prefs(this).edit().putLong("last_notif_t", now).apply()
        } catch (_: Exception) {
            // Never fail silently stale (v0.4.30): if the rich
            // build throws, post the basic level/state copy.
            if (Notify.postMonitor(this, snap)) {
                lastNotifAt = System.currentTimeMillis()
                lastLevel = snap.level
                lastCharging = snap.plugged != 0
                lastScreenOn = snap.screenOn
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Logic.backgroundLaneAllowed(
                Store.monitoring(this), Store.bootBlocked(this))
        ) {
            try {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } catch (_: Exception) {
            }
            Notify.cancelAll(this)
            stopSelf()
            return START_NOT_STICKY
        }
        val snap = Battery.snapshot(this)
        Store.runIo {
            refreshNotification(snap, force = true, bypassGate = true)
        }
        return START_STICKY
    }

    /**
     * Swiped out of Recents (v0.4.35): ColorOS may kill the
     * service right after this. Arm the watchdog for 1 minute
     * (forced, sooner than any pending 15-minute trigger) and
     * try to restart the service now, so the notification is
     * refreshed within a minute instead of going stale for
     * hours. Service OFF: nothing is armed or restarted.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        DiagLog.log(this, "W", "Service",
            "Removed from Recents, restarting")
        if (Logic.backgroundLaneAllowed(
                Store.monitoring(this), Store.bootBlocked(this))
        ) {
            Watchdog.schedule(this, delayMs = 60_000L, force = true)
            BackgroundJob.schedule(this)
            BackgroundJob.scheduleSoon(this, 60_000L, force = true)
            try {
                val i = Intent(this, MonitorService::class.java)
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(i)
                else startService(i)
            } catch (_: Exception) {
                // Background start blocked: the 1-minute
                // watchdog still re-posts the notification.
            }
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        // System-killed while Service is ON (v0.4.38): arm a
        // 60-second watchdog/job instead of waiting for the
        // next regular lane. Service OFF writes monitoring=
        // false before stopping, and boot-blocked sets its
        // flag first, so neither re-arms here.
        val laneAllowed = Logic.backgroundLaneAllowed(
            Store.monitoring(this), Store.bootBlocked(this))
        DiagLog.log(this, "W", "Service",
            "Service destroyed" +
                if (laneAllowed)
                    " while ON, watchdog/job armed for 60s"
                else " (Service OFF or boot-blocked)")
        if (laneAllowed) {
            Watchdog.schedule(this, delayMs = 60_000L, force = true)
            BackgroundJob.scheduleSoon(this, 60_000L, force = true)
        }
        handler.removeCallbacks(ticker)
        receiver?.let {
            try {
                unregisterReceiver(it)
            } catch (_: Exception) {
            }
        }
        super.onDestroy()
    }
}

/**
 * Watchdog alarm (v0.4.30, reworked v0.4.35): ColorOS can
 * kill the foreground service while discharging; the dynamic
 * screen-on receiver dies with it and the notification stays
 * stale for hours (2026-12-29 screenshot: 10:45 AM copy still
 * on the lockscreen at 1:45 PM).
 *
 * v0.4.35: one-shot setAndAllowWhileIdle chain instead of
 * setInexactRepeating — inexact repeating alarms can be
 * deferred for hours in Doze/OEM standby, while
 * setAndAllowWhileIdle fires in Doze maintenance windows.
 * Each fire re-arms the next one. schedule() is idempotent
 * (next_watchdog_t): ensureService/onCreate no longer push
 * the trigger 15 minutes further out on every call. No
 * exact-alarm permission, no new permission at all. Cancelled on
 * Service OFF.
 */
object Watchdog {
    private fun pendingIntent(ctx: Context): PendingIntent {
        val i = Intent(ctx, WatchdogReceiver::class.java)
        return PendingIntent.getBroadcast(
            ctx, 41, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** Exact alarms allowed? Null = Android <12, not needed. */
    fun exactAlarmGranted(ctx: Context): Boolean? {
        if (Build.VERSION.SDK_INT < 31) return null
        return try {
            val am = ctx.getSystemService(Context.ALARM_SERVICE)
                as AlarmManager
            am.canScheduleExactAlarms()
        } catch (_: Exception) {
            false
        }
    }

    /**
     * App standby bucket (v0.4.38), 0 = unknown. Rare (40) /
     * restricted (45) is where ColorOS/Doze defer alarms and
     * jobs for hours; logged with every arm/fire and shown in
     * Background health so deferral has a named cause.
     */
    fun standbyBucket(ctx: Context): Int {
        if (Build.VERSION.SDK_INT < 28) return 0
        return try {
            val usm = ctx.getSystemService(
                Context.USAGE_STATS_SERVICE)
                as android.app.usage.UsageStatsManager
            usm.appStandbyBucket
        } catch (_: Exception) {
            0
        }
    }

    fun schedule(
        ctx: Context,
        delayMs: Long = Logic.WATCHDOG_INTERVAL_MS,
        force: Boolean = false
    ) {
        if (!Logic.backgroundLaneAllowed(
                Store.monitoring(ctx), Store.bootBlocked(ctx))
        ) return
        try {
            val now = System.currentTimeMillis()
            val elapsedNow = SystemClock.elapsedRealtime()
            val prefs = Store.prefs(ctx)
            val next = prefs.getLong("next_watchdog_t", 0L)
            val nextElapsed = prefs.getLong("next_watchdog_elapsed", 0L)
            val am = ctx.getSystemService(Context.ALARM_SERVICE)
                as AlarmManager
            // Idempotent, but re-assert the SAME trigger with
            // the system (v0.4.36): if ColorOS dropped the
            // alarm, the stored time alone used to block
            // re-arming until it was already due. Re-setting
            // the same instant never pushes it later.
            if (!force && !Logic.watchdogShouldSchedule(next, now) &&
                nextElapsed > elapsedNow
            ) {
                arm(am, ctx, nextElapsed)
                return
            }
            val triggerElapsed = elapsedNow + delayMs
            val lane = arm(am, ctx, triggerElapsed)
            prefs.edit()
                .putLong("next_watchdog_t", now + delayMs)
                .putLong("next_watchdog_elapsed", triggerElapsed)
                .apply()
            // Arm evidence (v0.4.38): lane type, delay, exact
            // state and standby bucket, so a deferred fire in
            // a sent log names its cause. Throttled: heartbeat
            // re-asserts do not reach this branch, chain fires
            // arm once per interval.
            DiagLog.logThrottled(ctx, "I", "Watchdog",
                "Armed $lane in ${delayMs / 60000}m " +
                    "(exact=${exactAlarmGranted(ctx) ?: "not needed"} " +
                    "bucket=${Logic.standbyBucketLabel(standbyBucket(ctx))})",
                "watchdog-arm-$lane", 5 * 60_000L)
            if (exactAlarmGranted(ctx) == false) {
                DiagLog.logThrottled(ctx, "W", "Watchdog",
                    "Exact alarm not allowed: inexact lane can " +
                        "be deferred by Doze/ColorOS past the " +
                        "15m bound. Allow Alarms and reminders " +
                        "for MiraVolt.",
                    "watchdog-inexact", 6 * 60 * 60_000L)
            }
        } catch (e: Exception) {
            DiagLog.log(ctx, "E", "Watchdog",
                "Schedule failed ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /** Arm one trigger; returns the lane name for the log. */
    private fun arm(
        am: AlarmManager, ctx: Context, triggerElapsed: Long
    ): String {
        // Exact lane when the user allowed it (v0.4.36):
        // setExactAndAllowWhileIdle fires on time in Doze and
        // its receiver may start the foreground service.
        // Without the permission the inexact allow-while-idle
        // alarm is used; the app works either way, but Doze
        // quota / standby bucket can defer it (v0.4.38 log).
        return if (exactAlarmGranted(ctx) == true) {
            am.setExactAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                triggerElapsed, pendingIntent(ctx)
            )
            "exact"
        } else {
            am.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                triggerElapsed, pendingIntent(ctx)
            )
            "inexact"
        }
    }

    fun cancel(ctx: Context) {
        try {
            val am = ctx.getSystemService(Context.ALARM_SERVICE)
                as AlarmManager
            am.cancel(pendingIntent(ctx))
        } catch (_: Exception) {
        }
        try {
            Store.prefs(ctx).edit()
                .remove("next_watchdog_t")
                .remove("next_watchdog_elapsed").apply()
        } catch (_: Exception) {
        }
    }
}

class WatchdogReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!Store.monitoring(context)) {
            Watchdog.cancel(context)
            BackgroundJob.cancel(context)
            return
        }
        if (Store.bootBlocked(context)) {
            // Start-after-boot OFF and no app open / plug since
            // boot: skip sample, notification, service restart
            // AND the chain re-arm. Clearing next_watchdog_t
            // lets the app-open/plug ensureService arm fresh.
            Store.prefs(context).edit()
                .remove("next_watchdog_t")
                .remove("next_watchdog_elapsed").apply()
            DiagLog.log(context, "W", "Watchdog",
                "Fired but skipped: boot-blocked")
            return
        }
        // Record the fire + re-arm the one-shot chain first
        // (v0.4.35), so even if the work below is killed the
        // next wake-up is already scheduled.
        val expectedElapsed = Store.prefs(context)
            .getLong("next_watchdog_elapsed", 0L)
        val lateMs = Logic.watchdogLatenessMs(
            expectedElapsed, SystemClock.elapsedRealtime())
        Store.prefs(context).edit()
            .putLong("last_watchdog_t", System.currentTimeMillis())
            .apply()
        // Lateness evidence (v0.4.38): a fire far past its
        // trigger was deferred by Doze/ColorOS; the log now
        // says by how much, on which lane, in which bucket.
        DiagLog.log(context,
            if (lateMs > Logic.WATCHDOG_DEFERRED_MS) "W" else "I",
            "Watchdog",
            "Fired (exact alarm " +
                "${Watchdog.exactAlarmGranted(context) ?: "not needed"}, " +
                "late ${Logic.formatDuration(lateMs)}, bucket=" +
                "${Logic.standbyBucketLabel(Watchdog.standbyBucket(context))})" +
                if (lateMs > Logic.WATCHDOG_DEFERRED_MS)
                    " — alarm was deferred" else "")
        Watchdog.schedule(context, force = true)
        val snap = Battery.snapshot(context)
        val pending = goAsync()
        val app = context.applicationContext
        Store.preloadAsync(app)
        Store.runIo {
            try {
                if (Logic.backgroundLaneAllowed(
                        Store.monitoring(app), Store.bootBlocked(app))
                ) {
                    Notify.postMonitor(app, snap)
                    Engine.process(app, snap)
                    Engine.ensureService(app)
                }
            } finally {
                pending.finish()
            }
        }
    }
}

/**
 * Second background lane (v0.4.35): a persisted periodic
 * JobScheduler job (15 min, 5 min flex). Alarms and jobs are
 * deferred by different OEM/Doze rules, so if one lane is
 * held back the other still wakes the app to sample and
 * refresh the notification. Persisted = survives reboot
 * (RECEIVE_BOOT_COMPLETED already held). Schedule is
 * idempotent (getPendingJob check); cancelled on Service
 * OFF. BIND_JOB_SERVICE in the manifest is the system bind
 * permission for the job service, not a user permission.
 */
object BackgroundJob {
    const val JOB_ID = 4201
    const val JOB_ID_SOON = 4202
    const val PERIOD_MS = 15 * 60 * 1000L
    const val FLEX_MS = 5 * 60 * 1000L

    fun schedule(ctx: Context) {
        if (!Logic.backgroundLaneAllowed(
                Store.monitoring(ctx), Store.bootBlocked(ctx))
        ) return
        try {
            val js = ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE)
                as JobScheduler
            if (js.getPendingJob(JOB_ID) != null) return
            val job = JobInfo.Builder(
                JOB_ID, ComponentName(ctx, MonitorJobService::class.java)
            )
                .setPeriodic(PERIOD_MS, FLEX_MS)
                .setPersisted(true)
                .build()
            // Result checked + logged (v0.4.38): a failed
            // schedule used to vanish silently.
            val result = js.schedule(job)
            if (result != JobScheduler.RESULT_SUCCESS) {
                DiagLog.log(ctx, "E", "Job",
                    "Periodic job schedule failed (result $result, " +
                        "bucket=${Logic.standbyBucketLabel(Watchdog.standbyBucket(ctx))})")
            }
        } catch (e: Exception) {
            DiagLog.log(ctx, "E", "Job",
                "Periodic job schedule threw " +
                    "${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /**
     * One-off latency job chain (v0.4.36): a second JobScheduler
     * shape beside the periodic job, re-armed on every fire.
     * Periodic jobs and latency jobs are deferred by different
     * OEM rules; both firing is harmless (sample dedupe).
     * v0.4.38: 10m latency / 15m deadline (was 15/20, stale
     * by design even when honoured), result checked + logged.
     */
    fun scheduleSoon(
        ctx: Context,
        delayMs: Long = Logic.WATCHDOG_INTERVAL_MS,
        force: Boolean = false
    ) {
        if (!Logic.backgroundLaneAllowed(
                Store.monitoring(ctx), Store.bootBlocked(ctx))
        ) return
        try {
            val js = ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE)
                as JobScheduler
            if (!force && js.getPendingJob(JOB_ID_SOON) != null) return
            val job = JobInfo.Builder(
                JOB_ID_SOON, ComponentName(ctx, MonitorJobService::class.java)
            )
                .setMinimumLatency(delayMs)
                .setOverrideDeadline(delayMs + FLEX_MS)
                .setPersisted(true)
                .build()
            val result = js.schedule(job)
            if (result != JobScheduler.RESULT_SUCCESS) {
                DiagLog.log(ctx, "E", "Job",
                    "One-off job schedule failed (result $result, " +
                        "bucket=${Logic.standbyBucketLabel(Watchdog.standbyBucket(ctx))})")
            } else {
                Store.prefs(ctx).edit().putLong(
                    "next_jobsoon_t",
                    System.currentTimeMillis() + delayMs).apply()
            }
        } catch (e: Exception) {
            DiagLog.log(ctx, "E", "Job",
                "One-off job schedule threw " +
                    "${e.javaClass.simpleName}: ${e.message}")
        }
    }

    fun cancel(ctx: Context) {
        try {
            val js = ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE)
                as JobScheduler
            js.cancel(JOB_ID)
            js.cancel(JOB_ID_SOON)
        } catch (_: Exception) {
        }
    }
}

class MonitorJobService : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        if (!Store.monitoring(this)) {
            BackgroundJob.cancel(this)
            return false
        }
        if (Store.bootBlocked(this)) {
            // Persisted job survived a reboot the user opted
            // out of measuring from: skip sample, notification
            // and service restart. The periodic job itself is
            // kept, so it works again once the flag clears
            // (app open / plug / Service toggle).
            DiagLog.log(this, "W", "Job",
                "Fired but skipped: boot-blocked")
            return false
        }
        Store.prefs(this).edit()
            .putLong("last_job_t", System.currentTimeMillis()).apply()
        DiagLog.log(this, "I", "Job",
            "Fired (job ${params?.jobId ?: -1}, bucket=" +
                "${Logic.standbyBucketLabel(Watchdog.standbyBucket(this))})")
        // Force re-arm (v0.4.38): non-force could see the
        // running job as still pending and let the one-off
        // chain die after a single fire.
        BackgroundJob.scheduleSoon(this, force = true)
        val snap = Battery.snapshot(this)
        val app = applicationContext
        Store.preloadAsync(app)
        Store.runIo {
            try {
                if (Logic.backgroundLaneAllowed(
                        Store.monitoring(app), Store.bootBlocked(app))
                ) {
                    Notify.postMonitor(app, snap)
                    Engine.process(app, snap)
                    Engine.ensureService(app)
                }
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        // Stopped early (constraints/OEM): ask to reschedule
        // only while the lane is allowed (Service ON and not
        // boot-blocked); the periodic schedule continues anyway.
        val reschedule = Logic.backgroundLaneAllowed(
            Store.monitoring(this), Store.bootBlocked(this))
        DiagLog.log(this, "W", "Job",
            "Stopped early (job ${params?.jobId ?: -1}), " +
                "reschedule=$reschedule")
        return reschedule
    }
}

/**
 * Monitor notification dismissed (v0.4.36): while Service is
 * ON it re-posts immediately and restarts the service. Only
 * Service OFF (or force stop) keeps it away.
 */
class NotifDismissReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!Logic.backgroundLaneAllowed(
                Store.monitoring(context), Store.bootBlocked(context))
        ) return
        DiagLog.log(context, "W", "Notification",
            "Dismissed while Service ON, re-posting")
        val snap = Battery.snapshot(context)
        val pending = goAsync()
        val app = context.applicationContext
        Store.runIo {
            try {
                Notify.postMonitor(app, snap)
                Engine.ensureService(app)
            } finally {
                pending.finish()
            }
        }
    }
}

/**
 * Manifest receiver: plug/unplug, boot, battery low/okay,
 * app updated — works when app is closed. Screen on/unlock
 * cannot be manifest receivers on Android 8+ (dynamic only,
 * in MonitorService), which is why the watchdog/job lanes
 * must resurrect the service before wake.
 */
class PowerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        DiagLog.installCrashHandler(context)
        DiagLog.log(context, "I", "Power",
            "Event ${intent.action?.substringAfterLast('.')}")
        val bootAction = intent.action == Intent.ACTION_BOOT_COMPLETED
        val plugAction = intent.action == Intent.ACTION_POWER_CONNECTED ||
            intent.action == Intent.ACTION_POWER_DISCONNECTED
        // Install-over (v0.4.38): updating kills the process,
        // the FGS and its dynamic wake receiver; alarms may
        // be dropped. Resurrect lanes + post here so measuring
        // resumes without waiting for an app open.
        val replacedAction =
            intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        if (replacedAction) {
            Store.prefs(context).edit()
                .remove("next_watchdog_t")
                .remove("next_watchdog_elapsed").apply()
            DiagLog.log(context, "I", "Power",
                "App updated, restarting background lanes")
        }
        if (bootAction) {
            // Always, before any early return (v0.4.35 fix):
            // alarms do not survive reboot, so a stale
            // next_watchdog_t must not make the idempotent
            // schedule() skip re-arming on the next app open.
            // Elapsed trigger too (v0.4.38): elapsedRealtime
            // resets at reboot, a stale value is meaningless.
            Store.prefs(context).edit()
                .remove("next_watchdog_t")
                .remove("next_watchdog_elapsed").apply()
            // Service ON + start-after-boot OFF: block both
            // background lanes (the persisted job survives
            // reboot) until app open / plug / Service toggle.
            Store.setBootBlocked(
                context,
                Store.monitoring(context) &&
                    !Store.startAfterBoot(context)
            )
            if (Store.bootBlocked(context)) {
                // The persisted job may have fired before this
                // receiver and already started the service:
                // stop it now. Light stop only — the periodic
                // job is kept so it works once the flag clears
                // (app open / plug / Service toggle).
                Engine.stopForBootBlock(context)
            }
        } else if (plugAction) {
            // Plugging/unplugging is a deliberate event:
            // measuring resumes from here.
            Store.clearBootBlocked(context)
        } else if (Store.bootBlocked(context)) {
            // Battery low/okay while boot-blocked must not
            // sample or re-arm the lanes either.
            return
        }
        // Service master switch (Settings top): OFF = no background
        // monitoring/notification at all, boot and plug events included.
        // Start-after-boot choice applies only while the service is ON.
        if (!Logic.serviceShouldRun(
                Store.monitoring(context), Store.startAfterBoot(context),
                intent.action == Intent.ACTION_BOOT_COMPLETED
            )
        ) return
        val snap = Battery.snapshot(context)
        val action = intent.action
        // Optional charging screen (default off) starts from main now;
        // Android may block background activity starts on some OEMs,
        // the screen also opens from Settings preview.
        if (action == Intent.ACTION_POWER_CONNECTED &&
            Store.chargingScreenOn(context)
        ) {
            try {
                context.startActivity(
                    Intent(context, ChargingActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) {
            }
        }
        // Sampling/session work loads history: IO thread, with goAsync
        // so the process is not killed before the work is queued/done.
        val pending = goAsync()
        val app = context.applicationContext
        Store.preloadAsync(app)
        Store.runIo {
            try {
                // Runtime re-check: Service turned OFF (or start-after-
                // boot changed) after this event was queued wins over
                // the queued task — no session/sample/alert while OFF.
                if (!Logic.serviceShouldRun(
                        Store.monitoring(app), Store.startAfterBoot(app),
                        action == Intent.ACTION_BOOT_COMPLETED
                    )
                ) return@runIo
                if (action != Intent.ACTION_POWER_CONNECTED &&
                    action != Intent.ACTION_POWER_DISCONNECTED &&
                    action != Intent.ACTION_BOOT_COMPLETED &&
                    Store.bootBlocked(app)
                ) return@runIo
                if (action == Intent.ACTION_BOOT_COMPLETED) {
                    // Alarms do not survive reboot (v0.4.35): the
                    // stored next trigger would make the
                    // idempotent schedule() skip re-arming, so
                    // clear it and let ensureService arm fresh.
                    // The persisted job survives on its own.
                    Store.prefs(app).edit()
                        .remove("next_watchdog_t")
                        .remove("next_watchdog_elapsed").apply()
                    // Possible sudden-shutdown log (v0.4.5): honest
                    // "possible" — a normal restart with a big drop
                    // after a long gap looks the same from here.
                    val p = Store.prefs(app)
                    val nowMs = System.currentTimeMillis()
                    if (Logic.possibleSuddenShutdown(
                            p.getInt("last_level", -1),
                            p.getLong("last_process_t", 0L), nowMs, snap.level)
                    ) {
                        val entry = "$nowMs,${p.getInt("last_level", -1)},${snap.level}"
                        val old = p.getString("shutdown_log", "") ?: ""
                        val entries = (if (old.isEmpty()) listOf(entry)
                            else old.split(";") + entry).takeLast(20)
                        p.edit().putString("shutdown_log",
                            entries.joinToString(";")).apply()
                    }
                }
                if (action == Intent.ACTION_POWER_DISCONNECTED) {
                    Engine.finishSession(app, snap,
                        System.currentTimeMillis(), exactEvent = true)
                }
                if (action == Intent.ACTION_POWER_CONNECTED) {
                    // Exact plug-in event (v0.4.37): receiver saw
                    // the flip, charge period starts here.
                    val t = System.currentTimeMillis()
                    Store.prefs(app).edit()
                        .putBoolean("period_charging", true)
                        .putLong("period_start_t", t)
                        .putLong("period_exact_t", t)
                        .putString("period_source", "EVENT")
                        .putLong("period_start_elapsed",
                            SystemClock.elapsedRealtime())
                        .putLong("period_start_uptime",
                            SystemClock.uptimeMillis())
                        .putInt("period_start_level", snap.level)
                        .putBoolean("period_start_screen", snap.screenOn)
                        .putInt("period_start_counter",
                            snap.chargeCounterMah ?: -1)
                        .apply()
                    DiagLog.log(app, "I", "Period",
                        "Plug-in event at ${snap.level}%, " +
                            "period start recorded")
                }
                // Post directly first (v0.4.36): plug/unplug must
                // refresh the notification without opening the
                // app, even if the background FGS start is
                // blocked. Then restart the service.
                Notify.postMonitor(app, snap)
                Engine.process(app, snap)
                Engine.ensureService(app)
                DiagLog.log(app, "I", "Power",
                    "Handled ${action?.substringAfterLast('.')}, " +
                        "notification posted, service start requested")
            } finally {
                pending.finish()
            }
        }
    }
}

// Widget updates load sessions (health widget): IO thread (v0.3.7).
// Note: widgets intentionally keep showing the battery level even
// when the Service switch is OFF (a widget the user placed should
// not go blank); they post no notification and store no sample.
class VoltWidgetProvider : android.appwidget.AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val app = context.applicationContext
        val snap = Battery.snapshot(context)
        val pending = goAsync()
        Store.runIo {
            try { Engine.updateWidget(app, snap) }
            finally { pending.finish() }
        }
    }
}

class VoltWidgetWideProvider : android.appwidget.AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val app = context.applicationContext
        val snap = Battery.snapshot(context)
        val pending = goAsync()
        Store.runIo {
            try { Engine.updateWidget(app, snap) }
            finally { pending.finish() }
        }
    }
}

class VoltWidgetHealthProvider : android.appwidget.AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val app = context.applicationContext
        val snap = Battery.snapshot(context)
        val pending = goAsync()
        Store.runIo {
            try { Engine.updateWidget(app, snap) }
            finally { pending.finish() }
        }
    }
}
