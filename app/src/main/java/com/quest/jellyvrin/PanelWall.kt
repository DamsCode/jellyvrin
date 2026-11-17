package com.quest.jellyvrin

/**
 * The screens along the side walls of a room, which show the film's poster when a film starts. The room model
 * carries one material for each side ("Panel_P" on the model's +x side, "Panel_M" on the other); each is one strip of
 * [Spec.panels] pictures side by side, one picture for each screen on that wall (scripts/build_panorama.py).
 */
object PanelWall {

    /** [panels] screens a side, each picture [columns] x [rows] pixels (the shape of a screen: 2.3 m by 5 m). */
    data class Spec(
        val panels: Int,
        val columns: Int,
        val rows: Int,
    ) {
        val textureW: Int get() = panels * columns
        val textureH: Int get() = rows
    }

    /** scripts/build_panorama.py: PANEL_*; the room "Panorama". */
    val PANORAMA = Spec(panels = 7, columns = 176, rows = 384)

    /**
     * Whether the poster is turned round on each wall. Along both walls the texture runs from the screen toward the back
     * of the room, so on the wall that is on the viewer's left the picture reads right to left.
     */
    const val FLIP_PLUS_WALL = true
    const val FLIP_MINUS_WALL = false

    private const val OPAQUE = 0xFF shl 24

    /** A wall's strip with every screen off. */
    fun black(spec: Spec): IntArray = IntArray(spec.textureW * spec.textureH) { OPAQUE }

    /** [pixels] (ARGB) with transparency laid over the opaque colour [onto]: a logo on a dark ground. */
    fun flattened(pixels: IntArray, onto: Int): IntArray = IntArray(pixels.size) { i ->
        val p = pixels[i]
        val a = (p ushr 24) / 255f
        fun mix(shift: Int): Int = ((((p shr shift) and 0xFF) * a + ((onto shr shift) and 0xFF) * (1f - a)) + 0.5f).toInt().coerceIn(0, 255)
        OPAQUE or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    }

    /** How bright the soft backdrop is, as a share of the poster: it fills what the poster leaves of the screen. */
    private const val BACKDROP_LEVEL = 0.45f

    /** The backdrop is the poster's colours on a grid of this many cells, blended between: a blur with no detail. */
    private const val BACKDROP_COLUMNS = 6
    private const val BACKDROP_ROWS = 12

    /**
     * One wall's strip with the [poster] (ARGB, [pw] x [ph]) in every screen: the whole poster, as large as the screen
     * lets it be and in the middle of it, with no part cut off. A poster narrower than the screen leaves room above and
     * below, a wider one at the sides; that room is filled with a soft, dimmed blur of the poster's own colours. [flip]
     * turns it round, for the wall on which the texture runs the other way.
     */
    fun posterPixels(poster: IntArray, pw: Int, ph: Int, spec: Spec, flip: Boolean): IntArray {
        val w = spec.textureW
        val h = spec.textureH
        val out = IntArray(w * h)
        if (pw <= 0 || ph <= 0 || poster.size < pw * ph) {
            out.fill(OPAQUE)
            return out
        }
        // Where the poster lies on the screen, in screen pixels: as large as fits, centred
        val scale = minOf(spec.columns.toFloat() / pw, spec.rows.toFloat() / ph)
        val dw = pw * scale
        val dh = ph * scale
        val left = (spec.columns - dw) / 2f
        val top = (spec.rows - dh) / 2f
        val backdrop = blurredColours(poster, pw, ph)
        // Each screen pixel takes four samples of the poster, which keeps a poster much larger than the screen from shimmering
        val offsets = floatArrayOf(0.25f, 0.75f)
        for (row in 0 until spec.rows) {
            for (col in 0 until spec.columns) {
                // Seen from the front; the texture of a wall that runs the other way is turned round
                val shown = if (flip) spec.columns - 1 - col else col
                var r = 0f
                var g = 0f
                var b = 0f
                val inside = shown + 0.5f >= left && shown + 0.5f <= left + dw && row + 0.5f >= top && row + 0.5f <= top + dh
                if (inside) {
                    for (oy in offsets) for (ox in offsets) {
                        val u = (shown + ox - left) / scale
                        val v = (row + oy - top) / scale
                        val p = sample(poster, pw, ph, u - 0.5f, v - 0.5f)
                        r += ((p shr 16) and 0xFF) * (1f / 4f)
                        g += ((p shr 8) and 0xFF) * (1f / 4f)
                        b += (p and 0xFF) * (1f / 4f)
                    }
                } else {
                    val c = backdropAt(backdrop, (shown + 0.5f) / spec.columns, (row + 0.5f) / spec.rows)
                    r = ((c shr 16) and 0xFF) * BACKDROP_LEVEL
                    g = ((c shr 8) and 0xFF) * BACKDROP_LEVEL
                    b = (c and 0xFF) * BACKDROP_LEVEL
                }
                val pixel = OPAQUE or (r.toInt().coerceIn(0, 255) shl 16) or (g.toInt().coerceIn(0, 255) shl 8) or b.toInt().coerceIn(0, 255)
                for (panel in 0 until spec.panels) out[row * w + panel * spec.columns + col] = pixel
            }
        }
        return out
    }

