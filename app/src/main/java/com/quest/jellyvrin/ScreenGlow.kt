package com.quest.jellyvrin

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max

/**
 * The light the film throws on the wall around it, as the picture of a wall-sized panel
 * that the room model carries (the "Glow_Screen" material, scripts/build_capsule.py and
 * scripts/build_theater.py). The panel is drawn additively: black adds nothing, so only
 * the glow shows.
 *
 * The picture is made here from the colours along the film's edges: bright against the
 * screen, fading with the distance, in the colour of the nearest part of the picture.
 */
object ScreenGlow {

    /**
     * Where the film's picture actually is on the wall, in room metres. It is the
     * screen only for a picture of the screen's own shape; a wider or narrower film
     * leaves part of the screen empty, and the glow has to start from the picture's edge.
     */
    data class Picture(val halfW: Float, val halfH: Float, val centreZ: Float)

    /**
     * One room's glow panel. [x0]..[x1] and [z0]..[z1] are its extent on the wall, in room
     * metres (x sideways from the centre line, z up); they must match the model's panel.
     * [reachM] is the distance over which the glow fades to a third. With [holeInPicture]
     * the panel is black where the picture is: for a panel that stands in front of the
     * picture's plane (in front of the drapes) rather than behind it.
     */
    data class Spec(
        val x0: Float,
        val x1: Float,
        val z0: Float,
        val z1: Float,
        val reachM: Float,
        val holeInPicture: Boolean,
        val textureW: Int,
        val textureH: Int,
        /** The picture when the film has the screen's own shape. */
        val nominal: Picture,
        /** A glossy floor in front of the screen that mirrors the film's colours, if the room has one. */
        val floor: FloorPanel? = null,
        /** A ceiling panel in front of the screen, if the room has one. */
        val ceiling: CeilingPanel? = null,
        /** A sheet of light in front of the fascia above the screen, if the room has one. */
        val top: TopBand? = null,
        /** The side walls next to the screen ("Glow_SideP" and "Glow_SideM"), if the room carries the light on to them. */
        val sides: SidePanel? = null,
        /** Whether the wall glow fades out toward the top border of its panel (false when something continues it above). */
        val fadeTop: Boolean = true,
        /** How strong the wall glow is: 1 is the picture's own colour right against it. */
        val strength: Float = 0.9f,
        /** 1: the light dies off exponentially (a long soft tail); 2: like a Gaussian (a crisper band that ends). */
        val falloffPower: Float = 1f,
        /** The glow fades to nothing over this distance from the panel's own borders, so no edge shows. */
        val edgeFadeM: Float = 0f,
        /** Above 1, dim colours are dimmed more than bright ones: a dark picture gives a faint glow, not a haze. */
        val contrast: Float = 1f,
        /** Share of the white part of a colour (its dimmest channel) taken out: greys and beiges stop making a haze. */
        val whiteRemoval: Float = 0f,
        /** Above 1, colours are pushed away from grey before the white is taken out. */
        val saturation: Float = 1f,
        /** The colour wave that crosses the room, if the room has one (see LightWave). */
        val wave: LightWave.Spec? = null,
        /** Smooths the picture-edge colours along each edge, this many segments: blotches become gradients. */
        val edgeBlur: Float = 0f,
        /** Screens along the side walls that show the film's poster, if the room has them (see PanelWall). */
        val panels: PanelWall.Spec? = null,
        /**
         * Rounds the glow's shape. 0: the light spreads from the picture's rectangle, so its outline is a rectangle with
         * rounded corners, however far it goes. With a radius [cornerRoundM] the light spreads as if the picture were a
         * shorter bar with this much of its length turned into the roundness: the glow is brightest along the picture's
         * edges and dies off toward the corners, a soft oval and not a frame.
         */
        val cornerRoundM: Float = 0f,
        /**
         * When not negative, there is no wall glow below the picture's bottom edge (the lights that would show under the
         * screen), and it rises to its full strength over this many metres above that edge. Negative: the glow goes all
         * the way down. The stage's reflection of the picture is a panel of its own and stays.
         */
        val glowBottomFadeM: Float = -1f,
    )

