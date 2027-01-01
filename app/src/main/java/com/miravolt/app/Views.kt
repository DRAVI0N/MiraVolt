package com.miravolt.app

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.app.AlertDialog
import android.widget.LinearLayout
import android.widget.TextView

data class Palette(
    val bg: Int, val card: Int, val cardAlt: Int, val text: Int,
    val muted: Int, val accent: Int, val onAccent: Int, val dark: Boolean,
    val success: Int, val warn: Int, val danger: Int,
    val glass: Boolean = false,
    // MiraHz parity surfaces: sheet + dock/header may differ from card
    // (AMOLED sheet #050505, dock/header #101010, card #0C0C0C).
    val sheet: Int = card, val dock: Int = card,
    val motion: Boolean = true, val intensity: Int = 1,
    val vibration: Boolean = false, val dynamic: Boolean = false
)

object Theme {
    val accents = listOf(
        "Olive" to 0xFF4A5D23.toInt(),
        "Forest" to 0xFF1B5E20.toInt(),
        "Teal" to 0xFF00695C.toInt(),
        "Indigo" to 0xFF3949AB.toInt(),
        "Plum" to 0xFF6A1B9A.toInt(),
        "Rust" to 0xFFBF360C.toInt(),
        "Amber" to 0xFFF9A825.toInt(),
        "Slate" to 0xFF455A64.toInt(),
        // Index 8: vibrant violet, first-run default (Dravion's choice 2026-12-23).
        // Appended so existing stored accent indices keep their meaning.
        "Violet" to 0xFF7C00E6.toInt()
    )

