package com.quest.jellyvrin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelWallTest {

    private val spec = PanelWall.PANORAMA
    private val shape = ScreenGlow.PANORAMA
    private val picture = shape.nominal

    private fun red(p: Int) = (p shr 16) and 0xFF
    private fun blue(p: Int) = p and 0xFF

    private fun edge(r: Float, g: Float, b: Float) =
        FloatArray(FilmColorSampler.SIDE_SEGMENTS * 3) { when (it % 3) { 0 -> r; 1 -> g; else -> b } }

    private fun historyOf(change: Float, left: FloatArray, right: FloatArray, before: FloatArray): PanelWall.History {
        val h = PanelWall.newHistory()
        var t = 0f
        while (t <= 12f) {
            if (t < change) h.add(t, before, before) else h.add(t, left, right)
            t += 0.05f
        }
        return h
    }

    /** The pixel of [panel]'s middle column and a row near the middle of the wall. */
    private fun middle(pixels: IntArray, panel: Int): Int =
        pixels[(spec.rows / 2) * spec.textureW + panel * spec.columns + spec.columns / 2]

    @Test
    fun `each wall takes the colour of its own edge of the picture`() {
        val h = PanelWall.newHistory()
        for (i in 0..20) h.add(i * 0.1f, edge(1f, 0f, 0f), edge(0f, 0f, 1f))
        val left = PanelWall.pixels(h, 2f, spec, true, picture, shape, 1f)
        val right = PanelWall.pixels(h, 2f, spec, false, picture, shape, 1f)
        assertTrue(red(middle(left, 0)) > 100 && blue(middle(left, 0)) < 20)
        assertTrue(blue(middle(right, 0)) > 100 && red(middle(right, 0)) < 20)
    }

    @Test
    fun `a new colour reaches the back panels after the front ones`() {
        val red = edge(1f, 0f, 0f)
        val blue = edge(0f, 0f, 1f)
        // red until 10 s, then blue: half a second later the front panel is blue, the back one still red
        val h = historyOf(10f, blue, blue, red)
        val pixels = PanelWall.pixels(h, 10.45f, spec, true, picture, shape, 1f)
        val front = middle(pixels, 0)
        val back = middle(pixels, spec.panels - 1)
        assertTrue("front blue ${blue(front)} red ${red(front)}", blue(front) > red(front))
        assertTrue("back red ${red(back)} blue ${blue(back)}", red(back) > blue(back))
    }

    @Test
    fun `a panel's rows follow the picture's edge from top to bottom`() {
        val top = edge(0f, 0f, 0f).also { for (s in 0 until 3) { it[s * 3] = 1f } }   // the first three segments red, the rest black
        val h = PanelWall.newHistory()
        for (i in 0..20) h.add(i * 0.1f, top, top)
        val pixels = PanelWall.pixels(h, 2f, spec, true, picture, shape, 1f)
        val upper = pixels[0 * spec.textureW + spec.columns / 2]
        val lower = pixels[(spec.rows - 1) * spec.textureW + spec.columns / 2]
        assertTrue("upper ${red(upper)} lower ${red(lower)}", red(upper) > red(lower) + 40)
    }

    @Test
    fun `no light and no history give black screens`() {
        val h = PanelWall.newHistory()
        assertTrue(PanelWall.pixels(h, 5f, spec, true, picture, shape, 1f).all { red(it) == 0 && blue(it) == 0 })
        val lit = PanelWall.newHistory()
        lit.add(0f, edge(1f, 1f, 1f), edge(1f, 1f, 1f))
        assertTrue(PanelWall.pixels(lit, 5f, spec, true, picture, shape, 0f).all { red(it) == 0 })
    }

    @Test
    fun `while a film plays the windows look like glass, darker at the edges and with a glint in the corner`() {
        val h = PanelWall.newHistory()
        for (i in 0..20) h.add(i * 0.1f, edge(1f, 1f, 1f), edge(1f, 1f, 1f))
        val pixels = PanelWall.pixels(h, 2f, spec, true, picture, shape, 1f)
        // along the bottom of the first window, away from the glint: the middle beats the edge
        val bottom = (spec.rows - 1) * spec.textureW
        assertTrue("edge ${red(pixels[bottom])} middle ${red(pixels[bottom + spec.columns / 2])}",
            red(pixels[bottom + spec.columns / 2]) > red(pixels[bottom]) + 20)
        // near the top left corner of the window the glint lifts the picture's colour: brighter than lower down, at
        // the same distance from the edge
        val corner = (spec.rows / 10) * spec.textureW + spec.columns / 5
        val lower = (spec.rows / 2) * spec.textureW + spec.columns / 5
        assertTrue("corner ${red(pixels[corner])} lower ${red(pixels[lower])}", red(pixels[corner]) > red(pixels[lower]))
        // while a black picture gets no glint at all (see "no light and no history give black screens")
    }

    @Test
    fun `time going backward starts the history afresh`() {
        val h = PanelWall.newHistory()
        h.add(10f, edge(1f, 0f, 0f), edge(1f, 0f, 0f))
        h.add(1f, edge(0f, 0f, 1f), edge(0f, 0f, 1f))
        val out = FloatArray(FilmColorSampler.SIDE_SEGMENTS * 6)
        h.at(1f, out)
        assertEquals(0f, out[0], 0.001f)
        assertEquals(1f, out[2], 0.001f)
    }

    @Test
    fun `the room's panels fit between its walls`() {
        val last = spec.firstYM + spec.pitchM * (spec.panels - 1) + spec.widthM / 2
        assertTrue(last < 30f)
        assertTrue(spec.pitchM > spec.widthM)
        assertEquals(spec.panels * spec.columns, spec.textureW)
    }

    private fun green(p: Int) = (p shr 8) and 0xFF

    @Test
    fun `with the house lights up the walls carry colours of their own, cyan on one side and magenta on the other`() {
        val plus = PanelWall.idlePixels(spec, 3f, plusWall = true)
        val minus = PanelWall.idlePixels(spec, 3f, plusWall = false)
        assertEquals(spec.textureW * spec.textureH, plus.size)
        for (panel in 0 until spec.panels) {
            val p = middle(plus, panel)
            val m = middle(minus, panel)
            assertTrue("plus panel $panel: blue ${blue(p)} red ${red(p)}", blue(p) > red(p) && blue(p) > 60)
            assertTrue("minus panel $panel: red ${red(m)} green ${green(m)}", red(m) > green(m) && red(m) > 40)
        }
    }

    @Test
    fun `the resting colours drift with time and never go black`() {
        val now = PanelWall.idlePixels(spec, 0f, plusWall = true)
        val later = PanelWall.idlePixels(spec, 6f, plusWall = true)
        assertTrue(now.indices.any { now[it] != later[it] })
        for (t in listOf(0f, 2f, 5f, 9f)) {
            val pixels = PanelWall.idlePixels(spec, t, plusWall = false)
            assertTrue("at $t s", pixels.all { maxOf(red(it), green(it), blue(it)) > 20 })
        }
    }

    @Test
    fun `the panorama washes its walls with the screen's colour, strongest near the screen`() {
        val shape = ScreenGlow.PANORAMA
        val wave = shape.wave!!
        assertTrue(shape.floor != null)
        assertTrue(wave.y1 <= 30f)
        val h = ColourHistory()
        h.add(0f, floatArrayOf(0.2f, 0.4f, 1f))
        h.add(30f, floatArrayOf(0.2f, 0.4f, 1f))
        val walls = LightWave.wallPixels(h, 10f, wave)
        fun blue(p: Int) = p and 0xFF
        val near = blue(walls[0])
        val far = blue(walls[wave.columns - 1])
        // a steady wash that is clearly there at the front and weaker, but not gone, at the back
        assertTrue("near $near", near > 60)
        assertTrue("far $far vs near $near", far in 1 until near)
    }
}