    /**
     * The floor panel in front of the screen (the "Glow_Floor" material), room metres:
     * [x0]..[x1] sideways, [y0]..[y1] from the wall toward the audience. The reflection is
     * strongest at the foot of the screen and fades with the distance from it.
     */
    data class FloorPanel(
        val x0: Float,
        val x1: Float,
        val y0: Float,
        val y1: Float,
        val textureW: Int,
        val textureH: Int,
        /** Metres from the wall over which the reflection fades to a third. */
        val reachM: Float,
        /** How strong the reflection is next to the picture's own light. */
        val strength: Float,
    )

    /**
     * The ceiling in front of the screen (the "Glow_CeilingFront" material): it picks up the light of the
     * picture's top edge, which matters when the picture fills the wall and leaves no wall above it.
     * [y0]..[y1] are distances from the curved wall, [z] its height. The light fades with that distance
     * ([reachM]) and with how far below the ceiling the picture's top edge is ([liftReachM]).
     */
    data class CeilingPanel(
        val x0: Float,
        val x1: Float,
        val y0: Float,
        val y1: Float,
        val z: Float,
        val textureW: Int,
        val textureH: Int,
        val reachM: Float,
        val liftReachM: Float,
        val strength: Float,
        /** The light eases out to nothing over this distance before the panel's far edge, so no line shows there. */
        val farFadeM: Float = 0f,
    )

    /**
     * A sheet of light in front of the cove fascia above the screen (the "Glow_Top" material). From the
     * seats the fascia hides the wall glow behind it, which leaves a dark band right above a picture that
     * reaches the top of the wall. The sheet runs from [z0] to [z1] (height) at [depthM] from the curved
     * wall, picks up the colours of the picture's top edge, and is strongest right above the picture.
     */
    data class TopBand(
        val x0: Float,
        val x1: Float,
        val z0: Float,
        val z1: Float,
        val textureW: Int,
        val textureH: Int,
        /** Metres above the picture's top edge over which the light fades to a third. */
        val reachM: Float,
        val strength: Float,
    )
/**     * The strip of each side wall nearest the screen, which the light of the picture's side edge falls on: [y0]..[y1] from the     * screen wall toward the audience, [z0]..[z1] in height. The light is the colour of the picture's edge on that side at that     * height, strongest against the screen wall, dying off with the distance from it ([reachM]).     */    data class SidePanel(        val y0: Float,        val y1: Float,        val z0: Float,        val z1: Float,        val textureW: Int,        val textureH: Int,        val reachM: Float,        val strength: Float,    )

    /** scripts/build_capsule.py: GLOW_*; the screen of TheaterExperiences.kt "Night City Capsule". */
    val NIGHT_CITY = Spec(
        x0 = -3.4f, x1 = 3.4f, z0 = 0.15f, z1 = 3.0f,
        reachM = 0.7f, holeInPicture = false, textureW = 64, textureH = 28, edgeBlur = 2.1f,
        nominal = Picture(halfW = 1.8f, halfH = 1.0125f, centreZ = 0.75f + 1.0125f),
    )

    /**
     * scripts/build_theater.py: GLOW_* and FLOOR_GLOW_*; the screen of "Multiplex"
     * (14 m x 5.86 m; the picture starts at 1.15 m, the frame at 1 m). The wall panel stands just in front of the wall, behind
     * the picture's plane, so it is lit up to the picture's edge.
     */
    val MULTIPLEX = Spec(
        x0 = -8.9f, x1 = 8.9f, z0 = 0.1f, z1 = 9.95f,
        reachM = 1.3f, holeInPicture = false, textureW = 256, textureH = 128,
        // halfW is the picture's half-width seen from the front: 21 * sin(7 / 21), the arc of the curved screen
        nominal = Picture(halfW = 6.877f, halfH = 2.93f, centreZ = 1.15f + 2.93f),
        floor = FloorPanel(x0 = -7.4f, x1 = 7.4f, y0 = 0.05f, y1 = 1.25f,
            textureW = 512, textureH = 128, reachM = 1.1f, strength = 0.9f),
        // The wall glow goes up to the ceiling and carries on there: a picture that fills the wall leaves
        // no wall above it, only the ceiling to catch its light
        ceiling = CeilingPanel(x0 = -8.9f, x1 = 8.9f, y0 = 0.05f, y1 = 9.0f, z = 9.97f,
            textureW = 512, textureH = 192, reachM = 3.5f, liftReachM = 3.0f, strength = 1.5f, farFadeM = 5f),
        // The cove fascia (9.25-9.45 m, standing 0.62 m out) hides the wall glow from the seats: a sheet
        // of light in front of it keeps the band above the picture from going black
        top = TopBand(x0 = -8.9f, x1 = 8.9f, z0 = 9.05f, z1 = 9.98f, textureW = 512, textureH = 64,
            reachM = 0.9f, strength = 0.9f),
        fadeTop = false,
        // A wide picture fills the screen and leaves only a ring of wall to light: a bright band
        // that ends cleanly reads better there than a long haze
        strength = 1.15f, falloffPower = 1.5f, edgeFadeM = 1.2f, contrast = 1.5f,
        whiteRemoval = 0.45f, saturation = 1.15f, edgeBlur = 6.7f, wave = LightWave.MULTIPLEX,
    )

