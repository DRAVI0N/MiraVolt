package com.miravolt.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator
import android.widget.Checkable
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

// MiraHz-exact UI components (v0.4.1), original Kotlin implementation
// measured from MiraHz Fix158 (Dravion's own app/design, his order).
// MiraVolt keeps its violet identity.

private fun animatorScale(ctx: Context): Float = try {
    android.provider.Settings.Global.getFloat(
        ctx.contentResolver,
        android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f
    )
} catch (_: Exception) {
    1f
}

private fun blendColor(a: Int, b: Int, t: Float): Int {
    fun ch(x: Int, y: Int) = (x + (y - x) * t).toInt().coerceIn(0, 255)
    return Color.argb(
        ch(Color.alpha(a), Color.alpha(b)),
        ch(Color.red(a), Color.red(b)),
        ch(Color.green(a), Color.green(b)),
        ch(Color.blue(a), Color.blue(b))
    )
}

/**
 * Jelly/metaball switch, MiraHz exact: track 70x34dp everywhere
 * (Service hero too), thumb 30dp centred in the 34dp track,
 * mid-travel +55% stretch / -22% height squeeze, trailing blob +
 * gooey bridge, Overshoot 2.2, duration by Animation Intensity
 * (Low 320 / Medium 450 / High 550ms, Motion off = instant),
 * landing squash bounce, thumb white when ON / muted when OFF,
 * 2dp rim. OFF track is card-inner + 1dp muted stroke.
 */
