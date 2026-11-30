package com.quest.jellyvrin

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
        // the column six metres from the screen, whatever the picture's resolution
        val front = pixels[top * spec.columns + ((6f - spec.y0) / (spec.y1 - spec.y0) * spec.columns).toInt()]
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
    fun `a change of colour travels as a front brighter than the steady tint`() {
        // isolate the front from the distance effects
        val flat = spec.copy(fadeInM = 0f, reachM = 1e6f, softness = 0f)
        val h = ColourHistory()
        var t = 0f
        while (t <= 11f) {
            // red until 10 s, then a quick change to blue over 0.4 s
            val f = ((t - 10f) / 0.4f).coerceIn(0f, 1f)
            h.add(t, floatArrayOf(1f - f, 0f, f))
            t += 0.02f
        }
        // at 10.9 s the front is 12-22 m out (the change left the screen at 10.0-10.4 s)
        val pixels = LightWave.wallPixels(h, 10.9f, flat)
        fun blueAt(y: Float): Int {
            val col = ((y - flat.y0) / (flat.y1 - flat.y0) * flat.columns).toInt()
            return blue(pixels[col])
        }
        val inFront = blueAt(16f)   // the change is passing here
        val steady = blueAt(5f)     // already blue for a while: only the steady tint
        assertTrue("front $inFront vs steady $steady", inFront > steady * 2)
        assertTrue(steady > 0)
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
            // the same colour, give or take the grain that keeps a soft gradient from banding
            for (row in 1 until spec.ceilingRows) {
                val p = pixels[row * spec.columns + col]
                assertTrue("column $col row $row", listOf(16, 8, 0).all { Math.abs(((p shr it) and 0xFF) - ((first shr it) and 0xFF)) <= 1 })
            }
        }
    }

    // --- the Panorama's wave: a travelling band, kept light enough to leave the walls in sight ---

    private val panorama = LightWave.PANORAMA

    @Test
    fun `the Panorama's wave never hides the wall, even at full strength on a white picture`() {
        val h = ColourHistory()
        var t = 0f
        // a picture that flashes between white and black all the time: the most the wave can be asked for
        while (t <= 10f) {
            h.add(t, if ((t * 4).toInt() % 2 == 0) floatArrayOf(1f, 1f, 1f) else floatArrayOf(0f, 0f, 0f))
            t += 0.02f
        }
        val limit = (panorama.maxLevel * 255).toInt() + 3
        for (gain in listOf(1f, 1.4f, 3f)) {
            val pixels = LightWave.wallPixels(h, 10f, panorama, gain)
            assertTrue("gain $gain: ${pixels.maxOf { red(it) }}", pixels.all { red(it) <= limit })
        }
    }

    @Test
    fun `on a calm picture the Panorama's wave is only a faint tint`() {
        val h = ColourHistory()
        h.add(0f, floatArrayOf(1f, 1f, 1f))
        h.add(30f, floatArrayOf(1f, 1f, 1f))
        val pixels = LightWave.wallPixels(h, 20f, panorama, 1.4f)
        val brightest = pixels.maxOf { red(it) }
        assertTrue("brightest $brightest", brightest < 60)
        assertTrue(brightest > 0)
    }

    @Test
    fun `a change of colour in the Panorama is a band much brighter than the calm behind it`() {
        val h = ColourHistory()
        var t = 0f
        while (t <= 12f) {
            val f = ((t - 10f) / 0.4f).coerceIn(0f, 1f)
            h.add(t, floatArrayOf(1f - f, 0f, f))
            t += 0.02f
        }
        // a slower room (12 m/s): two seconds after the change it left the screen, the band is 14 to 24 m out
        val slow = panorama.copy(speedMps = 12f)
        val pixels = LightWave.wallPixels(h, 12f, slow, 1f)
        fun blueAt(y: Float): Int = blue(pixels[((y - slow.y0) / (slow.y1 - slow.y0) * slow.columns).toInt()])
        val band = blueAt(18f)
        val calm = blueAt(5f)
        assertTrue("band $band vs calm $calm", band > calm * 3)
    }
}
