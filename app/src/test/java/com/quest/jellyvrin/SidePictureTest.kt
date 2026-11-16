package com.quest.jellyvrin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SidePictureTest {

    private val w = 256
    private val h = 144
    private val pw = FilmColorSampler.PICTURE_W
    private val ph = FilmColorSampler.PICTURE_H

    private fun frame(pixel: (x: Int, y: Int) -> Int) = IntArray(w * h) { pixel(it % w, it / w) }

    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    private fun cell(strip: FloatArray, row: Int, col: Int, channel: Int) = strip[(row * pw + col) * 3 + channel]

    @Test
    fun `the strips are only read when asked for`() {
        val pixels = frame { _, _ -> rgb(120, 120, 120) }
        val without = FilmColorSampler.sample(pixels, w, h)
        assertNull(without.leftPicture)
        assertNull(without.rightPicture)
        val with = FilmColorSampler.sample(pixels, w, h, withPictures = true)
        assertEquals(pw * ph * 3, with.leftPicture!!.size)
        assertEquals(pw * ph * 3, with.rightPicture!!.size)
    }

    @Test
    fun `each strip is the picture's own edge first and goes inward, on both sides`() {
        // brightness grows from the left of the picture to its right
        val pixels = frame { x, _ -> val g = 40 + x * 215 / (w - 1); rgb(g, g, g) }
        val colors = FilmColorSampler.sample(pixels, w, h, withPictures = true)
        val left = colors.leftPicture!!
        val right = colors.rightPicture!!
        // left strip: the edge (column 0) is darker than the inside of the strip
        assertTrue(cell(left, 10, 0, 0) < cell(left, 10, pw - 1, 0))
        // right strip: the edge (column 0) is the brightest, then it gets darker inward
        assertTrue(cell(right, 10, 0, 0) > cell(right, 10, pw - 1, 0))
        // and the right edge is brighter than the left one
        assertTrue(cell(right, 10, 0, 0) > cell(left, 10, 0, 0))
    }

    @Test
    fun `each strip keeps the colours of its own side and the rows of the picture`() {
        // red on the left half, blue on the right half; the top quarter is green
        val pixels = frame { x, y ->
            when {
                y < h / 4 -> rgb(40, 220, 40)
                x < w / 2 -> rgb(220, 40, 40)
                else -> rgb(40, 40, 220)
            }
        }
        val colors = FilmColorSampler.sample(pixels, w, h, withPictures = true)
        val left = colors.leftPicture!!
        val right = colors.rightPicture!!
        assertTrue(cell(left, ph - 5, 3, 0) > cell(left, ph - 5, 3, 2))
        assertTrue(cell(right, ph - 5, 3, 2) > cell(right, ph - 5, 3, 0))
        assertTrue(cell(left, 2, 3, 1) > cell(left, 2, 3, 0))
    }

    @Test
    fun `a strip picture is taken at once, follows the reading, and fades out with no film`() {
        val current = EdgeColors.black()
        val target = EdgeColors.black().also {
            it.leftPicture = FloatArray(pw * ph * 3) { 1f }
            it.rightPicture = FloatArray(pw * ph * 3) { 0.5f }
        }
        FilmColorSampler.blendInto(current, target, 0.1f)
        assertEquals(1f, current.leftPicture!![0], 0f)          // the first reading is taken as it is
        target.leftPicture = FloatArray(pw * ph * 3) { 0f }
        FilmColorSampler.blendInto(current, target, 0.5f)
        assertEquals(0.5f, current.leftPicture!![0], 1e-6f)
        // no pictures in the target: they fade away, and are dropped once dark
        val bare = EdgeColors.black()
        repeat(40) { FilmColorSampler.blendInto(current, bare, 0.3f) }
        assertNull(current.leftPicture)
        assertNull(current.rightPicture)
    }

    // --- The windows ---

    private val spec = PanelWall.PANORAMA
    private val shape = ScreenGlow.PANORAMA
    private val picture = shape.nominal

    private fun red(p: Int) = (p shr 16) and 0xFF
    private fun blue(p: Int) = p and 0xFF

    private fun strip(cell: (row: Int, col: Int) -> FloatArray): FloatArray {
        val s = FloatArray(pw * ph * 3)
        for (row in 0 until ph) for (col in 0 until pw) cell(row, col).copyInto(s, (row * pw + col) * 3)
        return s
    }

    private val red = floatArrayOf(1f, 0f, 0f)
    private val blue = floatArrayOf(0f, 0f, 1f)
    private val black = floatArrayOf(0f, 0f, 0f)

    private fun at(pixels: IntArray, panel: Int, columnInPanel: Int, row: Int = spec.rows / 2) =
        pixels[row * spec.textureW + panel * spec.columns + columnInPanel]

    @Test
    fun `a black picture gives black windows`() {
        val pixels = PanelWall.picturePixels(strip { _, _ -> black }, spec, picture, 1f)
        assertEquals(spec.textureW * spec.textureH, pixels.size)
        assertTrue(pixels.all { red(it) == 0 && blue(it) == 0 })
        val lit = PanelWall.picturePixels(strip { _, _ -> red }, spec, picture, 0f)
        assertTrue(lit.all { red(it) == 0 })
    }

    @Test
    fun `the first window carries on from the picture's edge, then goes inward along the wall`() {
        // the picture's own edge is red, everything inward of it blue
        val pixels = PanelWall.picturePixels(strip { _, col -> if (col == 0) red else blue }, spec, picture, 1f)
        val nearest = at(pixels, 0, 0)
        val further = at(pixels, 0, spec.columns - 1)
        assertTrue("nearest red ${red(nearest)} blue ${blue(nearest)}", red(nearest) > blue(nearest))
        assertTrue("further red ${red(further)} blue ${blue(further)}", blue(further) > red(further))
    }

    @Test
    fun `every window shows the picture the same way round, never flipped`() {
        // the picture's edge (a quarter of the strip) is red, everything inward of it blue
        val pixels = PanelWall.picturePixels(strip { _, col -> if (col < pw / 4) red else blue }, spec, picture, 1f)
        for (panel in 0..2) {
            val nearest = at(pixels, panel, 0)
            val furthest = at(pixels, panel, spec.columns - 1)
            assertTrue("window $panel nearest: red ${red(nearest)} blue ${blue(nearest)}", red(nearest) > blue(nearest))
            assertTrue("window $panel furthest: red ${red(furthest)} blue ${blue(furthest)}", blue(furthest) > red(furthest))
        }
    }

    @Test
    fun `the far windows keep only the colours of the strip`() {
        // a red edge column and blue inside: the mean of a row is mostly blue
        val pixels = PanelWall.picturePixels(strip { _, col -> if (col < pw / 2) red else blue }, spec, picture, 1f)
        val near = at(pixels, 0, 0)
        val far = at(pixels, spec.panels - 1, spec.columns / 2)
        assertTrue("near red ${red(near)} blue ${blue(near)}", red(near) > blue(near))
        // half red, half blue on average: the far window is a mix, with no more detail than that
        assertTrue("far red ${red(far)} blue ${blue(far)}", Math.abs(red(far) - blue(far)) < 60)
        // across a far window there is little left of the strip's detail, much less than across the first one
        val nearVariation = Math.abs(red(at(pixels, 0, 0)) - red(at(pixels, 0, spec.columns - 1)))
        val farVariation = Math.abs(red(at(pixels, spec.panels - 1, 0)) - red(at(pixels, spec.panels - 1, spec.columns - 1)))
        assertTrue("near $nearVariation far $farVariation", farVariation * 2 < nearVariation)
    }

    @Test
    fun `the rows of a window follow the picture from top to bottom`() {
        val pixels = PanelWall.picturePixels(strip { row, _ -> if (row < 4) red else black }, spec, picture, 1f)
        val upper = pixels[0 * spec.textureW + spec.columns / 2]
        val lower = pixels[(spec.rows - 1) * spec.textureW + spec.columns / 2]
        assertTrue("upper ${red(upper)} lower ${red(lower)}", red(upper) > red(lower) + 40)
    }

    @Test
    fun `a wider strip reaches deeper into the picture`() {
        // brightness grows from the left of the picture to its right
        val pixels = frame { x, _ -> val g = 40 + x * 215 / (w - 1); rgb(g, g, g) }
        val narrow = FilmColorSampler.sample(pixels, w, h, withPictures = true)
        val wide = FilmColorSampler.sample(pixels, w, h, withPictures = true, pictureReach = SideScreens.WIDE.reach)
        // the edge is the same, the inside of the strip is further into the picture (brighter on the left side)
        assertEquals(cell(narrow.leftPicture!!, 10, 0, 0), cell(wide.leftPicture!!, 10, 0, 0), 0.04f)
        assertTrue(cell(wide.leftPicture!!, 10, pw - 1, 0) > cell(narrow.leftPicture!!, 10, pw - 1, 0) + 0.04f)
    }

    @Test
    fun `the side screens setting is colours by default, and only the picture choices carry a strip`() {
        assertEquals(SideScreens.COLOURS, LightOptions().sideScreens)
        assertEquals(4, SideScreens.values().size)
        assertEquals(false, SideScreens.COLOURS.showsPicture)
        assertTrue(SideScreens.NARROW.showsPicture && SideScreens.PICTURE.showsPicture && SideScreens.WIDE.showsPicture)
        assertTrue(SideScreens.NARROW.reach < SideScreens.PICTURE.reach)
        assertTrue(SideScreens.PICTURE.reach < SideScreens.WIDE.reach)
        // no strip takes in the middle of the picture, where the characters are
        assertTrue(SideScreens.values().all { it.reach <= 0.25f })
        assertNotNull(SideScreens.values().firstOrNull { it == SideScreens.WIDE })
    }
}