    fun palette(ctx: Context): Palette {
        Store.ensureDefaultsMigration(ctx)
        val mode = Store.themeMode(ctx)
        val systemDark = (ctx.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val darkTheme = when (mode) {
            "dark", "amoled" -> true
            "light" -> false
            else -> systemDark
        }
        val accentIdx = Store.accentIndex(ctx)
        var accent = if (accentIdx >= accents.size) Store.accentCustom(ctx)
        else accents[accentIdx].second
        // Dynamic colours (MiraHz): Android 12+ system accent wins
        // while on; picking any accent turns it off (MainActivity).
        val dynamic = Store.dynamicColours(ctx)
        if (dynamic && android.os.Build.VERSION.SDK_INT >= 31) {
            try {
                accent = ctx.getColor(
                    if (darkTheme) android.R.color.system_accent1_200
                    else android.R.color.system_accent1_600
                )
            } catch (_: Exception) { }
        }
        val onAccent = Logic.onAccentFor(accent)
        // v0.4.36: surfaces derive from the accent (Logic
        // .surfacesFor) in Light/Dark/AMOLED — no fixed violet
        // tint left when the accent changes.
        val surfMode = when (mode) {
            "dark" -> "dark"
            "amoled" -> "amoled"
            "light" -> "light"
            else -> if (systemDark) "dark" else "light"
        }
        val surf = Logic.surfacesFor(accent, surfMode)
        val base = Palette(
            surf.bg, surf.card, surf.cardAlt, surf.text, surf.muted,
            accent, onAccent, surfMode != "light",
            if (surfMode == "light") 0xFF1B7A43.toInt() else 0xFF5FD08A.toInt(),
            if (surfMode == "light") 0xFFA85400.toInt() else 0xFFFFB74D.toInt(),
            if (surfMode == "light") 0xFFC62828.toInt() else 0xFFFF8A80.toInt(),
            sheet = surf.sheet, dock = surf.dock
        )
        Ui.currentAccent = accent
        val glass = Store.glassOn(ctx)
        return base.copy(
            muted = if (glass) Logic.glassMuted(surf.muted, surf.text)
                else surf.muted,
            glass = glass,
            motion = Store.motionOn(ctx),
            intensity = Store.animationIntensity(ctx),
            vibration = Store.vibrationOn(ctx),
            dynamic = dynamic
        )
    }

}

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

/**
 * MiraSoft Rounded (v0.4.9): the only app font, same files as MiraHz
 * res/font (regular/medium/semibold/bold). Old fonts removed;
 * label/mono places use MiraSoft weights.
 * Loading is crash-safe: any failure falls back to the system font.
 * Central helper so every TextView gets the font, dialogs included.
 */
object Fonts {
    private val cache = java.util.concurrent.ConcurrentHashMap<Int, Typeface>()
    fun get(ctx: Context, resId: Int): Typeface =
        cache.getOrPut(resId) {
            try { ctx.resources.getFont(resId) }
            catch (_: Exception) { Typeface.DEFAULT }
        }
    fun body(ctx: Context, bold: Boolean): Typeface = get(
        ctx, if (bold) R.font.mirasoft_bold else R.font.mirasoft_regular
    )
    fun medium(ctx: Context): Typeface = get(ctx, R.font.mirasoft_medium)
    fun semibold(ctx: Context): Typeface = get(ctx, R.font.mirasoft_semibold)
    /** Label font: MiraSoft by weight (old mono font deleted). */
    fun mono(ctx: Context, bold: Boolean = false): Typeface = get(
        ctx, if (bold) R.font.mirasoft_semibold else R.font.mirasoft_medium
    )
    /** Apply the body font to every TextView under [root] (dialogs). */
    fun applyAll(root: View) {
        if (root is TextView) {
            val wasBold = root.typeface?.isBold == true
            root.typeface = body(root.context, wasBold)
        }
        if (root is android.view.ViewGroup) {
            for (i in 0 until root.childCount) applyAll(root.getChildAt(i))
        }
    }
}

/** Outline/rim colour derived from the palette (MiraHz rim). */
val Palette.outline: Int
    get() = Logic.blendArgb(card, text, if (dark) 0.22 else 0.16)

/**
 * Simple original vector icon drawn in code (24dp viewport, 2dp stroke,
 * round caps) — settings rows show a real icon, never a letter.
 */
class MiraIconView(
    ctx: Context, private val kind: String, private val color: Int,
    sizeDp: Int = 24
) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color; style = Paint.Style.STROKE
        strokeWidth = 2f * ctx.resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color; style = Paint.Style.FILL
    }
    init {
        layoutParams = LinearLayout.LayoutParams(ctx.dp(sizeDp), ctx.dp(sizeDp))
        contentDescription = null
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    override fun onMeasure(w: Int, h: Int) {
        val s = context.dp(24)
        setMeasuredDimension(
            if (MeasureSpec.getMode(w) == MeasureSpec.EXACTLY) MeasureSpec.getSize(w) else s,
            if (MeasureSpec.getMode(h) == MeasureSpec.EXACTLY) MeasureSpec.getSize(h) else s
        )
    }
    override fun onDraw(canvas: Canvas) {
        val u = width / 24f // 1dp unit in px
        fun x(v: Float) = v * u
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
            canvas.drawLine(x(x1), x(y1), x(x2), x(y2), paint)
        fun circle(cx: Float, cy: Float, r: Float, filled: Boolean = false) =
            canvas.drawCircle(x(cx), x(cy), x(r), if (filled) fill else paint)
        fun rect(l: Float, t: Float, r: Float, b: Float, rad: Float = 2f) =
            canvas.drawRoundRect(RectF(x(l), x(t), x(r), x(b)), x(rad), x(rad), paint)
        fun path(vararg pts: Float, close: Boolean = false) {
            val pth = android.graphics.Path()
            pth.moveTo(x(pts[0]), x(pts[1]))
            var i = 2
            while (i < pts.size) { pth.lineTo(x(pts[i]), x(pts[i + 1])); i += 2 }
            if (close) pth.close()
            canvas.drawPath(pth, paint)
        }
        fun bolt(cx: Float = 12f, cy: Float = 12f, s: Float = 1f) {
            val pth = android.graphics.Path().apply {
                moveTo(x(cx + 2.5f * s), x(cy - 7f * s))
                lineTo(x(cx - 3.5f * s), x(cy + 1f * s))
                lineTo(x(cx - 0.5f * s), x(cy + 1f * s))
                lineTo(x(cx - 2.5f * s), x(cy + 7f * s))
                lineTo(x(cx + 3.5f * s), x(cy - 1f * s))
                lineTo(x(cx + 0.5f * s), x(cy - 1f * s))
                close()
            }
            canvas.drawPath(pth, fill)
        }
        fun moon() {
            val pth = android.graphics.Path().apply {
                arcTo(RectF(x(5f), x(4f), x(20f), x(19f)), 110f, 300f)
            }
            canvas.drawPath(pth, paint)
        }
        fun bell() {
            path(6f, 16f, 6f, 10f); path(18f, 16f, 18f, 10f)
            canvas.drawArc(RectF(x(6f), x(4f), x(18f), x(16f)), 180f, 180f, false, paint)
            line(4f, 16f, 20f, 16f); circle(12f, 19.5f, 1.6f, true)
        }
        fun battery(level: Float) {
            rect(3f, 8f, 19f, 16f, 2.5f); line(21.5f, 11f, 21.5f, 13f)
            if (level > 0f) canvas.drawRoundRect(
                RectF(x(5f), x(10f), x(5f + 12f * level), x(14f)),
                x(1f), x(1f), fill
            )
        }
        when (kind) {
            "chevron" -> path(9f, 5f, 16f, 12f, 9f, 19f)
            "theme" -> { circle(12f, 12f, 7f); line(12f, 5f, 12f, 19f)
                canvas.drawArc(RectF(x(5f), x(5f), x(19f), x(19f)), -90f, 180f, true, fill) }
            "accent" -> { circle(12f, 12f, 8f); circle(9f, 9f, 1.6f, true)
                circle(15.5f, 9.5f, 1.6f, true); circle(10f, 15.5f, 1.6f, true) }
            "glass", "layers" -> { path(12f, 4f, 21f, 9f, 12f, 14f, 3f, 9f, close = true)
                path(4f, 13f, 12f, 17.5f, 20f, 13f); path(4f, 17f, 12f, 21.5f, 20f, 17f) }
            "bolt" -> bolt()
            "bell" -> bell()
            "list" -> { line(8f, 6f, 20f, 6f); line(8f, 12f, 20f, 12f)
                line(8f, 18f, 20f, 18f); circle(4.5f, 6f, 1.2f, true)
                circle(4.5f, 12f, 1.2f, true); circle(4.5f, 18f, 1.2f, true) }
            "image" -> { rect(4f, 5f, 20f, 19f, 3f); circle(9f, 10f, 1.8f)
                path(5f, 18f, 10f, 13f, 14f, 17f, 17f, 14f, 20f, 17f) }
            "refresh" -> { canvas.drawArc(RectF(x(5f), x(5f), x(19f), x(19f)), -60f, 280f, false, paint)
                path(18.5f, 3.5f, 19.5f, 8f, 15f, 7.5f) }
            "eye" -> { path(3f, 12f, 7f, 6.5f, 17f, 6.5f, 21f, 12f, 17f, 17.5f, 7f, 17.5f, close = true)
                circle(12f, 12f, 3f) }
            "lock" -> { rect(6f, 11f, 18f, 20f, 2.5f)
                canvas.drawArc(RectF(x(8.5f), x(4.5f), x(15.5f), x(13f)), 180f, 180f, false, paint)
                circle(12f, 15.5f, 1.5f, true) }
            "pin" -> { line(12f, 20f, 12f, 7f); path(6f, 12f, 12f, 6f, 18f, 12f); line(5f, 21f, 19f, 21f) }
            "moon" -> moon()
            "chart" -> { line(5f, 4f, 5f, 19f); line(5f, 19f, 20f, 19f)
                path(7f, 15f, 11f, 10f, 14f, 13f, 19f, 6f) }
            "screen" -> { rect(6f, 3.5f, 18f, 20.5f, 2.5f); line(10.5f, 17.5f, 13.5f, 17.5f) }
            "doc" -> { path(7f, 3.5f, 15f, 3.5f, 18f, 7f, 18f, 20.5f, 7f, 20.5f, close = true)
                line(10f, 11f, 15.5f, 11f); line(10f, 15f, 15.5f, 15f) }
            "battery" -> battery(0.65f)
            "batteryLow" -> battery(0.2f)
            "temp" -> { line(12f, 4f, 12f, 15f); circle(12f, 17.5f, 3.5f)
                circle(12f, 17.5f, 1.4f, true) }
            "volume" -> { path(4f, 10f, 8f, 10f, 14f, 5.5f, 14f, 18.5f, 8f, 14f, 4f, 14f, close = true)
                canvas.drawArc(RectF(x(15f), x(8.5f), x(21f), x(15.5f)), -55f, 110f, false, paint) }
            "calendar" -> { rect(4f, 6f, 20f, 20f, 2.5f); line(4f, 10.5f, 20f, 10.5f)
                line(8.5f, 3.5f, 8.5f, 8f); line(15.5f, 3.5f, 15.5f, 8f) }
            "globe" -> { circle(12f, 12f, 8.5f); line(3.5f, 12f, 20.5f, 12f)
                canvas.drawOval(RectF(x(8f), x(3.5f), x(16f), x(20.5f)), paint) }
            "clock" -> { circle(12f, 12f, 8.5f); path(12f, 7.5f, 12f, 12f, 15.5f, 14f) }
            "power" -> { canvas.drawArc(RectF(x(6f), x(6f), x(18f), x(18f)), -50f, 280f, false, paint)
                line(12f, 3.5f, 12f, 11f) }
            "shield" -> { path(12f, 3.5f, 19f, 6f, 19f, 12f, 12f, 20.5f, 5f, 12f, 5f, 6f, close = true)
                path(9f, 12f, 11.5f, 14.5f, 15.5f, 9.5f) }
            "folder" -> { path(3.5f, 7f, 9f, 7f, 11.5f, 9.5f, 20.5f, 9.5f, 20.5f, 18.5f, 3.5f, 18.5f, close = true) }
            "pulse" -> path(3f, 12f, 8f, 12f, 10.5f, 6f, 14f, 18f, 16.5f, 12f, 21f, 12f)
            "info" -> { circle(12f, 12f, 8.5f); line(12f, 11f, 12f, 16.5f)
                circle(12f, 8f, 1.3f, true) }
            "gear" -> { circle(12f, 12f, 3.2f)
                for (a in 0 until 8) {
                    val rad = Math.toRadians(a * 45.0)
                    line(12f + 5.5f * kotlin.math.cos(rad).toFloat(),
                        12f + 5.5f * kotlin.math.sin(rad).toFloat(),
                        12f + 8f * kotlin.math.cos(rad).toFloat(),
                        12f + 8f * kotlin.math.sin(rad).toFloat())
                } }
            "alert" -> { path(12f, 4f, 21f, 19.5f, 3f, 19.5f, close = true)
                line(12f, 10f, 12f, 14.5f); circle(12f, 17.2f, 1.2f, true) }
            "plug" -> { path(8f, 4f, 8f, 9f); path(16f, 4f, 16f, 9f)
                path(5.5f, 9f, 18.5f, 9f, 18.5f, 13f, 12f, 16f, 5.5f, 13f, close = true)
                line(12f, 16f, 12f, 20.5f) }
            "dual" -> { rect(3f, 7f, 13f, 13f, 2f); rect(11f, 11f, 21f, 17f, 2f) }
            "wrench" -> { canvas.drawArc(RectF(x(5f), x(4f), x(15f), x(14f)), 60f, 270f, false, paint)
                line(13.5f, 13.5f, 20f, 20f) }
            else -> circle(12f, 12f, 4f, true)
        }
    }
}

