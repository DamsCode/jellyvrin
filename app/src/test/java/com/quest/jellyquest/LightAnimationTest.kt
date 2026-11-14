package com.quest.jellyquest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LightAnimationTest {

    @Test
    fun `a light's material name says what to play, its colour and its number`() {
        val spec = LightPatterns.parse("Anim_breathe_0DBFFF_3")
        assertNotNull(spec)
        assertEquals("breathe", spec!!.pattern)
        assertEquals(0x0D / 255f, spec.r, 0.0001f)
        assertEquals(0xBF / 255f, spec.g, 0.0001f)
        assertEquals(1f, spec.b, 0.0001f)
        assertEquals(3, spec.index)
    }

    @Test
    fun `other materials are not lights`() {
        assertNull(LightPatterns.parse("Capsule_Room"))
        assertNull(LightPatterns.parse("Anim_breathe_XYZ123_1"))
        assertNull(LightPatterns.parse("Anim_breathe_0DBFFF"))
    }

    @Test
    fun `every pattern stays between dark and full`() {
        for (pattern in listOf("breathe", "flicker", "hum", "blink", "chase", "unknown")) {
            for (index in 0..5) {
                var t = 0f
                while (t < 60f) {
                    val v = LightPatterns.brightness(pattern, t, index)
                    assertTrue("$pattern $index at $t: $v", v in 0f..1f)
                    t += 0.037f
                }
            }
        }
    }

    @Test
    fun `an unknown pattern leaves the light at full brightness`() {
        assertEquals(1f, LightPatterns.brightness("nonsense", 12.3f, 0), 0f)
    }

    @Test
    fun `breathing is slow and never goes out`() {
        val values = (0..2000).map { LightPatterns.brightness("breathe", it * 0.01f, 1) }
        assertTrue(values.min() >= 0.24f)
        assertTrue(values.max() > 0.95f)
        // slow: neighbouring samples 10 ms apart barely differ
        assertTrue(values.zipWithNext().all { (a, b) -> kotlin.math.abs(a - b) < 0.02f })
    }

    @Test
    fun `neighbouring breathing lights are not in step`() {
        val a = (0..500).map { LightPatterns.brightness("breathe", it * 0.02f, 0) }
        val b = (0..500).map { LightPatterns.brightness("breathe", it * 0.02f, 1) }
        assertTrue(a.zip(b).any { (x, y) -> kotlin.math.abs(x - y) > 0.2f })
    }

    @Test
    fun `a flickering light is mostly on but does dip`() {
        val values = (0..6000).map { LightPatterns.brightness("flicker", it * 0.01f, 0) }
        assertTrue(values.average() > 0.75)
        assertTrue(values.min() < 0.5f)
    }

    @Test
    fun `a blinking light is dim most of the time and flashes briefly`() {
        val values = (0..4000).map { LightPatterns.brightness("blink", it * 0.01f, 0) }
        val flashing = values.count { it == 1f }
        assertTrue(flashing > 0)
        assertTrue(flashing < values.size / 4)
    }

    @Test
    fun `a chase pulse reaches each row in turn, toward the screen`() {
        // The peak sits at row r when t / period + r / rows is a whole number minus a quarter:
        // later rows peak earlier, so the pulse runs from the back to the screen
        fun peakTime(row: Int): Float {
            var best = 0f
            var bestValue = -1f
            var t = 0f
            while (t < 3.2f) {
                val v = LightPatterns.brightness("chase", t, row)
                if (v > bestValue) { bestValue = v; best = t }
                t += 0.01f
            }
            return best
        }
        // row 5 is reached at least 0.5 s before row 0 within a period (modulo the period)
        val period = 3.2f
        val lead = ((peakTime(0) - peakTime(5)) % period + period) % period
        assertTrue("lead $lead", lead in 0.5f..1.2f)
    }

    @Test
    fun `a pattern is the same every time for the same moment`() {
        assertEquals(
            LightPatterns.brightness("flicker", 5.5f, 2),
            LightPatterns.brightness("flicker", 5.5f, 2),
            0f,
        )
    }
}
