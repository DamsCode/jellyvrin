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
        speedMps = 24f, reachM = 60f, strength = 1.5f,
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
    private const val IDLE_LEVEL = 0.9f

    /**
     * How fast the resting colours move, as a multiple of a slow drift (a colour cycle every 12 s). At 10 a point
     * of the wall changes colour about once a second. Do not go much beyond 30: a whole wall flickering faster than
     * about three times a second is unpleasant, and a risk for people sensitive to flashing lights.
     */
    private const val IDLE_SPEED = 10f

    // The colours of the two walls with the house lights up, as the room's own lights: the model's +x side
    // is washed in cyan and blue, the other in magenta and violet (scripts/build_panorama.py, build_lit_lights)
    private val IDLE_PLUS = arrayOf(floatArrayOf(0.05f, 0.85f, 1.0f), floatArrayOf(0.30f, 0.25f, 1.0f))
    private val IDLE_MINUS = arrayOf(floatArrayOf(1.0f, 0.12f, 0.62f), floatArrayOf(0.60f, 0.20f, 1.0f))

    /**
     * One wall's strip of pictures with the house lights up, when no film is carried: slow bands of its two
     * colours drift along the wall and up and down it. [plusWall] is the model's +x wall ("Panel_P").
     */
    fun idlePixels(spec: Spec, now: Float, plusWall: Boolean): IntArray {
        val w = spec.textureW
        val h = spec.textureH
        val out = IntArray(w * h)
        val (a, b) = if (plusWall) IDLE_PLUS else IDLE_MINUS
        // What depends on the row only
        val rowZ = FloatArray(h) { spec.z1 - (it + 0.5f) / h * (spec.z1 - spec.z0) }
        for (panel in 0 until spec.panels) {
            val centreY = spec.firstYM + spec.pitchM * panel
            for (col in 0 until spec.columns) {
                val y = centreY + ((col + 0.5f) / spec.columns - 0.5f) * spec.widthM
                val driftA = now * IDLE_SPEED * 0.5f + y * 0.45f
                val driftB = now * IDLE_SPEED * 0.35f - y * 0.6f
                for (row in 0 until h) {
                    val z = rowZ[row]
                    val mix = 0.5f + 0.5f * kotlin.math.sin(driftA + z * 0.6f)
                    val level = IDLE_LEVEL * (0.75f + 0.25f * kotlin.math.sin(driftB + z * 0.25f))
                    out[row * w + panel * spec.columns + col] = ScreenGlow.argb(
                        (a[0] + (b[0] - a[0]) * mix) * level,
                        (a[1] + (b[1] - a[1]) * mix) * level,
                        (a[2] + (b[2] - a[2]) * mix) * level,
                        row * w + panel * spec.columns + col)
                }
            }
        }
        return out
    }

    /** How bright the carried-on picture is, as a share of the picture itself (1 = as bright as the screen near it). */
    private const val PICTURE_STRENGTH = 1.0f

    /** The distance over which the picture's detail fades into plain colour: the further windows are blurred away. */
    private const val DETAIL_REACH_M = 10f

    /** Each window further from the screen shows less of the strip, stretched wider: this much less for each window. */
    private const val STRETCH_PER_WINDOW = 0.4f

    /**
     * One wall's strip of windows as the picture carried on: every window shows the outer strip of the picture
     * [strip] (see [EdgeColors.leftPicture]; column 0 is the picture's own edge) the same way round, with the picture's
     * edge on the side of the window nearest the screen and the picture's inside toward the back, as a mirror would
     * show it. (An earlier version bounced the strip back and forth along the wall, so that every other window showed
     * it the wrong way round.) The further a window is from the screen, the less of the strip it shows, stretched wider
     * and fading into the strip's mean colour of that height: the near windows show the scene's shapes, softly, the far
     * ones only its colours. No delay: the sides follow the picture as it is now. The colours are the picture's own,
     * as bright as the picture itself near the screen (none of the livelier tint that the room's lights take from
     * it, which made the windows look like lamps beside the screen, not like a continuation of it); [gain] scales
     * them.
     */
    fun picturePixels(
        strip: FloatArray,
        spec: Spec,
        picture: ScreenGlow.Picture,
        gain: Float,
    ): IntArray {
        val pw = FilmColorSampler.PICTURE_W
        val ph = FilmColorSampler.PICTURE_H
        val w = spec.textureW
        val h = spec.textureH
        val out = IntArray(w * h)
        val shaped = strip
        // The mean colour of each row of the strip: what the far windows show
        val mean = FloatArray(ph * 3)
        for (row in 0 until ph) for (col in 0 until pw) for (c in 0..2) mean[row * 3 + c] += shaped[(row * pw + col) * 3 + c] / pw
        // Where each texture row falls between two rows of the strip: the same for every column
        val pictureTop = picture.centreZ + picture.halfH
        val rowLow = IntArray(h)
        val rowFrac = FloatArray(h)
        for (row in 0 until h) {
            val z = spec.z1 - (row + 0.5f) / h * (spec.z1 - spec.z0)
            val down = ((pictureTop - z) / (2f * picture.halfH)).coerceIn(0f, 1f)
            val pos = (down * ph - 0.5f).coerceIn(0f, (ph - 1).toFloat())
            rowLow[row] = pos.toInt().coerceAtMost(ph - 2)
            rowFrac[row] = pos - rowLow[row]
        }
        val startY = spec.firstYM - spec.widthM / 2f
        for (panel in 0 until spec.panels) {
            val centreY = spec.firstYM + spec.pitchM * panel
            for (col in 0 until spec.columns) {
                val y = centreY + ((col + 0.5f) / spec.columns - 0.5f) * spec.widthM
                // Across the window, from the side nearest the screen: the strip from its edge inward, the same in every
                // window but stretched more the further the window is
                val across = (col + 0.5f) / spec.columns
                val u = across / (1f + STRETCH_PER_WINDOW * panel) * (pw - 1)
                val c0 = u.toInt().coerceAtMost(pw - 2)
                val fc = u - c0
                val detail = exp(-(y - startY).coerceAtLeast(0f) / DETAIL_REACH_M)
                val k = PICTURE_STRENGTH * gain * exp(-y / spec.reachM)
                for (row in 0 until h) {
                    val r0 = rowLow[row]
                    val fr = rowFrac[row]
                    val a = (r0 * pw + c0) * 3
                    val b = a + 3
                    val c = a + pw * 3
                    val d = c + 3
                    val at = row * w + panel * spec.columns + col
                    var rr = 0f
                    var gg = 0f
                    var bb = 0f
                    for (ch in 0..2) {
                        val top = shaped[a + ch] + (shaped[b + ch] - shaped[a + ch]) * fc
                        val bottom = shaped[c + ch] + (shaped[d + ch] - shaped[c + ch]) * fc
                        val sharp = top + (bottom - top) * fr
                        val flat = mean[r0 * 3 + ch] + (mean[(r0 + 1) * 3 + ch] - mean[r0 * 3 + ch]) * fr
                        val v = (flat + (sharp - flat) * detail) * k
                        when (ch) { 0 -> rr = v; 1 -> gg = v; else -> bb = v }
                    }
                    out[at] = ScreenGlow.argb(rr, gg, bb, at)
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
     * colour treatment, [gain] scales it.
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
                for (row in 0 until h) {
                    val i = rowLow[row] * 3
                    val f = rowFrac[row]
                    val at = row * w + panel * spec.columns + col
                    out[at] = ScreenGlow.argb(
                        (edge[i] + (edge[i + 3] - edge[i]) * f) * k,
                        (edge[i + 1] + (edge[i + 4] - edge[i + 1]) * f) * k,
                        (edge[i + 2] + (edge[i + 5] - edge[i + 2]) * f) * k, at)
                }
            }
        }
        return out
    }
}