/** Settings label -> vector icon kind (original paths, MiraIconView). */
fun iconKindFor(label: String): String {
    val l = label.lowercase()
    return when {
        "chevron" in l -> "chevron"
        "theme" in l -> "theme"
        "accent" in l || "colour" in l || "color" in l -> "accent"
        "glass" in l -> "glass"
        "motion" in l -> "pulse"
        "animation" in l -> "refresh"
        "vibration" in l -> "bell"
        "charging screen" in l -> "screen"
        "unplug" in l || "summary" in l -> "doc"
        "rich" in l -> "list"
        "icon type" in l -> "image"
        "refresh rate" in l -> "refresh"
        "appearance" in l -> "eye"
        "lockscreen" in l -> "lock"
        "keep on top" in l -> "pin"
        "screen is off" in l -> "moon"
        "active/idle" in l -> "chart"
        "screen stats" in l -> "screen"
        "awake" in l || "deep sleep" in l -> "moon"
        "notification" in l -> "bell"
        "charge reached" in l -> "bolt"
        "low battery" in l -> "batteryLow"
        "temperature" in l -> "temp"
        "quiet" in l -> "moon"
        "volume" in l -> "volume"
        "alert at" in l -> "alert"
        "reset" in l -> "refresh"
        "design capacity" in l -> "battery"
        "replaced" in l -> "calendar"
        "session" in l -> "layers"
        "dual" in l -> "dual"
        "series" in l -> "dual"
        "language" in l -> "globe"
        "reconfigure" in l || "set up" in l || "setup" in l -> "wrench"
        "inactivity" in l -> "clock"
        "recents" in l -> "layers"
        "boot" in l -> "power"
        "permission" in l -> "shield"
        "data" in l -> "folder"
        "diagnostics" in l -> "pulse"
        "about" in l -> "info"
        "shizuku" in l -> "plug"
        "alerts" in l -> "alert"
        "battery" in l -> "battery"
        "general" in l -> "gear"
        else -> "info"
    }
}

object Ui {
    /** Accent for ripples (M30): set on every Theme.palette() call. */
    @Volatile var currentAccent: Int = 0xFF7C00E6.toInt()

    /** Accent text colour: plain surface normally; in glass
     *  mode guaranteed >= 4.5:1 over gradient + blobs +
     *  glass surface (group titles, card accents, dock). */
    fun accentText(pal: Palette, surface: Int): Int = when {
        !pal.glass -> Logic.accentTextOn(pal.accent, surface, pal.text)
        surface == pal.bg -> Logic.accentTextOnGlass(
            pal.accent, pal.bg, pal.dark, pal.text)
        else -> Logic.accentTextOnGlassSurface(
            pal.accent, surface, pal.bg, pal.dark, pal.text)
    }

    /** Selected dock tab/dash colour. The MiraHz blend toward
     *  raw accent stays in opaque mode; glass uses the
     *  contrast-guaranteed accent text colour unblended. */
    fun dockSelected(pal: Palette): Int =
        if (pal.glass) accentText(pal, pal.dock)
        else Logic.dockSelectedColor(
            pal.accent, accentText(pal, pal.dock), pal.dark)

    /** Dock dash colour: the dash floats above the dock over
     *  the page background, so glass mode guarantees it
     *  against both. Opaque mode = selected colour. */
    fun dockDash(pal: Palette): Int =
        if (pal.glass) Logic.accentTextOnGlassAll(
            pal.accent, pal.bg, pal.dock, pal.dark, pal.text)
        else dockSelected(pal)

