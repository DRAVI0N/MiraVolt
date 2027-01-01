package com.miravolt.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.roundToInt

/**
 * Real backdrop blur for the Glass trial (v0.4.40).
 *
 * Android Views has no backdrop-filter: RenderEffect on a
 * view blurs that view's own content, never what is behind
 * it, and the previous build shipped only a translucent tint
 * (user: "Transparent to he Lekin blur Kahi BHI nahi").
 *
 * This engine captures the REAL backdrop — the animated blob
 * background plus the scrolling content, never the floating
 * header/dock themselves — at 1/4 resolution, box-blurs it
 * (3 passes, sigma ~20dp, lockscreen-card strength), and
 * every glass surface draws its own clipped slice of that
 * blurred backdrop at its real window position under its
 * translucent tint. Scrolling re-captures (throttled by the
 * measured capture cost), blob drift re-captures at ~4fps,
 * Motion OFF keeps one static capture so the blur stays.
 * During capture glass surfaces draw tint only, so the blur
 * never feeds back into itself.
 */
object GlassBackdrop {
    /** Engine for the currently shown screen, if Glass is on. */
    @Volatile var activeEngine: GlassBackdropEngine? = null

    /** True while the backdrop bitmap is being captured. */
    @Volatile var capturing: Boolean = false
}

