package com.quest.jellyvrin

import com.quest.jellyvrin.streaming.BassFilter
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LightReactionTest {

    @Test
    fun `a steady level is never a beat`() {
        val d = BeatDetector()
        var beats = 0
        repeat(300) { if (d.update(0.3f, 1f / 30f)) beats++ }
        // the average starts at the first reading, so nothing in a steady sound counts as a jump
        assertEquals(0, beats)
    }

    @Test
    fun `a sudden jump above the recent level is a beat`() {
        val d = BeatDetector()
        repeat(90) { d.update(0.2f, 1f / 30f) }
        assertTrue(d.update(0.8f, 1f / 30f))
    }

    @Test
    fun `a very soft sound is not a beat even when it is many times the recent level`() {
        val d = BeatDetector()
        repeat(90) { d.update(0.01f, 1f / 30f) }
        assertFalse(d.update(0.05f, 1f / 30f))     // five times the average, but too soft to be worth a flash
        val e = BeatDetector()
        repeat(90) { e.update(0.2f, 1f / 30f) }
        assertFalse(e.update(0.27f, 1f / 30f))     // a small rise over a steady level
    }

    @Test
    fun `a stronger beat flashes harder than a faint one`() {
        val loud = BeatDetector()
        repeat(30) { loud.update(0.9f, 1f / 30f) }   // a loud passage first: it is what a full flash is measured against
        repeat(200) { loud.update(0.1f, 1f / 30f) }
        assertTrue(loud.update(0.25f, 1f / 30f))
        val faint = loud.strength
        val big = BeatDetector()
        repeat(30) { big.update(0.9f, 1f / 30f) }
        repeat(200) { big.update(0.1f, 1f / 30f) }
        assertTrue(big.update(0.9f, 1f / 30f))
        assertTrue(faint >= BeatDetector.MIN_STRENGTH)
        assertTrue(faint < big.strength)
        assertEquals(1f, big.strength, 0f)
    }

    @Test
    fun `in a quiet film the same small beat flashes harder than in a loud one`() {
        val loud = BeatDetector()
        repeat(30) { loud.update(0.9f, 1f / 30f) }
        repeat(200) { loud.update(0.1f, 1f / 30f) }
        assertTrue(loud.update(0.25f, 1f / 30f))
        val quiet = BeatDetector()
        repeat(230) { quiet.update(0.1f, 1f / 30f) }
        assertTrue(quiet.update(0.25f, 1f / 30f))
        assertTrue(quiet.strength > loud.strength)
    }

    @Test
    fun `silence is never a beat`() {
        val d = BeatDetector()
        repeat(60) { d.update(0f, 1f / 30f) }
        assertFalse(d.update(0.01f, 1f / 30f))
    }

    @Test
    fun `after a beat it waits before calling another`() {
        val d = BeatDetector(refractorySeconds = 0.2f)
        repeat(90) { d.update(0.1f, 1f / 30f) }
        assertTrue(d.update(0.9f, 1f / 30f))
        assertFalse(d.update(1.0f, 1f / 30f))   // 33 ms later: too soon
        repeat(8) { d.update(0.1f, 1f / 30f) }
        assertTrue(d.update(1.0f, 1f / 30f))    // well past the wait
    }

    @Test
    fun `a flash starts high and dies away`() {
        val p = PulseEnvelope(decaySeconds = 0.2f)
        p.trigger(1f)
        assertEquals(1f, p.value, 0f)
        repeat(60) { p.step(1f / 30f) }
        assertEquals(0f, p.value, 0f)
    }

    @Test
    fun `a smaller flash does not cut a bigger one short`() {
        val p = PulseEnvelope()
        p.trigger(1f)
        p.trigger(0.4f)
        assertEquals(1f, p.value, 0f)
    }

    private fun sine(hz: Float, rate: Int, seconds: Float): FloatArray =
        FloatArray((rate * seconds).toInt()) { sin(2.0 * PI * hz * it / rate).toFloat() * 0.5f }

    @Test
    fun `the bass filter lets a low note through and holds back a high one`() {
        val rate = 48_000
        val low = BassFilter.bassRms(sine(60f, rate, 0.3f), rate)
        val high = BassFilter.bassRms(sine(4_000f, rate, 0.3f), rate)
        assertTrue("low $low high $high", low > 4 * high)
    }

    @Test
    fun `no sound has no bass`() {
        assertEquals(0f, BassFilter.bassRms(FloatArray(4800), 48_000), 0f)
        assertEquals(0f, BassFilter.bassRms(FloatArray(0), 48_000), 0f)
    }
}

class CutFlashTest {
    @Test
    fun `a small change of colour is not a cut`() {
        assertEquals(0f, CutFlash.strength(0.3f), 0f)
        assertEquals(0f, CutFlash.strength(CutFlash.THRESHOLD - 0.01f), 0f)
    }

    @Test
    fun `the flash grows with the jump up to a full flash`() {
        val faint = CutFlash.strength(CutFlash.THRESHOLD)
        val middle = CutFlash.strength((CutFlash.THRESHOLD + CutFlash.FULL_JUMP) / 2f)
        val full = CutFlash.strength(CutFlash.FULL_JUMP)
        assertEquals(CutFlash.MIN_STRENGTH, faint, 1e-6f)
        assertTrue(faint < middle && middle < full)
        assertEquals(1f, full, 0f)
        assertEquals(1f, CutFlash.strength(3f), 0f)
    }
}

class SideFlashTest {
    @Test
    fun `a flash with no side lights both walls alike`() {
        assertEquals(SideFlash.left(0f), SideFlash.right(0f), 0f)
        assertEquals(1f, SideFlash.left(0f), 0f)
    }

    @Test
    fun `a flash from the right is stronger on the right wall and weaker on the left`() {
        assertTrue(SideFlash.right(1f) > 1f)
        assertTrue(SideFlash.left(1f) < 1f)
        assertTrue(SideFlash.left(-1f) > 1f)
        assertTrue(SideFlash.right(-1f) < 1f)
    }

    @Test
    fun `the two walls together keep about the light of a flash with no side, and no wall goes dark`() {
        for (pan in listOf(-1f, -0.5f, 0.3f, 1f)) {
            assertEquals(2f, SideFlash.left(pan) + SideFlash.right(pan), 1e-5f)
            assertTrue(SideFlash.left(pan) >= SideFlash.MIN_GAIN && SideFlash.right(pan) >= SideFlash.MIN_GAIN)
        }
    }
}
