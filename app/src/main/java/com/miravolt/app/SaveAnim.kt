package com.miravolt.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout

/**
 * Shared save animation (v0.4.39), one component everywhere:
 * sheet option select -> accent border + button text changes,
 * Save pill shrinks to a circle with progress, green tick on
 * real success only, red X on error, red (never green) for
 * destructive work, then a pill toast ("saved • View").
 * Motion OFF or system animator scale 0 = instant, no stuck
 * half-state. Busy buttons ignore taps (double-tap safe).
 */
fun animatorScaleOf(ctx: Context): Float = try {
    Settings.Global.getFloat(
        ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f
    )
} catch (_: Exception) { 1f }

class MorphSaveButton(
    ctx: Context,
    private val pal: Palette,
    label: String,
    var destructive: Boolean = false,
    private val subtle: Boolean = false
) : View(ctx) {

    var label: String = label
        set(value) { field = value; if (phase == Logic.SaveAnimPhase.IDLE) {
            contentDescription = value; invalidate()
        } }
    var onTap: (() -> Unit)? = null
    var phase: Logic.SaveAnimPhase = Logic.SaveAnimPhase.IDLE
        private set

    private var morph = 0f          // 0 = full pill, 1 = circle
    private var mark = 0f           // tick / X draw progress
    private var spin = 0f
    private var shakeX = 0f
    private var morphAnimator: ValueAnimator? = null
    private var spinAnimator: ValueAnimator? = null
    private val handler = Handler(Looper.getMainLooper())
    private var holdRunnable: Runnable? = null
    private var generation = 0

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Fonts.body(ctx, true)
        textSize = 15f * ctx.resources.displayMetrics.scaledDensity
    }

    init {
        isClickable = true
        isFocusable = true
        contentDescription = label
        minimumHeight = ctx.dp(52)
        Ui.pressPop(this)
    }

    override fun onMeasure(w: Int, h: Int) {
        val mode = MeasureSpec.getMode(w)
        val size = MeasureSpec.getSize(w)
        val wanted = (textPaint.measureText(label) +
            context.dp(40)).toInt().coerceAtLeast(context.dp(96))
        val width = when {
            mode == MeasureSpec.EXACTLY -> size
            mode == MeasureSpec.AT_MOST && size > 0 ->
                minOf(wanted, size)
            else -> wanted
        }
        setMeasuredDimension(width, context.dp(52))
    }

    override fun performClick(): Boolean {
        super.performClick()
        if (!Logic.saveAnimAcceptsTap(phase)) return true
        onTap?.invoke()
        return true
    }

    /** Enter WORKING (pill shrinks, arc spins). False if busy. */
    fun beginWorking(): Boolean {
        if (!Logic.saveAnimAcceptsTap(phase)) return false
        phase = Logic.SaveAnimPhase.WORKING
        contentDescription = "$label, working"
        animateMorph(1f)
        startSpin()
        return true
    }

    /**
     * Finish with the REAL result. Success tick only when
     * [realSuccess]; destructive success is red, never green.
     * [onDone] runs after the tick/X hold (instant mode: next
     * frame). Error returns the button to idle after the hold
     * so the user can retry; success stays as a tick until
     * [resetToIdle] or the sheet/screen closes.
     */
    fun finish(
        realSuccess: Boolean,
        destructive: Boolean = this.destructive,
        onDone: (() -> Unit)? = null
    ) {
        if (phase == Logic.SaveAnimPhase.IDLE) beginWorking()
        if (phase != Logic.SaveAnimPhase.WORKING) return
        val gen = ++generation
        phase = Logic.saveAnimResultPhase(realSuccess, destructive)
        contentDescription = when (phase) {
            Logic.SaveAnimPhase.SUCCESS -> "$label, saved"
            Logic.SaveAnimPhase.DESTRUCTIVE_DONE -> "$label, done"
            else -> "$label, failed"
        }
        if (pal.vibration) try {
            performHapticFeedback(
                android.view.HapticFeedbackConstants.CONFIRM)
        } catch (_: Exception) { }
        animateMorph(1f)
        animateMark()
        val hold = Logic.saveAnimHoldMs(
            pal.intensity, pal.motion, animatorScaleOf(context))
        holdRunnable?.let { handler.removeCallbacks(it) }
        val r = Runnable {
            if (gen != generation) return@Runnable
            stopSpin()
            if (phase == Logic.SaveAnimPhase.ERROR) {
                phase = Logic.SaveAnimPhase.IDLE
                contentDescription = label
                mark = 0f
                animateMorph(0f)
            }
            onDone?.invoke()
        }
        holdRunnable = r
        if (hold == 0L) handler.post(r) else handler.postDelayed(r, hold)
    }

    /** Validation failed before any work: shake, stay idle,
     *  never show a tick. Instant mode: no shake. */
    fun shakeError() {
        if (phase != Logic.SaveAnimPhase.IDLE) return
        val dur = Logic.saveAnimMorphMs(
            pal.intensity, pal.motion, animatorScaleOf(context))
        if (dur == 0L) return
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 320
            interpolator = LinearInterpolator()
            addUpdateListener {
                val t = it.animatedValue as Float
                shakeX = kotlin.math.sin(t * Math.PI * 4).toFloat() *
                    context.dp(7) * (1f - t)
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) {
                    shakeX = 0f; invalidate()
                }
            })
            start()
        }
    }

    fun resetToIdle() {
        generation++
        holdRunnable?.let { handler.removeCallbacks(it) }
        stopSpin()
        morphAnimator?.cancel()
        phase = Logic.SaveAnimPhase.IDLE
        morph = 0f; mark = 0f; shakeX = 0f
        contentDescription = label
        invalidate()
    }

    private fun animateMorph(target: Float) {
        morphAnimator?.cancel()
        val dur = Logic.saveAnimMorphMs(
            pal.intensity, pal.motion, animatorScaleOf(context))
        if (dur == 0L) { morph = target; invalidate(); return }
        morphAnimator = ValueAnimator.ofFloat(morph, target).apply {
            duration = dur
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener {
                morph = it.animatedValue as Float; invalidate()
            }
            start()
        }
    }

    private fun animateMark() {
        val dur = Logic.saveAnimMorphMs(
            pal.intensity, pal.motion, animatorScaleOf(context))
        if (dur == 0L) { mark = 1f; invalidate(); return }
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = (dur * 0.8).toLong().coerceAtLeast(120)
            startDelay = dur / 3
            interpolator = OvershootInterpolator(1.4f)
            addUpdateListener {
                mark = (it.animatedValue as Float).coerceIn(0f, 1f)
                invalidate()
            }
            start()
        }
    }

    private fun startSpin() {
        stopSpin()
        if (Logic.saveAnimMorphMs(pal.intensity, pal.motion,
                animatorScaleOf(context)) == 0L) return
        spinAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 800
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                spin = it.animatedValue as Float
                if (phase == Logic.SaveAnimPhase.WORKING) invalidate()
            }
            start()
        }
    }

    private fun stopSpin() { spinAnimator?.cancel(); spinAnimator = null }

    override fun onDetachedFromWindow() {
        // Cancel animators so a rotated/closed screen never
        // leaks; the hold callback still fires (callers guard
        // isFinishing) so a real result is never swallowed.
        morphAnimator?.cancel(); stopSpin()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val h = height.toFloat()
        val pillW = width + (h - width) * morph
        val left = (width - pillW) / 2f + shakeX
        val rect = RectF(left, 0f, left + pillW, h)
        val fill = when (phase) {
            Logic.SaveAnimPhase.ERROR,
            Logic.SaveAnimPhase.DESTRUCTIVE_DONE -> pal.danger
            Logic.SaveAnimPhase.SUCCESS -> pal.accent
            else -> when {
                destructive &&
                    phase == Logic.SaveAnimPhase.IDLE -> pal.danger
                subtle && phase == Logic.SaveAnimPhase.IDLE ->
                    pal.cardAlt
                else -> pal.accent
            }
        }
        fillPaint.color = fill
        canvas.drawRoundRect(rect, h / 2f, h / 2f, fillPaint)
        val onFill = when (fill) {
            pal.danger -> Logic.onAccentFor(pal.danger)
            pal.cardAlt -> pal.text
            else -> pal.onAccent
        }
        // Label fades out before the pill gets narrower than it.
        val labelAlpha = (1f - morph * 2.2f).coerceIn(0f, 1f)
        if (labelAlpha > 0f) {
            textPaint.color = onFill
            textPaint.alpha = (labelAlpha * 255).toInt()
            val maxW = pillW - context.dp(32)
            var text = label
            while (text.isNotEmpty() &&
                textPaint.measureText(text) > maxW) {
                text = text.dropLast(1)
            }
            if (text.length < label.length && text.isNotEmpty())
                text = text.dropLast(1) + "…"
            canvas.drawText(
                text, width / 2f + shakeX,
                h / 2f - (textPaint.descent() + textPaint.ascent()) / 2f,
                textPaint
            )
            textPaint.alpha = 255
        }
        val cx = width / 2f + shakeX; val cy = h / 2f
        val r = h / 2f - context.dp(5)
        when (phase) {
            Logic.SaveAnimPhase.WORKING -> if (morph > 0.55f) {
                ringPaint.color = onFill
                ringPaint.strokeWidth = context.dp(3).toFloat()
                ringPaint.alpha = 90
                canvas.drawCircle(cx, cy, r, ringPaint)
                ringPaint.alpha = 255
                canvas.drawArc(
                    RectF(cx - r, cy - r, cx + r, cy + r),
                    spin, 110f, false, ringPaint)
            }
            Logic.SaveAnimPhase.SUCCESS,
            Logic.SaveAnimPhase.DESTRUCTIVE_DONE -> {
                // Green ring only for real non-destructive
                // success; destructive ring is red on red fill
                // with a white tick — visibly different.
                ringPaint.color = if (Logic.saveAnimShowsGreenTick(phase))
                    pal.success else onFill
                ringPaint.strokeWidth = context.dp(3).toFloat()
                ringPaint.alpha = 255
                canvas.drawCircle(cx, cy, r, ringPaint)
                drawTick(canvas, cx, cy, onFill)
            }
            Logic.SaveAnimPhase.ERROR -> {
                ringPaint.color = onFill
                ringPaint.strokeWidth = context.dp(3).toFloat()
                ringPaint.alpha = 255
                canvas.drawCircle(cx, cy, r, ringPaint)
                drawCross(canvas, cx, cy, onFill)
            }
            Logic.SaveAnimPhase.IDLE -> Unit
        }
    }

    private fun drawTick(canvas: Canvas, cx: Float, cy: Float, color: Int) {
        if (mark <= 0f) return
        val s = context.dp(11).toFloat()
        val p1x = cx - s; val p1y = cy + s * 0.1f
        val p2x = cx - s * 0.25f; val p2y = cy + s * 0.75f
        val p3x = cx + s; val p3y = cy - s * 0.7f
        markPaint.color = color
        markPaint.strokeWidth = context.dp(3).toFloat()
        val path = Path()
        path.moveTo(p1x, p1y)
        if (mark < 0.4f) {
            val t = mark / 0.4f
            path.lineTo(p1x + (p2x - p1x) * t, p1y + (p2y - p1y) * t)
        } else {
            path.lineTo(p2x, p2y)
            val t = (mark - 0.4f) / 0.6f
            path.lineTo(p2x + (p3x - p2x) * t, p2y + (p3y - p2y) * t)
        }
        canvas.drawPath(path, markPaint)
    }

    private fun drawCross(canvas: Canvas, cx: Float, cy: Float, color: Int) {
        if (mark <= 0f) return
        val s = context.dp(8).toFloat() * mark
        markPaint.color = color
        markPaint.strokeWidth = context.dp(3).toFloat()
        canvas.drawLine(cx - s, cy - s, cx + s, cy + s, markPaint)
        canvas.drawLine(cx + s, cy - s, cx - s, cy + s, markPaint)
    }
}