class GlassBackdropEngine(
    private val root: ViewGroup,
    private val sources: List<View>,
    private val bgColor: Int,
    // Background-only source (animated blobs). Surfaces
    // INSIDE the scrolling content (cards/tiles) slice this
    // layer: slicing the full capture would put a blurred
    // ghost of the card's own text under itself. Floating
    // surfaces (header/dock/pill) slice the full capture,
    // which is the real content passing behind them.
    private val bgSource: View? = null
) {
    private val downscale = Logic.glassBlurDownscale()
    private val scale = 1f / downscale
    private val density = root.resources.displayMetrics.density
    private val blurRadiusSmallPx =
        (Logic.glassBlurSigmaDp() * density / downscale)
            .roundToInt().coerceIn(2, 40)

    private var bitmap: Bitmap? = null
    private var bgBitmap: Bitmap? = null
    private var lastBgCaptureAt = 0L
    private var pixels: IntArray? = null
    private var blurTmp: IntArray? = null
    private var detached = false
    private var framePosted = false
    private var pendingUrgent = false
    private var lastCaptureAt = 0L
    private var lastCaptureCostMs = 0L

    private val registered: MutableSet<View> =
        Collections.newSetFromMap(WeakHashMap<View, Boolean>())

    private val frameCallback = Choreographer.FrameCallback {
        framePosted = false
        if (detached) return@FrameCallback
        val now = SystemClock.uptimeMillis()
        val interval = if (pendingUrgent) urgentIntervalMs()
            else LAZY_INTERVAL_MS
        if (lastCaptureAt != 0L && now - lastCaptureAt < interval) {
            // Too soon: wait for a later frame. The pending
            // request (and its urgency) stays alive.
            postFrame()
            return@FrameCallback
        }
        pendingUrgent = false
        captureNow()
    }

    private val layoutListener =
        View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, orr, ob ->
            if (r - l != orr - ol || b - t != ob - ot)
                requestCapture(urgent = true)
        }

    init {
        root.addOnLayoutChangeListener(layoutListener)
        // First capture before the first draw, so glass never
        // flashes sharp backdrop then blurs a frame later.
        val observer = root.viewTreeObserver
        observer.addOnPreDrawListener(
            object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    try {
                        if (observer.isAlive)
                            observer.removeOnPreDrawListener(this)
                    } catch (_: Exception) {
                    }
                    if (!detached) captureNow()
                    return true
                }
            })
    }

    fun detach() {
        detached = true
        root.removeOnLayoutChangeListener(layoutListener)
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        framePosted = false
        registered.clear()
        if (GlassBackdrop.activeEngine === this)
            GlassBackdrop.activeEngine = null
        bitmap?.recycle()
        bitmap = null
        bgBitmap?.recycle()
        bgBitmap = null
        pixels = null
        blurTmp = null
    }

    /** Scroll/layout/live-update = urgent; blob drift = lazy. */
    fun requestCapture(urgent: Boolean) {
        if (detached) return
        if (urgent) pendingUrgent = true
        postFrame()
    }

    private fun postFrame() {
        if (framePosted || detached) return
        framePosted = true
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    /** Adaptive scroll-capture cadence from measured cost:
     *  fast phones re-blur every frame, slow ones step down
     *  instead of janking the scroll itself. */
    private fun urgentIntervalMs(): Long = when {
        lastCaptureCostMs > 14L -> 66L
        lastCaptureCostMs > 8L -> 50L
        lastCaptureCostMs > 4L -> 33L
        else -> 16L
    }

    fun isInRoot(view: View): Boolean =
        view.rootView != null && view.rootView === root.rootView

    fun register(view: View) {
        registered.add(view)
    }

    fun captureNow() {
        if (detached || GlassBackdrop.capturing) return
        val w = root.width
        val h = root.height
        if (w <= 0 || h <= 0) return
        val started = SystemClock.uptimeMillis()
        val bw = (w * scale).roundToInt().coerceAtLeast(1)
        val bh = (h * scale).roundToInt().coerceAtLeast(1)
        if (pixels == null || pixels!!.size < bw * bh) {
            pixels = IntArray(bw * bh)
            blurTmp = IntArray(bw * bh)
        }
        var bmp = bitmap
        if (bmp == null || bmp.width != bw || bmp.height != bh) {
            bmp?.recycle()
            bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            bitmap = bmp
        }
        captureInto(bmp, sources)
        blurBitmap(bmp)
        // Background-only layer for in-content surfaces: the
        // blob background is fixed to the viewport, so scroll
        // never needs it re-captured — only blob drift does
        // (lazy cadence), keeping scroll capture single-cost.
        val bg = bgSource
        if (bg != null && (bgBitmap == null ||
                bgBitmap!!.width != bw || bgBitmap!!.height != bh ||
                started - lastBgCaptureAt >= LAZY_INTERVAL_MS)
        ) {
            var bgBmp = bgBitmap
            if (bgBmp == null || bgBmp.width != bw ||
                bgBmp.height != bh
            ) {
                bgBmp?.recycle()
                bgBmp = Bitmap.createBitmap(
                    bw, bh, Bitmap.Config.ARGB_8888)
                bgBitmap = bgBmp
            }
            captureInto(bgBmp, listOf(bg))
            blurBitmap(bgBmp)
            lastBgCaptureAt = SystemClock.uptimeMillis()
        }
        lastCaptureAt = SystemClock.uptimeMillis()
        lastCaptureCostMs = lastCaptureAt - started
        // Fresh slice for every glass surface on screen.
        for (view in registered.toList()) {
            if (view.isAttachedToWindow &&
                view.visibility == View.VISIBLE
            ) view.invalidate()
        }
    }

    private fun captureInto(bmp: Bitmap, drawSources: List<View>) {
        val canvas = Canvas(bmp)
        GlassBackdrop.capturing = true
        try {
            canvas.save()
            canvas.scale(scale, scale)
            canvas.drawColor(bgColor)
            for (source in drawSources) {
                if (source.visibility != View.VISIBLE) continue
                canvas.save()
                canvas.translate(
                    source.left.toFloat(), source.top.toFloat())
                source.draw(canvas)
                canvas.restore()
            }
            canvas.restore()
        } catch (_: Exception) {
            // A capture failure must never crash the screen;
            // surfaces keep the last good slice (or tint only).
        } finally {
            GlassBackdrop.capturing = false
        }
    }

    /** True when [view] lives inside the scrolling content
     *  (a card/tile), as opposed to floating over it. */
    private fun isInContent(view: View): Boolean {
        var parent = view.parent
        var guard = 0
        while (parent is View && guard++ < 32) {
            if (sources.contains(parent) && parent !== bgSource)
                return true
            parent = parent.parent
        }
        return false
    }

    /** 3-pass box blur (H+V) approximates a Gaussian with
     *  sigma ~= radius in downscaled pixels. Sliding window,
     *  O(w*h) per pass regardless of radius. */
    private fun blurBitmap(bmp: Bitmap) {
        val w = bmp.width
        val h = bmp.height
        val px = pixels ?: return
        val tmp = blurTmp ?: return
        if (px.size < w * h || tmp.size < w * h) return
        try {
            bmp.getPixels(px, 0, w, 0, 0, w, h)
            repeat(3) {
                boxBlurHorizontal(px, tmp, w, h, blurRadiusSmallPx)
                boxBlurVertical(tmp, px, w, h, blurRadiusSmallPx)
            }
            bmp.setPixels(px, 0, w, 0, 0, w, h)
        } catch (_: Exception) {
        }
    }

    private fun boxBlurHorizontal(
        src: IntArray, dst: IntArray, w: Int, h: Int, r: Int
    ) {
        val window = 2 * r + 1
        for (y in 0 until h) {
            val row = y * w
            var a = 0; var red = 0; var g = 0; var b = 0
            for (i in -r..r) {
                val p = src[row + i.coerceIn(0, w - 1)]
                a += p ushr 24; red += (p shr 16) and 0xFF
                g += (p shr 8) and 0xFF; b += p and 0xFF
            }
            for (x in 0 until w) {
                dst[row + x] = ((a / window) shl 24) or
                    ((red / window) shl 16) or
                    ((g / window) shl 8) or (b / window)
                val outP = src[row + (x - r).coerceIn(0, w - 1)]
                val inP = src[row + (x + r + 1).coerceIn(0, w - 1)]
                a += (inP ushr 24) - (outP ushr 24)
                red += ((inP shr 16) and 0xFF) -
                    ((outP shr 16) and 0xFF)
                g += ((inP shr 8) and 0xFF) - ((outP shr 8) and 0xFF)
                b += (inP and 0xFF) - (outP and 0xFF)
            }
        }
    }

    private fun boxBlurVertical(
        src: IntArray, dst: IntArray, w: Int, h: Int, r: Int
    ) {
        val window = 2 * r + 1
        for (x in 0 until w) {
            var a = 0; var red = 0; var g = 0; var b = 0
            for (i in -r..r) {
                val p = src[i.coerceIn(0, h - 1) * w + x]
                a += p ushr 24; red += (p shr 16) and 0xFF
                g += (p shr 8) and 0xFF; b += p and 0xFF
            }
            for (y in 0 until h) {
                dst[y * w + x] = ((a / window) shl 24) or
                    ((red / window) shl 16) or
                    ((g / window) shl 8) or (b / window)
                val outP = src[(y - r).coerceIn(0, h - 1) * w + x]
                val inP = src[(y + r + 1).coerceIn(0, h - 1) * w + x]
                a += (inP ushr 24) - (outP ushr 24)
                red += ((inP shr 16) and 0xFF) -
                    ((outP shr 16) and 0xFF)
                g += ((inP shr 8) and 0xFF) - ((outP shr 8) and 0xFF)
                b += (inP and 0xFF) - (outP and 0xFF)
            }
        }
    }

    private val slicePaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        colorFilter = ColorMatrixColorFilter(
            ColorMatrix().apply {
                setSaturation(Logic.glassBlurSaturation())
            })
    }
    private val clipPath = Path()
    private val srcRect = Rect()
    private val dstRect = RectF()
    private val viewLoc = IntArray(2)
    private val rootLoc = IntArray(2)

    /**
     * Draw the blurred backdrop slice behind [view] clipped
     * to the surface's rounded shape. Returns false when no
     * capture exists yet (tint only for that frame).
     */
    fun drawSlice(
        canvas: Canvas, view: View, bounds: Rect, radiusPx: Float
    ): Boolean {
        // In-content surfaces slice the background-only layer
        // (no ghost of their own text); floating surfaces
        // slice the full backdrop behind them.
        val bmp = (if (isInContent(view)) bgBitmap ?: bitmap
            else bitmap) ?: return false
        if (detached || bmp.isRecycled) return false
        if (root.width <= 0 || root.height <= 0) return false
        if (!isInRoot(view)) return false
        view.getLocationInWindow(viewLoc)
        root.getLocationInWindow(rootLoc)
        val sx = bmp.width.toFloat() / root.width
        val sy = bmp.height.toFloat() / root.height
        val left = viewLoc[0] - rootLoc[0] + bounds.left
        val top = viewLoc[1] - rootLoc[1] + bounds.top
        srcRect.set(
            (left * sx).roundToInt(), (top * sy).roundToInt(),
            ((left + bounds.width()) * sx).roundToInt(),
            ((top + bounds.height()) * sy).roundToInt()
        )
        dstRect.set(bounds)
        val radius = radiusPx.coerceAtMost(
            minOf(bounds.width(), bounds.height()) / 2f)
            .coerceAtLeast(0f)
        clipPath.reset()
        clipPath.addRoundRect(
            dstRect, radius, radius, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clipPath)
        canvas.drawBitmap(bmp, srcRect, dstRect, slicePaint)
        canvas.restore()
        return true
    }

    companion object {
        /** Blob-drift recapture cadence: blobs move at most
         *  ~13dp/s, so 4fps keeps the slice honest for a
         *  fraction of the battery of per-frame capture. */
        private const val LAZY_INTERVAL_MS = 250L
    }
}

