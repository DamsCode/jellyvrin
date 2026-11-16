package com.quest.jellyvrin

import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.PixelCopy
import android.view.Surface

/**
 * Colours along the picture's edges, RGB in 0..1, three floats per segment.
 * [top] and [bottom] run left to right; [left] and [right] run top to bottom. [average] is the whole
 * picture's colour.
 */
class EdgeColors(
    val top: FloatArray,
    val left: FloatArray,
    val right: FloatArray,
    val bottom: FloatArray = FloatArray(FilmColorSampler.TOP_SEGMENTS * 3),
    val average: FloatArray = FloatArray(3),
) {
    fun copy() = EdgeColors(top.copyOf(), left.copyOf(), right.copyOf(), bottom.copyOf(), average.copyOf())

    /**
     * The same colours smoothed along each edge, a Gaussian [sigma] segments wide: a patch of
     * colour in one segment spreads into its neighbours instead of standing out as a blotch.
     */
    fun blurred(sigma: Float) = EdgeColors(
        FilmColorSampler.blurSegments(top, sigma),
        FilmColorSampler.blurSegments(left, sigma),
        FilmColorSampler.blurSegments(right, sigma),
        FilmColorSampler.blurSegments(bottom, sigma),
        average,
    )

    companion object {
        fun black() = EdgeColors(
            FloatArray(FilmColorSampler.TOP_SEGMENTS * 3),
            FloatArray(FilmColorSampler.SIDE_SEGMENTS * 3),
            FloatArray(FilmColorSampler.SIDE_SEGMENTS * 3),
        )
    }
}

/**
 * Pure colour maths: finds the picture inside any letterbox bars, averages its edge
 * strips into segments, and smooths over time.
 */
object FilmColorSampler {
    const val TOP_SEGMENTS = 128
    const val SIDE_SEGMENTS = 64

    // A row/column darker than this on average counts as a letterbox bar.
    private const val BAR_THRESHOLD = 0.035f
    private const val SATURATION_BOOST = 1.35f

    private fun r(p: Int) = ((p shr 16) and 0xFF) / 255f
    private fun g(p: Int) = ((p shr 8) and 0xFF) / 255f
    private fun b(p: Int) = (p and 0xFF) / 255f
    private fun luma(p: Int) = 0.2126f * r(p) + 0.7152f * g(p) + 0.0722f * b(p)

    /** [left, top, right, bottom) of the actual picture, skipping black bars. */
    fun contentBounds(pixels: IntArray, w: Int, h: Int): IntArray {
        fun rowLuma(y: Int): Float {
            var s = 0f
            for (x in 0 until w) s += luma(pixels[y * w + x])
            return s / w
        }
        fun colLuma(x: Int): Float {
            var s = 0f
            for (y in 0 until h) s += luma(pixels[y * w + x])
            return s / h
        }
        var top = 0
        while (top < h && rowLuma(top) < BAR_THRESHOLD) top++
        if (top == h) return intArrayOf(0, 0, w, h) // all black: nothing to find
        var bottom = h
        while (bottom > top + 1 && rowLuma(bottom - 1) < BAR_THRESHOLD) bottom--
        var left = 0
        while (left < w - 1 && colLuma(left) < BAR_THRESHOLD) left++
        var right = w
        while (right > left + 1 && colLuma(right - 1) < BAR_THRESHOLD) right--
        return intArrayOf(left, top, right, bottom)
    }

    private fun average(pixels: IntArray, w: Int, x0: Int, y0: Int, x1: Int, y1: Int, out: FloatArray, at: Int) {
        var sr = 0f
        var sg = 0f
        var sb = 0f
        var n = 0
        for (y in y0 until y1) for (x in x0 until x1) {
            val p = pixels[y * w + x]
            sr += r(p); sg += g(p); sb += b(p); n++
        }
        if (n == 0) return
        var cr = sr / n
        var cg = sg / n
        var cb = sb / n
        // A light that is a touch more vivid than the picture reads better on dark walls
        val l = 0.2126f * cr + 0.7152f * cg + 0.0722f * cb
        cr = (l + (cr - l) * SATURATION_BOOST).coerceIn(0f, 1f)
        cg = (l + (cg - l) * SATURATION_BOOST).coerceIn(0f, 1f)
        cb = (l + (cb - l) * SATURATION_BOOST).coerceIn(0f, 1f)
        out[at] = cr; out[at + 1] = cg; out[at + 2] = cb
    }

    /** Average the picture's top, left and right edge strips into segments. */
    fun sample(pixels: IntArray, w: Int, h: Int): EdgeColors {
        val (l, t, r, b) = contentBounds(pixels, w, h)
        val cw = r - l
        val ch = b - t
        val stripH = (ch / 5).coerceAtLeast(1)
        val stripW = (cw / 8).coerceAtLeast(1)
        val top = FloatArray(TOP_SEGMENTS * 3)
        val left = FloatArray(SIDE_SEGMENTS * 3)
        val right = FloatArray(SIDE_SEGMENTS * 3)
        for (i in 0 until TOP_SEGMENTS) {
            val x0 = l + cw * i / TOP_SEGMENTS
            val x1 = (l + cw * (i + 1) / TOP_SEGMENTS).coerceAtLeast(x0 + 1).coerceAtMost(r)
            average(pixels, w, x0, t, x1, t + stripH, top, i * 3)
        }
        for (i in 0 until SIDE_SEGMENTS) {
            val y0 = t + ch * i / SIDE_SEGMENTS
            val y1 = (t + ch * (i + 1) / SIDE_SEGMENTS).coerceAtLeast(y0 + 1).coerceAtMost(b)
            average(pixels, w, l, y0, l + stripW, y1, left, i * 3)
            average(pixels, w, r - stripW, y0, r, y1, right, i * 3)
        }
        val bottomEdge = FloatArray(TOP_SEGMENTS * 3)
        for (i in 0 until TOP_SEGMENTS) {
            val x0 = l + cw * i / TOP_SEGMENTS
            val x1 = (l + cw * (i + 1) / TOP_SEGMENTS).coerceAtLeast(x0 + 1).coerceAtMost(r)
            average(pixels, w, x0, b - stripH, x1, b, bottomEdge, i * 3)
        }
        val whole = FloatArray(3)
        average(pixels, w, l, t, r, b, whole, 0)
        return EdgeColors(top, left, right, bottomEdge, whole)
    }

