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
    fun `a poster wider than a screen is shown whole, with a dimmed blur above and below`() {
        // red in the outer quarters, white in the middle; shown whole there is red at both sides
        val wide = poster(160, 80) { x, _ -> if (x < 40 || x >= 120) rgb(255, 0, 0) else rgb(255, 255, 255) }
        val a = PanelWall.posterPixels(wide, 160, 80, spec, flip = false)
        assertTrue(red(at(a, 0, 1, 20)) > 240 && green(at(a, 0, 1, 20)) < 20)
        assertTrue(red(at(a, 0, spec.columns - 2, 20)) > 240 && green(at(a, 0, spec.columns - 2, 20)) < 20)
        assertTrue(green(at(a, 0, 10, 20)) > 240)
        // above and below the poster is the blur: not black, and dimmer than the poster
        val above = at(a, 0, 10, 2)
        assertTrue(red(above) in 20..200)
        assertTrue(red(above) < red(at(a, 0, 10, 20)))
    }

    @Test
    fun `a poster narrower than a screen is shown whole, with a dimmed blur at the sides`() {
        // green in the top and bottom quarters, white between: shown whole, the top and bottom rows are green
        val tall = poster(40, 160) { _, y -> if (y < 40 || y >= 120) rgb(0, 255, 0) else rgb(255, 255, 255) }
        val a = PanelWall.posterPixels(tall, 40, 160, spec, flip = false)
        assertTrue(green(at(a, 0, 10, 1)) > 240 && red(at(a, 0, 10, 1)) < 20)
        assertTrue(green(at(a, 0, 10, spec.rows - 2)) > 240 && red(at(a, 0, 10, spec.rows - 2)) < 20)
        // at the side of the poster it is the blur
        val side = at(a, 0, 1, 20)
        assertTrue(green(side) in 20..200)
        assertTrue(green(side) < green(at(a, 0, 10, 1)))
    }

    @Test
    fun `a poster of the screen's own shape fills it from edge to edge`() {
        val same = poster(40, 80) { x, y -> if (x < 2 || x >= 38 || y < 2 || y >= 78) rgb(255, 0, 0) else rgb(0, 0, 255) }
        val a = PanelWall.posterPixels(same, 40, 80, spec, flip = false)
        assertTrue(red(at(a, 0, 0, 20)) > 200)
        assertTrue(red(at(a, 0, spec.columns - 1, 20)) > 200)
        assertTrue(red(at(a, 0, 10, 0)) > 200)
        assertTrue(red(at(a, 0, 10, spec.rows - 1)) > 200)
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
    fun `the posters ease to full brightness when paused and back to the dim level when playing`() {
        val min = PosterLevels.MIN_LEVEL
        assertTrue(min > 0f && min < 0.5f)
        var level = min
        repeat(100) { level = PosterLevels.ease(level, 1f, 0.01f) }
        assertEquals(1f, level, 1e-5f)
        assertEquals(1f, PosterLevels.ease(1f, 1f, 1f), 0f)
        repeat(200) { level = PosterLevels.ease(level, min, 0.01f) }
        assertEquals(min, level, 1e-5f)
        assertEquals(min, PosterLevels.ease(min, min, 1f), 0f)
        // coming up is quicker than going down
        val up = PosterLevels.ease(min, 1f, 0.1f) - min
        val down = 1f - PosterLevels.ease(1f, min, 0.1f)
        assertTrue(up > down)
    }

    @Test
    fun `the dim level is a whole step, so it is painted once and then left alone`() {
        assertEquals(PosterLevels.MIN_LEVEL * PosterLevels.STEPS, PosterLevels.step(PosterLevels.MIN_LEVEL).toFloat(), 1e-4f)
        assertEquals(PosterLevels.STEPS, PosterLevels.step(1f))
    }

    @Test
    fun `the panorama's screens are the shape of its windows`() {
        // 2.3 m wide by 5 m tall (scripts/build_panorama.py)
        val s = PanelWall.PANORAMA
        assertEquals(2.3f / 5.0f, s.columns.toFloat() / s.rows, 0.01f)
        assertEquals(7, s.panels)
    }
}

class PanoramaGlowTest {
    @Test
    fun `the wall glow of the panorama fits between its pilasters and is a real texture`() {
        val g = ScreenGlow.PANORAMA
        // the pilasters stand 0.4 m out of the side walls at 8.5 m (scripts/build_panorama.py)
        assertTrue(g.x1 <= 8.5f - 0.4f && -g.x0 <= 8.5f - 0.4f)
        assertEquals(-g.x0, g.x1, 0f)
        assertTrue(g.textureW >= 64 && g.textureH >= 32)
    }

