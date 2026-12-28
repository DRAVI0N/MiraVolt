package com.miravolt.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.AlarmManager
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
        // Service OFF wins over in-flight work: an alert task that
        // started before OFF was tapped must not post after
        // stopService cancelled everything. Checked here (covers
        // every alert caller) and again just before notify().
        if (!Store.monitoring(ctx)) return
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
        if (!Store.monitoring(ctx)) return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE)
            as NotificationManager
        nm.notify(id, n)
        // OFF tapped in the tiny window above: cancel what we just
        // posted (stopService's cancelAll may already have run).
        if (!Store.monitoring(ctx)) nm.cancel(id)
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
        val periodStart = periodStartMs(ctx, snap, history, now)
        val samples = mutableListOf<Logic.Sample>()
        if (prefs.getLong("period_start_t", 0) == periodStart) {
            samples.add(Logic.Sample(
                periodStart, prefs.getInt("period_start_level", snap.level),
                snap.charging, snap.tempC,
                prefs.getBoolean("period_start_screen", snap.screenOn),
                prefs.getInt("period_start_counter", -1).takeIf { it > 0 }
            ))
        }
        samples.addAll(history.filter { it.t in periodStart..now })
        samples.add(Logic.Sample(now, snap.level, snap.charging, snap.tempC,
            snap.screenOn, snap.chargeCounterMah, snap.watts,
            snap.voltageMv, snap.voltageApprox))
        val period = Logic.periodStats(samples, periodStart, now, snap.charging, capacity)
        val drain = if (snap.charging) null else Logic.drainStats(samples, capacity)
        // Period-split fallbacks (v0.4.30): Active sat on
        // "Measuring" while the screen split already had
        // 30m/2.9% — estimate from the split, labelled est.
        val activeEstimate = if (!snap.charging && drain?.activePerHour == null)
            Logic.periodDrainFallback(period, screenOn = true) else null
        val idlePeriodEstimate = if (!snap.charging && drain?.idlePerHour == null)
            Logic.periodDrainFallback(period, screenOn = false) else null
        // No screen-off data this period: estimate idle from the last 24h
        // of history instead of sitting on "Measuring" (v0.3.5).
        val idleEstimate = if (!snap.charging && drain?.idlePerHour == null &&
            idlePeriodEstimate == null)
            Logic.idleDrainEstimate24h(
                history + Logic.Sample(now, snap.level, snap.charging,
                    snap.tempC, snap.screenOn, snap.chargeCounterMah,
                    snap.watts, snap.voltageMv, snap.voltageApprox),
                now, capacity
            ) else null
        val sleep = if (snap.charging) null else {
            val baseElapsed = prefs.getLong("period_start_elapsed", -1)
            val baseUptime = prefs.getLong("period_start_uptime", -1)
            if (baseElapsed >= 0 && baseUptime >= 0 &&
                prefs.getLong("period_start_t", 0) == periodStart)
                Logic.sleepSplit(period.durationMs, period.screenOnMs,
                    SystemClock.elapsedRealtime() - baseElapsed,
                    SystemClock.uptimeMillis() - baseUptime)
            else null
        }
        val content = Logic.richNotification(
            charging = snap.charging, level = snap.level, precisePct = precise,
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
            showSleep = Store.notifShowSleep(ctx)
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
    fun postMonitor(ctx: Context, snap: Snapshot): Boolean {
        if (!Store.monitoring(ctx)) return false
        return try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE)
                as NotificationManager
            val notification = monitorNotification(ctx, snap)
            if (!Store.monitoring(ctx)) return false
            if (Store.notifKeepTop(ctx)) nm.cancel(ID_MONITOR)
            nm.notify(ID_MONITOR, notification)
            if (!Store.monitoring(ctx)) {
                nm.cancel(ID_MONITOR); return false
            }
            Store.prefs(ctx).edit()
                .putLong("last_notif_t", System.currentTimeMillis()).apply()
            true
        } catch (_: Exception) {
            // Rich build failed: basic level/state still beats
            // a silently stale notification.
            try {
                if (!Store.monitoring(ctx)) return false
                val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE)
                    as NotificationManager
                nm.notify(ID_MONITOR,
                    monitorNotification(ctx, snap, basicOnly = true))
                if (!Store.monitoring(ctx)) {
                    nm.cancel(ID_MONITOR); return false
                }
                Store.prefs(ctx).edit()
                    .putLong("last_notif_t", System.currentTimeMillis()).apply()
                true
            } catch (_: Exception) { false }
        }
    }

    /**
     * Start of the current charging/discharging period. The stored
     * start is validated against history (v0.4.11): a charge event
     * after it (flip missed while the service was dead) makes it
     * stale and the history-derived start wins, so Used/Charged
     * never spans a charge the user already did.
     */
    fun periodStartMs(ctx: Context, snap: Snapshot,
                      history: List<Logic.Sample>, now: Long): Long {
        val prefs = Store.prefs(ctx)
        val stored = when {
            snap.charging -> prefs.getLong("active_session_start", 0)
                .takeIf { it in 1..now }
                ?: prefs.getLong("period_start_t", 0)
            prefs.contains("period_charging") &&
                prefs.getBoolean("period_charging", snap.charging) ==
                    snap.charging ->
                prefs.getLong("period_start_t", 0)
            else -> 0L
        }
        return Logic.currentPeriodStart(history, snap.charging, now, stored)
    }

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
        // Defence in depth: callers check, but a task queued before
        // Service OFF must not sample or alert once it runs.
        if (!Store.monitoring(ctx)) return
        val p = Store.prefs(ctx)
        trackPeriod(ctx, snap, now)
        val lastProcess = p.getLong("last_process_t", 0)
        // Guard against double-processing the same event from two receivers.
        if (now - lastProcess < 3000 && lastProcess != 0L) {
            updateWidget(ctx, snap)
            return
        }
        // Re-check just before storing: OFF may have been tapped
        // while this task was running.
        if (!Store.monitoring(ctx)) return
        Store.addSample(
            ctx,
            Logic.Sample(now, snap.level, snap.charging, snap.tempC, snap.screenOn,
                snap.chargeCounterMah, snap.watts, snap.voltageMv,
                snap.voltageApprox)
        )
        integrateThroughput(ctx, snap, now, lastProcess)
        trackSession(ctx, snap, now)
        // Alerts re-check inside Notify.post as well.
        if (Store.monitoring(ctx)) checkAlerts(ctx, snap)
        p.edit().putLong("last_process_t", now)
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
            // Runtime re-check: turning Service OFF after this task was
            // queued must win — no sample/alert from a stale task. The
            // ON path writes the pref before enqueueing, so it is safe.
            if (Store.monitoring(app)) process(app, snap)
            after?.invoke()
        }
    }

    /** Remember when the current charge/discharge period began, with clock
     *  baselines so deep sleep (elapsed vs uptime) is measured, not guessed. */
    private fun trackPeriod(ctx: Context, snap: Snapshot, now: Long) {
        val p = Store.prefs(ctx)
        val known = p.contains("period_charging")
        if (!known || p.getBoolean("period_charging", snap.charging) != snap.charging) {
            p.edit()
                .putBoolean("period_charging", snap.charging)
                .putLong("period_start_t", now)
                .putLong("period_start_elapsed", SystemClock.elapsedRealtime())
                .putLong("period_start_uptime", SystemClock.uptimeMillis())
                .putInt("period_start_level", snap.level)
                .putBoolean("period_start_screen", snap.screenOn)
                .putInt("period_start_counter", snap.chargeCounterMah ?: -1)
                .apply()
        }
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

    fun finishSession(ctx: Context, snap: Snapshot, now: Long) {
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
        if (!Store.monitoring(ctx)) return
        trackPeriod(ctx, snap, now)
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
            val power = if (snap.watts > 0)
                "${"%.1f".format(snap.watts)} W" else "— W"
            val temp = "${"%.1f".format(snap.tempC)}°C • ${Logic.heatStatus(snap.tempC).label}"
            val compactIds = mgr.getAppWidgetIds(
                ComponentName(ctx, VoltWidgetProvider::class.java)
            )
            for (id in compactIds) {
                val views = RemoteViews(ctx.packageName, R.layout.widget_battery)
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
        if (!Store.monitoring(ctx)) return
        Watchdog.schedule(ctx)
        try {
            val i = Intent(ctx, MonitorService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i)
            else ctx.startService(i)
        } catch (_: Exception) {
            // Background start restrictions (some OEM ROMs): the app-open and
            // power-event paths will retry; never crash for this.
        }
    }

    fun stopService(ctx: Context) {
        Watchdog.cancel(ctx)
        try {
            ctx.stopService(Intent(ctx, MonitorService::class.java))
        } catch (_: Exception) {
        }
        // Service OFF also clears already-posted alert notifications,
        // not just the ongoing monitor one.
        Notify.cancelAll(ctx)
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
    private val ticker = object : Runnable {
        override fun run() {
            // Building the rich notification loads history: IO thread.
            val snap = Battery.snapshot(this@MonitorService)
            val now = System.currentTimeMillis()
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
        // Service OFF guard: started just before OFF was tapped (or
        // by a stale intent) — the startForeground above satisfies
        // the FGS deadline, now remove its notification and stop
        // without registering receivers or sampling anything.
        if (!Store.monitoring(this)) {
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
                // Sampling + rich notification on IO, in queue order.
                Engine.processAsync(context, s) {
                    refreshNotification(s, force = wake)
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
        lastNotifAt = System.currentTimeMillis()
        lastLevel = snap.level; lastCharging = snap.charging
        lastScreenOn = snap.screenOn
        lastCurrentMa = snap.currentMa; lastTempC = snap.tempC
        Engine.processAsync(this, snap) {
            refreshNotification(snap, force = true)
        }
        handler.postDelayed(ticker, refreshMs())
    }

    /** IO thread only: builds the rich notification from history. */
    private fun refreshNotification(snap: Snapshot, force: Boolean = false) {
        // Queued before Service OFF? OFF wins: never re-post the
        // monitor notification after stopService cancelled it.
        if (!Store.monitoring(this)) return
        val now = System.currentTimeMillis()
        val plugFlip = snap.charging != lastCharging
        // Don't update when screen is off (default on): same-level
        // ticks while dark are skipped to save battery, but a
        // plug flip, a level change or 15m of age always posts
        // (v0.4.30 — the lockscreen copy was 80m old). Screen-on
        // itself is forced by the receiver, so wake catches up
        // on the lockscreen immediately.
        if (!Logic.shouldRefreshNotification(
                snap.screenOn, Store.notifNoUpdateScreenOff(this),
                plugFlip, snap.level != lastLevel, now - lastNotifAt)
        ) {
            lastScreenOn = false
            return
        }
        val significant = snap.level != lastLevel || plugFlip ||
            (snap.screenOn && lastScreenOn == false) ||
            kotlin.math.abs(snap.tempC - lastTempC) >= 1f ||
            (snap.currentMa != null && lastCurrentMa != null &&
                kotlin.math.abs(snap.currentMa - lastCurrentMa!!) >= 200)
        if (!force && !significant && now - lastNotifAt < refreshMs()) return
        if (!force && now - lastNotifAt < minOf(10000L, refreshMs()) &&
            !plugFlip) return
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            // Build first (history load), then re-check monitoring
            // just before posting: OFF tapped while this task ran
            // must win over the notification, not be undone by it.
            val notification = Notify.monitorNotification(this, snap)
            if (!Store.monitoring(this)) return
            // Force keep on top: cancel + re-post with a fresh timestamp
            // so the shade re-sorts it above other notifications.
            if (Store.notifKeepTop(this)) nm.cancel(Notify.ID_MONITOR)
            nm.notify(Notify.ID_MONITOR, notification)
            // OFF in the tiny window above: cancel our own post
            // (stopService's cancelAll may already have run).
            if (!Store.monitoring(this)) {
                nm.cancel(Notify.ID_MONITOR)
                return
            }
            lastNotifAt = now; lastLevel = snap.level
            lastCharging = snap.charging; lastScreenOn = snap.screenOn
            lastCurrentMa = snap.currentMa
            lastTempC = snap.tempC
            Store.prefs(this).edit().putLong("last_notif_t", now).apply()
        } catch (_: Exception) {
            // Never fail silently stale (v0.4.30): if the rich
            // build throws, post the basic level/state copy.
            if (Notify.postMonitor(this, snap)) {
                lastNotifAt = System.currentTimeMillis()
                lastLevel = snap.level
                lastCharging = snap.charging
                lastScreenOn = snap.screenOn
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Store.monitoring(this)) {
            try {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } catch (_: Exception) {
            }
            Notify.cancelAll(this)
            stopSelf()
            return START_NOT_STICKY
        }
        val snap = Battery.snapshot(this)
        Store.runIo { refreshNotification(snap, force = true) }
        return START_STICKY
    }

    override fun onDestroy() {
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
 * Watchdog alarm (v0.4.30): ColorOS can kill the foreground
 * service while discharging; the dynamic screen-on receiver
 * dies with it and the notification stays stale for hours.
 * An inexact 15-minute alarm (no new permission) wakes the
 * process, samples, re-posts the notification directly and
 * tries to restart the service. Cancelled on Service OFF.
 */
object Watchdog {
    private fun pendingIntent(ctx: Context): PendingIntent {
        val i = Intent(ctx, WatchdogReceiver::class.java)
        return PendingIntent.getBroadcast(
            ctx, 41, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun schedule(ctx: Context) {
        if (!Store.monitoring(ctx)) return
        try {
            val am = ctx.getSystemService(Context.ALARM_SERVICE)
                as AlarmManager
            am.setInexactRepeating(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + Logic.NOTIF_MAX_STALE_MS,
                Logic.NOTIF_MAX_STALE_MS,
                pendingIntent(ctx)
            )
        } catch (_: Exception) {
        }
    }

    fun cancel(ctx: Context) {
        try {
            val am = ctx.getSystemService(Context.ALARM_SERVICE)
                as AlarmManager
            am.cancel(pendingIntent(ctx))
        } catch (_: Exception) {
        }
    }
}

class WatchdogReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!Store.monitoring(context)) {
            Watchdog.cancel(context)
            return
        }
        val snap = Battery.snapshot(context)
        val pending = goAsync()
        val app = context.applicationContext
        Store.preloadAsync(app)
        Store.runIo {
            try {
                if (Store.monitoring(app)) {
                    Engine.process(app, snap)
                    Notify.postMonitor(app, snap)
                    Engine.ensureService(app)
                }
            } finally {
                pending.finish()
            }
        }
    }
}

/** Manifest receiver: plug/unplug, boot, battery low/okay — works when app is closed. */
class PowerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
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
                if (action == Intent.ACTION_BOOT_COMPLETED) {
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
                    Engine.finishSession(app, snap, System.currentTimeMillis())
                }
                Engine.process(app, snap)
                Engine.ensureService(app)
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