enum class PillKind { SUCCESS, ERROR, INFO, DESTRUCTIVE }

/** Pill toast: bottom pill above the dock, icon + message +
 *  optional action ("View"), like the reference video.
 *  Latest wins; never stacks. */
object PillToast {
    private const val TAG = "mv_pill_toast"

    fun show(
        activity: Activity, pal: Palette, message: String,
        kind: PillKind = PillKind.INFO,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null
    ) {
        val decor = activity.window?.decorView as? ViewGroup ?: return
        showIn(decor, pal, message, kind, actionLabel, onAction,
            bottomDp = 104)
    }

    /** Inside a dialog sheet (validation errors stay visible). */
    fun showIn(
        parent: ViewGroup, pal: Palette, message: String,
        kind: PillKind = PillKind.INFO,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null,
        bottomDp: Int = 24
    ) {
        try {
            val ctx = parent.context
            parent.findViewWithTag<View>(TAG)?.let { parent.removeView(it) }
            val iconBase = when (kind) {
                PillKind.SUCCESS -> pal.success
                PillKind.ERROR, PillKind.DESTRUCTIVE -> pal.danger
                PillKind.INFO -> pal.accent
            }
            // Icon sits on its chipTint disc: guarantee the
            // glyph against that exact disc.
            val (iconColor, iconDisc) = Logic.pillIconColors(
                iconBase, pal.card, pal.dark, pal.text)
            val iconText = when (kind) {
                PillKind.SUCCESS -> "✓"
                PillKind.ERROR, PillKind.DESTRUCTIVE -> "✕"
                PillKind.INFO -> "i"
            }
            val pill = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                tag = TAG
                // Glass: real backdrop-blur pill over the
                // content (activity window only; inside a
                // sheet it draws tint over the blurred sheet).
                background = if (pal.glass) Ui.surface(
                    ctx, pal, 999f, baseColor = pal.card
                ) else Ui.rounded(pal.card, 999f, ctx).apply {
                    setStroke(ctx.dp(1), pal.outline)
                }
                elevation = ctx.dp(8).toFloat()
                setPadding(ctx.dp(14), ctx.dp(8), ctx.dp(14), ctx.dp(8))
                minimumHeight = ctx.dp(52)
                contentDescription = message
                isClickable = true
            }
            pill.addView(Ui.text(ctx, iconText, 16f, iconColor,
                bold = true, gravity = Gravity.CENTER).apply {
                background = Ui.rounded(iconDisc, 999f, ctx)
                layoutParams = LinearLayout.LayoutParams(
                    ctx.dp(32), ctx.dp(32))
                gravity = Gravity.CENTER
            })
            pill.addView(Ui.text(ctx, message, 14f, pal.text,
                bold = true).apply {
                maxLines = 2
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    leftMargin = ctx.dp(10)
                    if (actionLabel != null) rightMargin = ctx.dp(6)
                }
            })
            val handler = Handler(Looper.getMainLooper())
            fun dismiss() {
                handler.removeCallbacksAndMessages(null)
                val dur = Logic.pillToastAnimMs(
                    pal.intensity, pal.motion, animatorScaleOf(ctx))
                if (dur == 0L || pill.parent == null) {
                    (pill.parent as? ViewGroup)?.removeView(pill)
                } else {
                    pill.animate().alpha(0f)
                        .translationY(ctx.dp(16).toFloat())
                        .setDuration(dur)
                        .withEndAction {
                            (pill.parent as? ViewGroup)?.removeView(pill)
                        }.start()
                }
            }
            if (actionLabel != null) {
                pill.addView(Ui.text(ctx, actionLabel, 14f,
                    Ui.accentText(pal, pal.card),
                    bold = true, gravity = Gravity.CENTER).apply {
                    minimumHeight = ctx.dp(48)
                    gravity = Gravity.CENTER
                    setPadding(ctx.dp(12), 0, ctx.dp(6), 0)
                    isClickable = true
                    contentDescription = actionLabel
                    setOnClickListener { dismiss(); onAction?.invoke() }
                })
            }
            pill.setOnClickListener { dismiss() }
            val lp = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = ctx.dp(bottomDp)
                leftMargin = ctx.dp(20); rightMargin = ctx.dp(20)
            }
            // Decor may not be a FrameLayout on every OEM; fall
            // back to its own layout params type via addView.
            try {
                parent.addView(pill, lp)
            } catch (_: Exception) {
                parent.addView(pill)
            }
            pill.bringToFront()
            val dur = Logic.pillToastAnimMs(
                pal.intensity, pal.motion, animatorScaleOf(ctx))
            if (dur > 0L) {
                pill.alpha = 0f
                pill.translationY = ctx.dp(24).toFloat()
                pill.animate().alpha(1f).translationY(0f)
                    .setDuration(dur)
                    .setInterpolator(DecelerateInterpolator(1.5f))
                    .start()
            }
            handler.postDelayed({ dismiss() },
                if (kind == PillKind.ERROR) 4200L else 3200L)
        } catch (_: Exception) {
            // A toast must never crash the app.
        }
    }
}

/** Shared Cancel text under a morph save button (48dp). */
fun morphCancelText(
    ctx: Context, pal: Palette, onCancel: () -> Unit
): android.widget.TextView =
    Ui.text(ctx, "Cancel", 16f,
        Ui.accentText(pal, pal.sheet),
        bold = true, gravity = Gravity.CENTER).apply {
        minimumHeight = ctx.dp(48)
        gravity = Gravity.CENTER
        setPadding(ctx.dp(20), ctx.dp(10), ctx.dp(20), ctx.dp(6))
        isClickable = true
        contentDescription = "Cancel"
        background = Ui.rippleCard(
            ctx, android.graphics.Color.TRANSPARENT, 20f)
        setOnClickListener { onCancel() }
    }
