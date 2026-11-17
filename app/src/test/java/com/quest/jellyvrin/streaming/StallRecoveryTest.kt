package com.quest.jellyvrin.streaming

import com.quest.jellyvrin.streaming.StallRecovery.Action
import org.junit.Assert.assertEquals
import org.junit.Test

class StallRecoveryTest {
    @Test
    fun `nothing is done for a wait that is not long`() {
        assertEquals(Action.NONE, StallRecovery.next(0, 0, true))
        assertEquals(Action.NONE, StallRecovery.next(StallRecovery.RETRY_AFTER_S - 1, 0, true))
    }

    @Test
    fun `the first retry is a new jump to the same place, the next ones load the film again`() {
        val t = StallRecovery.RETRY_AFTER_S
        assertEquals(Action.SEEK_AGAIN, StallRecovery.next(t, 0, true))
        assertEquals(Action.NONE, StallRecovery.next(t + 5, 1, true))          // not yet another wait
        assertEquals(Action.LOAD_AGAIN, StallRecovery.next(t * 2, 1, true))
        assertEquals(Action.LOAD_AGAIN, StallRecovery.next(t * 3, 2, true))
    }

    @Test
    fun `it gives up after the last retry`() {
        assertEquals(Action.NONE, StallRecovery.next(1000, StallRecovery.MAX_RETRIES, true))
    }

    @Test
    fun `a film the viewer has paused is left alone`() {
        assertEquals(Action.NONE, StallRecovery.next(1000, 0, false))
    }

    @Test
    fun `a late check still makes the retry that is due`() {
        assertEquals(Action.SEEK_AGAIN, StallRecovery.next(60, 0, true))
    }
}