    @Test
    fun `the glow round the picture is bright at its edge and gone at the sides of the wall`() {
        val g = ScreenGlow.PANORAMA
        val red = EdgeColors(
            FloatArray(FilmColorSampler.TOP_SEGMENTS * 3) { if (it % 3 == 0) 1f else 0f },
            FloatArray(FilmColorSampler.SIDE_SEGMENTS * 3) { if (it % 3 == 0) 1f else 0f },
            FloatArray(FilmColorSampler.SIDE_SEGMENTS * 3) { if (it % 3 == 0) 1f else 0f },
            FloatArray(FilmColorSampler.TOP_SEGMENTS * 3) { if (it % 3 == 0) 1f else 0f },
            floatArrayOf(1f, 0f, 0f),
        )
        val pixels = ScreenGlow.pixels(red, 1f, g)
        fun r(col: Int, row: Int) = (pixels[row * g.textureW + col] shr 16) and 0xFF
        // a row level with the picture's middle, just outside its right edge (x = 7.2 m) and at the wall's side (x = 8.05 m)
        val row = ((g.z1 - g.nominal.centreZ) / (g.z1 - g.z0) * g.textureH).toInt()
        val near = ((7.2f - g.x0) / (g.x1 - g.x0) * g.textureW).toInt()
        val side = g.textureW - 1
        assertTrue(r(near, row) > 30)
        assertTrue(r(near, row) > r(side, row))
    }
}

class GlowShapeTest {
    private val picture = ScreenGlow.Picture(halfW = 7f, halfH = 2.9f, centreZ = 4f)
    private val base = ScreenGlow.PANORAMA.copy(cornerRoundM = 0f)
    private val round = ScreenGlow.PANORAMA.copy(cornerRoundM = 2.5f)

    private fun dist(spec: ScreenGlow.Spec, x: Float, z: Float): Float {
        val dx = maxOf(Math.abs(x) - picture.halfW, 0f)
        val dz = maxOf(Math.abs(z - picture.centreZ) - picture.halfH, 0f)
        return ScreenGlow.glowDistance(x, z, dx, dz, picture, spec)
    }

    @Test
    fun `level with an edge the light spreads from the edge, rounded or not`() {
        // beside the picture's middle, and above it
        assertEquals(dist(base, 7.8f, 4f), dist(round, 7.8f, 4f), 1e-4f)
        assertEquals(dist(base, 0f, 7.4f), dist(round, 0f, 7.4f), 1e-4f)
        assertEquals(0.8f, dist(round, 7.8f, 4f), 1e-4f)
    }

    @Test
    fun `toward the corners a rounded glow is further from the picture, so dimmer`() {
        // diagonally off a corner: 0.8 m beyond both edges
        val corner = dist(base, 7.8f, 7.7f)
        val rounded = dist(round, 7.8f, 7.7f)
        assertTrue("$rounded vs $corner", rounded > corner + 0.2f)
    }

    @Test
    fun `inside the picture there is no distance`() {
        assertEquals(0f, dist(round, 0f, 4f), 0f)
        assertEquals(0f, dist(round, 5f, 5f), 0f)
    }
}

class GlowBottomTest {
    private val g = ScreenGlow.PANORAMA
    private val picture = g.nominal

    private fun weight(spec: ScreenGlow.Spec, x: Float, z: Float): Float {
        val m = ScreenGlow.mask(spec, picture, false)
        val col = ((x - spec.x0) / (spec.x1 - spec.x0) * spec.textureW).toInt().coerceIn(0, spec.textureW - 1)
        val row = ((spec.z1 - z) / (spec.z1 - spec.z0) * spec.textureH).toInt().coerceIn(0, spec.textureH - 1)
        return m.weights[row * spec.textureW + col]
    }

    @Test
    fun `there is no wall glow below the picture's bottom edge, and it comes in above it`() {
        val bottom = picture.centreZ - picture.halfH
        assertTrue(g.glowBottomFadeM >= 0f)
        // beside the picture, a little below its bottom edge and level with it
        assertEquals(0f, weight(g, 7.5f, bottom - 0.3f), 0f)
        assertEquals(0f, weight(g, 7.5f, 0.3f), 0f)
        // and higher up it is there
        assertTrue(weight(g, 7.5f, bottom + 1.5f) > 0.05f)
        // ramping up from the edge
        assertTrue(weight(g, 7.5f, bottom + 0.1f) < weight(g, 7.5f, bottom + 0.6f))
    }

    @Test
    fun `without the option the glow goes all the way down, as in the multiplex`() {
        val all = g.copy(glowBottomFadeM = -1f)
        assertTrue(weight(all, 7.5f, 0.6f) > 0f)
        assertEquals(-1f, ScreenGlow.MULTIPLEX.glowBottomFadeM, 0f)
    }
}

class ServerLogoTest {
    private fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b

    @Test
    fun `a logo is laid on the dark ground, transparent parts showing the ground and opaque parts the logo`() {
        val ground = argb(255, 8, 8, 14)
        val flat = PanelWall.flattened(intArrayOf(argb(0, 255, 255, 255), argb(255, 200, 40, 90), argb(128, 255, 255, 255)), ground)
        assertEquals(argb(255, 8, 8, 14), flat[0])
        assertEquals(argb(255, 200, 40, 90), flat[1])
        // half transparent white: about half way between the ground and white
        val mid = (flat[2] shr 16) and 0xFF
        assertTrue(mid in 125..140)
        assertTrue(flat.all { (it ushr 24) == 0xFF })
    }

    @Test
    fun `the logo is looked for on the server's web page, best first`() {
        val urls = com.quest.jellyvrin.streaming.serverLogoUrls("https://media.example.com")
        assertEquals("https://media.example.com/web/touchicon512.png", urls.first())
        assertTrue(urls.all { it.startsWith("https://media.example.com/web/") && it.endsWith(".png") })
    }
}
