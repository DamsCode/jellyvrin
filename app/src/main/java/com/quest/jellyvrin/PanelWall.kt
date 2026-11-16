package com.quest.jellyvrin

import kotlin.math.exp

/**
 * Screens along the side walls of a room that carry on the picture in the film's own colours: the
 * left and right edges of the picture, stretched toward the back of the room and a little late the
 * further away they are, so that the colour sweeps along the wall. The room model carries one
 * material for each side ("Panel_P" on the model's +x side, "Panel_M" on the other); each is one
 * strip of [Spec.panels] pictures side by side, one picture for each screen on that wall
 * (scripts/build_panorama.py).
 */
object PanelWall {

    /**
     * [panels] screens a side, the first one centred [firstYM] metres from the screen wall and the
     * others every [pitchM] metres, each [widthM] wide and spanning [z0]..[z1] in height. Each
     * picture is [columns] x [rows] pixels. The colour reaches a panel [speedMps] metres a second
     * from the screen; [reachM] is the distance over which the light fades to a third.
     */
    data class Spec(
        val panels: Int,
        val firstYM: Float,
        val pitchM: Float,
        val widthM: Float,
        val z0: Float,
        val z1: Float,
        val speedMps: Float,
        val reachM: Float,
        val strength: Float,
        val columns: Int = 64,
        val rows: Int = 128,
    ) {
        val textureW: Int get() = panels * columns
        val textureH: Int get() = rows
    }

    /** scripts/build_panorama.py: PANEL_*; the room "Panorama". */
    val PANORAMA = Spec(
        panels = 7, firstYM = 3.2f, pitchM = 3.4f, widthM = 2.3f, z0 = 2.2f, z1 = 7.2f,
        speedMps = 24f, reachM = 60f, strength = 1.0f,
    )

    /**
     * What the picture's left and right edges were over the last few seconds, to be read back with a
     * delay. Each moment holds [size] numbers.
     */
    class History(private val size: Int, private val spanSeconds: Float = 4f) {
        private val times = ArrayList<Float>()
        private val values = ArrayList<FloatArray>()

        fun add(timeSeconds: Float, left: FloatArray, right: FloatArray) {
            if (times.isNotEmpty() && timeSeconds < times.last()) clear()
            val moment = FloatArray(size)
            val half = size / 2
            left.copyInto(moment, 0, 0, half)
            right.copyInto(moment, half, 0, half)
            times += timeSeconds
            values += moment
            var drop = 0
            while (drop < times.size - 2 && times[drop + 1] < timeSeconds - spanSeconds) drop++
            if (drop > 0) {
                times.subList(0, drop).clear()
                values.subList(0, drop).clear()
            }
        }

        fun clear() {
            times.clear()
            values.clear()
        }

        /** The numbers at [timeSeconds], blended between the two moments around it (black with no history). */
        fun at(timeSeconds: Float, out: FloatArray) {
            if (times.isEmpty()) {
                out.fill(0f)
                return
            }
            if (timeSeconds <= times.first()) {
                values.first().copyInto(out)
                return
            }
            if (timeSeconds >= times.last()) {
                values.last().copyInto(out)
                return
            }
            var i = times.size - 1
            while (i > 0 && times[i - 1] > timeSeconds) i--
            val f = (timeSeconds - times[i - 1]) / (times[i] - times[i - 1])
            for (c in 0 until size) out[c] = values[i - 1][c] + (values[i][c] - values[i - 1][c]) * f
        }
    }

    /** How bright the screens are with the house lights up, as a share of full white. */
    private const val IDLE_LEVEL = 0.85f

    /**
     * How fast the resting colours move, as a multiple of a slow drift (a colour cycle every 12 s). At 10 a point
     * of the wall changes colour about once a second. Do not go much beyond 30: a whole wall flickering faster than
     * about three times a second is unpleasant, and a risk for people sensitive to flashing lights.
     */
    private const val IDLE_SPEED = 10f

