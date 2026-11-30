package com.quest.jellyvrin

import kotlin.math.exp

/**
 * The colours the screen has had over the last few seconds, to be read back with a delay:
 * the light that left the screen [ago] seconds ago.
 */
class ColourHistory(private val spanSeconds: Float = 5f) {
    private val times = ArrayList<Float>()
    private val colours = ArrayList<FloatArray>()

    /** The screen's colour [rgb] at [timeSeconds]. Times must not go backward. */
    fun add(timeSeconds: Float, rgb: FloatArray) {
        if (times.isNotEmpty() && timeSeconds < times.last()) clear()
        times += timeSeconds
        colours += rgb.copyOf(3)
        var drop = 0
        while (drop < times.size - 2 && times[drop + 1] < timeSeconds - spanSeconds) drop++
        if (drop > 0) {
            times.subList(0, drop).clear()
            colours.subList(0, drop).clear()
        }
    }

    /** A copy that can be read on another thread while this one goes on being added to (the colours themselves never change). */
    fun copy(): ColourHistory {
        val c = ColourHistory(spanSeconds)
        c.times.addAll(times)
        c.colours.addAll(colours)
        return c
    }

    fun clear() {
        times.clear()
        colours.clear()
    }

    /**
     * The colour at [timeSeconds], blended between the two moments around it. Before the
     * first moment, the first colour; with no history at all, black.
     */
    fun at(timeSeconds: Float, out: FloatArray) {
        if (times.isEmpty()) {
            out[0] = 0f; out[1] = 0f; out[2] = 0f
            return
        }
        if (timeSeconds <= times.first()) {
            colours.first().copyInto(out)
            return
        }
        if (timeSeconds >= times.last()) {
            colours.last().copyInto(out)
            return
        }
        var i = times.size - 1
        while (i > 0 && times[i - 1] > timeSeconds) i--
        val t0 = times[i - 1]
        val t1 = times[i]
        val f = (timeSeconds - t0) / (t1 - t0)
        for (c in 0..2) out[c] = colours[i - 1][c] + (colours[i][c] - colours[i - 1][c]) * f
    }
}

/**
 * A colour that crosses the room in a wave. The light the screen gives off reaches each
 * part of the room a little later, in proportion to its distance from the screen: the
 * wall and ceiling panels of the room model are painted with the screen's colour as it
 * was when the wave left, so that a new colour sweeps from the front to the back.
 */
object LightWave {

    /**
     * One room's wave. [y0]..[y1] is the stretch of the room it crosses (metres from the
     * screen wall), at [speedMps]. [reachM] is the distance over which the light fades to a
     * third; [strength] scales it (the panels add light to what is already there).
     */
    data class Spec(
        val y0: Float,
        val y1: Float,
        val speedMps: Float,
        val reachM: Float,
        val strength: Float,
        /** The wave builds up over this many metres from the front, so it does not add to the glow beside the screen. */
        val fadeInM: Float = 0f,
        /** 0..1: how far the wave's colours are pulled toward grey, so that it tints the room instead of flooding it. */
        val softness: Float = 0f,
        /** The share of the light that stays on while the colour is steady; the rest comes with a change of colour. */
        val steady: Float = 1f,
        /** How much brighter a change of colour is while it passes: a front of light that travels, instead of a tint. */
        val frontGain: Float = 0f,
        /** Seconds over which a change of colour is measured. */
        val frontWindowS: Float = 0.2f,
        /**
         * The brightest the wave may get on a wall (0 to 1; 0 for no limit). Light is added to the wall, so a strong wave
         * would hide it: past this level it is pressed down gently, with its colour kept.
         */
        val maxLevel: Float = 0f,
        val columns: Int = 512,
        val wallRows: Int = 64,
        val ceilingRows: Int = 64,
    )

    /** scripts/build_theater.py: WAVE_Y0 and WAVE_Y1. */
    val MULTIPLEX = Spec(
        y0 = 2.0f, y1 = 30.0f, speedMps = 24f, reachM = 25f, strength = 0.6f, fadeInM = 10f,
        softness = 0.25f, steady = 0.35f, frontGain = 3.0f, frontWindowS = 0.3f,
    )