/**
 * Glass surface background: blurred backdrop slice (real,
 * from [GlassBackdropEngine]) under the translucent tint /
 * edge-shine layer. Used by Ui.surface for cards, header,
 * dock, rows and the pill toast whenever Glass is on.
 * Without an engine (dialog windows, first frame) it draws
 * the tint only — never a fake pre-blurred colour.
 */
class GlassSurfaceDrawable(
    private val tint: Drawable,
    private val radiusPx: Float
) : Drawable(), Drawable.Callback {

    init {
        tint.callback = this
    }

    override fun draw(canvas: Canvas) {
        val view = findView()
        val engine = GlassBackdrop.activeEngine
        if (view != null && engine != null &&
            !GlassBackdrop.capturing && engine.isInRoot(view)
        ) {
            engine.register(view)
            engine.drawSlice(canvas, view, bounds, radiusPx)
        }
        tint.bounds = bounds
        tint.draw(canvas)
    }

    /** The owning view, through Ripple/Layer callback chains. */
    private fun findView(): View? {
        var cb: Drawable.Callback? = callback
        var guard = 0
        while (cb is Drawable && guard++ < 8) cb = cb.callback
        return cb as? View
    }

    override fun onBoundsChange(bounds: Rect) {
        tint.bounds = bounds
    }

    override fun setAlpha(alpha: Int) {
        tint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
        tint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun invalidateDrawable(who: Drawable) = invalidateSelf()

    override fun scheduleDrawable(
        who: Drawable, what: Runnable, `when`: Long
    ) = scheduleSelf(what, `when`)

    override fun unscheduleDrawable(who: Drawable, what: Runnable) =
        unscheduleSelf(what)
}
