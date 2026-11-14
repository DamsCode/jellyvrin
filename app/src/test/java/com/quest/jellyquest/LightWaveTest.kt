package com.quest.jellyquest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LightWaveTest {

    private val red = floatArrayOf(1f, 0f, 0f)
    private val blue = floatArrayOf(0f, 0f, 1f)

    private fun colourAt(history: ColourHistory, t: Float): FloatArray =
        FloatArray(3).also { history.at(t, it) }

    @Test
    fun `an empty history is black`() {
        assertEquals(listOf(0f, 0f, 0f), colourAt(ColourHistory(), 3f).toList())
    }

    @Test
    fun `the history gives back each moment's colour and blends between them`() {
        val h = ColourHistory()
        h.add(0f, red)
        h.add(1f, blue)
        assertEquals(1f, colourAt(h, 0f)[0], 0.001f)
        assertEquals(1f, colourAt(h, 1f)[2], 0.001f)
        val mid = colourAt(h, 0.5f)
        assertEquals(0.5f, mid[0], 0.001f)
        assertEquals(0.5f, mid[2], 0.001f)
    }

    @Test
    fun `before the first moment and after the last, the nearest colour is kept`() {
        val h = ColourHistory()
        h.add(2f, red)
        h.add(3f, blue)
        assertEquals(1f, colourAt(h, -5f)[0], 0.001f)
        assertEquals(1f, colourAt(h, 99f)[2], 0.001f)
    }

    @Test
    fun `old moments are forgotten but the ones around the span's start are kept`() {
        val h = ColourHistory(spanSeconds = 2f)
        for (i in 0..100) h.add(i * 0.1f, if (i < 50) red else blue)
        // 10 s have passed: the span is only 2 s, so t = 9 is still known (blue) ...
        assertEquals(1f, colourAt(h, 9f)[2], 0.001f)
        // ... while t = 1 has been dropped: it reads as the oldest colour kept, which is blue
        assertEquals(1f, colourAt(h, 1f)[2], 0.001f)
    }

    @Test
    fun `time going backward starts the history afresh`() {
        val h = ColourHistory()
        h.add(10f, red)
        h.add(1f, blue)
        assertEquals(1f, colourAt(h, 1f)[2], 0.001f)
        assertEquals(0f, colourAt(h, 1f)[0], 0.001f)
    }

    private val spec = LightWave.MULTIPLEX

    private fun red(p: Int) = (p shr 16) and 0xFF
    private fun blue(p: Int) = p and 0xFF

    @Test
    fun `a new colour reaches the back of the room later than the front`() {
        val h = ColourHistory()
        // red until t = 10, then blue
        var t = 0f
        while (t <= 10.5f) { h.add(t, if (t < 10f) red else blue); t += 0.05f }
        // half a second after the switch: the front of the room (a few metres out) shows blue, the back is still red
        val pixels = LightWave.wallPixels(h, 10.5f, spec)
        val top = 0
        val front = pixels[top * spec.columns + 8]
        val back = pixels[top * spec.columns + spec.columns - 1]
        assertTrue("front should be blue: ${blue(front)} / red ${red(front)}", blue(front) > red(front))
        assertTrue("back should still be red: ${red(back)} / blue ${blue(back)}", red(back) > blue(back))
    }

    @Test
    fun `the wave reaches the back after the distance divided by its speed`() {
        val h = ColourHistory()
        var t = 0f
        while (t <= 14f) { h.add(t, if (t < 10f) red else blue); t += 0.05f }
        // 2.6 s after the switch every column has caught up: 30 m / 16 m/s is under 2 s
        val pixels = LightWave.wallPixels(h, 12.6f, spec)
        for (col in 0 until spec.columns) {
            val p = pixels[col]
            assertTrue("column $col", blue(p) >= red(p))
        }
    }

    @Test
    fun `the light fades toward the back of the room`() {
        val h = ColourHistory()
        h.add(0f, floatArrayOf(1f, 1f, 1f))
        h.add(30f, floatArrayOf(1f, 1f, 1f))
        val pixels = LightWave.wallPixels(h, 20f, spec)
        // from the middle of the room on (the front is kept dark on purpose, see below)
        assertTrue(red(pixels[spec.columns / 2]) > red(pixels[spec.columns - 1]))
    }

    @Test
    fun `the wave stays off beside the screen and builds up toward the audience`() {
        val h = ColourHistory()
        h.add(0f, floatArrayOf(1f, 1f, 1f))
        h.add(30f, floatArrayOf(1f, 1f, 1f))
        val walls = LightWave.wallPixels(h, 10f, spec)
        val ceiling = LightWave.ceilingPixels(h, 10f, spec)
        // right at the screen the wave adds next to nothing: only the glow shows there
        assertTrue("wall ${red(walls[0])}", red(walls[0]) < 8)
        assertTrue("ceiling ${red(ceiling[0])}", red(ceiling[0]) < 8)
        // ... and it has built up well before the middle of the room
        assertTrue(red(walls[spec.columns / 2]) > 5 * red(walls[0]).coerceAtLeast(1))
    }

    @Test
    fun `no strength and no light give a black wave`() {
        val h = ColourHistory()
        h.add(0f, floatArrayOf(1f, 1f, 1f))
        val off = LightWave.wallPixels(h, 5f, spec.copy(strength = 0f))
        assertTrue(off.all { red(it) == 0 && blue(it) == 0 })
        val dark = LightWave.wallPixels(ColourHistory(), 5f, spec)
        assertTrue(dark.all { red(it) == 0 && blue(it) == 0 })
    }

    @Test
    fun `the wall is brighter toward the top than the bottom`() {
        val h = ColourHistory()
        h.add(0f, floatArrayOf(1f, 1f, 1f))
        h.add(30f, floatArrayOf(1f, 1f, 1f))
        val pixels = LightWave.wallPixels(h, 10f, spec)
        val topRow = red(pixels[spec.columns / 2])
        val bottomRow = red(pixels[(spec.wallRows - 1) * spec.columns + spec.columns / 2])
        assertTrue(topRow > bottomRow)
    }

    @Test
    fun `the ceiling has one colour across the room`() {
        val h = ColourHistory()
        h.add(0f, floatArrayOf(1f, 0.5f, 0f))
        h.add(30f, floatArrayOf(1f, 0.5f, 0f))
        val pixels = LightWave.ceilingPixels(h, 10f, spec)
        for (col in listOf(0, 20, 63)) {
            val first = pixels[col]
            for (row in 1 until spec.ceilingRows) assertEquals(first, pixels[row * spec.columns + col])
        }
    }
}