    // The glass look of the screens: how much a window is brighter at its top than at its bottom, how much darker its
    // edges are than its middle, and the strength of the white glint in its upper corner. (A white band that slid
    // across each window diagonally was tried and taken out.)
    private const val GLASS_TOP_LIFT = 0.30f
    private const val GLASS_EDGE_DARKEN = 0.40f
    private const val GLASS_GLINT = 0.35f


    // The colours of the two walls with the house lights up, as the room's own lights: the model's +x side
    // is washed in cyan and blue, the other in magenta and violet (scripts/build_panorama.py, build_lit_lights)
    private val IDLE_PLUS = arrayOf(floatArrayOf(0.0f, 0.90f, 1.0f), floatArrayOf(0.22f, 0.10f, 1.0f))
    private val IDLE_MINUS = arrayOf(floatArrayOf(1.0f, 0.05f, 0.58f), floatArrayOf(0.62f, 0.10f, 1.0f))

    /**
     * What makes a window look like glass, worked out once for the size of its picture: the darker edges, the lighter
     * top and the corner glint.
     */
    private class GlassShape(val columns: Int, val rows: Int) {
        val edge = FloatArray(columns) {
            val across = Math.abs(2f * (it + 0.5f) / columns - 1f)
            1f - GLASS_EDGE_DARKEN * across * across * across
        }
        val lift = FloatArray(rows) { 1f + GLASS_TOP_LIFT * (0.5f - (it + 0.5f) / rows) }
        val glint = FloatArray(columns * rows)

        init {
            for (row in 0 until rows) {
                val v = (row + 0.5f) / rows                                 // 0 at the top of a window
                for (col in 0 until columns) {
                    val u = (col + 0.5f) / columns                          // 0..1 across the window
                    val gu = u - 0.18f
                    val gv = v - 0.10f
                    glint[row * columns + col] = GLASS_GLINT * exp(-(gu * gu + gv * gv) / 0.012f)
                }
            }
        }
    }

    private var glassShape: GlassShape? = null

    private fun glassOf(spec: Spec): GlassShape =
        glassShape?.takeIf { it.columns == spec.columns && it.rows == spec.rows }
            ?: GlassShape(spec.columns, spec.rows).also { glassShape = it }

    /**
     * One wall's strip of pictures with the house lights up, when no film is carried: slow bands of its two
     * saturated colours drift along the wall and up and down it, and each window looks like glass: lighter at the top,
     * darker at the edges, with a white glint in its upper corner.
     * [plusWall] is the model's +x wall ("Panel_P").
     */
    fun idlePixels(spec: Spec, now: Float, plusWall: Boolean): IntArray {
        val w = spec.textureW
        val h = spec.textureH
        val out = IntArray(w * h)
        val (a, b) = if (plusWall) IDLE_PLUS else IDLE_MINUS
        val glass = glassOf(spec)
        val rowZ = FloatArray(h) { spec.z1 - (it + 0.5f) / h * (spec.z1 - spec.z0) }
        for (panel in 0 until spec.panels) {
            val centreY = spec.firstYM + spec.pitchM * panel
            for (col in 0 until spec.columns) {
                val y = centreY + ((col + 0.5f) / spec.columns - 0.5f) * spec.widthM
                val edge = glass.edge[col]
                val driftA = now * IDLE_SPEED * 0.5f + y * 0.45f
                val driftB = now * IDLE_SPEED * 0.35f - y * 0.6f
                for (row in 0 until h) {
                    val z = rowZ[row]
                    val mix = 0.5f + 0.5f * kotlin.math.sin(driftA + z * 0.6f)
                    val level = IDLE_LEVEL * (0.8f + 0.2f * kotlin.math.sin(driftB + z * 0.25f)) * glass.lift[row] * edge
                    val white = glass.glint[row * spec.columns + col] * edge
                    val at = row * w + panel * spec.columns + col
                    out[at] = ScreenGlow.argb(
                        (a[0] + (b[0] - a[0]) * mix) * level + white,
                        (a[1] + (b[1] - a[1]) * mix) * level + white,
                        (a[2] + (b[2] - a[2]) * mix) * level + white, at)
                }
            }
        }
        return out
    }

