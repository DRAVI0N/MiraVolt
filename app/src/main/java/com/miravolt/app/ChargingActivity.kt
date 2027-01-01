package com.miravolt.app

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Optional charging screen (default off): clock + live battery values
 * while plugged in. Tap anywhere to close; closes itself on unplug.
 * Original MiraVolt design, violet palette follows the app theme.
 */
class ChargingActivity : Activity() {

    private var glassBg: AnimatedGlassBackground? = null
    private lateinit var clock: TextView
    private lateinit var level: TextView
    private lateinit var detail: TextView
    private val handler = Handler(Looper.getMainLooper())
    private var ticks = 0

    private val tick = object : Runnable {
        override fun run() {
            ticks++
            val snap = Battery.snapshot(this@ChargingActivity)
            clock.text = SimpleDateFormat("HH:mm", Locale.getDefault())
                .format(Date())
            level.text = "${snap.level}%"
            val ma = snap.currentMa?.let { "${abs(it)} mA" } ?: "measuring current"
            val watts = if (snap.watts > 0)
                "${if (snap.voltageApprox) "~" else ""}" +
                    "%.1f W".format(snap.watts)
            else "— W"
            detail.text = "${snap.stateLabel} • $ma • $watts\n" +
                "%.1f °C • %s\nTap to close".format(snap.tempC, snap.pluggedLabel)
            // Grace period so a preview while unplugged is readable.
            if (!snap.charging && ticks > 5) {
                finish()
                return
            }
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val pal = Theme.palette(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(pal.bg)
            val p = dp(24)
            setPadding(p, p, p, p)
            setOnClickListener { finish() }
            contentDescription = "Charging screen. Tap to close."
        }
        clock = Ui.text(this, "--:--", 56f, pal.text, bold = true,
            gravity = Gravity.CENTER)
        level = Ui.text(this, "--%", 72f, Ui.accentText(pal, pal.bg),
            bold = true,
            gravity = Gravity.CENTER)
        detail = Ui.text(this, "", 16f, pal.muted, gravity = Gravity.CENTER)
        root.addView(clock)
        root.addView(level)
        root.addView(detail)
        // Edge-to-edge: keep clock clear of the status bar.
        root.setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION")
            v.setPadding(dp(24), dp(24) + insets.systemWindowInsetTop,
                dp(24), dp(24))
            insets
        }
        if (pal.glass) {
            val frame = FrameLayout(this).apply {
                setBackgroundColor(pal.bg)
            }
            val bg = AnimatedGlassBackground(this, pal)
            frame.addView(bg, FrameLayout.LayoutParams(-1, -1))
            glassBg = bg
            root.setBackgroundColor(
                android.graphics.Color.TRANSPARENT)
            frame.addView(root, FrameLayout.LayoutParams(-1, -1))
            setContentView(frame)
        } else setContentView(root)
        root.requestApplyInsets()
    }

    override fun onResume() {
        super.onResume()
        glassBg?.start()
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    override fun onPause() {
        glassBg?.stop()
        handler.removeCallbacks(tick)
        super.onPause()
    }
}
