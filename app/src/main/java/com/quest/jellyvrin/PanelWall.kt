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
    val PANORAMA = Spec(panels = 7, columns = 144, rows = 312)

    /**
     * Whether the poster is turned round on each wall. Along both walls the texture runs from the screen toward the back
     * of the room, so on the wall that is on the viewer's left the picture reads right to left.
     */
    const val FLIP_PLUS_WALL = true
    const val FLIP_MINUS_WALL = false

    private const val OPAQUE = 0xFF shl 24

    /** A wall's strip with every screen off. */
    fun black(spec: Spec): IntArray = IntArray(spec.textureW * spec.textureH) { OPAQUE }

    /**
     * One wall's strip with the [poster] (ARGB, [pw] x [ph]) in every screen: scaled to fill the screen and trimmed on
     * the sides or top and bottom that overflow, so that a portrait poster loses a little at the sides. [flip] turns it
     * round, for the wall on which the texture runs the other way.
     */
    fun posterPixels(poster: IntArray, pw: Int, ph: Int, spec: Spec, flip: Boolean): IntArray {
        val w = spec.textureW
        val h = spec.textureH
        val out = IntArray(w * h)
        if (pw <= 0 || ph <= 0 || poster.size < pw * ph) {
            out.fill(OPAQUE)
            return out
        }
        val screenAspect = spec.columns.toFloat() / spec.rows
        val posterAspect = pw.toFloat() / ph
        // The part of the poster that fills the screen: [x0, x0 + sw) x [y0, y0 + sh), in poster pixels
        val sw: Float
        val sh: Float
        if (posterAspect > screenAspect) { sh = ph.toFloat(); sw = ph * screenAspect } else { sw = pw.toFloat(); sh = pw / screenAspect }
        val x0 = (pw - sw) / 2f
        val y0 = (ph - sh) / 2f
        // Each screen pixel takes four samples of the poster, which keeps a poster much larger than the screen from shimmering
        val offsets = floatArrayOf(0.25f, 0.75f)
        for (row in 0 until spec.rows) {
            for (col in 0 until spec.columns) {
                var r = 0f
                var g = 0f
                var b = 0f
                for (oy in offsets) for (ox in offsets) {
                    val across = (col + ox) / spec.columns
                    val u = x0 + (if (flip) 1f - across else across) * sw
                    val v = y0 + (row + oy) / spec.rows * sh
                    val p = sample(poster, pw, ph, u - 0.5f, v - 0.5f)
                    r += ((p shr 16) and 0xFF) * (1f / 4f)
                    g += ((p shr 8) and 0xFF) * (1f / 4f)
                    b += (p and 0xFF) * (1f / 4f)
                }
                val pixel = OPAQUE or (r.toInt().coerceIn(0, 255) shl 16) or (g.toInt().coerceIn(0, 255) shl 8) or b.toInt().coerceIn(0, 255)
                for (panel in 0 until spec.panels) out[row * w + panel * spec.columns + col] = pixel
            }
        }
        return out
    }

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
