package com.quest.jellyquest

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Log
import com.meta.spatial.core.Entity
import com.meta.spatial.runtime.AddressMode
import com.meta.spatial.runtime.BlendMode
import com.meta.spatial.runtime.DepthWrite
import com.meta.spatial.runtime.Filter
import com.meta.spatial.runtime.MaterialSidedness
import com.meta.spatial.runtime.SamplerConfig
import com.meta.spatial.runtime.SceneMaterial
import com.meta.spatial.runtime.SceneMesh
import com.meta.spatial.runtime.SceneTexture
import com.meta.spatial.runtime.SortOrder
import com.meta.spatial.toolkit.SceneObjectSystem
import kotlin.math.exp

/**
 * Plays the animated lights of a room model: the neon strips, blades and indicators that
 * the room's build script left out of the baked textures and gave a material of their own
 * (see [LightPatterns]), and the wall glow the film throws around the screen
 * ([ScreenGlow]). The rest of the room is a baked texture and does not change.
 *
 * The engine renders a material's own colour as black, so every light is given a
 * one-pixel texture of its own and it is that texture's colour which is changed.
 */
class RoomLights(private val sceneObjects: () -> SceneObjectSystem?) {

    private class Channel(val texture: SceneTexture, val spec: LightSpec) {
        /** Lights of the room's main strips take the film's colour; blades and indicators keep theirs. */
        val followsFilm = spec.pattern == "breathe" || spec.pattern == "flicker"
    }

    private class Bound(
        val channels: List<Channel>,
        val glow: SceneMaterial?,
        val floor: SceneMaterial?,
        val wallLeft: SceneMaterial?,
        val wallRight: SceneMaterial?,
        val ceiling: SceneMaterial?,
        val ceilingFront: SceneMaterial?,
        val top: SceneMaterial? = null,
    ) {
        var topTexture: SceneTexture? = null
        var glowTexture: SceneTexture? = null
        var floorTexture: SceneTexture? = null
        var ceilingFrontTexture: SceneTexture? = null
        var wallLeftTexture: SceneTexture? = null
        var wallRightTexture: SceneTexture? = null
        var ceilingTexture: SceneTexture? = null
    }

    private val bound = HashMap<Entity, Bound>()
    private var lastUpdateSeconds = -1f
    private var lastBindAttemptSeconds = -100f
    private var lastGlowSeconds = -100f
    private var lastWaveSeconds = -100f

    // The last glow painted, to skip a repaint that would change nothing, and the mask it used
    private var lastPainted: EdgeColors? = null
    private var lastPaintedStrength = -1f
    private var lastPaintedPicture: ScreenGlow.Picture? = null
    private var glowMask: ScreenGlow.Mask? = null

    /** What the film's edges look like now; the colours shown ease toward it. Null: no film. */
    private var filmTarget: EdgeColors? = null
    private val filmShown = EdgeColors.black()
    private var followAmount = 0f
    private var glowDrawnBlack = false

    // What the user chose (see LightOptions): halo and wave strengths, and whether the wave reacts to the sound
    var haloGain = 1f
    var waveGain = 1f
    var reactToSound = true

    /** The house lights are up (the film is paused): the lights are back to their own colours. */
    var houseLightsUp = false

    // Flashes the wave carries out: a cut of the picture, a beat of the bass
    private val pulse = PulseEnvelope()
    private val beat = BeatDetector()
    private var bassLevel = 0f
    private val previousAverage = FloatArray(3)
    private var hadFilm = false

    /** The screen's light over the last seconds, which the wave reads back with a delay. */
    private val history = ColourHistory()
    private var lastLitSeconds = -100f

    /** The colours along the film's edges (about four times a second), or null when no film plays. */
    fun setFilmColors(colors: EdgeColors?) {
        // A cut: the picture's overall colour jumps from one reading to the next
        if (colors != null && hadFilm && reactToSound) {
            var jump = 0f
            for (c in 0..2) jump += Math.abs(colors.average[c] - previousAverage[c])
            if (jump > CUT_THRESHOLD) pulse.trigger(CUT_PULSE)
        }
        if (colors != null) colors.average.copyInto(previousAverage)
        hadFilm = colors != null
        filmTarget = colors
    }

    /** How strong the film's bass is right now (0..1), read each frame while a film plays. */
    fun setBassLevel(level: Float) {
        bassLevel = level
    }

