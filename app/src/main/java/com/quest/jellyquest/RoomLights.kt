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

    private class Bound(val channels: List<Channel>, val glow: SceneMaterial?, val floor: SceneMaterial?) {
        var glowTexture: SceneTexture? = null
        var floorTexture: SceneTexture? = null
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

    /** Debug only: show every light in this colour instead of playing its pattern (null = play). */
    var fixedColour: Color? = null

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

        val fixed = fixedColour
        val tint = FloatArray(3)
        for (c in room.channels) {
            if (fixed != null) {
                c.texture.clear(fixed.red(), fixed.green(), fixed.blue(), 1f)
                continue
            }
            val k = LightPatterns.brightness(c.spec.pattern, timeSeconds, c.spec.index)
            tint[0] = c.spec.r; tint[1] = c.spec.g; tint[2] = c.spec.b
            if (c.followsFilm && followAmount > 0.001f) {
                ScreenGlow.followedColour(floatArrayOf(c.spec.r, c.spec.g, c.spec.b), filmShown.average, followAmount, tint)
            }
            c.texture.clear(tint[0] * k, tint[1] * k, tint[2] * k, 1f)
        }
        updateGlow(room, timeSeconds, spec, picture)
    }

    /** Redraw the wall glow a few times a second, and leave it black once the film is over. */
    private fun updateGlow(room: Bound, timeSeconds: Float, spec: ScreenGlow.Spec, picture: ScreenGlow.Picture) {
        if (room.glow == null && room.floor == null) return
        if (timeSeconds - lastGlowSeconds < GLOW_STEP_SECONDS && timeSeconds >= lastGlowSeconds) return
        val lit = filmTarget != null || filmShown.average.any { it > 0.004f }
        if (!lit && glowDrawnBlack) return
        lastGlowSeconds = timeSeconds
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
        }
        bound.clear()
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
        materials.forEachIndexed { i, material ->
            val name = mesh.getMaterialName(i)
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
            "glow ${glow != null}, floor ${floor != null}")
        return Bound(channels, glow, floor).also { bound[entity] = it }
    }

    private companion object {
        const val TAG = "RoomLights"
        const val GLOW_MATERIAL = "Glow_Screen"
        const val FLOOR_MATERIAL = "Glow_Floor"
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