    /**
     * scripts/build_panorama.py: a change of the picture's colour leaves the screen as a band of light that crosses the
     * walls and the ceiling to the back, dimmer as it goes. Between changes only a faint tint is left, and the light is
     * kept below [Spec.maxLevel] so that the walls stay in sight.
     */
    val PANORAMA = Spec(
        y0 = 3.83f, y1 = 30.0f, speedMps = 30f, reachM = 30f, strength = 0.5f, fadeInM = 0f,
        softness = 0.1f, steady = 0.2f, frontGain = 2.2f, frontWindowS = 0.45f, maxLevel = 0.45f,
    )

    /** The colour on the panel at [y] metres from the screen, at [now]. */
    private fun lightAt(
        history: ColourHistory, now: Float, y: Float, spec: Spec, gain: Float, out: FloatArray, previous: FloatArray,
    ) {
        val delayed = now - y / spec.speedMps
        history.at(delayed, out)
        // How much the colour is changing right here, right now: a front of light passing
        var intensity = spec.steady
        if (spec.frontGain > 0f) {
            history.at(delayed - spec.frontWindowS, previous)
            var change = 0f
            for (c in 0..2) change += Math.abs(out[c] - previous[c])
            intensity += spec.frontGain * change
        }
        var k = spec.strength * gain * exp(-y / spec.reachM)
        if (spec.fadeInM > 0f) {
            val t = ((y - spec.y0) / spec.fadeInM).coerceIn(0f, 1f)
            k *= t * t * (3f - 2f * t)
        }
        k *= intensity
        for (c in 0..2) out[c] *= k
        if (spec.maxLevel > 0f) {
            val top = maxOf(out[0], out[1], out[2])
            if (top > 0f) {
                // Pressed down gently: about as it was when weak, and never above maxLevel
                val pressed = spec.maxLevel * (1f - exp(-top / spec.maxLevel))
                for (c in 0..2) out[c] *= pressed / top
            }
        }
        if (spec.softness > 0f) {
            val luma = 0.2126f * out[0] + 0.7152f * out[1] + 0.0722f * out[2]
            for (c in 0..2) out[c] = out[c] + (luma - out[c]) * spec.softness
        }
    }

    /**
     * A side wall's picture, [Spec.columns] x [Spec.wallRows] ARGB pixels, top row first.
     * Columns run from the screen to the back of the room. The light is stronger toward
     * the top of the wall, where the cove is, and softer toward the wainscot.
     */
    fun wallPixels(history: ColourHistory, now: Float, spec: Spec, gain: Float = 1f): IntArray {
        val w = spec.columns
        val h = spec.wallRows
        val out = IntArray(w * h)
        val rgb = FloatArray(3)
        val prev = FloatArray(3)
        for (col in 0 until w) {
            val y = spec.y0 + (col + 0.5f) / w * (spec.y1 - spec.y0)
            lightAt(history, now, y, spec, gain, rgb, prev)
            for (row in 0 until h) {
                // row 0 is the top of the wall
                val height = 1f - (row + 0.5f) / h
                val k = 0.4f + 0.6f * height
                out[row * w + col] = ScreenGlow.argb(rgb[0] * k, rgb[1] * k, rgb[2] * k, row * w + col)
            }
        }
        return out
    }

    /**
     * The ceiling's picture, [Spec.columns] x [Spec.ceilingRows]: columns run from the screen to
     * the back, rows across the room. The colour is the same across.
     */
    fun ceilingPixels(history: ColourHistory, now: Float, spec: Spec, gain: Float = 1f): IntArray {
        val w = spec.columns
        val h = spec.ceilingRows
        val out = IntArray(w * h)
        val rgb = FloatArray(3)
        val prev = FloatArray(3)
        for (col in 0 until w) {
            val y = spec.y0 + (col + 0.5f) / w * (spec.y1 - spec.y0)
            lightAt(history, now, y, spec, gain, rgb, prev)
            for (row in 0 until h) {
                out[row * w + col] = ScreenGlow.argb(rgb[0] * 0.8f, rgb[1] * 0.8f, rgb[2] * 0.8f, row * w + col)
            }
        }
        return out
    }
}

/**
 * Notices a beat in a level that is read all the time (the bass of the sound): the moments
 * when it jumps well above what it has been lately. After a beat it waits a moment before
 * it can call another.
 */