    /**
     * scripts/build_panorama.py: GLOW_* and FLOOR_GLOW_*; the screen of "Panorama" is the Multiplex's. Its wall glow
     * (the light that spills out round the picture, behind the black bezel) fills the wall between the pilasters, which
     * stand 0.4 m out of the side walls: x = +-8.09 m, 1 cm from their face. There is none on the ceiling in front of the screen. The walls and ceiling take the screen's colour as a wave, the stage
     * reflects it, and the screens along the side walls show the film's poster.
     */
    val PANORAMA = Spec(
        x0 = -8.09f, x1 = 8.09f, z0 = 0.1f, z1 = 9.95f,
        reachM = 1.8f, holeInPicture = false, textureW = 256, textureH = 128,
        nominal = MULTIPLEX.nominal,
        // No light on the ceiling in front of the screen: a first version had it and did not please
        // A long soft tail in the shape of an oval: a first version with a crisp band round the picture, ending sharply
        // at the pilasters, read as a lit rectangle
        strength = 0.85f, falloffPower = 1f, edgeFadeM = 0.15f, cornerRoundM = 2.5f,
        // No wall light under the screen: only the stage's reflection of the picture
        glowBottomFadeM = 0.5f,
        // The light carries on over the front of each side wall, between the screen and the first window: the colour of the
        // picture's edge on that side, dying off with the distance from the screen wall
        sides = SidePanel(y0 = 1.655f, y1 = 3.83f, z0 = 0f, z1 = 9.7f, textureW = 64, textureH = 128, reachM = 1.0f, strength = 0.6f),
        contrast = 1.15f, whiteRemoval = 0.15f, saturation = 1.3f, edgeBlur = 6.7f,
        panels = PanelWall.PANORAMA,
        // The walls and ceiling take the screen's colour, and the stage reflects it
        wave = LightWave.PANORAMA,
        floor = MULTIPLEX.floor,
    )

    /**
     * The glow as ARGB pixels, top row first. [strength] scales it (1 = the colour of the
     * picture right against the screen). [mirrorX] flips left and right, for a model whose
     * x axis runs the other way.
     */
    /**
     * How much of the picture's light each pixel of the wall glow gets: the fall-off with the
     * distance from the picture and the fade at the panel's borders, 0 where a panel in front
     * of the picture is cut out. It depends only on where the picture is, so it can be worked
     * out once and used for every picture painted until the picture moves.
     */
    class Mask(val spec: Spec, val picture: Picture, val mirrorX: Boolean, val weights: FloatArray)

    fun mask(spec: Spec, picture: Picture, mirrorX: Boolean): Mask {
        val w = spec.textureW
        val h = spec.textureH
        val weights = FloatArray(w * h)
        for (row in 0 until h) {
            val z = spec.z1 - (row + 0.5f) / h * (spec.z1 - spec.z0)
            for (col in 0 until w) {
                var x = spec.x0 + (col + 0.5f) / w * (spec.x1 - spec.x0)
                if (mirrorX) x = -x
                val dx = max(abs(x) - picture.halfW, 0f)
                val dz = max(abs(z - picture.centreZ) - picture.halfH, 0f)
                if (spec.holeInPicture && dx == 0f && dz == 0f) continue
                var weight = falloff(glowDistance(x, z, dx, dz, picture, spec) / spec.reachM, spec.falloffPower) *
                    edgeWindow(x, z, spec)
                if (spec.glowBottomFadeM >= 0f) {
                    // Nothing below the picture's bottom edge; full strength a little above it
                    val above = z - (picture.centreZ - picture.halfH)
                    if (above <= 0f) continue
                    if (spec.glowBottomFadeM > 0f) {
                        val t = (above / spec.glowBottomFadeM).coerceIn(0f, 1f)
                        weight *= t * t * (3f - 2f * t)
                    }
                }
                weights[row * w + col] = weight
            }
        }
        return Mask(spec, picture, mirrorX, weights)
    }