    /**
     * [segments] (three floats each) smoothed by a Gaussian [sigma] segments wide. The colours at
     * the two ends are held beyond them, so the ends are not darkened. Total light is kept.
     */
    fun blurSegments(segments: FloatArray, sigma: Float): FloatArray {
        val count = segments.size / 3
        if (sigma <= 0f || count < 2) return segments
        val reach = (sigma * 3f).toInt().coerceAtLeast(1)
        val out = FloatArray(segments.size)
        for (i in 0 until count) {
            var total = 0f
            for (d in -reach..reach) {
                val w = Math.exp(-(d * d) / (2.0 * sigma * sigma)).toFloat()
                val j = (i + d).coerceIn(0, count - 1)
                for (c in 0..2) out[i * 3 + c] += segments[j * 3 + c] * w
                total += w
            }
            for (c in 0..2) out[i * 3 + c] /= total
        }
        return out
    }

    /** Move [current] a fraction [amount] of the way toward [target], in place. */
    fun blendInto(current: FloatArray, target: FloatArray, amount: Float) {
        for (i in current.indices) current[i] += (target[i] - current[i]) * amount
    }

    /** Move every colour of [current] a fraction [amount] of the way toward [target]. */
    fun blendInto(current: EdgeColors, target: EdgeColors, amount: Float) {
        blendInto(current.top, target.top, amount)
        blendInto(current.left, target.left, amount)
        blendInto(current.right, target.right, amount)
        blendInto(current.bottom, target.bottom, amount)
        blendInto(current.average, target.average, amount)
    }
}

/**
 * Watches the film and reports the colours along its edges a few times a second.
 *
 * It copies a thumbnail out of the video surface with [PixelCopy], which only reads:
 * the video path itself is untouched, so a failure here costs the glow and nothing else.
 * The copy is a full read-back of the picture, which is what made an earlier version lag,
 * so it is done only four times a second: the glow is smoothed between readings anyway.
 */
class FilmWatcher(
    private val surfaceProvider: () -> Surface?,
    private val onColors: (EdgeColors) -> Unit,
) {
    companion object {
        private const val TAG = "VirtualMonitor"
        private const val SAMPLE_W = 256
        private const val SAMPLE_H = 144
        private const val SLOW_DOWN_AFTER = 20
        private const val SLOW_INTERVAL_MS = 1000L
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private val bitmap = Bitmap.createBitmap(SAMPLE_W, SAMPLE_H, Bitmap.Config.ARGB_8888)
    private val pixels = IntArray(SAMPLE_W * SAMPLE_H)
    private var failures = 0
    private var loggedSuccess = false
    @Volatile private var running = false

    /** The time between two readings of the picture. */
    @Volatile var intervalMs = 125L

    fun start() {
        if (running) return
        running = true
        failures = 0
        val t = HandlerThread("FilmWatcher").also { it.start() }
        thread = t
        handler = Handler(t.looper).also { it.post(::capture) }
    }

    fun stop() {
        running = false
        handler?.removeCallbacksAndMessages(null)
        thread?.quitSafely()
        handler = null
        thread = null
    }

    private fun scheduleNext() {
        if (running) handler?.postDelayed(::capture, if (failures >= SLOW_DOWN_AFTER) SLOW_INTERVAL_MS else intervalMs)
    }

    private fun capture() {
        if (!running) return
        val surface = surfaceProvider()
        val h = handler
        if (surface == null || !surface.isValid || h == null) {
            scheduleNext()
            return
        }
        try {
            PixelCopy.request(surface, bitmap, { result -> onCopied(result) }, h)
        } catch (e: IllegalArgumentException) {
            // Surface released between the validity check and the request
            scheduleNext()
        }
    }

    private fun onCopied(result: Int) {
        if (!running) return
        if (result == PixelCopy.SUCCESS) {
            failures = 0
            if (!loggedSuccess) {
                loggedSuccess = true
                Log.i(TAG, "Film colours: reading the video surface works")
            }
            bitmap.getPixels(pixels, 0, SAMPLE_W, 0, 0, SAMPLE_W, SAMPLE_H)
            val fresh = FilmColorSampler.sample(pixels, SAMPLE_W, SAMPLE_H)
            mainHandler.post { if (running) onColors(fresh) }
        } else {
            // The surface is not readable right after a film starts, and again while the
            // screen is reshaped for the picture's size (a few seconds later): never give up,
            // just ask less often while it lasts.
            failures++
            if (failures == 1) Log.w(TAG, "Film colours: PixelCopy failed with code $result")
            if (failures == SLOW_DOWN_AFTER) Log.w(TAG, "Film colours: still cannot read the video; asking less often")
        }
        scheduleNext()
    }
}
