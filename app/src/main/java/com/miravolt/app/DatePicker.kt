package com.miravolt.app

import android.app.AlertDialog
import android.content.Context
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Original rounded, theme-aware date picker in MiraVolt style.
 * Replaces the raw platform DatePickerDialog, which showed a square
 * white box that ignored Light/Dark/AMOLED (Chowkidar v0.3.5).
 * Day / month / year steppers, 48dp targets, accent text checked
 * >= 4.5:1 on the card via Logic.accentTextOn. No third-party code.
 */
object DatePicker {

    fun show(
        ctx: Context, pal: Palette, title: String, initialMs: Long,
        showClear: Boolean,
        onPick: (ms: Long) -> Unit,
        onClear: () -> Unit = {}
    ) {
        val today = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        val cal = Calendar.getInstance().apply {
            timeInMillis = if (initialMs > 0) initialMs else today.timeInMillis
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            if (after(today)) timeInMillis = today.timeInMillis
        }
        val minYear = 2000
        val accentText = Logic.accentTextOn(pal.accent, pal.card, pal.text)

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            // Sheet surface comes from Ui.styleDialog (shared).
            val p = ctx.dp(20); setPadding(p, p, p, p)
        }
        root.addView(Ui.text(ctx, title, 18f, pal.text, bold = true))
        root.addView(Ui.spacer(ctx, 8))
        val big = Ui.text(ctx, "", 26f, accentText, bold = true,
            gravity = Gravity.CENTER)
        root.addView(big)
        root.addView(Ui.spacer(ctx, 12))

        fun stepButton(label: String, desc: String) = Button(ctx).apply {
            text = label; textSize = 20f; isAllCaps = false
            stateListAnimator = null
            typeface = Fonts.body(ctx, true)
            minHeight = ctx.dp(48); minWidth = ctx.dp(56)
            setTextColor(pal.text)
            background = Ui.pillBg(ctx, pal.cardAlt)
            contentDescription = desc
        }

        val valueViews = mutableMapOf<String, TextView>()
        fun stepperRow(
            label: String, key: String, onStep: (Int) -> Unit
        ): LinearLayout {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                    bottomMargin = ctx.dp(8)
                }
            }
            row.addView(Ui.text(ctx, label, 15f, pal.muted).apply {
                layoutParams = LinearLayout.LayoutParams(ctx.dp(64), -2)
            })
            val minus = stepButton("−", "Decrease $label")
            val value = Ui.text(ctx, "", 18f, pal.text, bold = true,
                gravity = Gravity.CENTER).apply {
                background = Ui.rounded(pal.cardAlt, 16f, ctx)
                minHeight = ctx.dp(48)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ctx.dp(48), 1f)
                    .apply {
                        leftMargin = ctx.dp(8); rightMargin = ctx.dp(8)
                    }
            }
            val plus = stepButton("+", "Increase $label")
            minus.setOnClickListener { onStep(-1) }
            plus.setOnClickListener { onStep(1) }
            valueViews[key] = value
            row.addView(minus); row.addView(value); row.addView(plus)
            return row
        }

        fun clamp() {
            if (cal.get(Calendar.YEAR) < minYear) {
                cal.set(minYear, Calendar.JANUARY, 1)
            }
            if (cal.after(today)) cal.timeInMillis = today.timeInMillis
        }
        fun refresh() {
            clamp()
            big.text = SimpleDateFormat("EEE, d MMM yyyy", Locale.US)
                .format(cal.time)
            valueViews["day"]?.text = cal.get(Calendar.DAY_OF_MONTH).toString()
            valueViews["month"]?.text = SimpleDateFormat("MMM", Locale.US)
                .format(cal.time)
            valueViews["year"]?.text = cal.get(Calendar.YEAR).toString()
        }
        root.addView(stepperRow("Day", "day") { d ->
            cal.add(Calendar.DAY_OF_MONTH, d); refresh()
        })
        root.addView(stepperRow("Month", "month") { d ->
            cal.add(Calendar.MONTH, d); refresh()
        })
        root.addView(stepperRow("Year", "year") { d ->
            cal.add(Calendar.YEAR, d); refresh()
        })
        refresh()

        val builder = AlertDialog.Builder(ctx)
            .setView(root)
            .setPositiveButton("OK") { _, _ -> onPick(cal.timeInMillis) }
            .setNegativeButton("Cancel", null)
        if (showClear) builder.setNeutralButton("Clear") { _, _ -> onClear() }
        val dialog = builder.create()
        dialog.setOnShowListener { Ui.styleDialog(dialog, pal) }
        dialog.show()
    }
}
