package com.quest.jellyvrin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DefaultRoomTest {
    @Test
    fun `the app starts in the Panorama, in a seat that exists there`() {
        val state = TheaterState()
        assertEquals("Panorama", state.screen.label)
        val panorama = THEATER_EXPERIENCES.first { it.name == "Panorama" }
        assertTrue(panorama.seats.any { it.distanceM == state.screen.distanceM })
        assertTrue(panorama.hasGlbEnvironment)
    }
}
