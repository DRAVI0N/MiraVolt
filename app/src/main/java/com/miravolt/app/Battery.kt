package com.miravolt.app

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager

data class Snapshot(
    val level: Int,
    val status: Int,
    val plugged: Int,
    val voltageMv: Int,
    val tempC: Float,
    val health: Int,
    val technology: String,
    val currentMa: Int?,        // signed, null when unsupported
    val chargeCounterMah: Int?, // remaining charge, null when unsupported
    val capacityPercent: Int?,
    val timeToFullMs: Long?,
    val screenOn: Boolean,
    val currentSource: String = "not reported by device",
    val rawCurrentNow: Int? = null,
    val rawCurrentAverage: Int? = null,
    val rawChargeCounterUah: Int? = null,
    val rawEnergyCounterNwh: Long? = null,
    val rawVoltageMv: Int = 0,
    val voltageApprox: Boolean = false,
    val cycleCount: Int? = null,       // EXTRA_CYCLE_COUNT, API 34+
    val shizukuCycleCount: Int? = null // dumpsys battery via Shizuku
) {
    val charging: Boolean
        get() = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
    val watts: Float get() = Logic.watts(currentMa ?: 0, voltageMv)

    val stateLabel: String
        get() = when (status) {
            BatteryManager.BATTERY_STATUS_CHARGING -> "Charging"
            BatteryManager.BATTERY_STATUS_FULL -> "Full"
            BatteryManager.BATTERY_STATUS_DISCHARGING -> "Discharging"
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "Not charging"
            else -> "Unknown"
        }

    val pluggedLabel: String
        get() = when (plugged) {
            BatteryManager.BATTERY_PLUGGED_AC -> "AC adapter"
            BatteryManager.BATTERY_PLUGGED_USB -> "USB"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "Wireless"
            BatteryManager.BATTERY_PLUGGED_DOCK -> "Dock"
            0 -> "Not plugged in"
            else -> "Plugged in"
        }

    val healthLabel: String
        get() = when (health) {
            BatteryManager.BATTERY_HEALTH_GOOD -> "Good"
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> "Overheating"
            BatteryManager.BATTERY_HEALTH_DEAD -> "Dead"
            BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "Over voltage"
            BatteryManager.BATTERY_HEALTH_COLD -> "Cold"
            BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> "Failure"
            else -> "Unknown"
        }
}

object Battery {
    // Stateful fallbacks for OEMs (e.g. ColorOS) where CURRENT_NOW is
    // 0 / unsupported / reported in mA instead of uA.
    private var lastChargeUah: Int? = null
    private var lastChargeAtMs: Long = 0L
    private var lastEnergyNwh: Long? = null
    private var lastEnergyAtMs: Long = 0L
    @Volatile private var shizukuMa: Int? = null
    @Volatile private var shizukuVoltageMv: Int = 0
    @Volatile private var shizukuFetchedAtMs: Long = 0L
    @Volatile private var shizukuFetching: Boolean = false
    @Volatile private var shizukuCycles: Int? = null
    @Volatile private var cyclesFetchedAtMs: Long = 0L

    private fun refreshShizukuCache(ctx: Context, charging: Boolean) {
        val now = System.currentTimeMillis()
        if (shizukuFetching || now - shizukuFetchedAtMs < 15000) return
        if (ShizukuSupport.status(ctx) != ShizukuSupport.Status.GRANTED) return
        shizukuFetching = true
        val appCtx = ctx.applicationContext
        Thread {
            try {
                val text = ShizukuSupport.exec(appCtx, "dumpsys batteryproperties")
                if (text != null) {
                    val (ma, mv) = Logic.parseBatteryProperties(text, charging)
                    if (ma != null) shizukuMa = ma
                    if (mv > 0) shizukuVoltageMv = mv
                }
                if (System.currentTimeMillis() - cyclesFetchedAtMs > 600000) {
                    cyclesFetchedAtMs = System.currentTimeMillis()
                    val dump = ShizukuSupport.exec(appCtx, "dumpsys battery")
                    if (dump != null) {
                        Logic.cycleFromDumpsys(Logic.parseDumpsysBattery(dump))
                            ?.let { shizukuCycles = it }
                    }
                }
            } catch (_: Exception) {
            } finally {
                shizukuFetchedAtMs = System.currentTimeMillis()
                shizukuFetching = false
            }
        }.start()
    }