    /**
     * Set every light of the room shown by [entity] to its colour at [timeSeconds].
     * Safe to call every frame: it does nothing until the model is loaded and at most
     * 30 times a second after that.
     */
    fun update(entity: Entity?, timeSeconds: Float, spec: ScreenGlow.Spec, pictureOf: () -> ScreenGlow.Picture = { spec.nominal }) {
        if (entity == null) return
        if (timeSeconds - lastUpdateSeconds < MIN_STEP_SECONDS && timeSeconds >= lastUpdateSeconds) return
        val room = bound[entity] ?: bind(entity, timeSeconds) ?: return
        val dt = if (lastUpdateSeconds < 0f || timeSeconds < lastUpdateSeconds) 0f
        else (timeSeconds - lastUpdateSeconds).coerceAtMost(0.5f)
        lastUpdateSeconds = timeSeconds

        // Ease toward the film's colours (or toward black once it is over)
        val ease = 1f - exp(-dt * EASE_PER_SECOND)
        FilmColorSampler.blendInto(filmShown, filmTarget ?: BLACK, ease)
        // The lights follow the film only while it is being shown: with the house lights up (a pause)
        // they go back to their own colours
        val following = filmTarget != null && haloGain > 0f && !houseLightsUp
        followAmount += ((if (following) FOLLOW_AMOUNT else 0f) - followAmount) * ease
        pulse.step(dt)
        if (reactToSound && filmTarget != null && !houseLightsUp && beat.update(bassLevel, dt)) pulse.trigger(BEAT_PULSE)

        val tint = FloatArray(3)
        for (c in room.channels) {
            val k = LightPatterns.brightness(c.spec.pattern, timeSeconds, c.spec.index)
            tint[0] = c.spec.r; tint[1] = c.spec.g; tint[2] = c.spec.b
            if (c.followsFilm && followAmount > 0.001f) {
                ScreenGlow.followedColour(floatArrayOf(c.spec.r, c.spec.g, c.spec.b), filmShown.average, followAmount, tint)
                // While they follow the film they are softer than the lights of the room: the wall behind
                // them is dark, and a bright lamp there draws the eye away from the picture
                val soften = 1f - (followAmount / FOLLOW_AMOUNT).coerceIn(0f, 1f) * (1f - FOLLOW_LEVEL)
                for (i in 0..2) tint[i] *= soften
            }
            c.texture.clear(tint[0] * k, tint[1] * k, tint[2] * k, 1f)
        }
        // What the screen is giving off now, to be seen further back in the room a moment later
        val screenLight = filmShown.average.copyOf()
        ScreenGlow.shapeColour(screenLight, spec)
        val flash = 1f + PULSE_GAIN * pulse.value
        for (c in 0..2) screenLight[c] *= flash
        history.add(timeSeconds, screenLight)
        updateGlow(room, timeSeconds, spec, pictureOf)
    }

    private fun due(now: Float, last: Float, step: Float) = now - last >= step || now < last

    /** Whether the glow would look different from the last one painted (the film's colours, strength or picture moved). */
    private fun glowChanged(strength: Float, picture: ScreenGlow.Picture): Boolean {
        val last = lastPainted ?: return true
        if (strength != lastPaintedStrength || picture != lastPaintedPicture) return true
        fun differs(a: FloatArray, b: FloatArray): Boolean {
            for (i in a.indices) if (Math.abs(a[i] - b[i]) > UNCHANGED_EPSILON) return true
            return false
        }
        return differs(filmShown.top, last.top) || differs(filmShown.left, last.left) ||
            differs(filmShown.right, last.right) || differs(filmShown.bottom, last.bottom) ||
            differs(filmShown.average, last.average)
    }