class BeatDetector(
    /** How far above its recent average the level must jump, as a multiple of it. */
    private val sensitivity: Float = 2.0f,
    /** A level below this is too soft to be worth a flash, however it compares with the average. */
    private val minLevel: Float = 0.06f,
    private val refractorySeconds: Float = 0.18f,
    /** Seconds over which the average follows the level. */
    private val averagingSeconds: Float = 1.5f,
    /** How far above the average (in level, not as a multiple) a beat must reach, so that a faint bump is not one. */
    private val minRise: Float = 0.04f,
    /**
     * A beat this far above the average gets a full flash in a loud film; a smaller one, a proportionally smaller flash.
     * In a quiet film (whose bass never gets near the top) the same flash is reached at [minFullRise] to [fullRise]
     * scaled to the film's own loudest bass, so that a quiet film still has flashes worth seeing.
     */
    private val fullRise: Float = 0.40f,
    private val minFullRise: Float = 0.08f,
) {
    private var average = 0f
    /** The loudest bass of the film so far, slowly forgotten: what a full flash is measured against. */
    private var peak = 0f
    private var cooldown = 0f
    private var started = false

    /** How strong the last beat was, from [MIN_STRENGTH] (just over the threshold) to 1 (a full flash). */
    var strength = 0f
        private set

    /** Feed the latest [level] and the [dt] seconds since the last one; true on a beat. */
    fun update(level: Float, dt: Float): Boolean {
        if (!started) {
            // The first reading is the starting point, not a jump away from silence
            started = true
            average = level
            return false
        }
        cooldown -= dt
        peak = maxOf(level, peak * exp(-dt / PEAK_FORGET_SECONDS))
        val rise = level - average
        val beat = cooldown <= 0f && level > minLevel && level > average * sensitivity && rise >= minRise
        if (beat) {
            cooldown = refractorySeconds
            val full = (peak * FULL_SHARE_OF_PEAK).coerceIn(minFullRise, fullRise)
            strength = (rise / full).coerceIn(MIN_STRENGTH, 1f)
        }
        average += (level - average) * (1f - exp(-dt / averagingSeconds))
        return beat
    }

    fun reset() {
        average = 0f
        cooldown = 0f
        started = false
        peak = 0f
        strength = 0f
    }

    companion object {
        const val MIN_STRENGTH = 0.3f
        const val PEAK_FORGET_SECONDS = 45f
        const val FULL_SHARE_OF_PEAK = 0.45f
    }
}

/** A flash that dies away: set it to its height on an event, then let it fall. */
class PulseEnvelope(private val decaySeconds: Float = 0.22f) {
    var value = 0f
        private set

    fun trigger(height: Float) {
        if (height > value) value = height
    }

    fun step(dt: Float) {
        value *= exp(-dt / decaySeconds)
        if (value < 0.003f) value = 0f
    }
}

/**
 * How hard the room flashes for a cut of the picture. A cut is a jump of the picture's overall colour from one reading
 * to the next ([jump]: the three channels' changes added up, 0 to 3). Small changes are not cuts at all; from
 * [THRESHOLD] up the flash grows with the jump, to its full strength at [FULL_JUMP]: a faint change of scene gives a
 * faint flash, going from night to day a full one.
 */
object CutFlash {
    const val THRESHOLD = 0.55f
    const val FULL_JUMP = 1.3f
    const val MIN_STRENGTH = 0.3f

    /** 0 when [jump] is no cut, otherwise from [MIN_STRENGTH] to 1. */
    fun strength(jump: Float): Float {
        if (jump < THRESHOLD) return 0f
        return ((jump - THRESHOLD) / (FULL_JUMP - THRESHOLD)).coerceIn(MIN_STRENGTH, 1f)
    }
}

/**
 * How much of a flash each side of the room gets when the sound that caused it came from one side. [pan] is from -1 (all on
 * the viewer's left) to 1 (all on the right): the near side takes more, the far side less, and the two together keep about
 * the same total light as a flash with no side.
 */
object SideFlash {
    const val STRENGTH = 0.7f
    const val MIN_GAIN = 0.3f
    const val MAX_GAIN = 1.7f

    fun left(pan: Float): Float = (1f - STRENGTH * pan).coerceIn(MIN_GAIN, MAX_GAIN)
    fun right(pan: Float): Float = (1f + STRENGTH * pan).coerceIn(MIN_GAIN, MAX_GAIN)
}
