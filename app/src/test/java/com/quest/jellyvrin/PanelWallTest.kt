package com.quest.jellyvrin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelWallTest {

    private val spec = PanelWall.Spec(panels = 3, columns = 20, rows = 40)

    private fun red(p: Int) = (p shr 16) and 0xFF
    private fun green(p: Int) = (p shr 8) and 0xFF
    private fun blue(p: Int) = p and 0xFF
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    private fun poster(w: Int, h: Int, pixel: (x: Int, y: Int) -> Int) = IntArray(w * h) { pixel(it % w, it / w) }

    private fun at(pixels: IntArray, panel: Int, col: Int, row: Int) = pixels[row * spec.textureW + panel * spec.columns + col]

    @Test
    fun `a screen off is black and opaque`() {
        val black = PanelWall.black(spec)
        assertEquals(spec.textureW * spec.textureH, black.size)
        assertTrue(black.all { it == rgb(0, 0, 0) })
    }

    @Test
    fun `every screen shows the whole poster, the same way`() {
        // a poster with the shape of a screen: red on the left half, blue on the right
        val p = poster(40, 80) { x, _ -> if (x < 20) rgb(255, 0, 0) else rgb(0, 0, 255) }
        val pixels = PanelWall.posterPixels(p, 40, 80, spec, flip = false)
        for (panel in 0 until spec.panels) {
            assertTrue(red(at(pixels, panel, 2, 20)) > 240)
            assertTrue(blue(at(pixels, panel, spec.columns - 3, 20)) > 240)
        }
    }

    @Test
    fun `flipping turns the poster round`() {
        val p = poster(40, 80) { x, _ -> if (x < 20) rgb(255, 0, 0) else rgb(0, 0, 255) }
        val pixels = PanelWall.posterPixels(p, 40, 80, spec, flip = true)
        assertTrue(blue(at(pixels, 0, 2, 20)) > 240)
        assertTrue(red(at(pixels, 0, spec.columns - 3, 20)) > 240)
    }

    @Test
    fun `a poster narrower than a screen is trimmed top and bottom, a wider one at the sides`() {
        // narrower than the screen's 1:2: green in the top and bottom quarters, white between; they are trimmed away
        val tall = poster(40, 160) { _, y -> if (y < 40 || y >= 120) rgb(0, 255, 0) else rgb(255, 255, 255) }
        val a = PanelWall.posterPixels(tall, 40, 160, spec, flip = false)
        assertTrue(green(at(a, 0, 10, 0)) > 200 && red(at(a, 0, 10, 0)) > 200)
        // wider: red in the outer quarters, white in the middle; the red is trimmed away
        val wide = poster(160, 80) { x, _ -> if (x < 40 || x >= 120) rgb(255, 0, 0) else rgb(255, 255, 255) }
        val b = PanelWall.posterPixels(wide, 160, 80, spec, flip = false)
        for (col in 0 until spec.columns) assertTrue(green(at(b, 0, col, 20)) > 200)
    }

    @Test
    fun `no poster leaves the screens black`() {
        val pixels = PanelWall.posterPixels(IntArray(0), 0, 0, spec, flip = false)
        assertTrue(pixels.all { it == rgb(0, 0, 0) })
    }

    @Test
    fun `dimming scales the colours and keeps them opaque`() {
        val src = intArrayOf(rgb(200, 100, 50), rgb(255, 255, 255))
        val out = IntArray(2)
        PanelWall.dimmed(src, 0.5f, out)
        assertEquals(100, red(out[0]))
        assertEquals(50, green(out[0]))
        assertEquals(25, blue(out[0]))
        assertEquals(0xFF, (out[0] shr 24) and 0xFF)
        PanelWall.dimmed(src, 1f, out)
        assertEquals(255, red(out[1]))
        PanelWall.dimmed(src, 0f, out)
        assertTrue(out.all { it == rgb(0, 0, 0) })
    }

    @Test
    fun `the poster fades in, stays, fades down to a dim level and stays there`() {
        val min = PosterTimeline.MIN_LEVEL
        assertEquals(0f, PosterTimeline.level(-1f), 0f)
        assertEquals(0f, PosterTimeline.level(0f), 0f)
        assertEquals(0.5f, PosterTimeline.level(PosterTimeline.FADE_IN_SECONDS / 2f), 1e-5f)
        assertEquals(1f, PosterTimeline.level(PosterTimeline.FADE_IN_SECONDS + 1f), 0f)
        val fadeOutStart = PosterTimeline.FADE_IN_SECONDS + PosterTimeline.HOLD_SECONDS
        assertEquals(1f, PosterTimeline.level(fadeOutStart), 1e-5f)
        assertEquals((1f + min) / 2f, PosterTimeline.level(fadeOutStart + PosterTimeline.FADE_OUT_SECONDS / 2f), 1e-5f)
        assertEquals(min, PosterTimeline.level(fadeOutStart + PosterTimeline.FADE_OUT_SECONDS), 1e-5f)
        assertEquals(min, PosterTimeline.level(1000f), 0f)
        assertTrue(min > 0f && min < 0.5f)
        assertEquals(PosterTimeline.STEPS, PosterTimeline.step(PosterTimeline.FADE_IN_SECONDS + 1f))
        // the dim level is a whole step, so it is painted once and then left alone
        assertEquals(min * PosterTimeline.STEPS, PosterTimeline.step(1000f).toFloat(), 1e-4f)
    }

    @Test
    fun `the panorama's screens are the shape of its windows`() {
        // 2.3 m wide by 5 m tall (scripts/build_panorama.py)
        val s = PanelWall.PANORAMA
        assertEquals(2.3f / 5.0f, s.columns.toFloat() / s.rows, 0.01f)
        assertEquals(7, s.panels)
    }
}