    fun rounded(color: Int, radiusDp: Float, ctx: Context): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radiusDp * ctx.resources.displayMetrics.density
        }

    /** Ripple contained inside the rounded shape of the tapped element. */
    fun rippleCard(ctx: Context, color: Int, radiusDp: Float = 20f): RippleDrawable {
        val content = rounded(color, radiusDp, ctx)
        val mask = rounded(Color.WHITE, radiusDp, ctx)
        return RippleDrawable(ColorStateList.valueOf(Logic.rippleColour(currentAccent)), content, mask)
    }


    /** Rounded ripple background for buttons/segmented items (Material pill). */
    fun pillBg(ctx: Context, color: Int, radiusDp: Float = 999f) =
        rippleCard(ctx, color, radiusDp)

    /**
     * Segmented control track (MiraHz): window colour + 1dp rim;
     * selected item is a solid accent pill + rim (segmentedItem).
     */
    fun segmentedTrack(ctx: Context, pal: Palette): GradientDrawable =
        rounded(pal.bg, 999f, ctx).apply {
            setStroke(ctx.dp(1), pal.outline)
        }

    fun segmentedItem(ctx: Context, pal: Palette, selected: Boolean) =
        if (selected) rippleCard(ctx, pal.accent, 999f).also {
            // Rim around the solid accent pill.
            (it.getDrawable(0) as? GradientDrawable)?.setStroke(ctx.dp(1), pal.outline)
        } else rippleCard(ctx, android.graphics.Color.TRANSPARENT, 999f)

    /** Bottom-sheet surface: top corners 28dp, bottom 0.
     *  Glass + real window blur behind it = lower alpha so the
     *  blurred backdrop shows; Glass without blur available =
     *  near-opaque fallback alpha (styleDialog decides). */
    fun sheetBg(
        ctx: Context, pal: Palette, alphaOverride: Int? = null
    ): GradientDrawable {
        val r = 28f * ctx.resources.displayMetrics.density
        return GradientDrawable().apply {
            // AMOLED sheet #050505; Glass keeps the same base
            // colour at sheet alpha, geometry never changes.
            setColor(if (pal.glass) Logic.withAlpha(
                pal.sheet,
                alphaOverride ?: Logic.glassSheetAlpha(pal.dark)
            ) else pal.sheet)
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
    }

    /** Rounded filled input background, theme-aware. */
    fun inputBg(ctx: Context, pal: Palette) = rounded(pal.cardAlt, 16f, ctx)

    /**
     * Card/header/dock surface. Glass style (v0.4.40): REAL
     * backdrop blur slice (GlassBlur.kt captures + blurs what
     * is behind the surface) under a saturated translucent
     * tint with edge shine; otherwise the classic solid card.
     * Ripple stays inside the rounded shape.
     */
    fun surface(
        ctx: Context, pal: Palette, radiusDp: Float = 20f,
        clickable: Boolean = false, baseColor: Int = pal.card
    ): android.graphics.drawable.Drawable {
        if (!pal.glass) {
            // MiraHz card separation: Light uses shadow, Dark/AMOLED a
            // subtle stroke (overlapping dark shadows blob together).
            val base = rounded(baseColor, radiusDp, ctx).apply {
                if (pal.dark) setStroke(
                    ctx.dp(1), Logic.blendArgb(baseColor, pal.text, 0.14)
                )
            }
            if (!clickable) return base
            val mask = rounded(Color.WHITE, radiusDp, ctx)
            return RippleDrawable(ColorStateList.valueOf(Logic.rippleColour(pal.accent)), base, mask)
        }
        // Liquid glass: saturated translucent fill with a
        // top-light gradient, bright edge shine and an inset
        // highlight line just inside the border.
        val saturated = Logic.glassFillColor(baseColor, pal.accent, pal.dark)
        val alpha = Logic.glassCardAlpha(pal.dark)
        val top = Logic.withAlpha(
            Logic.blendArgb(saturated, 0xFFFFFFFF.toInt(),
                if (pal.dark) 0.04 else 0.35), alpha)
        val bottom = Logic.withAlpha(saturated, alpha)
        val density = ctx.resources.displayMetrics.density
        val body = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(top, bottom)).apply {
            cornerRadius = radiusDp * density
            setStroke(ctx.dp(1), Logic.withAlpha(
                0xFFFFFFFF.toInt(), Logic.glassEdgeAlpha(pal.dark)))
        }
        val inset = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            cornerRadius = (radiusDp - 1f).coerceAtLeast(0f) * density
            setStroke(ctx.dp(1), Logic.withAlpha(
                0xFFFFFFFF.toInt(),
                Logic.glassHighlightAlpha(pal.dark)))
        }
        val tint = LayerDrawable(arrayOf(body, inset)).apply {
            setLayerInset(1, ctx.dp(1), ctx.dp(1), ctx.dp(1), ctx.dp(1))
        }
        // Blurred backdrop slice under the tint (v0.4.40).
        val glass = GlassSurfaceDrawable(tint, radiusDp * density)
        if (!clickable) return glass
        val mask = rounded(Color.WHITE, radiusDp, ctx)
        return RippleDrawable(ColorStateList.valueOf(Logic.rippleColour(pal.accent)), glass, mask)
    }

    /** Dock surface: opaque normally; liquid glass (edge
     *  shine + inset highlight) only with the Glass trial on. */
    fun dockSurface(
        ctx: Context, pal: Palette
    ): android.graphics.drawable.Drawable =
        if (pal.glass) surface(ctx, pal, 36f, baseColor = pal.dock)
        else rounded(pal.dock, 36f, ctx).apply {
            if (pal.dark) setStroke(
                ctx.dp(1), Logic.blendArgb(pal.dock, pal.text, 0.14)
            )
        }

    /** Accent-tinted gradient page background for glass style. */
    fun glassBackground(ctx: Context, pal: Palette): GradientDrawable =
        GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(
                Logic.glassGradientTop(pal.bg, pal.accent, pal.dark), pal.bg
            )
        )

    /**
     * Shared bottom-sheet dialog style (MiraHz): sheet pinned to the
     * bottom, top corners 28dp, bottom 0, opaque, light dim, Space
     * Grotesk everywhere, accent pill primary button. Every pick()/
     * confirm/ClockPicker/DatePicker dialog uses this one style.
     */
    fun styleDialog(dialog: AlertDialog, pal: Palette) {
        val ctx = dialog.context
        dialog.window?.apply {
            // Glass sheets (v0.4.40): REAL system cross-window
            // backdrop blur behind the sheet window (API 31+),
            // the same mechanism as lockscreen cards. When the
            // device has cross-window blur disabled (battery
            // saver / OEM setting) or API <31, the sheet falls
            // back to near-opaque alpha so text stays readable
            // — honestly no blur there, never fake tint blur.
            val blurOk = pal.glass &&
                android.os.Build.VERSION.SDK_INT >= 31 && try {
                    val wm = ctx.getSystemService(
                        android.view.WindowManager::class.java)
                    wm?.isCrossWindowBlurEnabled == true
                } catch (_: Exception) { false }
            setBackgroundDrawable(sheetBg(
                ctx, pal,
                alphaOverride = if (pal.glass && !blurOk)
                    Logic.glassSheetFallbackAlpha() else null
            ))
            setGravity(Gravity.BOTTOM)
            setLayout(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setDimAmount(0.45f) // MiraHz sheet dim
            setSoftInputMode(
                android.view.WindowManager.LayoutParams
                    .SOFT_INPUT_ADJUST_RESIZE
            )
            decorView.setPadding(0, 0, 0, 0)
            // Slide-up entrance, MiraHz sheet motion (Motion gated).
            try {
                attributes = attributes.apply {
                    windowAnimations = if (pal.motion)
                        R.style.SheetAnimation else 0
                    if (blurOk) {
                        flags = flags or
                            android.view.WindowManager.LayoutParams
                                .FLAG_BLUR_BEHIND or
                            android.view.WindowManager.LayoutParams
                                .FLAG_DIM_BEHIND
                        blurBehindRadius =
                            ctx.dp(Logic.glassSheetBlurRadiusDp())
                    }
                }
            } catch (_: Exception) { }
        }
        // Drag handle 40x4dp centred, marginBottom 14, sheet padding
        // 0/10/8 (MiraHz dr_rate_sheet). Guarded: OEM dialog layouts
        // differ, a missing panel must never crash the sheet.
        try {
            val decor = dialog.window?.decorView as? android.view.ViewGroup
            val panel = decor?.let { findSheetPanel(it) }
            if (panel != null && panel.findViewWithTag<View>("mv_handle") == null) {
                panel.clipChildren = false
                panel.clipToPadding = false
                panel.setPadding(0, ctx.dp(10), 0, ctx.dp(8))
                val handle = View(ctx).apply {
                    tag = "mv_handle"
                    background = rounded(pal.muted, 999f, ctx)
                    layoutParams = LinearLayout.LayoutParams(
                        ctx.dp(40), ctx.dp(4)
                    ).apply {
                        gravity = Gravity.CENTER_HORIZONTAL
                        bottomMargin = ctx.dp(14)
                    }
                    contentDescription = null
                    importantForAccessibility =
                        View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                panel.addView(handle, 0)
            }
        } catch (_: Exception) { }
        fun tint(id: Int, color: Int) {
            (dialog.findViewById<android.widget.TextView>(id))?.setTextColor(color)
        }
        tint(android.R.id.title, pal.text)
        tint(android.R.id.message, pal.muted)
        // Title 20sp bold padding 20 sides; message 16sp (MiraHz).
        dialog.findViewById<android.widget.TextView>(android.R.id.title)?.apply {
            textSize = 20f
            typeface = Fonts.body(context, true)
            setPadding(ctx.dp(20), paddingTop, ctx.dp(20), ctx.dp(4))
        }
        dialog.findViewById<android.widget.TextView>(android.R.id.message)?.apply {
            textSize = 16f
            setTextColor(pal.text)
            setPadding(ctx.dp(20), paddingTop, ctx.dp(20), ctx.dp(4))
        }
        for (which in intArrayOf(
            AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE,
            AlertDialog.BUTTON_NEUTRAL
        )) {
            dialog.getButton(which)?.apply {
                isAllCaps = false; textSize = 16f
                typeface = Fonts.body(context, true)
                if (which == AlertDialog.BUTTON_POSITIVE) {
                    setTextColor(pal.onAccent)
                    background = rippleCard(context, pal.accent, 999f)
                } else {
                    // Cancel: 16sp bold accent text, no filled pill.
                    setTextColor(accentText(pal, pal.sheet))
                    background = rippleCard(
                        context, android.graphics.Color.TRANSPARENT, 999f
                    )
                }
                val p = context.dp(16); setPadding(p, 0, p, 0)
                minimumHeight = context.dp(48)
            }
        }
        dialog.listView?.let { lv ->
            lv.setBackgroundColor(android.graphics.Color.TRANSPARENT)
            // Option rows 56dp, radius 20 inner card, 10dp gap,
            // padding 16, label 16sp (MiraHz dr_rate_option_row).
            lv.divider = rounded(android.graphics.Color.TRANSPARENT, 0f, ctx)
            lv.dividerHeight = ctx.dp(10)
            lv.setPadding(ctx.dp(20), ctx.dp(10), ctx.dp(20), ctx.dp(10))
            lv.clipToPadding = false
            fun tintRows() {
                for (i in 0 until lv.childCount) {
                    (lv.getChildAt(i) as? android.widget.TextView)?.apply {
                        setTextColor(pal.text)
                        textSize = 16f
                        typeface = Fonts.body(context, false)
                        minHeight = context.dp(56)
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(ctx.dp(16), 0, ctx.dp(16), 0)
                        background = rippleCard(context, pal.cardAlt, 20f)
                    }
                }
            }
            tintRows()
            lv.post { tintRows() }
        }
        dialog.window?.decorView?.let { Fonts.applyAll(it) }
        // Re-apply title size after Fonts.applyAll (it keeps sizes,
        // but be explicit so the sheet title stays 20sp bold).
        dialog.findViewById<android.widget.TextView>(android.R.id.title)?.apply {
            textSize = 20f; typeface = Fonts.body(context, true)
        }
    }

    /** First vertical LinearLayout panel inside the dialog decor. */
    private fun findSheetPanel(root: android.view.ViewGroup): LinearLayout? {
        if (root is LinearLayout &&
            root.orientation == LinearLayout.VERTICAL && root.childCount > 0
        ) return root
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i)
            if (child is android.view.ViewGroup) {
                findSheetPanel(child)?.let { return it }
            }
        }
        return null
    }

    fun text(
        ctx: Context, s: String, sizeSp: Float, color: Int,
        bold: Boolean = false, gravity: Int = Gravity.START,
        mono: Boolean = false
    ): TextView = TextView(ctx).apply {
        text = s
        textSize = sizeSp
        setTextColor(color)
        this.gravity = gravity
        typeface = if (mono) Fonts.mono(ctx, bold) else Fonts.body(ctx, bold)
        includeFontPadding = false
    }

    fun card(ctx: Context, pal: Palette, clickable: Boolean = false): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = surface(ctx, pal, 24f, clickable)
            elevation = if (pal.dark) 0f else ctx.dp(3).toFloat()
            val p = ctx.dp(20)
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = ctx.dp(12) }
        }

    fun row(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
    }

    fun spacer(ctx: Context, hDp: Int): View = View(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(1, ctx.dp(hDp))
    }

    /**
     * Card heading (MiraHz: no accent bar, MiraSoft Bold).
     * v0.4.33: title takes remaining width and wraps to 2 lines
     * instead of ellipsizing — "Current session" / "Battery
     * temperature" were cut in half-width Home cards.
     */
    fun cardTitle(ctx: Context, pal: Palette, title: String): LinearLayout {
        val r = row(ctx)
        r.addView(text(ctx, title, 18f, pal.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            maxLines = 2
        })
        return r
    }

    /** Status pill: colour + text label together, never colour alone. */
    fun chip(ctx: Context, pal: Palette, label: String, color: Int): TextView =
        // Chip text must reach 4.5:1 on cardAlt (light semantic colours
        // were 4.19-4.41:1); hue-kept adjustment when needed.
        text(ctx, label, 13f,
            Logic.accentTextOn(color, Logic.chipTint(color, pal.card, pal.dark), pal.text),
            bold = true).apply {
            background = rounded(Logic.chipTint(color, pal.card, pal.dark), 999f, ctx)
            val h = ctx.dp(12); val v = ctx.dp(6)
            setPadding(h, v, h, v)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

    /**
     * Press feel: hold = scale down slightly, release = smooth pop back
     * with a small overshoot. Returns false from the touch listener so
     * ripple, click and scroll keep working; scroll intercept sends
     * ACTION_CANCEL and detach resets scale, so a row can never stick.
     * Skipped when the system animator duration scale is 0 (animations
     * off in developer/accessibility settings).
     */
    fun pressPop(view: View) {
        // Motion option off = no press-pop (MiraHz parity M29).
        if (!Store.motionOn(view.context)) return
        val scale = try {
            android.provider.Settings.Global.getFloat(
                view.context.contentResolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f
            )
        } catch (_: Exception) { 1f }
        if (scale == 0f) return
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN ->
                    v.animate().scaleX(0.97f).scaleY(0.97f)
                        .setDuration(90).setInterpolator(
                            android.view.animation.DecelerateInterpolator()
                        ).start()
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL,
                android.view.MotionEvent.ACTION_OUTSIDE ->
                    v.animate().scaleX(1f).scaleY(1f)
                        .setDuration(220).setInterpolator(
                            android.view.animation.OvershootInterpolator(2.2f)
                        ).start()
            }
            false
        }
        view.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {}
                override fun onViewDetachedFromWindow(v: View) {
                    v.animate().cancel(); v.scaleX = 1f; v.scaleY = 1f
                }
            }
        )
    }

    /**
     * Pale accent icon circle for settings rows (MiraHz): 52dp disc,
     * real 24dp vector icon in accent tint (never a letter), 12dp gap.
     */
    fun iconCircle(
        ctx: Context, pal: Palette, label: String, sizeDp: Int = 52
    ): View {
        val discColor = Logic.blendArgb(
            pal.card, pal.accent, if (pal.dark) 0.30 else 0.16
        )
        val frame = android.widget.FrameLayout(ctx).apply {
            background = rounded(discColor, 999f, ctx)
            layoutParams = LinearLayout.LayoutParams(
                ctx.dp(sizeDp), ctx.dp(sizeDp)
            )
        }
        frame.addView(MiraIconView(
            ctx, iconKindFor(label),
            Logic.accentTextOn(pal.accent, discColor, pal.text)
        ).apply {
            layoutParams = android.widget.FrameLayout.LayoutParams(
                ctx.dp(24), ctx.dp(24), Gravity.CENTER
            )
        })
        return frame
    }

    /** 22dp vector chevron for choice/category rows. */
    fun chevron(ctx: Context, pal: Palette): View =
        MiraIconView(ctx, "chevron", pal.muted, 22).apply {
            layoutParams = LinearLayout.LayoutParams(ctx.dp(22), ctx.dp(22)).apply {
                leftMargin = ctx.dp(8)
            }
        }

    /**
     * Group label (MiraHz): MiraSoft Semibold 11sp, all caps,
     * letterSpacing 0.08, margins top 24 / bottom 10 / start 4.
     */
    fun groupTitle(ctx: Context, pal: Palette, title: String): TextView =
        text(ctx, title.uppercase(), 11f,
            accentText(pal, pal.bg),
            bold = true, mono = true)
            .apply {
                letterSpacing = 0.08f
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = ctx.dp(24)
                    bottomMargin = ctx.dp(10)
                    leftMargin = ctx.dp(4)
                }
            }

    fun labelValue(ctx: Context, pal: Palette, label: String, value: String): LinearLayout {
        val r = row(ctx)
        r.minimumHeight = ctx.dp(40)
        val l = text(ctx, label, 14f, pal.muted)
        l.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        l.maxLines = 2
        l.ellipsize = android.text.TextUtils.TruncateAt.END
        val v = text(ctx, value, 15f, pal.text, bold = true, gravity = Gravity.END)
        v.maxLines = 2
        v.ellipsize = android.text.TextUtils.TruncateAt.END
        r.addView(l); r.addView(v)
        return r
    }

    /**
     * Label above, value below (v0.4.33 half-width Home cards):
     * long values like "6.7%/h • 2h 47m • 18.8% (1336 mAh)"
     * wrap in full instead of squeezing/ellipsizing the label.
     * Returns the column; value view is child index 1.
     */
    fun stackedLabelValue(
        ctx: Context, pal: Palette, label: String, value: String
    ): LinearLayout {
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = ctx.dp(8) }
        }
        col.addView(text(ctx, label, 13f, pal.muted))
        col.addView(text(ctx, value, 15f, pal.text, bold = true))
        return col
    }
}