    /** [colors] with the spec's colour shaping applied to every colour of every edge. */
    internal fun shapedColors(colors: EdgeColors, spec: Spec): EdgeColors {
        val smoothed = if (spec.edgeBlur > 0f) colors.blurred(spec.edgeBlur) else colors
        val shaped = smoothed.copy()
        val rgb = FloatArray(3)
        fun shape(values: FloatArray) {
            for (i in 0 until values.size / 3) {
                rgb[0] = values[i * 3]; rgb[1] = values[i * 3 + 1]; rgb[2] = values[i * 3 + 2]
                shapeColour(rgb, spec)
                values[i * 3] = rgb[0]; values[i * 3 + 1] = rgb[1]; values[i * 3 + 2] = rgb[2]
            }
        }
        shape(shaped.top); shape(shaped.left); shape(shaped.right); shape(shaped.bottom)
        shape(shaped.average)
        return shaped
    }

    fun pixels(
        colors: EdgeColors,
        strength: Float,
        spec: Spec = NIGHT_CITY,
        mirrorX: Boolean = false,
        picture: Picture = spec.nominal,
        mask: Mask? = null,
    ): IntArray {
        val w = spec.textureW
        val h = spec.textureH
        val out = IntArray(w * h)
        val usable = mask?.takeIf { it.spec == spec && it.picture == picture && it.mirrorX == mirrorX }
            ?: mask(spec, picture, mirrorX)
        val shaped = shapedColors(colors, spec)
        val rgb = FloatArray(3)
        for (row in 0 until h) {
            val z = spec.z1 - (row + 0.5f) / h * (spec.z1 - spec.z0)
            for (col in 0 until w) {
                val weight = usable.weights[row * w + col]
                if (weight <= 0f) {
                    out[row * w + col] = argb(0f, 0f, 0f)
                    continue
                }
                var x = spec.x0 + (col + 0.5f) / w * (spec.x1 - spec.x0)
                if (mirrorX) x = -x
                colourAt(shaped, x, z, rgb, picture)
                val k = strength * weight
                out[row * w + col] = argb(rgb[0] * k, rgb[1] * k, rgb[2] * k, row * w + col)
            }
        }
        return out
    }

    /**
     * The reflection of the film on the floor panel as ARGB pixels, top row first (the row
     * farthest from the screen). Each column takes the colour of the picture's bottom edge
     * above it; beyond the picture's sides the reflection fades out.
     */
    fun floorPixels(
        colors: EdgeColors,
        strength: Float,
        floor: FloorPanel,
        mirrorX: Boolean = false,
        picture: Picture,
    ): IntArray {
        val w = floor.textureW
        val h = floor.textureH
        val out = IntArray(w * h)
        val rgb = FloatArray(3)
        for (row in 0 until h) {
            // Row 0 is the far end (y1); the last row is against the screen (y0)
            val y = floor.y1 - (row + 0.5f) / h * (floor.y1 - floor.y0)
            val depth = exp(-(y - floor.y0) / floor.reachM)
            for (col in 0 until w) {
                var x = floor.x0 + (col + 0.5f) / w * (floor.x1 - floor.x0)
                if (mirrorX) x = -x
                val across = ((x + picture.halfW) / (2 * picture.halfW)).coerceIn(0f, 1f)
                segmentColour(colors.bottom, FilmColorSampler.TOP_SEGMENTS, across, rgb)
                val aside = max(abs(x) - picture.halfW, 0f)
                val k = strength * floor.strength * depth * exp(-aside / 0.5f)
                out[row * w + col] = argb(rgb[0] * k, rgb[1] * k, rgb[2] * k, row * w + col)
            }
        }
        return out
    }