    /**
     * Redraw the wave and the wall glow a few times a second (the glow only when it has changed),
     * and leave them black once the film is over.
     */
    private fun updateGlow(room: Bound, timeSeconds: Float, spec: ScreenGlow.Spec, pictureOf: () -> ScreenGlow.Picture) {
        val wave = spec.wave
        val hasWave = wave != null && (room.wallLeft != null || room.wallRight != null || room.ceiling != null)
        if (room.glow == null && room.floor == null && room.ceilingFront == null && room.top == null && !hasWave) return
        val lit = filmTarget != null || filmShown.average.any { it > 0.004f }
        if (lit) lastLitSeconds = timeSeconds
        // The wave goes on a while after the film: the last light still has to reach the back
        val waveBusy = hasWave && timeSeconds - lastLitSeconds < WAVE_TAIL_SECONDS
        if (!lit && glowDrawnBlack && !waveBusy) return

        if (wave != null && hasWave && due(timeSeconds, lastWaveSeconds, WAVE_STEP_SECONDS)) {
            lastWaveSeconds = timeSeconds
            val walls = LightWave.wallPixels(history, timeSeconds, wave, waveGain)
            room.wallLeft?.let { room.wallLeftTexture = paint(it, walls, wave.columns, wave.wallRows, room.wallLeftTexture) }
            room.wallRight?.let { room.wallRightTexture = paint(it, walls, wave.columns, wave.wallRows, room.wallRightTexture) }
            room.ceiling?.let {
                room.ceilingTexture = paint(it, LightWave.ceilingPixels(history, timeSeconds, wave, waveGain),
                    wave.columns, wave.ceilingRows, room.ceilingTexture)
            }
        }

        if ((room.glow != null || room.floor != null || room.ceilingFront != null || room.top != null) &&
            due(timeSeconds, lastGlowSeconds, GLOW_STEP_SECONDS)) {
            lastGlowSeconds = timeSeconds
            val strength = if (lit) spec.strength * haloGain else 0f
            val picture = pictureOf()
            if (glowChanged(strength, picture)) {
                room.glow?.let { material ->
                    val m = glowMask?.takeIf { it.spec == spec && it.picture == picture }
                        ?: ScreenGlow.mask(spec, picture, MIRROR_GLOW_X).also { glowMask = it }
                    val pixels = ScreenGlow.pixels(filmShown, strength, spec, MIRROR_GLOW_X, picture, m)
                    room.glowTexture = paint(material, pixels, spec.textureW, spec.textureH, room.glowTexture)
                }
                val floor = spec.floor
                if (floor != null) room.floor?.let { material ->
                    val pixels = ScreenGlow.floorPixels(filmShown, strength, floor, MIRROR_GLOW_X, picture)
                    room.floorTexture = paint(material, pixels, floor.textureW, floor.textureH, room.floorTexture)
                }
                val ceilingSpec = spec.ceiling
                if (ceilingSpec != null) room.ceilingFront?.let { material ->
                    val pixels = ScreenGlow.ceilingPixels(filmShown, strength, spec, ceilingSpec, MIRROR_GLOW_X, picture)
                    room.ceilingFrontTexture = paint(material, pixels, ceilingSpec.textureW, ceilingSpec.textureH, room.ceilingFrontTexture)
                }
                val topSpec = spec.top
                if (topSpec != null) room.top?.let { material ->
                    val pixels = ScreenGlow.topPixels(filmShown, strength, spec, topSpec, MIRROR_GLOW_X, picture)
                    room.topTexture = paint(material, pixels, topSpec.textureW, topSpec.textureH, room.topTexture)
                }
                lastPainted = filmShown.copy()
                lastPaintedStrength = strength
                lastPaintedPicture = picture
            }
            glowDrawnBlack = !lit
        }
    }