/** Big battery ring with percentage and state in the centre. */
/**
 * Premium animated glass background (v0.4.39, Glass trial ON
 * only): large soft accent blobs drift on slow 14-18s sine
 * paths over the theme gradient. Radial-gradient falloff is
 * the native blur/saturate look. Motion OFF or animator
 * scale 0 = one static frame. Animation stops when detached,
 * hidden, or the window is not visible (screen off /
 * background = no battery drain), throttled to ~30fps.
 */
class AnimatedGlassBackground(
    ctx: Context, private val pal: Palette
) : View(ctx) {
    /** Called when a new blob frame is drawn, so the backdrop
     *  blur engine can re-capture lazily (v0.4.40). */
    var onFrame: (() -> Unit)? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val matrix = android.graphics.Matrix()
    private var running = false
    private var accumulatedMs: Long
        get() = sharedAccumulatedMs
        set(value) { sharedAccumulatedMs = value }
    private var cachedW = 0f
    private var cachedH = 0f
    private var baseShader: android.graphics.LinearGradient? = null
    private val blobShaders =
        arrayOfNulls<android.graphics.RadialGradient>(
            Logic.GLASS_BLOB_COUNT)
    private var startedAt = 0L
    private var lastFrameAt = 0L
    private val choreographer = android.view.Choreographer.getInstance()
    private val frameCallback = object :
        android.view.Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastFrameAt >= 33L) {
                lastFrameAt = now
                invalidate()
                onFrame?.invoke()
            }
            choreographer.postFrameCallback(this)
        }
    }

    private fun motionAllowed(): Boolean =
        pal.motion && animatorScaleOf(context) != 0f

    fun start() {
        if (running || !motionAllowed()) return
        running = true
        startedAt = android.os.SystemClock.uptimeMillis()
        choreographer.postFrameCallback(frameCallback)
    }

    fun stop() {
        if (!running) return
        running = false
        accumulatedMs +=
            android.os.SystemClock.uptimeMillis() - startedAt
        choreographer.removeFrameCallback(frameCallback)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (visibility == VISIBLE) start()
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(
        changedView: View, visibility: Int
    ) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) start() else stop()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) start() else stop()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        // Theme gradient base (cached per size).
        if (baseShader == null || cachedW != w || cachedH != h) {
            cachedW = w; cachedH = h
            baseShader = android.graphics.LinearGradient(
                0f, 0f, 0f, h,
                Logic.glassGradientTop(pal.bg, pal.accent, pal.dark),
                pal.bg, android.graphics.Shader.TileMode.CLAMP)
            blobShaders.fill(null)
        }
        paint.shader = baseShader
        paint.alpha = 255
        canvas.drawRect(0f, 0f, w, h, paint)
        val elapsed = accumulatedMs + if (running)
            android.os.SystemClock.uptimeMillis() - startedAt
            else 0L
        val minSide = minOf(w, h)
        for (i in 0 until Logic.GLASS_BLOB_COUNT) {
            val (fx, fy) = Logic.glassBlobCenter(i, elapsed)
            val cx = fx * w; val cy = fy * h
            val radius = Logic.glassBlobRadiusFraction(i) * minSide
            val colour = Logic.glassBlobColor(pal.accent, i, pal.dark)
            val peak = Logic.glassBlobAlpha(pal.dark)
            val shader = blobShaders[i] ?: android.graphics
                .RadialGradient(
                    0f, 0f, radius,
                    intArrayOf(
                        Logic.withAlpha(colour, peak),
                        Logic.withAlpha(colour, peak / 2),
                        Logic.withAlpha(colour, 0)
                    ),
                    floatArrayOf(0f, 0.55f, 1f),
                    android.graphics.Shader.TileMode.CLAMP
                ).also { blobShaders[i] = it }
            matrix.setTranslate(cx, cy)
            shader.setLocalMatrix(matrix)
            paint.shader = shader
            canvas.drawCircle(cx, cy, radius, paint)
        }
        paint.shader = null
    }

    companion object {
        // Shared across screen rebuilds: blobs keep drifting
        // from where they were, never jump on navigation.
        @Volatile private var sharedAccumulatedMs = 0L
    }
}

