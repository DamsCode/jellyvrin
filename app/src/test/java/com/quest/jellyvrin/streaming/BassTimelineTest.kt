package com.quest.jellyvrin.streaming

import org.junit.Assert.assertEquals
import org.junit.Test

class BassTimelineTest {

    @Test
    fun `an empty timeline is silent`() {
        assertEquals(0f, BassTimeline().levelAt(100), 0f)
        assertEquals(0L, BassTimeline().aheadOf(100))
    }

    @Test
    fun `the level read is that of the stretch being heard, not the latest`() {
        val t = BassTimeline()
        // 20 ms buffers; a loud one (0.9) from 200 to 220 ms, quiet (0.1) elsewhere; the player has queued up to 600 ms
        for (end in 20..600 step 20) t.add(end.toLong(), if (end == 220) 0.9f else 0.1f)
        assertEquals(0.9f, t.levelAt(210), 0f)
        assertEquals(0.1f, t.levelAt(100), 0f)
        assertEquals(0.1f, t.levelAt(230), 0f)
        // the latest reading is what is about to be heard in 400 ms, which is not the loud stretch
        assertEquals(0.1f, t.levelAt(600), 0f)
    }

    @Test
    fun `how much sound is queued ahead of the moment heard`() {
        val t = BassTimeline()
        for (end in 20..600 step 20) t.add(end.toLong(), 0.5f)
        assertEquals(400L, t.aheadOf(200))
        assertEquals(0L, t.aheadOf(900))
    }

    @Test
    fun `past the newest reading it is the newest, and before the stream it is silence`() {
        val t = BassTimeline()
        t.add(20, 0.2f)
        t.add(40, 0.7f)
        assertEquals(0.7f, t.levelAt(500), 0f)
        assertEquals(0f, t.levelAt(-5), 0f)
    }

    @Test
    fun `old readings are dropped once the timeline is full`() {
        val t = BassTimeline(capacity = 8)
        for (i in 1..20) t.add(i * 10L, i / 100f)
        // 8 kept: 130..200 ms; 135 ms falls in the stretch ending at 140
        assertEquals(0.14f, t.levelAt(135), 1e-6f)
        assertEquals(0.2f, t.levelAt(200), 1e-6f)
    }

    @Test
    fun `a stream that starts over (a seek) forgets the old readings`() {
        val t = BassTimeline()
        for (end in 20..400 step 20) t.add(end.toLong(), 0.8f)
        t.add(20, 0.1f)
        assertEquals(0.1f, t.levelAt(10), 0f)
        assertEquals(0L, t.aheadOf(20))
    }
}
