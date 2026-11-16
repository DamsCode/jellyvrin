package com.quest.jellyvrin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenGlowTest {

    private val spec = ScreenGlow.NIGHT_CITY

    private fun solid(w: Int, h: Int, argb: Int) = IntArray(w * h) { argb }

    private val red = 0xFFFF0000.toInt()
    private val black = 0xFF000000.toInt()

    @Test
    fun `black bars around the picture are skipped`() {
        val w = 32
        val h = 18
        val pixels = IntArray(w * h) { black }
        for (y in 3 until 15) for (x in 0 until w) pixels[y * w + x] = red
        val (l, t, r, b) = FilmColorSampler.contentBounds(pixels, w, h)
        assertEquals(0, l)
        assertEquals(3, t)
        assertEquals(w, r)
        assertEquals(15, b)
    }

    @Test
    fun `a small bright shape in the middle of a black frame is not taken for the whole picture`() {
        // a logo: bright pixels in the middle, black all round, well beyond what a bar can be
        val w = 64
        val h = 36
        val pixels = IntArray(w * h) { black }
        for (y in 14 until 22) for (x in 22 until 42) pixels[y * w + x] = red
        val (l, t, r, b) = FilmColorSampler.contentBounds(pixels, w, h)
        assertEquals(listOf(0, 0, w, h), listOf(l, t, r, b))
        // so the edges the lights read are the frame's own (black), not the logo's
        val colours = FilmColorSampler.sample(pixels, w, h, withPictures = true)
        assertEquals(0f, colours.left[0], 0.001f)
        assertEquals(0f, colours.right[0], 0.001f)
        assertEquals(0f, colours.leftPicture!![0], 0.001f)
    }

    @Test
    fun `an all-black frame has no bars to find`() {
        val (l, t, r, b) = FilmColorSampler.contentBounds(solid(32, 18, black), 32, 18)
        assertEquals(listOf(0, 0, 32, 18), listOf(l, t, r, b))
    }

    @Test
    fun `the edges of a red picture are red and its average too`() {
        val colours = FilmColorSampler.sample(solid(32, 18, red), 32, 18)
        assertEquals(1f, colours.top[0], 0.001f)
        assertEquals(0f, colours.top[1], 0.001f)
        assertEquals(1f, colours.left[0], 0.001f)
        assertEquals(1f, colours.right[0], 0.001f)
        assertEquals(1f, colours.average[0], 0.001f)
    }

    @Test
    fun `left and right edges are read separately`() {
        val w = 32
        val h = 18
        val green = 0xFF00FF00.toInt()
        val pixels = IntArray(w * h) { if (it % w < w / 2) red else green }
        val colours = FilmColorSampler.sample(pixels, w, h)
        assertTrue(colours.left[0] > 0.9f && colours.left[1] < 0.1f)
        assertTrue(colours.right[1] > 0.9f && colours.right[0] < 0.1f)
        assertTrue(colours.top[0] > 0.9f)                                           // first top segment: left
        assertTrue(colours.top[(FilmColorSampler.TOP_SEGMENTS - 1) * 3 + 1] > 0.9f) // last: right
    }

    @Test
    fun `blending moves a fraction of the way`() {
        val current = floatArrayOf(0f, 1f)
        FilmColorSampler.blendInto(current, floatArrayOf(1f, 0f), 0.25f)
        assertEquals(0.25f, current[0], 0.0001f)
        assertEquals(0.75f, current[1], 0.0001f)
    }

    private fun pixelAt(pixels: IntArray, x: Float, z: Float, mirror: Boolean = false): Int {
        val col = (((x - spec.x0) / (spec.x1 - spec.x0)) * spec.textureW).toInt()
            .coerceIn(0, spec.textureW - 1)
        val row = (((spec.z1 - z) / (spec.z1 - spec.z0)) * spec.textureH).toInt()
            .coerceIn(0, spec.textureH - 1)
        return pixels[row * spec.textureW + (if (mirror) spec.textureW - 1 - col else col)]
    }

    private fun red(p: Int) = (p shr 16) and 0xFF
    private fun green(p: Int) = (p shr 8) and 0xFF
    private fun blue(p: Int) = p and 0xFF

    private val test = EdgeColors(
        top = FloatArray(FilmColorSampler.TOP_SEGMENTS * 3) { if (it % 3 == 1) 1f else 0f },   // green
        left = FloatArray(FilmColorSampler.SIDE_SEGMENTS * 3) { if (it % 3 == 0) 1f else 0f }, // red
        right = FloatArray(FilmColorSampler.SIDE_SEGMENTS * 3) { if (it % 3 == 2) 1f else 0f }, // blue
        average = floatArrayOf(0.5f, 0.5f, 0.5f),
    )

    @Test
    fun `the wall above the picture glows in the colour of its top edge`() {
        val pixels = ScreenGlow.pixels(test, 1f)
        val p = pixelAt(pixels, 0f, spec.nominal.centreZ + spec.nominal.halfH + 0.15f)
        assertTrue(green(p) > 150)
        assertTrue(red(p) < 30 && blue(p) < 30)
    }

    @Test
    fun `each side glows in its own colour`() {
        val pixels = ScreenGlow.pixels(test, 1f)
        // x < 0 is the picture's left in a model that is not mirrored
        val left = pixelAt(pixels, -spec.nominal.halfW - 0.15f, spec.nominal.centreZ)
        val right = pixelAt(pixels, spec.nominal.halfW + 0.15f, spec.nominal.centreZ)
        assertTrue(red(left) > 150 && blue(left) < 30)
        assertTrue(blue(right) > 150 && red(right) < 30)
    }

    @Test
    fun `a film shorter than the screen glows from its own edge, not the screen's`() {
        val centre = spec.nominal.centreZ
        // a wide film: 0.5 m shorter than the screen on each side
        val wide = ScreenGlow.Picture(spec.nominal.halfW, spec.nominal.halfH - 0.5f, centre)
        val pixels = ScreenGlow.pixels(test, 1f, picture = wide)
        // just above the film's real top edge, a place the screen itself would still cover
        val p = pixelAt(pixels, 0f, centre + wide.halfH + 0.1f)
        assertTrue("green ${green(p)}", green(p) > 150)
        assertTrue(red(p) < 30 && blue(p) < 30)
        // and it fades from there: higher up is dimmer than right against the film
        val higher = pixelAt(pixels, 0f, centre + spec.nominal.halfH + 0.3f)
        assertTrue(green(higher) < green(p))
    }

    @Test
    fun `a narrow film glows from its own sides`() {
        val centre = spec.nominal.centreZ
        val narrow = ScreenGlow.Picture(spec.nominal.halfW - 0.8f, spec.nominal.halfH, centre)
        val pixels = ScreenGlow.pixels(test, 1f, picture = narrow)
        val left = pixelAt(pixels, -narrow.halfW - 0.1f, centre)
        assertTrue(red(left) > 150 && blue(left) < 30)
    }

    @Test
    fun `mirroring swaps the two sides`() {
        val pixels = ScreenGlow.pixels(test, 1f, mirrorX = true)
        val atNegativeX = pixelAt(pixels, -spec.nominal.halfW - 0.15f, spec.nominal.centreZ)
        assertTrue(blue(atNegativeX) > 150 && red(atNegativeX) < 30)
    }

    @Test
    fun `the glow fades with distance from the picture`() {
        val pixels = ScreenGlow.pixels(test, 1f)
        val near = green(pixelAt(pixels, 0f, spec.nominal.centreZ + spec.nominal.halfH + 0.1f))
        val far = green(pixelAt(pixels, 0f, spec.z1 - 0.02f))
        assertTrue(near > far)
        assertTrue(far < near * 0.9f)
    }

    @Test
    fun `the multiplex wall glows next to the picture and fades with the distance`() {
        val m = ScreenGlow.MULTIPLEX
        val pixels = ScreenGlow.pixels(test, 1f, m)
        fun at(x: Float, z: Float): Int {
            val col = (((x - m.x0) / (m.x1 - m.x0)) * m.textureW).toInt().coerceIn(0, m.textureW - 1)
            val row = (((m.z1 - z) / (m.z1 - m.z0)) * m.textureH).toInt().coerceIn(0, m.textureH - 1)
            return pixels[row * m.textureW + col]
        }
        val top = m.nominal.centreZ + m.nominal.halfH
        val near = at(0f, top + 0.25f)
        assertTrue("green ${green(near)}", green(near) > 120)
        assertTrue(red(near) < 40 && blue(near) < 40)
        // a metre and a half higher, the wall has lost a good part of it
        val far = at(0f, top + 1.6f)
        assertTrue("far green ${green(far)}", green(far) < green(near) * 0.7f)
    }

    @Test
    fun `the multiplex glow dies out before the edges of its panel`() {
        val m = ScreenGlow.MULTIPLEX
        val pixels = ScreenGlow.pixels(test, 1f, m)
        // the two side columns are all but black: no cut-off edge shows on the wall (the top is not faded:
        // the glow carries on onto the ceiling there)
        for (row in 0 until m.textureH) {
            val left = pixels[row * m.textureW]
            val right = pixels[row * m.textureW + m.textureW - 1]
            assertTrue("left edge row $row", red(left) + green(left) + blue(left) <= 3)
            assertTrue("right edge row $row", red(right) + green(right) + blue(right) <= 3)
        }
    }

    @Test
    fun `a crisp falloff keeps its strength near the picture and ends sooner than a soft one`() {
        assertEquals(1f, ScreenGlow.falloff(0f, 1f), 0.0001f)
        assertEquals(1f, ScreenGlow.falloff(0f, 2f), 0.0001f)
        // close in, the crisp one is brighter; far out, it is darker
        assertTrue(ScreenGlow.falloff(0.3f, 2f) > ScreenGlow.falloff(0.3f, 1f))
        assertTrue(ScreenGlow.falloff(2.5f, 2f) < ScreenGlow.falloff(2.5f, 1f))
    }

    private fun uniform(r: Float, g: Float, b: Float) = EdgeColors(
        top = FloatArray(FilmColorSampler.TOP_SEGMENTS * 3) { listOf(r, g, b)[it % 3] },
        left = FloatArray(FilmColorSampler.SIDE_SEGMENTS * 3) { listOf(r, g, b)[it % 3] },
        right = FloatArray(FilmColorSampler.SIDE_SEGMENTS * 3) { listOf(r, g, b)[it % 3] },
        bottom = FloatArray(FilmColorSampler.TOP_SEGMENTS * 3) { listOf(r, g, b)[it % 3] },
        average = floatArrayOf(r, g, b),
    )

    private fun brightestAboveThePicture(pixels: IntArray, m: ScreenGlow.Spec): Int {
        val col = m.textureW / 2
        val row = (((m.z1 - (m.nominal.centreZ + m.nominal.halfH + 0.3f)) / (m.z1 - m.z0)) * m.textureH).toInt()
        val p = pixels[row * m.textureW + col]
        return red(p) + green(p) + blue(p)
    }

    @Test
    fun `on the multiplex a grey or beige picture edge makes clearly less glow than a vivid one`() {
        val m = ScreenGlow.MULTIPLEX
        val grey = brightestAboveThePicture(ScreenGlow.pixels(uniform(0.6f, 0.58f, 0.55f), 1f, m), m)
        val vivid = brightestAboveThePicture(ScreenGlow.pixels(uniform(0.7f, 0.1f, 0.9f), 1f, m), m)
        assertTrue("grey $grey vs vivid $vivid", vivid > 2 * grey)
    }

    @Test
    fun `white is removed from the multiplex glow but a pure colour keeps its strength`() {
        val m = ScreenGlow.MULTIPLEX
        val pure = ScreenGlow.pixels(uniform(1f, 0f, 0f), 1f, m)
        val row = (((m.z1 - (m.nominal.centreZ + m.nominal.halfH + 0.3f)) / (m.z1 - m.z0)) * m.textureH).toInt()
        val p = pure[row * m.textureW + m.textureW / 2]
        assertTrue("red ${red(p)}", red(p) > 200)
    }

    @Test
    fun `night city glow is left as it was`() {
        // No saturation or white removal there: a plain grey still makes a plain grey glow
        val n = ScreenGlow.NIGHT_CITY
        assertEquals(1f, n.saturation, 0f)
        assertEquals(0f, n.whiteRemoval, 0f)
        val grey = ScreenGlow.pixels(uniform(0.5f, 0.5f, 0.5f), 1f, n)
        assertTrue(grey.any { red(it) > 40 && red(it) == green(it) && green(it) == blue(it) })
    }

    @Test
    fun `blurring spreads a patch of colour into its neighbours and keeps the light`() {
        // one red segment among eight black ones
        val segments = FloatArray(8 * 3).also { it[3 * 3] = 1f }
        val blurred = FilmColorSampler.blurSegments(segments, 1.2f)
        assertTrue(blurred[3 * 3] < 1f)
        assertTrue(blurred[2 * 3] > 0.05f && blurred[4 * 3] > 0.05f)
        // nothing is lost, up to the little that spills past the ends
        assertEquals(1f, blurred.filterIndexed { i, _ -> i % 3 == 0 }.sum(), 0.05f)
    }

    @Test
    fun `no blur leaves the colours as they are`() {
        val segments = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f)
        assertTrue(FilmColorSampler.blurSegments(segments, 0f) === segments)
    }

    @Test
    fun `a uniform edge stays uniform when blurred`() {
        val segments = FloatArray(8 * 3) { 0.4f }
        FilmColorSampler.blurSegments(segments, 1.5f).forEach { assertEquals(0.4f, it, 0.001f) }
    }

    @Test
    fun `the multiplex glow changes more gently along the wall than an unblurred one`() {
        val m = ScreenGlow.MULTIPLEX
        // alternating vivid and dark segments down the right side
        val side = FloatArray(FilmColorSampler.SIDE_SEGMENTS * 3) { if ((it / 3) % 2 == 0 && it % 3 == 0) 1f else 0f }
        val patchy = EdgeColors(
            top = FloatArray(FilmColorSampler.TOP_SEGMENTS * 3),
            left = side.copyOf(), right = side.copyOf(),
            bottom = FloatArray(FilmColorSampler.TOP_SEGMENTS * 3),
            average = floatArrayOf(0.5f, 0.1f, 0.1f),
        )
        fun roughness(spec: ScreenGlow.Spec): Int {
            val pixels = ScreenGlow.pixels(patchy, 1f, spec)
            val col = ((m.nominal.halfW + 0.35f - m.x0) / (m.x1 - m.x0) * m.textureW).toInt()
            var total = 0
            for (row in 1 until m.textureH) {
                total += kotlin.math.abs(red(pixels[row * m.textureW + col]) - red(pixels[(row - 1) * m.textureW + col]))
            }
            return total
        }
        assertTrue(roughness(m) < roughness(m.copy(edgeBlur = 0f)))
    }

    @Test
    fun `the ceiling takes the light of the picture's top edge and fades away from the screen`() {
        val m = ScreenGlow.MULTIPLEX
        val ceiling = m.ceiling!!
        // a picture that fills the wall: its top edge is near the ceiling
        val tall = ScreenGlow.Picture(m.nominal.halfW, 3.9f, 5.0f)
        val pixels = ScreenGlow.ceilingPixels(test, 1f, m, ceiling, picture = tall)
        fun at(x: Float, y: Float): Int {
            val col = (((x - ceiling.x0) / (ceiling.x1 - ceiling.x0)) * ceiling.textureW).toInt().coerceIn(0, ceiling.textureW - 1)
            val row = (((ceiling.y1 - y) / (ceiling.y1 - ceiling.y0)) * ceiling.textureH).toInt().coerceIn(0, ceiling.textureH - 1)
            return pixels[row * ceiling.textureW + col]
        }
        val near = at(0f, 0.3f)
        val far = at(0f, 5.5f)
        assertTrue("green near ${green(near)}", green(near) > 80)
        assertTrue(red(near) < 30 && blue(near) < 30)   // the test edge colours are green on top
        assertTrue(green(far) < green(near) / 2)
        // no line where the panel ends: the last row is dark, and no row jumps from the one before it
        assertTrue("last row ${green(at(0f, ceiling.y1 - 0.05f))}", green(at(0f, ceiling.y1 - 0.05f)) < 4)
        var previous = green(at(0f, ceiling.y0 + 0.05f))
        var y = ceiling.y0 + 0.05f
        while (y < ceiling.y1) {
            val now = green(at(0f, y))
            assertTrue("step at $y: $previous -> $now", previous - now < 45)
            previous = now
            y += (ceiling.y1 - ceiling.y0) / ceiling.textureH
        }
        // a picture that leaves the ceiling far above gives it much less
        val low = ScreenGlow.ceilingPixels(test, 1f, m, ceiling, picture = ScreenGlow.Picture(m.nominal.halfW, 2.93f, 4.08f))
        val lowNear = low[(ceiling.textureH - 1) * ceiling.textureW + ceiling.textureW / 2]
        assertTrue(green(lowNear) < green(near))
    }

    @Test
    fun `the sheet above the screen is lit right above a picture that fills the wall and fades higher up`() {
        val m = ScreenGlow.MULTIPLEX
        val band = m.top!!
        // a 16:9 film enlarged: its top edge is at 9.03 m, just under the fascia
        val tall = ScreenGlow.Picture(m.nominal.halfW, 3.9f, 5.13f)
        val pixels = ScreenGlow.topPixels(test, 1f, m, band, picture = tall)
        fun at(x: Float, z: Float): Int {
            val col = (((x - band.x0) / (band.x1 - band.x0)) * band.textureW).toInt().coerceIn(0, band.textureW - 1)
            val row = (((band.z1 - z) / (band.z1 - band.z0)) * band.textureH).toInt().coerceIn(0, band.textureH - 1)
            return pixels[row * band.textureW + col]
        }
        val justAbove = at(0f, 9.15f)
        val higher = at(0f, 9.7f)
        assertTrue("green ${green(justAbove)}", green(justAbove) > 60)
        assertTrue(red(justAbove) < 30 && blue(justAbove) < 30)   // the test edge colours are green on top
        assertTrue(green(higher) < green(justAbove))
        // beside the picture it dies away
        assertTrue(green(at(8.5f, 9.15f)) < green(justAbove) / 2)
    }

    @Test
    fun `the sheet above the screen stays dark when the picture is low and when there is no light`() {
        val m = ScreenGlow.MULTIPLEX
        val band = m.top!!
        val low = ScreenGlow.topPixels(test, 1f, m, band, picture = ScreenGlow.Picture(m.nominal.halfW, 2.93f, 4.08f))
        assertTrue(low.all { green(it) < 40 })   // a faint trace at most, where the wall glow has long faded
        val tall = ScreenGlow.Picture(m.nominal.halfW, 3.9f, 5.13f)
        assertTrue(ScreenGlow.topPixels(test, 0f, m, band, picture = tall).all { green(it) == 0 })
    }

    @Test
    fun `the floor in front of the screen mirrors the bottom edge of the picture`() {
        val m = ScreenGlow.MULTIPLEX
        val floor = m.floor!!
        val bottomRed = EdgeColors(
            top = FloatArray(FilmColorSampler.TOP_SEGMENTS * 3),
            left = FloatArray(FilmColorSampler.SIDE_SEGMENTS * 3),
            right = FloatArray(FilmColorSampler.SIDE_SEGMENTS * 3),
            bottom = FloatArray(FilmColorSampler.TOP_SEGMENTS * 3) { if (it % 3 == 0) 1f else 0f },
        )
        val pixels = ScreenGlow.floorPixels(bottomRed, 1f, floor, picture = m.nominal)
        fun at(x: Float, y: Float): Int {
            val col = (((x - floor.x0) / (floor.x1 - floor.x0)) * floor.textureW).toInt().coerceIn(0, floor.textureW - 1)
            val row = (((floor.y1 - y) / (floor.y1 - floor.y0)) * floor.textureH).toInt().coerceIn(0, floor.textureH - 1)
            return pixels[row * floor.textureW + col]
        }
        val atFoot = at(0f, floor.y0 + 0.05f)
        val away = at(0f, floor.y1 - 0.05f)
        assertTrue("red ${red(atFoot)}", red(atFoot) > 60)
        assertTrue(green(atFoot) < 10 && blue(atFoot) < 10)
        assertTrue(red(away) < red(atFoot))
        // beyond the picture's side the reflection has faded out
        assertTrue(red(at(floor.x1 - 0.05f, floor.y0 + 0.05f)) < red(atFoot))
    }

    @Test
    fun `a panel behind the picture is lit all the way to its edge`() {
        // Night City: the picture hides the panel's middle, so no hole is cut
        assertTrue(!ScreenGlow.NIGHT_CITY.holeInPicture)
        val pixels = ScreenGlow.pixels(test, 1f)
        assertTrue(pixels.any { red(it) + green(it) + blue(it) > 0 })
    }

    @Test
    fun `no strength, no glow`() {
        val pixels = ScreenGlow.pixels(test, 0f)
        assertTrue(pixels.all { red(it) == 0 && green(it) == 0 && blue(it) == 0 })
    }

    @Test
    fun `a light that follows the film takes its hue at its own level`() {
        val out = FloatArray(3)
        // a cyan light (peak 1.0), film mostly red but dim: the light turns red at full level
        ScreenGlow.followedColour(floatArrayOf(0f, 1f, 1f), floatArrayOf(0.2f, 0f, 0f), 1f, out)
        assertEquals(1f, out[0], 0.001f)
        assertEquals(0f, out[1], 0.001f)
        assertEquals(0f, out[2], 0.001f)
    }

    @Test
    fun `a light follows only as far as asked`() {
        val out = FloatArray(3)
        ScreenGlow.followedColour(floatArrayOf(0f, 1f, 1f), floatArrayOf(1f, 0f, 0f), 0.5f, out)
        assertEquals(0.5f, out[0], 0.001f)
        assertEquals(0.5f, out[1], 0.001f)
    }

    @Test
    fun `a black film leaves the light as it is`() {
        val out = FloatArray(3)
        ScreenGlow.followedColour(floatArrayOf(0f, 1f, 1f), floatArrayOf(0f, 0f, 0f), 1f, out)
        assertEquals(0f, out[0], 0.001f)
        assertEquals(1f, out[1], 0.001f)
    }
}