    /**
     * The ceiling's glow as ARGB pixels, top row first (the row farthest from the screen). Each
     * column takes the colour of the picture's top edge below it; beyond the picture's sides it fades.
     */
    fun ceilingPixels(
        colors: EdgeColors,
        strength: Float,
        spec: Spec,
        ceiling: CeilingPanel,
        mirrorX: Boolean = false,
        picture: Picture,
        shaped: EdgeColors? = null,
    ): IntArray {
        val w = ceiling.textureW
        val h = ceiling.textureH
        val out = IntArray(w * h)
        val top = (shaped ?: shapedColors(colors, spec)).top
        val rgb = FloatArray(3)
        // The nearer the picture's top edge is to the ceiling, the more light reaches it
        val lift = exp(-max(ceiling.z - (picture.centreZ + picture.halfH), 0f) / ceiling.liftReachM)
        for (row in 0 until h) {
            // Row 0 is the far end (y1); the last row is against the screen wall (y0)
            val y = ceiling.y1 - (row + 0.5f) / h * (ceiling.y1 - ceiling.y0)
            var depth = exp(-(y - ceiling.y0) / ceiling.reachM)
            if (ceiling.farFadeM > 0f) {
                val t = ((ceiling.y1 - y) / ceiling.farFadeM).coerceIn(0f, 1f)
                depth *= t * t * (3f - 2f * t)
            }
            for (col in 0 until w) {
                var x = ceiling.x0 + (col + 0.5f) / w * (ceiling.x1 - ceiling.x0)
                if (mirrorX) x = -x
                val across = ((x + picture.halfW) / (2 * picture.halfW)).coerceIn(0f, 1f)
                segmentColour(top, FilmColorSampler.TOP_SEGMENTS, across, rgb)
                val aside = max(abs(x) - picture.halfW, 0f)
                val edge = ((ceiling.x1 - abs(x)) / 1.2f).coerceIn(0f, 1f)
                val k = strength * ceiling.strength * depth * lift * exp(-aside / 0.8f) * edge * edge * (3f - 2f * edge)
                out[row * w + col] = argb(rgb[0] * k, rgb[1] * k, rgb[2] * k, row * w + col)
            }
        }
        return out
    }

    /**
     * The light on one side wall near the screen as ARGB pixels, top row first, the first column against the screen wall.
     * [leftEdge]: this wall takes the colours of the picture's left edge (else its right one). Each row takes the colour of the
     * edge at that height; the light dies off with the distance from the screen wall, and above and below the picture. With
     * a spec that has no wall glow under the picture ([Spec.glowBottomFadeM]) there is none here either.
     */
    fun sidePixels(
        colors: EdgeColors,
        strength: Float,
        spec: Spec,
        side: SidePanel,
        leftEdge: Boolean,
        picture: Picture,
        shaped: EdgeColors? = null,
    ): IntArray {
        val w = side.textureW
        val h = side.textureH
        val out = IntArray(w * h)
        val edge = (shaped ?: shapedColors(colors, spec)).let { if (leftEdge) it.left else it.right }
        val rgb = FloatArray(3)
        val pictureTop = picture.centreZ + picture.halfH
        val pictureBottom = picture.centreZ - picture.halfH
        for (row in 0 until h) {
            val z = side.z1 - (row + 0.5f) / h * (side.z1 - side.z0)
            // Beyond the picture's top and bottom the colour is that of its nearest end and the light fades
            val down = ((pictureTop - z) / (2f * picture.halfH)).coerceIn(0f, 1f)
            segmentColour(edge, FilmColorSampler.SIDE_SEGMENTS, down, rgb)
            val beyond = max(max(z - pictureTop, pictureBottom - z), 0f)
            var vertical = falloff(beyond / spec.reachM, spec.falloffPower)
            if (spec.glowBottomFadeM >= 0f) {
                val above = z - pictureBottom
                vertical *= if (above <= 0f) 0f else if (spec.glowBottomFadeM > 0f) {
                    val t = (above / spec.glowBottomFadeM).coerceIn(0f, 1f)
                    t * t * (3f - 2f * t)
                } else 1f
            }
            if (vertical <= 0f) {
                for (col in 0 until w) out[row * w + col] = argb(0f, 0f, 0f)
                continue
            }
            for (col in 0 until w) {
                val y = side.y0 + (col + 0.5f) / w * (side.y1 - side.y0)
                // Eases out at the far end of the strip, so that no line shows where it stops
                val fadeEnd = ((side.y1 - y) / 0.5f).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
                val k = strength * side.strength * vertical * exp(-(y - side.y0) / side.reachM) * fadeEnd
                out[row * w + col] = argb(rgb[0] * k, rgb[1] * k, rgb[2] * k, row * w + col)
            }
        }
        return out
    }