class JellySwitch(
    ctx: Context,
    private val pal: Palette
) : View(ctx), Checkable {

    private var checkedState = false
    private var fraction = 0f
    private var squash = 0f // landing squash 0..1 (decays)
    private var animator: ValueAnimator? = null
    var onToggle: ((Boolean) -> Unit)? = null

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * ctx.resources.displayMetrics.density
    }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * ctx.resources.displayMetrics.density
    }

    init {
        isClickable = true
        isFocusable = true
        minimumHeight = ctx.dp(48)
        accessibilityDelegate = object : AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(
                host: View,
                info: android.view.accessibility.AccessibilityNodeInfo
            ) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = "android.widget.Switch"
                info.isCheckable = true
                info.isChecked = checkedState
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    info.stateDescription = if (checkedState) "On" else "Off"
                }
            }
        }
    }

    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension(context.dp(70), context.dp(48))
    }

    override fun isChecked(): Boolean = checkedState

    override fun setChecked(checked: Boolean) {
        if (checkedState == checked && fraction == if (checked) 1f else 0f) return
        checkedState = checked
        animateTo(if (checked) 1f else 0f)
        sendAccessibilityEvent(
            android.view.accessibility.AccessibilityEvent.TYPE_VIEW_CLICKED
        )
    }

    override fun toggle() {
        setChecked(!checkedState)
        if (pal.vibration) {
            try {
                performHapticFeedback(
                    android.view.HapticFeedbackConstants.KEYBOARD_TAP
                )
            } catch (_: Exception) { }
        }
        onToggle?.invoke(checkedState)
    }

    override fun performClick(): Boolean {
        super.performClick()
        toggle()
        return true
    }

    fun setCheckedSilently(checked: Boolean) {
        checkedState = checked
        animator?.cancel()
        fraction = if (checked) 1f else 0f
        squash = 0f
        invalidate()
    }

    private fun animateTo(target: Float) {
        animator?.cancel()
        val dur = Logic.switchDurationMs(pal.intensity, pal.motion)
        if (dur == 0L || animatorScale(context) == 0f) {
            fraction = target; squash = 0f; invalidate(); return
        }
        val from = fraction
        animator = ValueAnimator.ofFloat(from, target).apply {
            duration = dur
            interpolator = OvershootInterpolator(2.2f)
            addUpdateListener {
                fraction = it.animatedValue as Float
                // Landing squash: grows as the thumb nears the end,
                // bounces with the overshoot past the target.
                val overshoot = kotlin.math.abs(fraction - target)
                squash = (overshoot * 2.2f).coerceIn(0f, 1f) *
                    if (it.animatedFraction > 0.55f) 1f else 0f
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    fraction = target; squash = 0f; invalidate()
                }
            })
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        fraction = if (checkedState) 1f else 0f
        squash = 0f
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val d = resources.displayMetrics.density
        val trackH = 34f * d
        val top = (height - trackH) / 2f
        val rect = RectF(0f, top, width.toFloat(), top + trackH)
        // OFF: card-inner fill; ON: accent. 1dp muted stroke both themes
        // (fades out as it turns on so ON reads solid accent).
        trackPaint.color = blendColor(pal.cardAlt, pal.accent, fraction.coerceIn(0f, 1f))
        canvas.drawRoundRect(rect, trackH / 2, trackH / 2, trackPaint)
        strokePaint.color = Logic.withAlpha(
            pal.muted, (255 * (1f - fraction.coerceIn(0f, 1f))).toInt().coerceAtLeast(0)
        )
        val insetStroke = strokePaint.strokeWidth / 2
        canvas.drawRoundRect(
            RectF(insetStroke, top + insetStroke,
                width - insetStroke, top + trackH - insetStroke),
            trackH / 2, trackH / 2, strokePaint
        )
        // Thumb geometry: 30dp thumb centred in 34dp track (2dp
        // inset top/bottom and at both ends), jelly stretch/squeeze.
        val thumbD = 30f * d
        val inset = (trackH - thumbD) / 2
        val travel = width - thumbD - 2 * inset
        val f = fraction
        val cx = inset + thumbD / 2 + travel * f
        val cy = top + trackH / 2
        val stretch = Logic.jellyStretch(f.coerceIn(0f, 1f))
        val squeeze = Logic.jellySqueeze(f.coerceIn(0f, 1f)) *
            (1f - 0.18f * squash)
        val thumbW = thumbD * stretch * (1f + 0.12f * squash)
        val thumbH = thumbD * squeeze
        val thumbColor = blendColor(pal.muted, Logic.switchThumbOn(), f.coerceIn(0f, 1f))
        thumbPaint.color = thumbColor
        // Trailing blob + bridge (gooey metaball): a smaller circle
        // lags behind the thumb, joined by a tapering bridge shape.
        val mid = sin(f.coerceIn(0f, 1f) * Math.PI).toFloat()
        if (mid > 0.03f) {
            val dir = if (checkedState) 1f else -1f
            val lag = thumbD * 0.55f * mid
            val blobCx = cx - dir * lag
            val blobR = thumbD * 0.30f * mid + thumbD * 0.10f
            canvas.drawCircle(blobCx, cy, blobR, thumbPaint)
            val bridge = android.graphics.Path().apply {
                moveTo(blobCx, cy - blobR * 0.8f)
                quadTo(
                    (blobCx + cx) / 2, cy - thumbH * 0.28f,
                    cx, cy - thumbH * 0.42f
                )
                lineTo(cx, cy + thumbH * 0.42f)
                quadTo(
                    (blobCx + cx) / 2, cy + thumbH * 0.28f,
                    blobCx, cy + blobR * 0.8f
                )
                close()
            }
            canvas.drawPath(bridge, thumbPaint)
        }
        val thumbRect = RectF(
            cx - thumbW / 2, cy - thumbH / 2,
            cx + thumbW / 2, cy + thumbH / 2
        )
        canvas.drawRoundRect(thumbRect, thumbH / 2, thumbH / 2, thumbPaint)
        // 2dp rim around the thumb.
        rimPaint.color = Logic.withAlpha(
            blendColor(pal.muted, pal.accent, f.coerceIn(0f, 1f)), 160
        )
        val ri = rimPaint.strokeWidth / 2
        canvas.drawRoundRect(
            RectF(thumbRect.left + ri, thumbRect.top + ri,
                thumbRect.right - ri, thumbRect.bottom - ri),
            thumbH / 2, thumbH / 2, rimPaint
        )
    }
}