class RingView(ctx: Context, private val pal: Palette) : View(ctx) {
    var level: Int = 0
    var centerTop: String = ""
    var centerBottom: String = ""

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    private val bigText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER; typeface = Fonts.body(ctx, true)
    }
    private val smallText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER; typeface = Fonts.body(ctx, false)
    }

    override fun onMeasure(w: Int, h: Int) {
        val size = context.dp(220)
        setMeasuredDimension(size, size)
    }

    override fun onDraw(canvas: Canvas) {
        val stroke = context.dp(16).toFloat()
        val inset = stroke / 2 + context.dp(4)
        val rect = RectF(inset, inset, width - inset, height - inset)
        track.color = pal.cardAlt; track.strokeWidth = stroke
        arc.color = when {
            level <= 15 -> pal.danger
            level <= 30 -> pal.warn
            else -> pal.accent
        }
        arc.strokeWidth = stroke
        canvas.drawArc(rect, -90f, 360f, false, track)
        canvas.drawArc(rect, -90f, 360f * level / 100f, false, arc)
        bigText.color = pal.text
        bigText.textSize = context.dp(52).toFloat()
        canvas.drawText("$level%", width / 2f, height / 2f + context.dp(8), bigText)
        smallText.color = pal.muted
        smallText.textSize = context.dp(15).toFloat()
        canvas.drawText(centerTop, width / 2f, height / 2f + context.dp(34), smallText)
        if (centerBottom.isNotEmpty()) {
            // Drawn bolt (no emoji/glyph icons): small filled lightning path.
            val cx = width / 2f; val cy = height / 2f - context.dp(46)
            val u = context.dp(1).toFloat()
            val bolt = android.graphics.Path().apply {
                moveTo(cx + 3 * u, cy - 10 * u)
                lineTo(cx - 5 * u, cy + 2 * u)
                lineTo(cx - 0.5f * u, cy + 2 * u)
                lineTo(cx - 3 * u, cy + 10 * u)
                lineTo(cx + 5 * u, cy - 2 * u)
                lineTo(cx + 0.5f * u, cy - 2 * u)
                close()
            }
            val boltPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = pal.accent; style = Paint.Style.FILL
            }
            canvas.drawPath(bolt, boltPaint)
        }
    }
}

