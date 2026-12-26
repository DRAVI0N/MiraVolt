package com.miravolt.app

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Optional Shizuku engine (read-only). MiraVolt works fully without it;
 * when granted it unlocks `dumpsys battery` / `dumpsys batterystats`
 * summaries via a Shizuku UserService running with shell uid.
 * Nothing here writes settings or changes device state.
 */
object ShizukuSupport {

    enum class Status { NOT_INSTALLED, NOT_RUNNING, NOT_GRANTED, GRANTED }

    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

    fun status(ctx: Context): Status {
        val installed = try {
            ctx.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (_: Exception) {
            false
        }
        if (!installed) return Status.NOT_INSTALLED
        val running = try {
            Shizuku.pingBinder()
        } catch (_: Exception) {
            false
        }
        if (!running) return Status.NOT_RUNNING
        val granted = try {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Exception) {
            false
        }
        return if (granted) Status.GRANTED else Status.NOT_GRANTED
    }

    fun statusLabel(status: Status): String = when (status) {
        Status.NOT_INSTALLED -> "Not installed"
        Status.NOT_RUNNING -> "Installed, not running"
        Status.NOT_GRANTED -> "Running, permission not granted"
        Status.GRANTED -> "Granted"
    }

    fun requestPermission(onResult: (Boolean) -> Unit) {
        try {
            if (Shizuku.isPreV11()) {
                onResult(false)
                return
            }
            val listener = object : Shizuku.OnRequestPermissionResultListener {
                override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                    Shizuku.removeRequestPermissionResultListener(this)
                    onResult(grantResult == PackageManager.PERMISSION_GRANTED)
                }
            }
            Shizuku.addRequestPermissionResultListener(listener)
            Shizuku.requestPermission(42)
        } catch (_: Exception) {
            onResult(false)
        }
    }

    /** Runs a fixed read-only command through the UserService. Blocking; call off UI thread. */
    fun exec(ctx: Context, command: String): String? {
        if (status(ctx) != Status.GRANTED) return null
        val latch = CountDownLatch(1)
        var service: IRemoteService? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                service = IRemoteService.Stub.asInterface(binder)
                latch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                latch.countDown()
            }
        }
        val args = Shizuku.UserServiceArgs(
            ComponentName(ctx.packageName, RemoteService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("shizuku")
            .debuggable(false)
            .version(1)
        return try {
            Shizuku.bindUserService(args, connection)
            if (!latch.await(10, TimeUnit.SECONDS)) return null
            val result = service?.exec(command)
            try {
                service?.destroy()
            } catch (_: Exception) {
            }
            try {
                Shizuku.unbindUserService(args, connection, true)
            } catch (_: Exception) {
            }
            result
        } catch (_: Exception) {
            null
        }
    }

    // Extras are expensive (3 dumpsys via binder): cache for 30s so live
    // UI refreshes never re-run them. force=true is the manual refresh
    // (user explicitly opening Shizuku extras).
    @Volatile private var cachedExtras: Extras? = null
    @Volatile private var cachedAtMs: Long = 0L
    @Volatile private var loading: Boolean = false

    fun loadExtras(ctx: Context, force: Boolean = false, onDone: (Extras?) -> Unit) {
        val now = System.currentTimeMillis()
        val cached = cachedExtras
        if (!force && cached != null && now - cachedAtMs < 30000) {
            android.os.Handler(android.os.Looper.getMainLooper())
                .post { onDone(cached) }
            return
        }
        if (loading && !force) {
            android.os.Handler(android.os.Looper.getMainLooper())
                .post { onDone(cached) }
            return
        }
        loading = true
        thread {
            try {
                val battery = exec(ctx, "dumpsys battery")
                val properties = exec(ctx, "dumpsys batteryproperties")
                val stats = exec(ctx, "dumpsys batterystats --charged")
                    ?: exec(ctx, "dumpsys batterystats")
                val extras = if (battery == null && stats == null) null else Extras(
                    batteryFields = Logic.parseDumpsysBattery(
                        (battery ?: "") + "\n" + (properties ?: "")
                    ),
                    powerUse = Logic.parsePowerUse(stats ?: ""),
                    times = Logic.parseBatterystatsTimes(stats ?: "")
                )
                if (extras != null) {
                    cachedExtras = extras
                    cachedAtMs = System.currentTimeMillis()
                }
                android.os.Handler(android.os.Looper.getMainLooper())
                    .post { onDone(extras ?: cachedExtras) }
            } finally {
                loading = false
            }
        }
    }

    data class Extras(
        val batteryFields: Map<String, String>,
        val powerUse: List<Pair<String, Float>>,
        val times: Map<String, String>
    )
}

/** Runs in the Shizuku-spawned process (shell uid). Read-only commands only. */
class RemoteService : IRemoteService.Stub() {
    override fun exec(command: String): String {
        // Hard allow-list: only these fixed read-only dumpsys commands.
        val allowed = setOf(
            "dumpsys battery",
            "dumpsys batteryproperties",
            "dumpsys batterystats",
            "dumpsys batterystats --charged"
        )
        if (command !in allowed) return ""
        return try {
            val process = Runtime.getRuntime().exec(arrayOf("sh", "-c", command))
            val output = process.inputStream.bufferedReader().readText()
            process.waitFor()
            output
        } catch (e: Exception) {
            ""
        }
    }

    override fun destroy() {
        System.exit(0)
    }
}
