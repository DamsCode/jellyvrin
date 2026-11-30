package com.quest.jellyvrin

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
        /** The side screens: the model's +x wall, and the other one. */
        val panelPlus: SceneMaterial? = null,
        val panelMinus: SceneMaterial? = null,
        /** The side walls next to the screen: the model's +x wall, and the other one. */
        val sidePlus: SceneMaterial? = null,
        val sideMinus: SceneMaterial? = null,
        /** The rims of the seats, which the film's light falls on. */
        val seatRim: SceneTexture? = null,
    ) {
        var sidePlusTexture: SceneTexture? = null
        var sideMinusTexture: SceneTexture? = null
        var panelPlusTexture: SceneTexture? = null
        var panelMinusTexture: SceneTexture? = null
        var topTexture: SceneTexture? = null
        var glowTexture: SceneTexture? = null
        var floorTexture: SceneTexture? = null
        var ceilingFrontTexture: SceneTexture? = null
        var wallLeftTexture: SceneTexture? = null
        var wallRightTexture: SceneTexture? = null
        var ceilingTexture: SceneTexture? = null

        /** The brightness step of the poster last painted on the side screens (-1: never, so paint them). */
        var panelStep = -1

        /** Every live texture has been painted black once (see prime), so the room can be shown without a white flash. */
        var primed = false
    }

    private val bound = HashMap<Entity, Bound>()
    private var lastUpdateSeconds = -1f
    private val bindAttempts = HashMap<Entity, Float>()

    // The last glow painted, to skip a repaint that would change nothing, and the mask it used
    @Volatile private var glowMask: ScreenGlow.Mask? = null
    private val painter = TexturePainter()

    /** What the film's edges look like now; the colours shown ease toward it. Null: no film. */
    private var filmTarget: EdgeColors? = null
    private val filmShown = EdgeColors.black()
    private var followAmount = 0f

    // What the user chose (see LightOptions): halo and wave strengths, and whether the wave reacts to the sound
    var haloGain = 1f
    var waveGain = 1f
    var reactToSound = true

    /** How fast the film's colour crosses the room, as a multiple of the room's own speed. */
    var waveSpeed = 1f

    /** How quickly the lights follow a new reading of the picture: about as many times a second as it is read. */
    var easePerSecond = EASE_PER_SECOND

    /** The house lights are up (the film is paused): the lights are back to their own colours. */
    var houseLightsUp = false

    // Flashes the wave carries out: a cut of the picture, a beat of the bass
    private val pulse = PulseEnvelope()
    private val beat = BeatDetector()
    private var bassLevel = 0f

    // Which side the sound is on (-1 the viewer's left, 1 the right), and the side of the flash now showing
    private var bassPan = 0f
    private var pulsePan = 0f
    private val previousAverage = FloatArray(3)
    private var hadFilm = false

    /** The screen's light over the last seconds, which the wave reads back with a delay. */
    // Long enough for the slowest wave speed: the back of the room reads colours up to 30 m / 6 m/s = 5 s old, and more
    // when the speed is chosen lower still
    private val history = ColourHistory(spanSeconds = 14f)

    // The same for each side wall, as the viewer sees them: a flash from a sound on one side is stronger on that side
    private val historyLeft = ColourHistory(spanSeconds = 14f)
    private val historyRight = ColourHistory(spanSeconds = 14f)

    // The flashes of the beat and the cuts alone: they light the walls even when the wave is off
    private val flashHistory = ColourHistory(spanSeconds = 14f)
    private val flashHistoryLeft = ColourHistory(spanSeconds = 14f)
    private val flashHistoryRight = ColourHistory(spanSeconds = 14f)
    private val flashLightLeft = FloatArray(3)
    private val flashLightRight = FloatArray(3)
    private val sideLight = FloatArray(3)
    private val flashLight = FloatArray(3)
    private var lastPulseSeconds = -100f
    private var flashWallsBlack = false

    /** How bright a flash is on the walls when the wave is off (0 when the room does not react to sound). */
    var flashGain = 0f
    private var lastLitSeconds = -100f

    private val seatShown = FloatArray(3)

    /** The colours along the film's edges (about four times a second), or null when no film plays. */
    fun setFilmColors(colors: EdgeColors?) {
        // A cut: the picture's overall colour jumps from one reading to the next
        if (colors != null && hadFilm && reactToSound) {
            var jump = 0f
            for (c in 0..2) jump += Math.abs(colors.average[c] - previousAverage[c])
            val strength = CutFlash.strength(jump)
            if (strength > 0f) triggerPulse(CUT_PULSE * strength, 0f)
        }
        if (colors != null) colors.average.copyInto(previousAverage)
        hadFilm = colors != null
        filmTarget = colors
    }

    /** Where the sound being heard is, from -1 (all on the viewer's left) to 1 (all on the right). */
    fun setBassPan(pan: Float) {
        bassPan = pan
    }

    /** A flash: it takes the side of the sound if it is stronger than the one still showing. */
    private fun triggerPulse(height: Float, pan: Float) {
        val before = pulse.value
        pulse.trigger(height)
        if (pulse.value > before) pulsePan = pan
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
        if (entity != shownEntity) {
            // The other version of the room (lit or dark) comes on: its lights were painted a while ago, or never
            // (they start white). What was painted last is no guide to what this one holds, so paint it all again.
            shownEntity = entity
            wallPainted.colors = null
            smallPainted.colors = null
            flashWallsBlack = false
            room.panelStep = -1
            jobs.forEach { it.last = -100f; it.blackDone = false }
        }
        val dt = if (lastUpdateSeconds < 0f || timeSeconds < lastUpdateSeconds) 0f
        else (timeSeconds - lastUpdateSeconds).coerceAtMost(0.5f)
        lastUpdateSeconds = timeSeconds
        if (posterPlus != null) posterLevel = PosterLevels.ease(posterLevel, if (posterBright) 1f else PosterLevels.MIN_LEVEL, dt)

        // Ease toward the film's colours (or toward black once it is over)
        val ease = 1f - exp(-dt * easePerSecond)
        FilmColorSampler.blendInto(filmShown, filmTarget ?: BLACK, ease)
        // The lights follow the film only while it is being shown: with the house lights up (a pause)
        // they go back to their own colours
        val following = filmTarget != null && haloGain > 0f && !houseLightsUp
        followAmount += ((if (following) FOLLOW_AMOUNT else 0f) - followAmount) * ease
        pulse.step(dt)
        if (reactToSound && filmTarget != null && !houseLightsUp && beat.update(bassLevel, dt)) {
            triggerPulse(BEAT_PULSE * beat.strength, bassPan)
        }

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
        val flashHeight = PULSE_GAIN * pulse.value
        val gainLeft = SideFlash.left(pulsePan)
        val gainRight = SideFlash.right(pulsePan)
        // The flash on its own, for the walls when the wave is off: the same colour, only while a flash lasts
        for (c in 0..2) {
            flashLight[c] = screenLight[c] * flashHeight
            flashLightLeft[c] = screenLight[c] * flashHeight * gainLeft
            flashLightRight[c] = screenLight[c] * flashHeight * gainRight
        }
        if (pulse.value > 0.01f) lastPulseSeconds = timeSeconds
        flashHistory.add(timeSeconds, flashLight)
        flashHistoryLeft.add(timeSeconds, flashLightLeft)
        flashHistoryRight.add(timeSeconds, flashLightRight)
        // The screen's light with the flash on it: the same for the ceiling, and by side for the two walls
        for (c in 0..2) sideLight[c] = screenLight[c] * (1f + flashHeight * gainLeft)
        historyLeft.add(timeSeconds, sideLight)
        for (c in 0..2) sideLight[c] = screenLight[c] * (1f + flashHeight * gainRight)
        historyRight.add(timeSeconds, sideLight)
        for (c in 0..2) screenLight[c] *= 1f + flashHeight
        history.add(timeSeconds, screenLight)
        room.seatRim?.let { rim ->
            // The seats take the picture's overall colour, slowly and without the flashes of the beat and the cuts:
            // hundreds of rims flickering together read as a shimmer
            val target = filmShown.average.copyOf()
            ScreenGlow.shapeColour(target, spec)
            val follow = 1f - exp(-dt * SEAT_EASE_PER_SECOND)
            for (c in 0..2) seatShown[c] += (target[c] - seatShown[c]) * follow
            val gain = SEAT_GLOW * haloGain
            rim.clear(SEAT_BASE[0] + seatShown[0] * gain, SEAT_BASE[1] + seatShown[1] * gain,
                SEAT_BASE[2] + seatShown[2] * gain, 1f)
        }
        updateGlow(room, timeSeconds, spec, pictureOf)
    }

    private fun due(now: Float, last: Float, step: Float) = now - last >= step || now < last

    /** One kind of repaint: how often it wants to run, when it last did, and what it has cost. */
    private class Job(val name: String, val step: Float) {
        var last = -100f
        var blackDone = false
        var runs = 0
        var costNs = 0L
        var worstNs = 0L
    }

    /** What a repaint last drew, to skip one that would change nothing. */
    private class Painted {
        var colors: EdgeColors? = null
        var strength = -1f
        var picture: ScreenGlow.Picture? = null
    }

    private val wallJob = Job("wall", GLOW_WALL_STEP_SECONDS)
    private val smallJob = Job("floor+ceiling+top", GLOW_STEP_SECONDS)
    private val panelsJob = Job("side screens", PANEL_STEP_SECONDS)
    private val waveJob = Job("wave", WAVE_STEP_SECONDS)
    private val jobs = arrayOf(wallJob, smallJob, panelsJob, waveJob)
    private val wallPainted = Painted()
    private val smallPainted = Painted()

    /** What the repaints cost since the last call, a line of text for the log; resets the counts. */
    fun costReport(): String {
        val text = jobs.filter { it.runs > 0 }.joinToString("; ") {
            "${it.name} ${"%.2f".format(it.costNs / 1e6 / it.runs)} ms avg / ${"%.2f".format(it.worstNs / 1e6)} worst x${it.runs}"
        }
        jobs.forEach { it.runs = 0; it.costNs = 0; it.worstNs = 0 }
        return text
    }

    /** Whether the film's colours, the strength or the picture differ from what [painted] last drew. */
    private fun changed(painted: Painted, strength: Float, picture: ScreenGlow.Picture): Boolean {
        val last = painted.colors ?: return true
        if (strength != painted.strength || picture != painted.picture) return true
        fun differs(a: FloatArray, b: FloatArray): Boolean {
            for (i in a.indices) if (Math.abs(a[i] - b[i]) > UNCHANGED_EPSILON) return true
            return false
        }
        return differs(filmShown.top, last.top) || differs(filmShown.left, last.left) ||
            differs(filmShown.right, last.right) || differs(filmShown.bottom, last.bottom) ||
            differs(filmShown.average, last.average)
    }

    private fun remember(painted: Painted, strength: Float, picture: ScreenGlow.Picture) {
        painted.colors = filmShown.copy()
        painted.strength = strength
        painted.picture = picture
    }

    /**
     * Redraw the wave, the side screens and the glow a few times a second, and leave them black once the
     * film is over. The repaints are heavy enough that several in one frame would drop it: each frame runs
     * the one that is most overdue, and another only while the frame's time budget allows.
     */
    private fun updateGlow(room: Bound, timeSeconds: Float, spec: ScreenGlow.Spec, pictureOf: () -> ScreenGlow.Picture) {
        takeFinished(room)
        val wave = spec.wave
        val hasWave = wave != null && (room.wallLeft != null || room.wallRight != null || room.ceiling != null)
        val panelSpec = spec.panels
        val hasPanels = panelSpec != null && (room.panelPlus != null || room.panelMinus != null)
        val hasWall = room.glow != null
        val hasSmall = room.floor != null || room.ceilingFront != null || room.top != null ||
            room.sidePlus != null || room.sideMinus != null
        if (!hasWall && !hasSmall && !hasWave && !hasPanels) return
        val lit = filmTarget != null || filmShown.average.any { it > 0.004f }
        if (lit) lastLitSeconds = timeSeconds
        // The last light still has to reach the back of the room after the film
        val active = lit || timeSeconds - lastLitSeconds < WAVE_TAIL_SECONDS

        val started = System.nanoTime()
        var ran = 0
        while (true) {
            var best = -1
            var bestRatio = 1f
            for (i in jobs.indices) {
                if (ran and (1 shl i) != 0) continue
                val job = jobs[i]
                val present = when (i) { 0 -> hasWall; 1 -> hasSmall; 2 -> hasPanels; else -> hasWave }
                // The side screens follow the poster's own timeline, film or not
                val wanted = if (i == 2) wantedPosterStep() != room.panelStep else active || !job.blackDone
                if (!present || !wanted) continue
                val ratio = if (timeSeconds < job.last) 99f else (timeSeconds - job.last) / job.step
                if (ratio >= bestRatio) { best = i; bestRatio = ratio }
            }
            if (best < 0) break
            ran = ran or (1 shl best)
            val job = jobs[best]
            job.last = timeSeconds
            val t0 = System.nanoTime()
            val strength = if (lit) spec.strength * haloGain else 0f
            when (best) {
                0 -> paintWall(room, spec, strength, pictureOf())
                1 -> paintSmall(room, spec, strength, pictureOf())
                2 -> paintPosterScreens(room, panelSpec!!)
                else -> paintWave(room, wave!!, timeSeconds)
            }
            if (best != 2) job.blackDone = !active
            val spent = System.nanoTime() - t0
            job.runs++
            job.costNs += spent
            if (spent > job.worstNs) job.worstNs = spent
            if (System.nanoTime() - started > FRAME_BUDGET_NS) break
        }
    }

    private fun paintWave(room: Bound, roomWave: LightWave.Spec, timeSeconds: Float) {
        // The last picture of the wave is still being worked out: this one waits for the next turn, with fresher colours
        if (painter.isBusy(WAVE_KEY)) return
        // With the wave off but the room reacting to sound, the walls and ceiling light up for the flashes only
        val flashOnly = waveGain <= 0f && flashGain > 0f
        // Flashes alone cross the room at once; the speed chosen is for the wave
        val speed = if (flashOnly) FLASH_SPEED_FACTOR else waveSpeed
        var wave = if (speed == 1f) roomWave else roomWave.copy(speedMps = roomWave.speedMps * speed)
        var source = history
        var sourceLeft = historyLeft
        var sourceRight = historyRight
        var gain = waveGain
        if (flashOnly) {
            // A flash has gone from the room once it has reached the back
            val quiet = timeSeconds - lastPulseSeconds > wave.y1 / wave.speedMps + FLASH_TAIL_SECONDS
            if (quiet && flashWallsBlack) return
            flashWallsBlack = quiet
            source = flashHistory
            sourceLeft = flashHistoryLeft
            sourceRight = flashHistoryRight
            gain = flashGain
            wave = wave.copy(steady = 1f, frontGain = 0f, maxLevel = 0f)
        } else {
            flashWallsBlack = false
        }
        // Worked out on the painter's thread, from a copy of the history as it is now
        val past = source.copy()
        // The model's -x wall (the "left" material) is on the viewer's right when the model's x runs the other way
        val pastForLeftWall = (if (MIRROR_GLOW_X) sourceRight else sourceLeft).copy()
        val pastForRightWall = (if (MIRROR_GLOW_X) sourceLeft else sourceRight).copy()
        val wantLeft = room.wallLeft != null
        val wantRight = room.wallRight != null
        val wantCeiling = room.ceiling != null
        painter.submit(WAVE_KEY) {
            WaveResult(
                left = if (wantLeft) bitmapOf(LightWave.wallPixels(pastForLeftWall, timeSeconds, wave, gain),
                    wave.columns, wave.wallRows) else null,
                right = if (wantRight) bitmapOf(LightWave.wallPixels(pastForRightWall, timeSeconds, wave, gain),
                    wave.columns, wave.wallRows) else null,
                ceiling = if (wantCeiling) bitmapOf(LightWave.ceilingPixels(past, timeSeconds, wave, gain),
                    wave.columns, wave.ceilingRows) else null,
            )
        }
    }

    // The version of the room whose lights were painted last
    private var shownEntity: Entity? = null

    // --- The film's poster on the side screens ---

    /** A poster at one brightness step, already made into bitmaps by the worker thread. */
    private class Dimmed(val step: Int, val plus: Bitmap, val minus: Bitmap)

    private var posterPlus: IntArray? = null
    private var posterMinus: IntArray? = null
    private var posterSpec: PanelWall.Spec? = null
    private var posterLevel = PosterLevels.MIN_LEVEL

    /** The film is paused: the posters come up to full brightness; while it plays they are dim. */
    var posterBright = false

    @Volatile private var dimmed: Dimmed? = null
    private val dimming = java.util.concurrent.atomic.AtomicBoolean(false)
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
        Thread(task, "PosterDimming").also { it.isDaemon = true }
    }

    /**
     * The poster appears on the side screens now, at the dim level, or at full brightness if the film is paused (see
     * [PosterLevels]); one strip of pixels for each wall.
     */
    fun showPoster(plus: IntArray, minus: IntArray, spec: PanelWall.Spec) {
        posterPlus = plus
        posterMinus = minus
        posterSpec = spec
        posterLevel = if (posterBright) 1f else PosterLevels.MIN_LEVEL
        dimmed = null
    }

    /** The side screens go dark (the film is over). */
    fun clearPoster() {
        posterPlus = null
        posterMinus = null
        dimmed = null
        posterBright = false
    }

    /** The brightness step the side screens should be at now: 0 when there is no poster. */
    private fun wantedPosterStep(): Int {
        if (posterPlus == null) return 0
        return PosterLevels.step(posterLevel)
    }

    /**
     * Put the side screens at the poster's brightness for now. The dimmed poster is made on a worker thread (it is
     * a big picture), one step behind: the screens show the last one made while the next is being prepared.
     */
    private fun paintPosterScreens(room: Bound, spec: PanelWall.Spec) {
        val want = wantedPosterStep()
        if (want == room.panelStep) return
        val plus = posterPlus
        val minus = posterMinus
        if (want == 0 || plus == null || minus == null) {
            val black = PanelWall.black(spec)
            room.panelPlus?.let { room.panelPlusTexture = paint(it, black, spec.textureW, spec.textureH, room.panelPlusTexture) }
            room.panelMinus?.let { room.panelMinusTexture = paint(it, black, spec.textureW, spec.textureH, room.panelMinusTexture) }
            room.panelStep = 0
            return
        }
        dimmed?.let { ready ->
            dimmed = null
            room.panelPlus?.let { room.panelPlusTexture = paintBitmap(it, ready.plus, room.panelPlusTexture) }
            room.panelMinus?.let { room.panelMinusTexture = paintBitmap(it, ready.minus, room.panelMinusTexture) }
            room.panelStep = ready.step
        }
        if (want != room.panelStep && dimming.compareAndSet(false, true)) {
            worker.execute {
                try {
                    val level = want.toFloat() / PosterLevels.STEPS
                    val scratch = IntArray(plus.size)
                    PanelWall.dimmed(plus, level, scratch)
                    val p = Bitmap.createBitmap(scratch, spec.textureW, spec.textureH, Bitmap.Config.ARGB_8888)
                    PanelWall.dimmed(minus, level, scratch)
                    val m = Bitmap.createBitmap(scratch, spec.textureW, spec.textureH, Bitmap.Config.ARGB_8888)
                    dimmed = Dimmed(want, p, m)
                } finally {
                    dimming.set(false)
                }
            }
        }
    }

    private fun paintWall(room: Bound, spec: ScreenGlow.Spec, strength: Float, picture: ScreenGlow.Picture) {
        if (room.glow == null || painter.isBusy(WALL_KEY)) return
        if (!changed(wallPainted, strength, picture)) return
        val colors = filmShown.copy()
        painter.submit(WALL_KEY) {
            val m = glowMask?.takeIf { it.spec == spec && it.picture == picture }
                ?: ScreenGlow.mask(spec, picture, MIRROR_GLOW_X).also { glowMask = it }
            bitmapOf(ScreenGlow.pixels(colors, strength, spec, MIRROR_GLOW_X, picture, m), spec.textureW, spec.textureH)
        }
        remember(wallPainted, strength, picture)
    }

    /** The reflection on the stage, the ceiling in front of the screen and the sheet above it: small textures. */
    private fun paintSmall(room: Bound, spec: ScreenGlow.Spec, strength: Float, picture: ScreenGlow.Picture) {
        if (painter.isBusy(SMALL_KEY)) return
        if (!changed(smallPainted, strength, picture)) return
        val colors = filmShown.copy()
        val wantFloor = room.floor != null
        val wantCeiling = room.ceilingFront != null
        val wantTop = room.top != null
        val wantSidePlus = room.sidePlus != null
        val wantSideMinus = room.sideMinus != null
        painter.submit(SMALL_KEY) {
            val floor = spec.floor
            val floorBitmap = if (floor != null && wantFloor) {
                bitmapOf(ScreenGlow.floorPixels(colors, strength, floor, MIRROR_GLOW_X, picture), floor.textureW, floor.textureH)
            } else null
            // The colour shaping is the same for both, so it is done once
            val shaped = if (spec.ceiling != null || spec.top != null || spec.sides != null) ScreenGlow.shapedColors(colors, spec) else null
            val ceilingSpec = spec.ceiling
            val ceilingBitmap = if (ceilingSpec != null && wantCeiling) {
                bitmapOf(ScreenGlow.ceilingPixels(colors, strength, spec, ceilingSpec, MIRROR_GLOW_X, picture, shaped),
                    ceilingSpec.textureW, ceilingSpec.textureH)
            } else null
            val topSpec = spec.top
            val topBitmap = if (topSpec != null && wantTop) {
                bitmapOf(ScreenGlow.topPixels(colors, strength, spec, topSpec, MIRROR_GLOW_X, picture, shaped),
                    topSpec.textureW, topSpec.textureH)
            } else null
            // The model's +x wall is the picture's left (see MIRROR_GLOW_X)
            val sideSpec = spec.sides
            val sidePlusBitmap = if (sideSpec != null && wantSidePlus) {
                bitmapOf(ScreenGlow.sidePixels(colors, strength, spec, sideSpec, MIRROR_GLOW_X, picture, shaped),
                    sideSpec.textureW, sideSpec.textureH)
            } else null
            val sideMinusBitmap = if (sideSpec != null && wantSideMinus) {
                bitmapOf(ScreenGlow.sidePixels(colors, strength, spec, sideSpec, !MIRROR_GLOW_X, picture, shaped),
                    sideSpec.textureW, sideSpec.textureH)
            } else null
            SmallResult(floorBitmap, ceilingBitmap, topBitmap, sidePlusBitmap, sideMinusBitmap)
        }
        remember(smallPainted, strength, picture)
    }

    // --- Textures worked out on the painter's thread ---

    private class SmallResult(val floor: Bitmap?, val ceiling: Bitmap?, val top: Bitmap?, val sidePlus: Bitmap?, val sideMinus: Bitmap?)
    private class WaveResult(val left: Bitmap?, val right: Bitmap?, val ceiling: Bitmap?)

    private fun bitmapOf(pixels: IntArray, w: Int, h: Int): Bitmap = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)

    /** Put on the room the pictures that the painter has finished since the last frame. */
    private fun takeFinished(room: Bound) {
        (painter.take(WALL_KEY) as? Bitmap)?.let { bmp ->
            room.glow?.let { room.glowTexture = paintBitmap(it, bmp, room.glowTexture) }
        }
        (painter.take(SMALL_KEY) as? SmallResult)?.let { r ->
            r.floor?.let { bmp -> room.floor?.let { room.floorTexture = paintBitmap(it, bmp, room.floorTexture) } }
            r.ceiling?.let { bmp -> room.ceilingFront?.let { room.ceilingFrontTexture = paintBitmap(it, bmp, room.ceilingFrontTexture) } }
            r.top?.let { bmp -> room.top?.let { room.topTexture = paintBitmap(it, bmp, room.topTexture) } }
            r.sidePlus?.let { bmp -> room.sidePlus?.let { room.sidePlusTexture = paintBitmap(it, bmp, room.sidePlusTexture) } }
            r.sideMinus?.let { bmp -> room.sideMinus?.let { room.sideMinusTexture = paintBitmap(it, bmp, room.sideMinusTexture) } }
        }
        (painter.take(WAVE_KEY) as? WaveResult)?.let { r ->
            r.left?.let { bmp -> room.wallLeft?.let { room.wallLeftTexture = paintBitmap(it, bmp, room.wallLeftTexture) } }
            r.right?.let { bmp -> room.wallRight?.let { room.wallRightTexture = paintBitmap(it, bmp, room.wallRightTexture) } }
            r.ceiling?.let { bmp -> room.ceiling?.let { room.ceilingTexture = paintBitmap(it, bmp, room.ceilingTexture) } }
        }
    }

    /** Give [material] a texture made of [pixels], and drop the one it had. */
    private fun paint(material: SceneMaterial, pixels: IntArray, w: Int, h: Int, old: SceneTexture?): SceneTexture =
        paintBitmap(material, Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888), old)

    private fun paintBitmap(material: SceneMaterial, bitmap: Bitmap, old: SceneTexture?): SceneTexture {
        val fresh = SceneTexture(bitmap, GLOW_SAMPLER)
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

    private fun destroyTextures(room: Bound) {
        room.channels.forEach { it.texture.destroy() }
        room.glowTexture?.destroy()
        room.floorTexture?.destroy()
        room.ceilingFrontTexture?.destroy()
        room.topTexture?.destroy()
        room.sidePlusTexture?.destroy()
        room.sideMinusTexture?.destroy()
        room.seatRim?.destroy()
        room.panelPlusTexture?.destroy()
        room.panelMinusTexture?.destroy()
        room.wallLeftTexture?.destroy()
        room.wallRightTexture?.destroy()
        room.ceilingTexture?.destroy()
    }

    /**
     * Forget what the lights have done (history, what was painted) but keep the models that are bound: a new room is
     * loading while the old one is still on show.
     */
    fun resetState() {
        shownEntity = null
        painter.clear()
        history.clear()
        historyLeft.clear()
        historyRight.clear()
        flashHistoryLeft.clear()
        flashHistoryRight.clear()
        flashHistory.clear()
        flashWallsBlack = false
        seatShown.fill(0f)
        jobs.forEach { it.last = -100f; it.blackDone = false }
        wallPainted.colors = null
        smallPainted.colors = null
        glowMask = null
    }

    /** Forget one model: its materials are gone once its entity is destroyed. */
    fun forget(entity: Entity?) {
        if (entity == null) return
        bindAttempts.remove(entity)
        bound.remove(entity)?.let { destroyTextures(it) }
    }

    /** Forget every model: their materials are gone once the entities are destroyed. */
    fun reset() {
        resetState()
        bound.values.forEach { destroyTextures(it) }
        bound.clear()
        bindAttempts.clear()
    }

    /**
     * Make the model of [entity] ready to be shown: find its lights as soon as it has loaded and paint every one of them
     * black. Until then they are white (a light's own texture starts white), and a room shown before its lights are painted
     * is a white room for as long as that takes. True once it is ready; false while it is still loading.
     */
    fun prime(entity: Entity?, timeSeconds: Float, spec: ScreenGlow.Spec): Boolean {
        if (entity == null) return true
        val room = bound[entity] ?: bind(entity, timeSeconds) ?: return false
        if (room.primed) return true
        fun black(material: SceneMaterial?, w: Int, h: Int, old: SceneTexture?): SceneTexture? =
            if (material == null) old else paint(material, IntArray(w * h) { BLACK_PIXEL }, w, h, old)
        room.glowTexture = black(room.glow, spec.textureW, spec.textureH, room.glowTexture)
        spec.floor?.let { room.floorTexture = black(room.floor, it.textureW, it.textureH, room.floorTexture) }
        spec.ceiling?.let { room.ceilingFrontTexture = black(room.ceilingFront, it.textureW, it.textureH, room.ceilingFrontTexture) }
        spec.top?.let { room.topTexture = black(room.top, it.textureW, it.textureH, room.topTexture) }
        spec.sides?.let {
            room.sidePlusTexture = black(room.sidePlus, it.textureW, it.textureH, room.sidePlusTexture)
            room.sideMinusTexture = black(room.sideMinus, it.textureW, it.textureH, room.sideMinusTexture)
        }
        spec.wave?.let {
            room.wallLeftTexture = black(room.wallLeft, it.columns, it.wallRows, room.wallLeftTexture)
            room.wallRightTexture = black(room.wallRight, it.columns, it.wallRows, room.wallRightTexture)
            room.ceilingTexture = black(room.ceiling, it.columns, it.ceilingRows, room.ceilingTexture)
        }
        spec.panels?.let {
            room.panelPlusTexture = black(room.panelPlus, it.textureW, it.textureH, room.panelPlusTexture)
            room.panelMinusTexture = black(room.panelMinus, it.textureW, it.textureH, room.panelMinusTexture)
            room.panelStep = 0
        }
        // The animated lights (neon, blades, indicators) at their own colour, not white
        for (c in room.channels) {
            val k = LightPatterns.brightness(c.spec.pattern, timeSeconds, c.spec.index)
            c.texture.clear(c.spec.r * k, c.spec.g * k, c.spec.b * k, 1f)
        }
        room.primed = true
        Log.i(TAG, "Room lights ready to be shown")
        return true
    }

    /** Find the lights in the model, or null while it is still loading (tried ten times a second). */
    private fun bind(entity: Entity, now: Float): Bound? {
        val last = bindAttempts[entity]
        if (last != null && now - last < BIND_RETRY_SECONDS && now >= last) return null
        bindAttempts[entity] = now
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
        var seatRim: SceneTexture? = null
        var panelPlus: SceneMaterial? = null
        var sidePlus: SceneMaterial? = null
        var sideMinus: SceneMaterial? = null
        var panelMinus: SceneMaterial? = null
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
            if (name == SEAT_RIM_MATERIAL) {
                seatRim = SceneTexture(Color.valueOf(SEAT_BASE[0], SEAT_BASE[1], SEAT_BASE[2], 1f), SAMPLER)
                material.setAlbedoTexture(seatRim!!)
                return@forEachIndexed
            }
            if (name == PANEL_PLUS_MATERIAL || name == PANEL_MINUS_MATERIAL) {
                // The screens show colour as they are: no additive blending
                if (name == PANEL_PLUS_MATERIAL) panelPlus = material else panelMinus = material
                return@forEachIndexed
            }
            if (name == SIDE_PLUS_MATERIAL || name == SIDE_MINUS_MATERIAL) {
                makeAdditive(material)
                if (name == SIDE_PLUS_MATERIAL) sidePlus = material else sideMinus = material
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
        if (BuildConfig.DEBUG) {
            // For a possible fade between the lit and the dark room: what the model's materials let the app set
            materials.forEachIndexed { i, m ->
                if (mesh.getMaterialName(i).startsWith("Glow_") || mesh.getMaterialName(i).startsWith("Panel_")) return@forEachIndexed
                Log.i(TAG, "Material $i (${mesh.getMaterialName(i)}) attributes: " +
                    (m.params?.joinToString { "${it.name}:${it.type}" } ?: "none"))
            }
        }
        Log.i(TAG, "Animated lights bound: ${channels.size} (of ${materials.size} materials), " +
            "glow ${glow != null}, floor ${floor != null}, wave panels " +
            "${listOfNotNull(wallLeft, wallRight, ceiling).size}")
        return Bound(channels, glow, floor, wallLeft, wallRight, ceiling, ceilingFront, top, panelPlus, panelMinus, sidePlus, sideMinus, seatRim).also { bound[entity] = it }
    }

    private companion object {
        const val TAG = "RoomLights"
        // The kinds of texture the painter works out (see TexturePainter)
        const val WALL_KEY = "wall"
        const val SMALL_KEY = "small"
        const val WAVE_KEY = "wave"
        const val GLOW_MATERIAL = "Glow_Screen"
        const val FLOOR_MATERIAL = "Glow_Floor"
        const val CEILING_FRONT_MATERIAL = "Glow_CeilingFront"
        const val TOP_MATERIAL = "Glow_Top"
        // The side screens of the Panorama room (scripts/build_panorama.py): the model's +x wall and the other
        const val PANEL_PLUS_MATERIAL = "Panel_P"
        const val PANEL_MINUS_MATERIAL = "Panel_M"
        // The strip of each side wall nearest the screen, which the picture's edge lights (the model's +x wall and the other)
        const val SIDE_PLUS_MATERIAL = "Glow_SideP"
        const val SIDE_MINUS_MATERIAL = "Glow_SideM"
        // The poster's brightness changes in steps: no need to look for the next one more often than this
        const val PANEL_STEP_SECONDS = 0.05f
        // One frame of the lights may spend this long on repaints before the rest wait for the next frame
        const val FRAME_BUDGET_NS = 2_500_000L
        // The rims of the Panorama's seats: nearly black, and lit by the film's overall colour
        const val SEAT_RIM_MATERIAL = "Seat_Rim"
        const val SEAT_EASE_PER_SECOND = 1.5f
        const val SEAT_GLOW = 0.045f
        val SEAT_BASE = floatArrayOf(0.004f, 0.007f, 0.02f)
        // The wave's panels (scripts/build_theater.py)
        const val WALL_LEFT_MATERIAL = "Glow_WallL"
        const val WALL_RIGHT_MATERIAL = "Glow_WallR"
        const val CEILING_MATERIAL = "Glow_Ceiling"
        const val WAVE_TAIL_SECONDS = 4f
        /** A flash fades within this long of reaching a part of the room. */
        const val FLASH_TAIL_SECONDS = 1f
        /** How much faster than the room's own speed a flash alone crosses it: at once, as the lights always did. */
        const val FLASH_SPEED_FACTOR = 10f
        const val CUT_PULSE = 1f
        const val BEAT_PULSE = 0.7f
        // At the top of a flash the wave carries this much more light
        const val PULSE_GAIN = 0.9f
        const val MIN_STEP_SECONDS = 1f / 30f
        /** A model that is still loading is looked at again this often. */
        const val BIND_RETRY_SECONDS = 0.1f
        const val BLACK_PIXEL = 0xFF000000.toInt()
        const val GLOW_STEP_SECONDS = 0.033f   // the small surfaces: 30 times a second
        const val GLOW_WALL_STEP_SECONDS = 0.066f   // the wall glow is the big texture: about 15 times a second
        const val WAVE_STEP_SECONDS = 0.05f     // 20 times a second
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