    /** The poster's average colour in each cell of a coarse grid ([BACKDROP_COLUMNS] x [BACKDROP_ROWS]), as ARGB. */
    private fun blurredColours(poster: IntArray, pw: Int, ph: Int): IntArray {
        val cells = BACKDROP_COLUMNS * BACKDROP_ROWS
        val sum = FloatArray(cells * 3)
        val count = IntArray(cells)
        for (y in 0 until ph) {
            val cy = (y * BACKDROP_ROWS / ph).coerceAtMost(BACKDROP_ROWS - 1)
            for (x in 0 until pw) {
                val cx = (x * BACKDROP_COLUMNS / pw).coerceAtMost(BACKDROP_COLUMNS - 1)
                val p = poster[y * pw + x]
                val i = cy * BACKDROP_COLUMNS + cx
                sum[i * 3] += ((p shr 16) and 0xFF).toFloat()
                sum[i * 3 + 1] += ((p shr 8) and 0xFF).toFloat()
                sum[i * 3 + 2] += (p and 0xFF).toFloat()
                count[i]++
            }
        }
        return IntArray(cells) { i ->
            val n = count[i].coerceAtLeast(1)
            OPAQUE or ((sum[i * 3] / n).toInt() shl 16) or ((sum[i * 3 + 1] / n).toInt() shl 8) or (sum[i * 3 + 2] / n).toInt()
        }
    }

    /** The backdrop's colour at ([u], [v]) over the whole screen (0..1), blended between the centres of the cells. */
    private fun backdropAt(cells: IntArray, u: Float, v: Float): Int =
        sample(cells, BACKDROP_COLUMNS, BACKDROP_ROWS, u * BACKDROP_COLUMNS - 0.5f, v * BACKDROP_ROWS - 0.5f)

    /** The colour of a poster at the fractional position ([x], [y]), blended between the four pixels around it. */
    private fun sample(poster: IntArray, pw: Int, ph: Int, x: Float, y: Float): Int {
        val cx = x.coerceIn(0f, (pw - 1).toFloat())
        val cy = y.coerceIn(0f, (ph - 1).toFloat())
        val x0 = cx.toInt().coerceAtMost(pw - 2).coerceAtLeast(0)
        val y0 = cy.toInt().coerceAtMost(ph - 2).coerceAtLeast(0)
        val x1 = (x0 + 1).coerceAtMost(pw - 1)
        val y1 = (y0 + 1).coerceAtMost(ph - 1)
        val fx = cx - x0
        val fy = cy - y0
        fun channel(shift: Int): Int {
            val a = (poster[y0 * pw + x0] shr shift) and 0xFF
            val b = (poster[y0 * pw + x1] shr shift) and 0xFF
            val c = (poster[y1 * pw + x0] shr shift) and 0xFF
            val d = (poster[y1 * pw + x1] shr shift) and 0xFF
            val top = a + (b - a) * fx
            val bottom = c + (d - c) * fx
            return (top + (bottom - top) * fy).toInt()
        }
        return OPAQUE or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    /** [pixels] with every colour multiplied by [level] (0 black, 1 as it is), written to [out]. */
    fun dimmed(pixels: IntArray, level: Float, out: IntArray) {
        val k = (level.coerceIn(0f, 1f) * 256f).toInt()
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (((p shr 16) and 0xFF) * k) shr 8
            val g = (((p shr 8) and 0xFF) * k) shr 8
            val b = ((p and 0xFF) * k) shr 8
            out[i] = OPAQUE or (r.coerceAtMost(255) shl 16) or (g.coerceAtMost(255) shl 8) or b.coerceAtMost(255)
        }
    }
}

/**
 * How bright the posters are on the screens. They stand at a dim level while the film plays, and come up to full
 * brightness while it is paused; the brightness eases between the two.
 */
object PosterLevels {
    /** The dim level, as a whole number of steps so that it is painted once and then left alone. */
    const val MIN_LEVEL = 4f / 24f

    /** The brightness steps the posters change by: each one is a repaint of both walls. */
    const val STEPS = 24

    /** The time to go from the dim level to full brightness, and back. */
    const val RISE_SECONDS = 0.8f
    const val FALL_SECONDS = 1.5f

    /** [level] moved toward [target] (the dim level or 1) after [dt] seconds. */
    fun ease(level: Float, target: Float, dt: Float): Float {
        val span = 1f - MIN_LEVEL
        return if (target > level) minOf(target, level + dt / RISE_SECONDS * span)
        else maxOf(target, level - dt / FALL_SECONDS * span)
    }

    /** [level] as a whole number of [STEPS], what is actually painted. */
    fun step(level: Float): Int = Math.round(level * STEPS)
}