/**
 * Inside-Circle slider (MiraHz Option 4): big pill track, white circle
 * thumb inside filling the track's full height, accent fill from the
 * left edge to the thumb centre, inactive track in outline colour,
 * theme-coloured thumb rim, no thumb shadow.
 */
class MiraSlider(ctx: Context, private val pal: Palette) : View(ctx) {
    var value: Float = 1f
        set(v) {
            field = Logic.clamp01(v)
            invalidate()
        }
    var onChange: ((Float) -> Unit)? = null

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * ctx.resources.displayMetrics.density
    }
    private var pressed = false

    init {
        isClickable = true
        minimumHeight = ctx.dp(56)
        contentDescription = "Brightness slider"
    }

    override fun onMeasure(w: Int, h: Int) {
        // MiraHz touch height 56dp, thumb travel inset 18dp each end.
        setMeasuredDimension(MeasureSpec.getSize(w), context.dp(56))
    }

    override fun onDraw(canvas: Canvas) {
        val trackH = context.dp(36).toFloat()
        val top = (height - trackH) / 2f
        val r = trackH / 2
        trackPaint.color = pal.outline
        canvas.drawRoundRect(RectF(0f, top, width.toFloat(), top + trackH), r, r, trackPaint)
        val cx = r + (width - trackH) * value
        fillPaint.color = pal.accent
        if (cx > 0f) {
            canvas.save()
            canvas.clipRect(0f, top, cx, top + trackH)
            canvas.drawRoundRect(RectF(0f, top, width.toFloat(), top + trackH), r, r, fillPaint)
            canvas.restore()
        }
        canvas.drawCircle(cx, top + r, r, thumbPaint)
        // Ring 1dp rim; pressed 2dp accent (MiraHz dr_slider_thumb).
        ringPaint.strokeWidth = (if (pressed) 2f else 1f) *
            resources.displayMetrics.density
        ringPaint.color = if (pressed) pal.accent else pal.outline
        canvas.drawCircle(cx, top + r, r - ringPaint.strokeWidth / 2, ringPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                pressed = true
                val trackH = context.dp(36).toFloat()
                val usable = (width - trackH).coerceAtLeast(1f)
                value = Logic.clamp01((event.x - trackH / 2) / usable)
                onChange?.invoke(value)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pressed = false
                invalidate()
                if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}

/**
 * Vertical colour slider (MiraHz DravionColorSlider): 52dp column,
 * 36dp pill track, white thumb radius 18dp inside the track,
 * gradient fill bottom->top. Used for Sat + Bright side columns.
 */
class VerticalColorSlider(
    ctx: Context, private val pal: Palette, private val label: String
) : View(ctx) {
    var value: Float = 1f
        set(v) { field = Logic.clamp01(v); invalidate() }
    var bottomColor: Int = Color.BLACK
        set(v) { field = v; invalidate() }
    var topColor: Int = Color.WHITE
        set(v) { field = v; invalidate() }
    var onChange: ((Float) -> Unit)? = null
    private var pressed = false
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    init {
        isClickable = true
        contentDescription = label
        minimumWidth = ctx.dp(52)
        minimumHeight = ctx.dp(48)
    }

    override fun onMeasure(w: Int, h: Int) {
        val heightPx = if (MeasureSpec.getMode(h) == MeasureSpec.EXACTLY)
            MeasureSpec.getSize(h) else context.dp(252)
        setMeasuredDimension(context.dp(52), heightPx)
    }

    override fun onDraw(canvas: Canvas) {
        val d = resources.displayMetrics.density
        val trackW = 36f * d
        val left = (width - trackW) / 2f
        val r = trackW / 2f
        trackPaint.shader = android.graphics.LinearGradient(
            0f, height.toFloat(), 0f, 0f,
            bottomColor, topColor, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(
            RectF(left, 0f, left + trackW, height.toFloat()), r, r, trackPaint
        )
        trackPaint.shader = null
        val cy = r + (height - trackW) * (1f - value)
        canvas.drawCircle(width / 2f, cy, r, thumbPaint)
        ringPaint.strokeWidth = (if (pressed) 2f else 1f) * d
        ringPaint.color = if (pressed) pal.accent else pal.outline
        canvas.drawCircle(
            width / 2f, cy, r - ringPaint.strokeWidth / 2, ringPaint
        )
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                pressed = true
                val trackW = context.dp(36).toFloat()
                val usable = (height - trackW).coerceAtLeast(1f)
                value = Logic.clamp01(1f - (event.y - trackW / 2) / usable)
                onChange?.invoke(value)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pressed = false
                invalidate()
                if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}

/**
 * Round colour wheel, MiraHz exact size 252dp (picker dp(252)): hue
 * around the disc, saturation by radius, brightness from the slider
 * below it. Selector ring (14dp radius, white 3dp stroke over a soft
 * shadow ring) follows the finger. No centre dot (MiraHz).
 */
class ColorWheelView(ctx: Context, private val pal: Palette) : View(ctx) {
    var hue: Float = 265f
    var saturation: Float = 0.85f
    var brightness: Float = 0.9f
    var onPick: ((Int) -> Unit)? = null

    private val discPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val selectorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * ctx.resources.displayMetrics.density
        color = Color.WHITE
    }
    private val selectorShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f * ctx.resources.displayMetrics.density
        color = 0x66000000
    }

    init {
        isClickable = true
        contentDescription = "Colour wheel"
    }

    fun pickedColor(): Int = Logic.hsvToArgb(hue, saturation, brightness)

    fun setFromColor(argb: Int) {
        val hsv = FloatArray(3)
        Color.colorToHSV(argb, hsv)
        hue = hsv[0]
        saturation = hsv[1].coerceIn(0f, 1f)
        brightness = hsv[2].coerceIn(0f, 1f)
        invalidate()
    }

    override fun onMeasure(w: Int, h: Int) {
        val size = context.dp(252)
        val avail = MeasureSpec.getSize(w)
        val s = if (avail in 1 until size) avail else size
        setMeasuredDimension(s, s)
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val radius = minOf(width, height) / 2f - context.dp(14)
        val hueColors = IntArray(13) { i ->
            Logic.hsvToArgb(i * 30f, 1f, brightness)
        }
        discPaint.shader = SweepGradient(cx, cy, hueColors, null)
        canvas.drawCircle(cx, cy, radius, discPaint)
        discPaint.shader = RadialGradient(
            cx, cy, radius,
            intArrayOf(Color.WHITE, Color.TRANSPARENT),
            floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, radius, discPaint)
        discPaint.shader = null
        // Rim so the disc edge reads on any sheet colour.
        val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1f * resources.displayMetrics.density
            color = pal.outline
        }
        canvas.drawCircle(cx, cy, radius, rim)
        val ang = Math.toRadians(hue.toDouble())
        val sx = cx + (radius * saturation * cos(ang)).toFloat()
        val sy = cy + (radius * saturation * sin(ang)).toFloat()
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = pickedColor() }
        val ringR = context.dp(14).toFloat()
        canvas.drawCircle(sx, sy, ringR, fill)
        canvas.drawCircle(sx, sy, ringR, selectorShadow)
        canvas.drawCircle(sx, sy, ringR, selectorPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val cx = width / 2f
                val cy = height / 2f
                val radius = minOf(width, height) / 2f - context.dp(14)
                val dx = event.x - cx
                val dy = event.y - cy
                var deg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble()))
                if (deg < 0) deg += 360.0
                hue = deg.toFloat()
                saturation = Logic.clamp01((hypot(dx, dy) / radius).toFloat())
                invalidate()
                onPick?.invoke(pickedColor())
                return true
            }
            MotionEvent.ACTION_UP -> {
                performClick()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}