/** 24h chart: level line with charging segments in accent, or temperature line. */
class ChartView(
    ctx: Context,
    private val pal: Palette,
    private val samples: List<Logic.Sample>,
    private val temperature: Boolean,
    private val power: Boolean = false
) : View(ctx) {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3f; strokeCap = Paint.Cap.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val axis = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11f * resources.displayMetrics.density
        typeface = Fonts.mono(ctx, false)
    }
    private val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1f }

    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension(MeasureSpec.getSize(w), context.dp(170))
    }

    override fun onDraw(canvas: Canvas) {
        val now = System.currentTimeMillis()
        val start = now - 24 * 3600 * 1000L
        val pts = samples.filter { it.t >= start && (!power || it.watts > 0f) }
            .sortedBy { it.t }
        axis.color = pal.muted
        grid.color = pal.cardAlt
        if (pts.size < 2) {
            canvas.drawText(
                if (power) "No power readings yet — they appear while charging or in use"
                else "Not enough data yet — check back after some use",
                context.dp(8).toFloat(), height / 2f, axis
            )
            return
        }
        val padL = context.dp(34).toFloat()
        val padR = context.dp(8).toFloat()
        val padT = context.dp(10).toFloat()
        val padB = context.dp(22).toFloat()
        val w = width - padL - padR
        val h = height - padT - padB
        val minV: Float; val maxV: Float
        if (power) {
            minV = 0f
            maxV = maxOf(10f, pts.maxOf { it.watts } * 1.2f)
        } else if (temperature) {
            minV = minOf(15f, pts.minOf { it.tempC } - 2)
            maxV = maxOf(45f, pts.maxOf { it.tempC } + 2)
        } else {
            minV = 0f; maxV = 100f
        }
        fun x(t: Long) = padL + w * (t - start).toFloat() / (24 * 3600 * 1000f)
        fun y(v: Float) = padT + h * (1f - (v - minV) / (maxV - minV))
        fun value(s: Logic.Sample) = when {
            power -> s.watts
            temperature -> s.tempC
            else -> s.level.toFloat()
        }

        for (i in 0..4) {
            val v = minV + (maxV - minV) * i / 4
            val yy = y(v)
            canvas.drawLine(padL, yy, width - padR, yy, grid)
            canvas.drawText(
                when {
                    power -> "${v.toInt()}W"
                    temperature -> "${v.toInt()}°"
                    else -> "${v.toInt()}"
                },
                context.dp(4).toFloat(), yy + axis.textSize / 3, axis
            )
        }
        // Hour labels every 6h.
        val fmt = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
        for (i in 0..4) {
            val t = start + i * 6 * 3600 * 1000L
            canvas.drawText(fmt.format(java.util.Date(t)), x(t) - context.dp(14), height - context.dp(4).toFloat(), axis)
        }
        // Hot threshold line on the temperature chart.
        if (temperature && 40f in minV..maxV) {
            val hotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = pal.danger; strokeWidth = 2f
                pathEffect = android.graphics.DashPathEffect(floatArrayOf(8f, 6f), 0f)
            }
            canvas.drawLine(padL, y(40f), width - padR, y(40f), hotPaint)
            val hotLabel = Paint(axis).apply { color = pal.danger }
            canvas.drawText("Hot 40°", width - padR - context.dp(44), y(40f) - 4f, hotLabel)
        }
        // Charging segment shading (level and power charts).
        if (!temperature) {
            fill.color = (pal.accent and 0x00FFFFFF) or 0x22000000
            var segStart: Long? = null
            for (s in pts) {
                if (s.charging && segStart == null) segStart = s.t
                if (!s.charging && segStart != null) {
                    canvas.drawRect(x(segStart), padT, x(s.t), padT + h, fill)
                    segStart = null
                }
            }
            if (segStart != null) canvas.drawRect(x(segStart), padT, x(pts.last().t), padT + h, fill)
        }
        line.color = if (temperature) pal.warn else pal.accent
        val path = android.graphics.Path()
        pts.forEachIndexed { i, s ->
            if (i == 0) path.moveTo(x(s.t), y(value(s))) else path.lineTo(x(s.t), y(value(s)))
        }
        canvas.drawPath(path, line)
        // Last point dot.
        fill.color = line.color
        canvas.drawCircle(x(pts.last().t), y(value(pts.last())), context.dp(4).toFloat(), fill)
    }
}

/** Thin bar showing a battery % range (from..to) for timeline cards. */
class RangeBarView(
    ctx: Context, private val pal: Palette,
    private val fromPct: Int, private val toPct: Int, private val barColor: Int,
    // Track colour: cardAlt on cards; Screen Time tiles are cardAlt
    // themselves, so they pass pal.card or the track would vanish.
    trackColor: Int = pal.cardAlt
) : View(ctx) {
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = trackColor }
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = barColor }
    override fun onMeasure(w: Int, h: Int) =
        setMeasuredDimension(MeasureSpec.getSize(w), context.dp(8))
    override fun onDraw(canvas: Canvas) {
        val r = height / 2f
        canvas.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), r, r, track)
        val lo = minOf(fromPct, toPct).coerceIn(0, 100) / 100f
        val hi = maxOf(fromPct, toPct).coerceIn(0, 100) / 100f
        if (hi > lo) canvas.drawRoundRect(
            RectF(width * lo, 0f, width * hi, height.toFloat()), r, r, bar
        )
    }
}

/** Capacity-over-time points with linear trendline; tap shows nearest point. */
class CapacityChartView(
    ctx: Context, private val pal: Palette,
    private val points: List<Pair<Long, Float>>,
    private val designMah: Int,
    private val onTapPoint: (Long, Float) -> Unit
) : View(ctx) {
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = pal.accent }
    private val trend = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = pal.muted; style = Paint.Style.STROKE; strokeWidth = 2f
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(8f, 6f), 0f)
    }
    private val designLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = pal.muted; style = Paint.Style.STROKE; strokeWidth = 1f
    }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = pal.muted; textSize = 11f * resources.displayMetrics.density
        typeface = Fonts.mono(ctx, false)
    }
    init { isClickable = true; contentDescription = "Capacity over time chart" }
    override fun onMeasure(w: Int, h: Int) =
        setMeasuredDimension(MeasureSpec.getSize(w), context.dp(170))

    private fun bounds(): FloatArray {
        val ys = points.map { it.second } + listOf(designMah.toFloat())
        var lo = (ys.minOrNull() ?: 0f) * 0.95f
        var hi = (ys.maxOrNull() ?: 1f) * 1.02f
        if (hi - lo < 100f) { hi += 50f; lo -= 50f }
        return floatArrayOf(lo, hi)
    }
    private fun xy(p: Pair<Long, Float>, lo: Float, hi: Float): Pair<Float, Float> {
        val t0 = points.first().first; val t1 = points.last().first
        val x = if (t1 > t0) context.dp(8) + (width - context.dp(16)) *
            (p.first - t0).toFloat() / (t1 - t0) else width / 2f
        val y = height - context.dp(18) - (height - context.dp(36)) * (p.second - lo) / (hi - lo)
        return x to y
    }
    override fun onDraw(canvas: Canvas) {
        if (points.isEmpty()) {
            canvas.drawText("No capacity data yet", context.dp(8).toFloat(), height / 2f, label)
            return
        }
        val (lo, hi) = bounds()
        if (designMah > 0) {
            val y = xy(points.first().first to designMah.toFloat(), lo, hi).second
            canvas.drawLine(0f, y, width.toFloat(), y, designLine)
            canvas.drawText("Design $designMah mAh", context.dp(8).toFloat(), y - 4f, label)
        }
        Logic.trendLine(points)?.let { (slope, intercept) ->
            val t0 = points.first().first
            fun yAt(t: Long): Float {
                val days = (t - t0) / 86400000.0
                return (intercept + slope * days).toFloat()
            }
            val a = xy(points.first().first to yAt(points.first().first), lo, hi)
            val b = xy(points.last().first to yAt(points.last().first), lo, hi)
            canvas.drawLine(a.first, a.second, b.first, b.second, trend)
        }
        for (p in points) {
            val (x, y) = xy(p, lo, hi)
            canvas.drawCircle(x, y, context.dp(4).toFloat(), dot)
        }
    }
    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        if (event.action == android.view.MotionEvent.ACTION_UP && points.isNotEmpty()) {
            val (lo, hi) = bounds()
            val nearest = points.minByOrNull {
                kotlin.math.abs(xy(it, lo, hi).first - event.x)
            }
            if (nearest != null) onTapPoint(nearest.first, nearest.second)
            performClick()
            return true
        }
        return super.onTouchEvent(event)
    }
    override fun performClick(): Boolean { super.performClick(); return true }
}

/** Small trend line for dashboard cards (power / temperature). */
class SparklineView(
    ctx: Context, private val pal: Palette,
    private val values: List<Float>, private val lineColor: Int
) : View(ctx) {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = lineColor; style = Paint.Style.STROKE
        strokeWidth = 3f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = (lineColor and 0x00FFFFFF) or 0x22000000; style = Paint.Style.FILL
    }
    init { contentDescription = "Trend graph" }
    override fun onMeasure(w: Int, h: Int) =
        setMeasuredDimension(MeasureSpec.getSize(w), context.dp(56))
    override fun onDraw(canvas: Canvas) {
        if (values.size < 2) return
        var lo = values.min(); var hi = values.max()
        if (hi - lo < 0.1f) { hi += 0.05f; lo -= 0.05f }
        val pad = context.dp(4).toFloat()
        fun x(i: Int) = pad + (width - 2 * pad) * i / (values.size - 1)
        fun y(v: Float) = pad + (height - 2 * pad) * (1f - (v - lo) / (hi - lo))
        val path = android.graphics.Path()
        values.forEachIndexed { i, v ->
            if (i == 0) path.moveTo(x(i), y(v)) else path.lineTo(x(i), y(v))
        }
        val area = android.graphics.Path(path).apply {
            lineTo(x(values.size - 1), height - pad)
            lineTo(x(0), height - pad)
            close()
        }
        canvas.drawPath(area, fill)
        canvas.drawPath(path, line)
        val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = lineColor }
        canvas.drawCircle(x(values.size - 1), y(values.last()), context.dp(3).toFloat(), dot)
    }
}

