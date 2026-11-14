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
    ) {
        var glowTexture: SceneTexture? = null
        var floorTexture: SceneTexture? = null
        var wallLeftTexture: SceneTexture? = null
        var wallRightTexture: SceneTexture? = null
        var ceilingTexture: SceneTexture? = null
    }

    private val bound = HashMap<Entity, Bound>()
    private var lastUpdateSeconds = -1f
    private var lastBindAttemptSeconds = -100f
    private var lastGlowSeconds = -100f

    /** What the film's edges look like now; the colours shown ease toward it. Null: no film. */
    private var filmTarget: EdgeColors? = null
    private val filmShown = EdgeColors.black()
    private var followAmount = 0f
    private var glowDrawnBlack = false

    /** The screen's light over the last seconds, which the wave reads back with a delay. */
    private val history = ColourHistory()
    private var lastLitSeconds = -100f

    /** The colours along the film's edges (about four times a second), or null when no film plays. */
    fun setFilmColors(colors: EdgeColors?) {
        filmTarget = colors
    }

    /**
     * Set every light of the room shown by [entity] to its colour at [timeSeconds].
     * Safe to call every frame: it does nothing until the model is loaded and at most
     * 30 times a second after that.
     */
    fun update(entity: Entity?, timeSeconds: Float, spec: ScreenGlow.Spec, picture: ScreenGlow.Picture = spec.nominal) {
        if (entity == null) return
        if (timeSeconds - lastUpdateSeconds < MIN_STEP_SECONDS && timeSeconds >= lastUpdateSeconds) return
        val room = bound[entity] ?: bind(entity, timeSeconds) ?: return
        val dt = if (lastUpdateSeconds < 0f || timeSeconds < lastUpdateSeconds) 0f
        else (timeSeconds - lastUpdateSeconds).coerceAtMost(0.5f)
        lastUpdateSeconds = timeSeconds

        // Ease toward the film's colours (or toward black once it is over)
        val ease = 1f - exp(-dt * EASE_PER_SECOND)
        FilmColorSampler.blendInto(filmShown, filmTarget ?: BLACK, ease)
        followAmount += ((if (filmTarget != null) FOLLOW_AMOUNT else 0f) - followAmount) * ease

        val tint = FloatArray(3)
        for (c in room.channels) {
            val k = LightPatterns.brightness(c.spec.pattern, timeSeconds, c.spec.index)
            tint[0] = c.spec.r; tint[1] = c.spec.g; tint[2] = c.spec.b
            if (c.followsFilm && followAmount > 0.001f) {
                ScreenGlow.followedColour(floatArrayOf(c.spec.r, c.spec.g, c.spec.b), filmShown.average, followAmount, tint)
            }
            c.texture.clear(tint[0] * k, tint[1] * k, tint[2] * k, 1f)
        }
        // What the screen is giving off now, to be seen further back in the room a moment later
        val screenLight = filmShown.average.copyOf()
        ScreenGlow.shapeColour(screenLight, spec)
        history.add(timeSeconds, screenLight)
        updateGlow(room, timeSeconds, spec, picture)
    }

    /** Redraw the wall glow and the wave a few times a second, and leave them black once the film is over. */
    private fun updateGlow(room: Bound, timeSeconds: Float, spec: ScreenGlow.Spec, picture: ScreenGlow.Picture) {
        val wave = spec.wave
        val hasWave = wave != null && (room.wallLeft != null || room.wallRight != null || room.ceiling != null)
        if (room.glow == null && room.floor == null && !hasWave) return
        if (timeSeconds - lastGlowSeconds < GLOW_STEP_SECONDS && timeSeconds >= lastGlowSeconds) return
        val lit = filmTarget != null || filmShown.average.any { it > 0.004f }
        if (lit) lastLitSeconds = timeSeconds
        // The wave goes on a while after the film: the last light still has to reach the back
        val waveBusy = hasWave && timeSeconds - lastLitSeconds < WAVE_TAIL_SECONDS
        if (!lit && glowDrawnBlack && !waveBusy) return
        lastGlowSeconds = timeSeconds
        if (wave != null && hasWave) {
            val walls = LightWave.wallPixels(history, timeSeconds, wave)
            room.wallLeft?.let { room.wallLeftTexture = paint(it, walls, wave.columns, wave.wallRows, room.wallLeftTexture) }
            room.wallRight?.let { room.wallRightTexture = paint(it, walls, wave.columns, wave.wallRows, room.wallRightTexture) }
            room.ceiling?.let {
                room.ceilingTexture = paint(it, LightWave.ceilingPixels(history, timeSeconds, wave),
                    wave.columns, wave.ceilingRows, room.ceilingTexture)
            }
        }
        val strength = if (lit) spec.strength else 0f
        room.glow?.let { material ->
            val pixels = ScreenGlow.pixels(filmShown, strength, spec, MIRROR_GLOW_X, picture)
            room.glowTexture = paint(material, pixels, spec.textureW, spec.textureH, room.glowTexture)
        }
        val floor = spec.floor
        if (floor != null) room.floor?.let { material ->
            val pixels = ScreenGlow.floorPixels(filmShown, strength, floor, MIRROR_GLOW_X, picture)
            room.floorTexture = paint(material, pixels, floor.textureW, floor.textureH, room.floorTexture)
        }
        glowDrawnBlack = !lit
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
            room.wallLeftTexture?.destroy()
            room.wallRightTexture?.destroy()
            room.ceilingTexture?.destroy()
        }
        bound.clear()
        history.clear()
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
        return Bound(channels, glow, floor, wallLeft, wallRight, ceiling).also { bound[entity] = it }
    }

    private companion object {
        const val TAG = "RoomLights"
        const val GLOW_MATERIAL = "Glow_Screen"
        const val FLOOR_MATERIAL = "Glow_Floor"
        // The wave's panels (scripts/build_theater.py)
        const val WALL_LEFT_MATERIAL = "Glow_WallL"
        const val WALL_RIGHT_MATERIAL = "Glow_WallR"
        const val CEILING_MATERIAL = "Glow_Ceiling"
        const val WAVE_TAIL_SECONDS = 4f
        const val MIN_STEP_SECONDS = 1f / 30f
        const val GLOW_STEP_SECONDS = 0.05f
        const val EASE_PER_SECOND = 8f
        const val FOLLOW_AMOUNT = 0.8f
        // Whether the model's x axis runs the other way from the picture's left and right
        const val MIRROR_GLOW_X = true
        val BLACK = EdgeColors.black()
        val SAMPLER = SamplerConfig(Filter.NEAREST, Filter.NEAREST, Filter.NEAREST,
            AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE, 0f)
        val GLOW_SAMPLER = SamplerConfig(Filter.LINEAR, Filter.LINEAR, Filter.NEAREST,
            AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE, 0f)
    }
}