    /**
     * The sheet of light above the screen as ARGB pixels, top row first. Each column takes the colour of the
     * picture's top edge below it; the light fades with the height above that edge and beyond the picture's
     * sides, and eases out at the sheet's own borders.
     */
    fun topPixels(
        colors: EdgeColors,
        strength: Float,
        spec: Spec,
        band: TopBand,
        mirrorX: Boolean = false,
        picture: Picture,
        shaped: EdgeColors? = null,
    ): IntArray {
        val w = band.textureW
        val h = band.textureH
        val out = IntArray(w * h)
        val top = (shaped ?: shapedColors(colors, spec)).top
        val rgb = FloatArray(3)
        val pictureTop = picture.centreZ + picture.halfH
        for (row in 0 until h) {
            val z = band.z1 - (row + 0.5f) / h * (band.z1 - band.z0)
            val above = max(z - pictureTop, 0f)
            val vertical = falloff(above / band.reachM, spec.falloffPower)
            // Eases out at the very top, where the ceiling takes over
            val ease = ((band.z1 - z) / 0.25f).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
            for (col in 0 until w) {
                var x = band.x0 + (col + 0.5f) / w * (band.x1 - band.x0)
                if (mirrorX) x = -x
                val across = ((x + picture.halfW) / (2 * picture.halfW)).coerceIn(0f, 1f)
                segmentColour(top, FilmColorSampler.TOP_SEGMENTS, across, rgb)
                val aside = max(abs(x) - picture.halfW, 0f)
                val edge = ((band.x1 - abs(x)) / 1.2f).coerceIn(0f, 1f)
                val k = strength * band.strength * vertical * ease * exp(-aside / 0.8f) * edge * edge * (3f - 2f * edge)
                out[row * w + col] = argb(rgb[0] * k, rgb[1] * k, rgb[2] * k, row * w + col)
            }
        }
        return out
    }

    private val colourTmp = FloatArray(3)

    /** The colour of the picture nearest to the wall point ([x], [z]), into [out]. */
    internal fun colourAt(
        colors: EdgeColors,
        x: Float,
        z: Float,
        out: FloatArray,
        picture: Picture,
    ) {
        val dx = max(abs(x) - picture.halfW, 0f)
        val dzUp = max(z - picture.centreZ - picture.halfH, 0f)
        val dzDown = max(picture.centreZ - picture.halfH - z, 0f)
        val total = dx + dzUp + dzDown
        if (total < 1e-4f) {
            for (c in 0..2) out[c] = colors.average[c]
            return
        }
        val across = ((x + picture.halfW) / (2 * picture.halfW)).coerceIn(0f, 1f)
        val down = ((picture.centreZ + picture.halfH - z) / (2 * picture.halfH)).coerceIn(0f, 1f)
        val side = if (x < 0f) colors.left else colors.right
        val tmp = colourTmp
        for (c in 0..2) out[c] = 0f
        fun add(weight: Float, source: FloatArray, t: Float, count: Int) {
            if (weight <= 0f) return
            segmentColour(source, count, t, tmp)
            for (c in 0..2) out[c] += tmp[c] * weight / total
        }
        add(dzUp, colors.top, across, FilmColorSampler.TOP_SEGMENTS)
        add(dx, side, down, FilmColorSampler.SIDE_SEGMENTS)
        // Below the picture: the console. The whole picture's colour, a little subdued
        if (dzDown > 0f) for (c in 0..2) out[c] += colors.average[c] * 0.6f * dzDown / total
    }

    /**
     * A colour of the picture made into the colour of its light, in place: pushed away from
     * grey, stripped of its white part, then given the contrast curve, as the spec asks.
     */
    fun shapeColour(rgb: FloatArray, spec: Spec) {
        if (spec.saturation != 1f) {
            val luma = 0.2126f * rgb[0] + 0.7152f * rgb[1] + 0.0722f * rgb[2]
            for (c in 0..2) rgb[c] = (luma + (rgb[c] - luma) * spec.saturation).coerceIn(0f, 1f)
        }
        if (spec.whiteRemoval > 0f) {
            val white = minOf(rgb[0], rgb[1], rgb[2]) * spec.whiteRemoval
            for (c in 0..2) rgb[c] -= white
        }
        if (spec.contrast != 1f) {
            for (c in 0..2) rgb[c] = contrastCurve(rgb[c], spec.contrast)
        }
    }

