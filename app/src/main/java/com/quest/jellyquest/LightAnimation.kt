package com.quest.jellyquest

import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.sin

/**
 * An animated light in a room model. The room's build script (scripts/build_capsule.py)
 * names the material of each such light "Anim_<pattern>_<RRGGBB>_<n>": what to play on it,
 * the colour it has at full brightness (linear, 0-255), and a number that tells
 * neighbouring lights apart so they do not move in step.
 */
data class LightSpec(
    val pattern: String,
    val r: Float,
    val g: Float,
    val b: Float,
    val index: Int,
)

/** The movements a light can have, as a brightness between 0 (dark) and 1 (full). */
object LightPatterns {
    const val PREFIX = "Anim_"

    /** Rows of step lights in the Multiplex (NROWS in scripts/build_theater.py) and the time a pulse takes to climb. */
    private const val CHASE_ROWS = 19f
    private const val CHASE_PERIOD_S = 3.2f

    private val NAME = Regex("^Anim_([a-z]+)_([0-9A-Fa-f]{6})_(\\d+)")

    fun parse(materialName: String): LightSpec? {
        val m = NAME.find(materialName) ?: return null
        val hex = m.groupValues[2]
        fun channel(at: Int) = hex.substring(at, at + 2).toInt(16) / 255f
        return LightSpec(m.groupValues[1], channel(0), channel(2), channel(4), m.groupValues[3].toInt())
    }

    /** Brightness of a light playing [pattern] at [timeSec], offset by its [index]. */
    fun brightness(pattern: String, timeSec: Float, index: Int): Float = when (pattern) {
        // A slow swell: a light that seems to breathe. Every few lights have another pace.
        "breathe" -> {
            val period = 4f + (index % 3) * 0.8f
            val wave = 0.5f + 0.5f * sin(2f * PI.toFloat() * timeSec / period + index * 1.7f)
            0.25f + 0.75f * wave
        }
        // A warm light that is not quite steady, now and then dipping for a moment
        "flicker" -> {
            val unsteady = 0.82f + 0.18f * valueNoise(timeSec * 9f + index * 17f)
            val dip = fraction((timeSec + index * 3.1f) / 7.3f) < 0.025f
            if (dip) 0.3f else unsteady
        }
        // The hum of an energy blade: a quick shimmer on a slow swell
        "hum" -> {
            val shimmer = 0.05f * sin(2f * PI.toFloat() * 7.3f * timeSec + index)
            val swell = 0.06f * sin(2f * PI.toFloat() * 0.7f * timeSec + index * 2.3f)
            (0.9f + shimmer + swell).coerceIn(0f, 1f)
        }
        // A pulse of light climbing a row of lights toward the screen: [index] is the row
        // (0 = nearest the screen, ROWS - 1 = the back), so every row peaks in its turn
        "chase" -> {
            val wave = 0.5f + 0.5f * sin(2f * PI.toFloat() * (timeSec / CHASE_PERIOD_S + index / CHASE_ROWS))
            0.15f + 0.85f * wave * wave * wave
        }
        // A small indicator: a short flash every couple of seconds, dim in between
        "blink" -> if (fraction((timeSec + index * 0.37f) / 2f) < 0.12f) 1f else 0.2f
        else -> 1f
    }

    private fun fraction(x: Float): Float = x - floor(x)

    /** Smooth noise between 0 and 1: random values at whole numbers, blended in between. */
    private fun valueNoise(x: Float): Float {
        val i = floor(x)
        val f = x - i
        val smooth = f * f * (3f - 2f * f)
        val a = hash01(i.toInt())
        val b = hash01(i.toInt() + 1)
        return a + (b - a) * smooth
    }

    private fun hash01(n: Int): Float {
        var h = n * 374761393 + 668265263
        h = (h xor (h ushr 13)) * 1274126177
        h = h xor (h ushr 16)
        return (h and 0xFFFF) / 65535f
    }
}