    /** A history sized for the film's two side edges. */
    fun newHistory(): History = History(FilmColorSampler.SIDE_SEGMENTS * 3 * 2, spanSeconds = 14f)

    /**
     * One wall's strip of pictures as ARGB pixels, [Spec.textureW] x [Spec.textureH], top row first.
     * [leftEdge]: this wall takes the picture's left edge (else its right one). [shape] gives the light its
     * colour treatment, [gain] scales it. The windows look like glass: lighter at the top, darker at the edges, with a
     * glint in the upper corner (stronger on a bright picture than on a dark one).
     */
    fun pixels(
        history: History,
        now: Float,
        spec: Spec,
        leftEdge: Boolean,
        picture: ScreenGlow.Picture,
        shape: ScreenGlow.Spec,
        gain: Float,
    ): IntArray {
        val w = spec.textureW
        val h = spec.textureH
        val out = IntArray(w * h)
        val segments = FilmColorSampler.SIDE_SEGMENTS
        val moment = FloatArray(segments * 3 * 2)
        val edge = FloatArray(segments * 3)
        val rgb = FloatArray(3)
        val glass = glassOf(spec)
        val pictureTop = picture.centreZ + picture.halfH
        // Where each row falls between two segments of the edge: the same for every column
        val rowLow = IntArray(h)
        val rowFrac = FloatArray(h)
        for (row in 0 until h) {
            val z = spec.z1 - (row + 0.5f) / h * (spec.z1 - spec.z0)
            val down = ((pictureTop - z) / (2f * picture.halfH)).coerceIn(0f, 1f)
            val pos = (down * segments - 0.5f).coerceIn(0f, (segments - 1).toFloat())
            rowLow[row] = pos.toInt().coerceAtMost(segments - 2)
            rowFrac[row] = pos - rowLow[row]
        }
        for (panel in 0 until spec.panels) {
            val centreY = spec.firstYM + spec.pitchM * panel
            for (col in 0 until spec.columns) {
                val y = centreY + ((col + 0.5f) / spec.columns - 0.5f) * spec.widthM
                history.at(now - y / spec.speedMps, moment)
                moment.copyInto(edge, 0, if (leftEdge) 0 else segments * 3, if (leftEdge) segments * 3 else segments * 6)
                // The colour treatment is done once for each segment, not for each pixel
                for (s in 0 until segments) {
                    rgb[0] = edge[s * 3]; rgb[1] = edge[s * 3 + 1]; rgb[2] = edge[s * 3 + 2]
                    ScreenGlow.shapeColour(rgb, shape)
                    edge[s * 3] = rgb[0]; edge[s * 3 + 1] = rgb[1]; edge[s * 3 + 2] = rgb[2]
                }
                val k = spec.strength * gain * exp(-y / spec.reachM)
                val across = glass.edge[col]
                for (row in 0 until h) {
                    val i = rowLow[row] * 3
                    val f = rowFrac[row]
                    val at = row * w + panel * spec.columns + col
                    val r = edge[i] + (edge[i + 3] - edge[i]) * f
                    val g = edge[i + 1] + (edge[i + 4] - edge[i + 1]) * f
                    val b = edge[i + 2] + (edge[i + 5] - edge[i + 2]) * f
                    val shade = k * glass.lift[row] * across
                    // The glint is the picture lighting the glass: none on a black picture, more on a bright one
                    val bright = minOf(1f, (0.2126f * r + 0.7152f * g + 0.0722f * b) * 2f)
                    val white = glass.glint[row * spec.columns + col] * across * k * bright
                    out[at] = ScreenGlow.argb(r * shade + white, g * shade + white, b * shade + white, at)
                }
            }
        }
        return out
    }
}