    // Synchronized (v0.4.11): counter-delta baselines below are
    // mutated here and snapshot() runs on both main (live tick)
    // and IO (monitor) threads; unsynchronized races corrupted
    // the delta-current estimate.
    @Synchronized
    fun snapshot(ctx: Context, intent: Intent? = null): Snapshot {
        val sticky = intent ?: ctx.registerReceiver(
            null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        )
        val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val level = sticky?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = sticky?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val status = sticky?.getIntExtra(BatteryManager.EXTRA_STATUS, 0) ?: 0
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        fun prop(id: Int): Int? = try {
            val v = bm.getIntProperty(id)
            if (v == Int.MIN_VALUE) null else v
        } catch (_: Exception) {
            null
        }

        val rawNow = prop(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        val rawAverage = prop(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE)
        val chargeCounterUah = prop(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        val chargeMah = chargeCounterUah?.takeIf { it > 0 }?.div(1000)
        val energyNwh = try {
            bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER)
                .takeIf { it != Long.MIN_VALUE && it != 0L }
        } catch (_: Exception) {
            null
        }
        val rawVoltage = sticky?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
        var voltageMv = Logic.normalizeVoltageMv(rawVoltage)
        // Whole-volts reporters (raw 3/4) are coarse; prefer Shizuku mV.
        val voltageApprox = rawVoltage in 1..99 && shizukuVoltageMv <= 0
        if ((voltageMv <= 0 || rawVoltage in 1..99) && shizukuVoltageMv > 0) {
            voltageMv = shizukuVoltageMv
        }

        // Charge/energy counter delta estimates (baseline kept >=3s apart).
        val nowMs = System.currentTimeMillis()
        var chargeDeltaMa: Int? = null
        if (chargeCounterUah != null) {
            chargeDeltaMa = Logic.estimateCurrentMaFromChargeDelta(
                lastChargeUah, chargeCounterUah, nowMs - lastChargeAtMs, charging
            )
            if (lastChargeUah == null || nowMs - lastChargeAtMs >= 3000) {
                if (chargeDeltaMa == null && lastChargeUah != null &&
                    nowMs - lastChargeAtMs in 3000..600000 &&
                    chargeCounterUah == lastChargeUah
                ) {
                    // Counter unchanged: keep old baseline so delta can accumulate.
                } else {
                    lastChargeUah = chargeCounterUah; lastChargeAtMs = nowMs
                }
            }
        }
        var energyDeltaMa: Int? = null
        if (energyNwh != null) {
            energyDeltaMa = Logic.estimateCurrentMaFromEnergyDelta(
                lastEnergyNwh, energyNwh, nowMs - lastEnergyAtMs, voltageMv, charging
            )
            if (lastEnergyNwh == null || nowMs - lastEnergyAtMs >= 3000) {
                if (!(energyDeltaMa == null && lastEnergyNwh != null &&
                        nowMs - lastEnergyAtMs in 3000..600000 && energyNwh == lastEnergyNwh)
                ) {
                    lastEnergyNwh = energyNwh; lastEnergyAtMs = nowMs
                }
            }
        }

        val pick = Logic.pickCurrent(
            rawNow, rawAverage, chargeDeltaMa, energyDeltaMa, shizukuMa, charging
        )
        if (pick.ma == null || voltageMv <= 0 || shizukuCycles == null)
            refreshShizukuCache(ctx, charging)

        val capacity = prop(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val timeToFull = if (Build.VERSION.SDK_INT >= 28) {
            try {
                bm.computeChargeTimeRemaining().takeIf { it > 0 }
            } catch (_: Exception) {
                null
            }
        } else null

        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        // Dual-cell / cells-in-series corrections (v0.3.5, default off).
        val dual = Store.dualCell(ctx)
        return Snapshot(
            level = Logic.clampLevel(if (level < 0) (capacity ?: 0) else level, scale),
            status = status,
            plugged = sticky?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0,
            voltageMv = Logic.adjustVoltageMv(voltageMv, Store.cellsSeries(ctx)),
            tempC = (sticky?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f,
            health = sticky?.getIntExtra(BatteryManager.EXTRA_HEALTH, 0) ?: 0,
            technology = sticky?.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY) ?: "—",
            currentMa = pick.ma?.let { Logic.adjustCurrentMa(it, dual) },
            chargeCounterMah = chargeMah?.let { Logic.adjustCapacityMah(it, dual) },
            capacityPercent = capacity,
            timeToFullMs = timeToFull,
            screenOn = pm.isInteractive,
            currentSource = pick.source,
            rawCurrentNow = rawNow,
            rawCurrentAverage = rawAverage,
            rawChargeCounterUah = chargeCounterUah,
            rawEnergyCounterNwh = energyNwh,
            rawVoltageMv = rawVoltage,
            voltageApprox = voltageApprox,
            cycleCount = if (Build.VERSION.SDK_INT >= 34) {
                sticky?.getIntExtra(BatteryManager.EXTRA_CYCLE_COUNT, -1)
                    ?.takeIf { it > 0 }
            } else null,
            shizukuCycleCount = shizukuCycles
        )
    }

    /**
     * Design capacity in mAh. A valid user-entered value wins over the
     * device PowerProfile value; clearing it falls back to the device.
     * 0 = unknown. Priority rule lives in Logic.resolveDesignCapacity.
     */
    private fun deviceDesignCapacityMah(ctx: Context): Int = try {
        val cls = Class.forName("com.android.internal.os.PowerProfile")
        val profile = cls.getConstructor(Context::class.java).newInstance(ctx)
        (cls.getMethod("getBatteryCapacity").invoke(profile) as Double).toInt()
    } catch (_: Exception) {
        0
    }

    fun designCapacityMah(ctx: Context): Int =
        Logic.adjustCapacityMah(
            Logic.resolveDesignCapacity(
                Store.designCapacityUser(ctx), deviceDesignCapacityMah(ctx)
            ).first,
            Store.dualCell(ctx)
        )

    fun designCapacitySource(ctx: Context): String =
        Logic.resolveDesignCapacity(
            Store.designCapacityUser(ctx), deviceDesignCapacityMah(ctx)
        ).second
}