/** Two-part bar (screen on vs off share) with rounded ends. */
class SplitBarView(
    ctx: Context, private val pal: Palette,
    private val firstFraction: Float, private val firstColor: Int
) : View(ctx) {
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = pal.cardAlt }
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = firstColor }
    init { contentDescription = "Screen on and off share bar" }
    override fun onMeasure(w: Int, h: Int) =
        setMeasuredDimension(MeasureSpec.getSize(w), context.dp(10))
    override fun onDraw(canvas: Canvas) {
        val r = height / 2f
        canvas.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), r, r, track)
        val frac = firstFraction.coerceIn(0f, 1f)
        if (frac > 0f) canvas.drawRoundRect(
            RectF(0f, 0f, maxOf(width * frac, height.toFloat()), height.toFloat()),
            r, r, bar
        )
    }
}

/**
 * Calendar heatmap (v0.4.1): month grid, each day coloured by
 * charge/drain movement. Drain-heavy = danger tint, charge-heavy =
 * success tint, mixed = accent; intensity by Logic.heatLevel.
 * Tap a day for detail. Monday-first.
 */
class HeatmapView(
    ctx: Context, private val pal: Palette,
    private val days: List<Logic.DayHeat>,
    private val firstWeekdayOffset: Int, // 0=Mon .. 6=Sun for day 1
    private val todayDay: Int,
    private val onTapDay: (Logic.DayHeat) -> Unit
) : View(ctx) {
    private val cellPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val numPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Fonts.mono(ctx, true)
    }
    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = pal.muted
        typeface = Fonts.mono(ctx, true)
    }
    init {
        isClickable = true
        contentDescription = "Calendar heatmap, tap a day for detail"
    }
    private fun rows(): Int =
        (firstWeekdayOffset + days.size + 6) / 7
    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        val cell = width / 7f
        setMeasuredDimension(width, (cell * (rows() + 0.6f)).toInt())
    }
    private fun cellColor(day: Logic.DayHeat): Int {
        val level = Logic.heatLevel(day)
        if (level == 0) return Logic.withAlpha(pal.cardAlt, 90)
        val base = when {
            day.usedPercent > day.chargedPercent * 1.4 -> pal.danger
            day.chargedPercent > day.usedPercent * 1.4 -> pal.success
            else -> pal.accent
        }
        val t = when (level) { 1 -> 0.14; 2 -> 0.30; 3 -> 0.52; else -> 0.78 }
        return Logic.blendArgb(pal.card, base, t)
    }
    override fun onDraw(canvas: Canvas) {
        val cell = width / 7f
        val headH = cell * 0.6f
        numPaint.textSize = cell * 0.34f
        headPaint.textSize = cell * 0.30f
        val heads = listOf("M", "T", "W", "T", "F", "S", "S")
        for (i in 0 until 7) {
            canvas.drawText(
                heads[i], cell * (i + 0.5f),
                headH * 0.72f, headPaint
            )
        }
        val gap = context.dp(3).toFloat()
        for (day in days) {
            val idx = firstWeekdayOffset + day.dayOfMonth - 1
            val col = idx % 7; val row = idx / 7
            val l = col * cell + gap; val top = headH + row * cell + gap
            val r = (col + 1) * cell - gap; val b = headH + (row + 1) * cell - gap
            cellPaint.color = cellColor(day)
            val rad = context.dp(10).toFloat()
            canvas.drawRoundRect(RectF(l, top, r, b), rad, rad, cellPaint)
            if (day.dayOfMonth == todayDay) {
                val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = 2f * resources.displayMetrics.density
                    color = pal.accent
                }
                canvas.drawRoundRect(RectF(l, top, r, b), rad, rad, ring)
            }
            numPaint.color = if (Logic.heatLevel(day) >= 4)
                Logic.onAccentFor(cellColor(day)) else pal.text
            canvas.drawText(
                day.dayOfMonth.toString(), (l + r) / 2,
                (top + b) / 2 - (numPaint.descent() + numPaint.ascent()) / 2,
                numPaint
            )
        }
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            val cell = width / 7f
            val headH = cell * 0.6f
            val col = (event.x / cell).toInt()
            val row = ((event.y - headH) / cell).toInt()
            if (col in 0..6 && row >= 0 && event.y >= headH) {
                val dayNum = row * 7 + col - firstWeekdayOffset + 1
                days.firstOrNull { it.dayOfMonth == dayNum }
                    ?.let { onTapDay(it) }
            }
            performClick()
            return true
        }
        return super.onTouchEvent(event)
    }
    override fun performClick(): Boolean { super.performClick(); return true }
}

/** Charger compare graph: two average charging curves overlaid. */
class ChargerCompareView(
    ctx: Context, private val pal: Palette,
    private val curveA: Logic.ChargerCurve,
    private val curveB: Logic.ChargerCurve,
    private val colorA: Int, private val colorB: Int
) : View(ctx) {
    private val axis = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = pal.muted
        textSize = 11f * ctx.resources.displayMetrics.density
        typeface = Fonts.mono(ctx, false)
    }
    private val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = pal.cardAlt; strokeWidth = 1f
    }
    init { contentDescription = "Charger speed comparison graph" }
    override fun onMeasure(w: Int, h: Int) =
        setMeasuredDimension(MeasureSpec.getSize(w), context.dp(190))
    override fun onDraw(canvas: Canvas) {
        val padL = context.dp(36).toFloat(); val padR = context.dp(10).toFloat()
        val padT = context.dp(10).toFloat(); val padB = context.dp(24).toFloat()
        val w = width - padL - padR; val h = height - padT - padB
        val maxGain = maxOf(
            curveA.points.maxOfOrNull { it.second } ?: 0f,
            curveB.points.maxOfOrNull { it.second } ?: 0f, 10f
        )
        fun x(min: Float) = padL + w * min / 120f
        fun y(gain: Float) = padT + h * (1f - gain / maxGain)
        for (i in 0..4) {
            val gain = maxGain * i / 4
            canvas.drawLine(padL, y(gain), width - padR, y(gain), grid)
            canvas.drawText("+${gain.toInt()}%", context.dp(2).toFloat(),
                y(gain) + axis.textSize / 3, axis)
        }
        for (min in listOf(0, 30, 60, 90, 120)) {
            canvas.drawText("${min}m", x(min.toFloat()) - context.dp(10),
                height - context.dp(6).toFloat(), axis)
        }
        fun drawCurve(curve: Logic.ChargerCurve, color: Int) {
            if (curve.points.size < 2) return
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color; style = Paint.Style.STROKE
                strokeWidth = 3f * resources.displayMetrics.density
                strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
            }
            val path = android.graphics.Path()
            curve.points.forEachIndexed { i, pt ->
                if (i == 0) path.moveTo(x(pt.first), y(pt.second))
                else path.lineTo(x(pt.first), y(pt.second))
            }
            canvas.drawPath(path, paint)
            val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
            val last = curve.points.last()
            canvas.drawCircle(x(last.first), y(last.second),
                context.dp(4).toFloat(), dot)
        }
        drawCurve(curveA, colorA)
        drawCurve(curveB, colorB)
    }
}
