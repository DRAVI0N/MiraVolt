package com.miravolt.app

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Diagnostics event log (v0.4.36), MiraHz EventLog shape:
 * "yyyy-MM-dd HH:mm:ss I Tag msg" lines in event.log, one
 * background writer thread (log() never blocks the caller),
 * identical line within 10s written once, 2MB cap auto-trim
 * to the newest ~1MB at a line boundary so the log can never
 * crash or slow the app. Background engine events land here
 * (service, watchdog, job, notification, plug, screen, gaps)
 * so a stale notification shows its reason in the log.
 */
object DiagLog {
    private const val FILE = "event.log"
    private const val CAP_BYTES = 2_000_000L
    private const val KEEP_BYTES = 1_000_000

    private val writer = Executors.newSingleThreadExecutor { r ->
        Thread(r, "miravolt-eventlog").apply { isDaemon = true }
    }
    private val recent = LinkedHashMap<String, Long>()
    private val throttle = mutableMapOf<String, Long>()
    @Volatile private var crashHandlerInstalled = false

    private fun fmt(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())

    fun log(ctx: Context, level: String, tag: String, msg: String) {
        try {
            val key = "$level|$tag|$msg"
            val now = System.currentTimeMillis()
            synchronized(recent) {
                val last = recent[key]
                if (last != null && now - last < 10_000L) return
                recent[key] = now
                while (recent.size > 64)
                    recent.remove(recent.keys.first())
            }
            val clean = msg.replace("\n", " ").take(1000)
            val line = "${fmt()} $level $tag $clean\n"
            val app = ctx.applicationContext
            writer.execute {
                try {
                    val f = File(app.filesDir, FILE)
                    FileOutputStream(f, true).use {
                        it.write(line.toByteArray(Charsets.UTF_8))
                    }
                    if (f.length() > CAP_BYTES) {
                        val bytes = f.readBytes()
                        val kept = Logic.trimLogBytes(bytes, KEEP_BYTES)
                        FileOutputStream(f, false).use { it.write(kept) }
                    }
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
        }
    }

    fun logThrottled(
        ctx: Context, level: String, tag: String, msg: String,
        key: String, minIntervalMs: Long
    ) {
        val now = System.currentTimeMillis()
        synchronized(throttle) {
            val last = throttle[key]
            if (last != null && now - last < minIntervalMs) return
            throttle[key] = now
            if (throttle.size > 128) throttle.clear()
        }
        log(ctx, level, tag, msg)
    }

    /** Wait until queued writes land (Diagnostics read/clear). */
    fun flush() {
        try {
            val latch = CountDownLatch(1)
            writer.execute { latch.countDown() }
            latch.await(3, TimeUnit.SECONDS)
        } catch (_: Exception) {
        }
    }

    /** IO thread only (flush + file read). */
    fun read(ctx: Context): String {
        flush()
        return try {
            val f = File(ctx.filesDir, FILE)
            if (!f.exists()) "" else {
                val bytes = f.readBytes()
                String(
                    Logic.trimLogBytes(bytes, KEEP_BYTES * 2),
                    Charsets.UTF_8
                )
            }
        } catch (_: Exception) {
            ""
        }
    }

    /** Clear and verify the file is really empty.
     *  IO thread only (flush waits for the writer). */
    fun clearVerified(ctx: Context): Boolean {
        clear(ctx)
        return try {
            val f = File(ctx.applicationContext.filesDir, FILE)
            !f.exists() || f.length() == 0L
        } catch (_: Exception) { false }
    }

    fun clear(ctx: Context) {
        val app = ctx.applicationContext
        writer.execute {
            try {
                FileOutputStream(File(app.filesDir, FILE), false)
                    .use { it.write(ByteArray(0)) }
            } catch (_: Exception) {
            }
        }
        flush()
        synchronized(recent) { recent.clear() }
        synchronized(throttle) { throttle.clear() }
    }

    /**
     * Record an uncaught crash in the log + prefs, then hand
     * over to the previous handler (the crash still crashes;
     * this only leaves evidence). Installed once per process.
     */
    fun installCrashHandler(ctx: Context) {
        if (crashHandlerInstalled) return
        crashHandlerInstalled = true
        val app = ctx.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val where = error.stackTrace.firstOrNull()
                    ?.let { "${it.className}.${it.methodName}:${it.lineNumber}" }
                    ?: "unknown"
                Store.prefs(app).edit()
                    .putLong("last_crash_t", System.currentTimeMillis())
                    .putString(
                        "last_crash",
                        "${error.javaClass.simpleName}: ${error.message} at $where"
                    )
                    .commit()
                log(
                    app, "E", "Crash",
                    "${error.javaClass.simpleName}: ${error.message} " +
                        "at $where (thread ${thread.name})"
                )
                flush()
            } catch (_: Exception) {
            }
            previous?.uncaughtException(thread, error)
        }
    }
}
