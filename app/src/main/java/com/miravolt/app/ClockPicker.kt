package com.miravolt.app

import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Original circular clock time picker in MiraVolt style (violet accent,
 * theme-aware). Tap or drag on the dial to pick hour, then minute;
 * AM/PM toggle and keyboard input included. No third-party assets/code.
 */
object ClockPicker {

    fun show(
        ctx: Context, pal: Palette, hour24: Int, minute: Int,
        onPick: (hour24: Int, minute: Int) -> Unit
    ) {
        var hour = hour24.coerceIn(0, 23)
        var min = minute.coerceIn(0, 59)
        var minuteMode = false
        var keyboardMode = false

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            // Sheet surface comes from Ui.styleDialog (shared).
            val p = ctx.dp(20); setPadding(p, p, p, p)
        }
        root.addView(Ui.text(ctx, "Wake-up time", 18f, pal.text, bold = true))
        root.addView(Ui.spacer(ctx, 12))

        // Big time display: hour / minute tappable, AM/PM toggle.
        val display = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        fun bigButton(): Button = Button(ctx).apply {
            textSize = 40f; isAllCaps = false; stateListAnimator = null
            typeface = Fonts.body(ctx, true)
            minHeight = ctx.dp(72); minWidth = ctx.dp(84)
            setPadding(ctx.dp(8), 0, ctx.dp(8), 0)
        }
        val hourBtn = bigButton().apply { contentDescription = "Hour" }
        val colon = Ui.text(ctx, ":", 40f, pal.text, bold = true).apply {
            setPadding(ctx.dp(4), 0, ctx.dp(4), 0)
        }
        val minBtn = bigButton().apply { contentDescription = "Minute" }
        val ampmCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.segmentedTrack(ctx, pal)
            val p = ctx.dp(4); setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                leftMargin = ctx.dp(10)
            }
        }
        fun ampmButton(label: String) = Button(ctx).apply {
            text = label; textSize = 15f; isAllCaps = false; stateListAnimator = null
            typeface = Fonts.body(ctx, true)
            minHeight = ctx.dp(48); minWidth = ctx.dp(64)
            contentDescription = label
        }
        val amBtn = ampmButton("AM")
        val pmBtn = ampmButton("PM")
        ampmCol.addView(amBtn); ampmCol.addView(pmBtn)
        display.addView(hourBtn); display.addView(colon)
        display.addView(minBtn); display.addView(ampmCol)
        root.addView(display)
        root.addView(Ui.spacer(ctx, 12))

        val dial = DialView(ctx, pal)
        dial.layoutParams = LinearLayout.LayoutParams(ctx.dp(280), ctx.dp(280)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        }
        root.addView(dial)

        // Step buttons: 48dp targets, TalkBack friendly alternative to dragging.
        val steps = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
        }
        fun stepButton(label: String, desc: String) = Button(ctx).apply {
            text = label; textSize = 20f; isAllCaps = false; stateListAnimator = null
            typeface = Fonts.body(ctx, true)
            minHeight = ctx.dp(52); minWidth = ctx.dp(84)
            setTextColor(pal.text)
            background = Ui.pillBg(ctx, pal.cardAlt)
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                leftMargin = ctx.dp(6); rightMargin = ctx.dp(6)
            }
            contentDescription = desc
        }
        val minusBtn = stepButton("−", "Decrease")
        val plusBtn = stepButton("+", "Increase")
        steps.addView(minusBtn); steps.addView(plusBtn)
        root.addView(Ui.spacer(ctx, 12))
        root.addView(steps)

        // Keyboard input row (hidden until toggled).
        val kbRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            visibility = View.GONE
        }
        fun timeField(desc: String) = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            gravity = Gravity.CENTER; textSize = 24f
            typeface = Fonts.body(ctx, true)
            minHeight = ctx.dp(56); minWidth = ctx.dp(80)
            setTextColor(pal.text); contentDescription = desc
            background = Ui.inputBg(ctx, pal)
            setPadding(ctx.dp(12), ctx.dp(8), ctx.dp(12), ctx.dp(8))
            setSelectAllOnFocus(true)
        }
        val hourField = timeField("Hour, 1 to 12")
        val minField = timeField("Minute, 0 to 59")
        kbRow.addView(hourField)
        kbRow.addView(Ui.text(ctx, " : ", 24f, pal.text, bold = true))
        kbRow.addView(minField)
        root.addView(kbRow)
        // Keyboard hint + error line (shown only in keyboard mode).
        val kbHint = Ui.text(
            ctx, "Hour 1–12, minute 0–59", 13f, pal.muted,
            gravity = Gravity.CENTER
        ).apply { visibility = View.GONE }
        root.addView(kbHint)
        val kbError = Ui.text(
            ctx, "", 14f, 0xFFC62828.toInt(), bold = true,
            gravity = Gravity.CENTER
        ).apply { visibility = View.GONE }
        root.addView(kbError)

        val modeBtn = Button(ctx).apply {
            text = "⌨ Keyboard"; minHeight = ctx.dp(52); isAllCaps = false
            typeface = Fonts.body(ctx, true)
            stateListAnimator = null; textSize = 15f
            setTextColor(pal.onAccent)
            background = Ui.pillBg(ctx, pal.accent)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = ctx.dp(14)
            }
            contentDescription = "Switch to keyboard input"
        }
        root.addView(modeBtn)

        fun hour12() = if (hour % 12 == 0) 12 else hour % 12
        fun refresh() {
            hourBtn.text = hour12().toString()
            minBtn.text = "%02d".format(min)
            val sel = pal.accent; val unsel = pal.cardAlt
            hourBtn.background = Ui.segmentedItem(ctx, pal, !minuteMode)
            hourBtn.setTextColor(if (!minuteMode) pal.onAccent else pal.text)
            minBtn.background = Ui.segmentedItem(ctx, pal, minuteMode)
            minBtn.setTextColor(if (minuteMode) pal.onAccent else pal.text)
            amBtn.background = Ui.segmentedItem(ctx, pal, hour < 12)
            amBtn.setTextColor(if (hour < 12) pal.onAccent else pal.text)
            pmBtn.background = Ui.segmentedItem(ctx, pal, hour >= 12)
            pmBtn.setTextColor(if (hour >= 12) pal.onAccent else pal.text)
            dial.minuteMode = minuteMode
            dial.selected = if (minuteMode) min else hour12()
            dial.contentDescription =
                if (minuteMode) "Minute dial, selected $min. Drag or use plus and minus buttons."
                else "Hour dial, selected ${hour12()}. Drag or use plus and minus buttons."
            dial.invalidate()
            if (keyboardMode) {
                if (!hourField.hasFocus()) hourField.setText(hour12().toString())
                if (!minField.hasFocus()) minField.setText("%02d".format(min))
            }
        }
        fun setHour12(h12: Int) {
            val pm = hour >= 12
            hour = (h12 % 12) + if (pm) 12 else 0
        }
        dial.onPick = { value, finished ->
            if (minuteMode) min = value else setHour12(value)
            refresh()
            if (finished && !minuteMode) { minuteMode = true; refresh() }
        }
        hourBtn.setOnClickListener { minuteMode = false; refresh() }
        minBtn.setOnClickListener { minuteMode = true; refresh() }
        amBtn.setOnClickListener { if (hour >= 12) hour -= 12; refresh() }
        pmBtn.setOnClickListener { if (hour < 12) hour += 12; refresh() }
        minusBtn.setOnClickListener {
            if (minuteMode) min = (min + 59) % 60 else setHour12((hour12() + 10) % 12 + 1)
            refresh()
        }
        plusBtn.setOnClickListener {
            if (minuteMode) min = (min + 1) % 60 else setHour12(hour12() % 12 + 1)
            refresh()
        }
        modeBtn.setOnClickListener {
            keyboardMode = !keyboardMode
            dial.visibility = if (keyboardMode) View.GONE else View.VISIBLE
            steps.visibility = if (keyboardMode) View.GONE else View.VISIBLE
            kbRow.visibility = if (keyboardMode) View.VISIBLE else View.GONE
            kbHint.visibility = if (keyboardMode) View.VISIBLE else View.GONE
            if (!keyboardMode) kbError.visibility = View.GONE
            modeBtn.text = if (keyboardMode) "◔ Clock dial" else "⌨ Keyboard"
            modeBtn.contentDescription =
                if (keyboardMode) "Switch to clock dial" else "Switch to keyboard input"
            refresh()
            if (keyboardMode) hourField.requestFocus()
        }
        refresh()

        // Save animation (v0.4.39): shared morph button;
        // invalid keyboard input shakes it and keeps the
        // picker open — no tick for a time that was not saved.
        lateinit var dialog: AlertDialog
        val saveBtn = MorphSaveButton(ctx, pal, "Save wake-up time")
        saveBtn.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, ctx.dp(52))
            .apply { topMargin = ctx.dp(14) }
        saveBtn.onTap = tap@{
            if (keyboardMode) {
                val h = hourField.text.toString().trim().toIntOrNull()
                val m = minField.text.toString().trim().toIntOrNull()
                if (h == null || h !in 1..12 || m == null || m !in 0..59) {
                    kbError.text = "Enter hour 1\u201312 and minute 0\u201359"
                    kbError.visibility = View.VISIBLE
                    if (h == null || h !in 1..12) {
                        hourField.error = "1\u201312"
                        hourField.requestFocus()
                    } else {
                        minField.error = "0\u201359"
                        minField.requestFocus()
                    }
                    saveBtn.shakeError()
                    dialog.window?.decorView?.let { decor ->
                        PillToast.showIn(
                            decor as android.view.ViewGroup, pal,
                            "Enter hour 1\u201312 and minute 0\u201359",
                            PillKind.ERROR)
                    }
                    return@tap
                }
                setHour12(h); min = m
            }
            if (!saveBtn.beginWorking()) return@tap
            try {
                onPick(hour, min)
                saveBtn.finish(true) { dialog.dismiss() }
            } catch (_: Exception) {
                saveBtn.finish(false)
            }
        }
        root.addView(saveBtn)
        root.addView(morphCancelText(ctx, pal) { dialog.dismiss() })
        dialog = AlertDialog.Builder(ctx).setView(root).create()
        dialog.setOnShowListener { Ui.styleDialog(dialog, pal) }
        dialog.show()
    }

    /** Circular dial: 12 numbers, hand + selected bubble, tap/drag picking. */
    private class DialView(ctx: Context, private val pal: Palette) : View(ctx) {
        var minuteMode: Boolean = false
        var selected: Int = 7
        var onPick: ((value: Int, finished: Boolean) -> Unit)? = null

        private val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = pal.cardAlt }
        private val handPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = pal.accent; strokeWidth = context.dp(3).toFloat(); strokeCap = Paint.Cap.ROUND
        }
        private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = pal.accent }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = pal.text; textAlign = Paint.Align.CENTER
            textSize = context.dp(18).toFloat()
            typeface = Fonts.body(ctx, false)
        }
        private val selTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = pal.onAccent; textAlign = Paint.Align.CENTER
            textSize = context.dp(18).toFloat()
            typeface = Fonts.body(ctx, true)
        }

        init {
            isFocusable = true
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f; val cy = height / 2f
            val radius = minOf(cx, cy) - context.dp(6)
            canvas.drawCircle(cx, cy, radius, circlePaint)
            val ringR = radius - context.dp(28)
            // Hand + selected bubble.
            val selAngle = angleFor(selected)
            val sx = cx + ringR * cos(selAngle); val sy = cy + ringR * sin(selAngle)
            canvas.drawLine(cx, cy, sx, sy, handPaint)
            canvas.drawCircle(cx, cy, context.dp(5).toFloat(), bubblePaint)
            canvas.drawCircle(sx, sy, context.dp(24).toFloat(), bubblePaint)
            // Numbers.
            for (i in 0 until 12) {
                val value = if (minuteMode) i * 5 else if (i == 0) 12 else i
                val a = angleFor(value)
                val x = cx + ringR * cos(a); val y = cy + ringR * sin(a)
                val label = if (minuteMode) "%02d".format(value) else value.toString()
                val paint = if (value == selected) selTextPaint else textPaint
                canvas.drawText(label, x, y - (paint.descent() + paint.ascent()) / 2, paint)
            }
            // Selected value may not be a labelled minute (e.g. 37): draw it in bubble.
            if (minuteMode && selected % 5 != 0) {
                canvas.drawText(
                    "%02d".format(selected), sx,
                    sy - (selTextPaint.descent() + selTextPaint.ascent()) / 2, selTextPaint
                )
            }
        }

        private fun angleFor(value: Int): Float {
            val fraction = if (minuteMode) value / 60f else (value % 12) / 12f
            return (fraction * 2 * Math.PI - Math.PI / 2).toFloat()
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.action) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    pick(event.x, event.y, finished = false); return true
                }
                MotionEvent.ACTION_UP -> {
                    pick(event.x, event.y, finished = true)
                    performClick(); return true
                }
            }
            return super.onTouchEvent(event)
        }

        override fun performClick(): Boolean {
            super.performClick(); return true
        }

        private fun pick(x: Float, y: Float, finished: Boolean) {
            val cx = width / 2f; val cy = height / 2f
            var angle = atan2(y - cy, x - cx) + Math.PI / 2
            if (angle < 0) angle += 2 * Math.PI
            val fraction = angle / (2 * Math.PI)
            val value = if (minuteMode) {
                (fraction * 60).roundToInt() % 60
            } else {
                val h = (fraction * 12).roundToInt() % 12
                if (h == 0) 12 else h
            }
            onPick?.invoke(value, finished)
        }
    }
}