    private const val CURVE_STEPS = 1024
    private var curvePower = 0f
    private var curve = FloatArray(0)

    /** [v] to the power [power], read from a table made for that power (a power is slow to work out for every pixel). */
    private fun contrastCurve(v: Float, power: Float): Float {
        if (power != curvePower) {
            curve = FloatArray(CURVE_STEPS + 1) { Math.pow(it / CURVE_STEPS.toDouble(), power.toDouble()).toFloat() }
            curvePower = power
        }
        val x = v.coerceIn(0f, 1f) * CURVE_STEPS
        val i = x.toInt().coerceAtMost(CURVE_STEPS - 1)
        return curve[i] + (curve[i + 1] - curve[i]) * (x - i)
    }

    /**
     * How far the point ([x], [z]) is from the picture, for the light to spread by: [dx] and [dz] are its distances
     * beyond the picture's sides and top or bottom. Level with an edge it is the distance to that edge; toward the
     * corners it is longer when the spec rounds the shape ([Spec.cornerRoundM]), so that the glow is an oval.
     */
    internal fun glowDistance(x: Float, z: Float, dx: Float, dz: Float, picture: Picture, spec: Spec): Float {
        val r = spec.cornerRoundM
        if (r <= 0f) return hypot(dx, dz)
        val ix = max(abs(x) - (picture.halfW - r), 0f)
        val iz = max(abs(z - picture.centreZ) - (picture.halfH - r), 0f)
        return max(hypot(ix, iz) - r, 0f)
    }

    /** How much light is left at [t] reaches from the picture's edge. */
    internal fun falloff(t: Float, power: Float): Float =
        if (power == 1f) exp(-t) else exp(-0.7f * Math.pow(t.toDouble(), power.toDouble()).toFloat())

    /** 1 well inside the panel, easing to 0 at its borders over the spec's edge fade. */
    internal fun edgeWindow(x: Float, z: Float, spec: Spec): Float {
        if (spec.edgeFadeM <= 0f) return 1f
        val nearest = minOf(x - spec.x0, spec.x1 - x, z - spec.z0, if (spec.fadeTop) spec.z1 - z else Float.MAX_VALUE)
        val t = (nearest / spec.edgeFadeM).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /** Colour at position [t] (0..1) along [count] segments, blended between neighbours' centres. */
    internal fun segmentColour(source: FloatArray, count: Int, t: Float, out: FloatArray) {
        val pos = (t * count - 0.5f).coerceIn(0f, (count - 1).toFloat())
        val i = pos.toInt().coerceAtMost(count - 2)
        val f = pos - i
        for (c in 0..2) out[c] = source[i * 3 + c] * (1 - f) + source[(i + 1) * 3 + c] * f
    }

    /**
     * A colour as an ARGB pixel. [index] (the pixel's place) picks a fixed grain of under one level that is
     * added before rounding: a soft dark gradient then does not break into visible bands. Black stays black.
     */
    internal fun argb(r: Float, g: Float, b: Float, index: Int = 0): Int {
        fun byte(v: Float, channel: Int): Int {
            val h = ((index * 73856093) xor (channel * 19349663)) * -1640531535
            val grain = ((h ushr 8) and 0xFFFF) / 65536f - 0.5f
            return (v.coerceIn(0f, 1f) * 255f + 0.5f + grain).toInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (byte(r, 0) shl 16) or (byte(g, 1) shl 8) or byte(b, 2)
    }

    /** The colour of a light that follows the film: the picture's hue at the light's own level. */
    fun followedColour(base: FloatArray, film: FloatArray, amount: Float, out: FloatArray) {
        val peak = max(film[0], max(film[1], film[2]))
        val level = max(base[0], max(base[1], base[2]))
        for (c in 0..2) {
            val hue = if (peak > 0.02f) film[c] / peak * level else base[c]
            out[c] = base[c] + (hue - base[c]) * amount
        }
    }
}
