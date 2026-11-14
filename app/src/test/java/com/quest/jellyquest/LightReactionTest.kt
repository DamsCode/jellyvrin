package com.quest.jellyquest

import com.quest.jellyquest.streaming.BassFilter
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