    /** Give [material] a texture made of [pixels], and drop the one it had. */
    private fun paint(material: SceneMaterial, pixels: IntArray, w: Int, h: Int, old: SceneTexture?): SceneTexture {
        val fresh = SceneTexture(Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888), GLOW_SAMPLER)
        material.setAlbedoTexture(fresh)
        old?.destroy()
        return fresh
    }

    /** Light added on top of what is behind it: black adds nothing. */
    private fun makeAdditive(material: SceneMaterial) {
        material.setBlendMode(BlendMode.ADDITIVE)
        material.setDepthWrite(DepthWrite.DISABLE)
        material.setSidedness(MaterialSidedness.DOUBLE_SIDED)
        material.setSortOrder(SortOrder.TRANSLUCENT)
    }

    /** Forget the models: their materials are gone once the entities are destroyed. */
    fun reset() {
        bound.values.forEach { room ->
            room.channels.forEach { it.texture.destroy() }
            room.glowTexture?.destroy()
            room.floorTexture?.destroy()
            room.ceilingFrontTexture?.destroy()
            room.topTexture?.destroy()
            room.wallLeftTexture?.destroy()
            room.wallRightTexture?.destroy()
            room.ceilingTexture?.destroy()
        }
        bound.clear()
        history.clear()
        lastPainted = null
        glowMask = null
        glowDrawnBlack = false
    }

    /** Find the lights in the model, or null while it is still loading (tried twice a second). */
    private fun bind(entity: Entity, now: Float): Bound? {
        if (now - lastBindAttemptSeconds < 0.5f && now >= lastBindAttemptSeconds) return null
        lastBindAttemptSeconds = now
        val future = sceneObjects()?.getSceneObject(entity) ?: return null
        if (!future.isDone) return null
        val mesh: SceneMesh = try {
            future.get().mesh
        } catch (e: Exception) {
            Log.w(TAG, "Room model has no scene object yet: ${e.message}")
            return null
        } ?: return null
        val materials = mesh.materials ?: return null
        val channels = ArrayList<Channel>()
        var glow: SceneMaterial? = null
        var floor: SceneMaterial? = null
        var ceilingFront: SceneMaterial? = null
        var top: SceneMaterial? = null
        var wallLeft: SceneMaterial? = null
        var wallRight: SceneMaterial? = null
        var ceiling: SceneMaterial? = null
        materials.forEachIndexed { i, material ->
            val name = mesh.getMaterialName(i)
            if (name == WALL_LEFT_MATERIAL || name == WALL_RIGHT_MATERIAL || name == CEILING_MATERIAL) {
                makeAdditive(material)
                when (name) {
                    WALL_LEFT_MATERIAL -> wallLeft = material
                    WALL_RIGHT_MATERIAL -> wallRight = material
                    else -> ceiling = material
                }
                return@forEachIndexed
            }
            if (name == GLOW_MATERIAL) {
                makeAdditive(material)
                glow = material
                return@forEachIndexed
            }
            if (name == CEILING_FRONT_MATERIAL) {
                makeAdditive(material)
                ceilingFront = material
                return@forEachIndexed
            }
            if (name == TOP_MATERIAL) {
                makeAdditive(material)
                top = material
                return@forEachIndexed
            }
            if (name == FLOOR_MATERIAL) {
                makeAdditive(material)
                floor = material
                return@forEachIndexed
            }
            val spec = LightPatterns.parse(name) ?: return@forEachIndexed
            val texture = SceneTexture(Color.valueOf(1f, 1f, 1f, 1f), SAMPLER)
            material.setAlbedoTexture(texture)
            channels += Channel(texture, spec)
        }
        Log.i(TAG, "Animated lights bound: ${channels.size} (of ${materials.size} materials), " +
            "glow ${glow != null}, floor ${floor != null}, wave panels " +
            "${listOfNotNull(wallLeft, wallRight, ceiling).size}")
        return Bound(channels, glow, floor, wallLeft, wallRight, ceiling, ceilingFront, top).also { bound[entity] = it }
    }

    private companion object {
        const val TAG = "RoomLights"
        const val GLOW_MATERIAL = "Glow_Screen"
        const val FLOOR_MATERIAL = "Glow_Floor"
        const val CEILING_FRONT_MATERIAL = "Glow_CeilingFront"
        const val TOP_MATERIAL = "Glow_Top"
        // The wave's panels (scripts/build_theater.py)
        const val WALL_LEFT_MATERIAL = "Glow_WallL"
        const val WALL_RIGHT_MATERIAL = "Glow_WallR"
        const val CEILING_MATERIAL = "Glow_Ceiling"
        const val WAVE_TAIL_SECONDS = 4f
        // A cut is a jump of the picture's overall colour this big (the three channels added up)
        const val CUT_THRESHOLD = 0.45f
        const val CUT_PULSE = 1f
        const val BEAT_PULSE = 0.7f
        // At the top of a flash the wave carries this much more light
        const val PULSE_GAIN = 0.9f
        const val MIN_STEP_SECONDS = 1f / 30f
        const val GLOW_STEP_SECONDS = 0.066f   // about 15 times a second
        const val WAVE_STEP_SECONDS = 0.1f      // the wave moves slowly: 10 times a second is smooth
        const val UNCHANGED_EPSILON = 0.003f
        const val EASE_PER_SECOND = 8f
        const val FOLLOW_AMOUNT = 0.55f   // how far the lights take the film's hue (they keep some of their warm own)
        const val FOLLOW_LEVEL = 0.5f     // how bright they are while following it, against their own level
        // Whether the model's x axis runs the other way from the picture's left and right
        const val MIRROR_GLOW_X = true
        val BLACK = EdgeColors.black()
        val SAMPLER = SamplerConfig(Filter.NEAREST, Filter.NEAREST, Filter.NEAREST,
            AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE, 0f)
        val GLOW_SAMPLER = SamplerConfig(Filter.LINEAR, Filter.LINEAR, Filter.NEAREST,
            AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE, 0f)
    }
}