/**
 * Dock glow + top dash overlay, NEW MiraHz reference values
 * (MainScreen.kt MiraDock, re-read 2026-12-27): NO filled pill
 * inside the dock. A 26x5dp solid accent dash sits centred over
 * the selected tab just above the dock top edge, and a soft
 * tilted elliptical accent glow (alpha 0.34 light / 0.42 dark,
 * stops 0 / 0.55 x0.45 / 1 transparent, radiusX 74dp, tilt -8
 * degrees, scaleY 0.58) is centred on the selected icon and
 * spills OUTSIDE the dock, fading out — no clipPath, no hard cut.
 *
 * Geometry: the shell gives this view negative margins
 * (INSET_X_DP / INSET_Y_DP on every side) around the 88dp dock
 * container (72dp dock at the bottom + 16dp above it for the
 * dash), so the spill has real canvas to fade in. Parents keep
 * clipChildren=false / clipToPadding=false. Dash y=6dp and glow
 * centre y=46dp are in 88dp-container coordinates, exactly like
 * the reference. Dash + glow slide together (centreX animated
 * by the shell); the dash keeps its fixed 26x5dp size.
 */
class DockGlowView(
    ctx: Context,
    private val pal: Palette,
    private val tabCount: Int
) : View(ctx) {
    companion object {
        /** Extra canvas around the 88dp container for the spill. */
        const val INSET_X_DP = 80
        const val INSET_Y_DP = 48
        /** Tab row side padding in the shell (dock padding 7dp). */
        const val TAB_PAD_DP = 7
    }

    /** Animated centre x in px (this view's coords); set by shell. */
    var centreX: Float = -1f
        set(v) { field = v; invalidate() }
    /** Kept for the shell slide; dash size stays fixed (reference). */
    var slideStretch: Float = 0f
        set(v) { field = v; invalidate() }

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Logic.dockSelectedColor(
            pal.accent,
            Logic.accentTextOn(pal.accent, pal.dock, pal.text),
            pal.dark
        )
    }

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /**
     * Centre x of a tab in this view's coordinates: inset + tab
     * padding + equal share of the padded dock width, so the dash
     * sits exactly over the real tab centre.
     */
    fun tabCentre(index: Int): Float {
        if (width == 0) return -1f
        val d = resources.displayMetrics.density
        val dockWidth = width - 2f * INSET_X_DP * d
        val pad = TAB_PAD_DP * d
        return INSET_X_DP * d + pad +
            (dockWidth - 2f * pad) * (index + 0.5f) / tabCount
    }

    override fun onDraw(canvas: Canvas) {
        if (centreX < 0f || width == 0) return
        val d = resources.displayMetrics.density
        val cx = centreX
        // Glow centre: y=46dp in the 88dp container (reference),
        // i.e. 30dp below the dock top edge, on the selected icon.
        val cy = (INSET_Y_DP + 46) * d
        val alphas = Logic.dockGlowAlphas(pal.dark)
        if (alphas[0] > 0) {
            // Reference: radiusX 74dp, stops 0 / 0.55 / 1.
            val radius = Logic.dockGlowRadiusDp() * d
            glowPaint.shader = RadialGradient(
                0f, 0f, radius,
                intArrayOf(
                    Logic.withAlpha(pal.accent, alphas[0]),
                    Logic.withAlpha(pal.accent, alphas[1]),
                    Logic.withAlpha(pal.accent, alphas[2])
                ),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
            )
            canvas.save()
            // NO clip: the glow spills outside the dock and fades.
            canvas.translate(cx, cy)
            canvas.rotate(-8f) // reference tilt
            canvas.scale(1f, 0.58f) // reference ellipse squash
            canvas.drawCircle(0f, 0f, radius, glowPaint)
            canvas.restore()
            glowPaint.shader = null
        }
        // Top dash indicator: 26x5dp, y=6dp in the 88dp container
        // (5dp gap above the dock top edge), fully rounded,
        // centred exactly over the selected tab.
        val dw = 26f * d
        val dh = 5f * d
        val dy = (INSET_Y_DP + 6) * d
        canvas.drawRoundRect(
            RectF(cx - dw / 2, dy, cx + dw / 2, dy + dh),
            dh / 2, dh / 2, dashPaint
        )
    }
}
