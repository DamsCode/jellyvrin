package com.quest.jellyquest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RowPositionsTest {

    private val multiplex = THEATER_EXPERIENCES.first { it.name == "Multiplex" }
    private val imax = THEATER_EXPERIENCES.first { it.name == "IMAX" }

    @Test
    fun `modelled room exposes its real rows nearest first`() {
        val rows = multiplex.rowPositions()
        assertEquals(19, rows.size)
        assertEquals(5.0f, rows.first().distanceM, 0.001f)
        assertEquals(0f, rows.first().riserHeightM, 0.001f)
        assertEquals(5.0f + 1.07f * 18, rows.last().distanceM, 0.001f)
        assertEquals(0.2275f * 18, rows.last().riserHeightM, 0.001f)
    }

    @Test
    fun `seat presets of a modelled room sit exactly on a row`() {
        val rows = multiplex.rowPositions()
        for (seat in multiplex.seats) {
            val row = rows.minByOrNull { kotlin.math.abs(it.distanceM - seat.distanceM) }!!
            assertEquals("${seat.label} distance", row.distanceM, seat.distanceM, 0.01f)
            assertEquals("${seat.label} floor height", row.riserHeightM, seat.riserHeightM, 0.001f)
        }
    }

    @Test
    fun `room without modelled rows offers positions up to its furthest preset`() {
        val rows = imax.rowPositions()
        assertTrue(rows.size > 3)
        assertEquals(imax.seats.minOf { it.distanceM } * 0.5f, rows.first().distanceM, 0.001f)
        assertTrue(rows.last().distanceM <= imax.seats.maxOf { it.distanceM } + 0.01f)
        assertTrue(rows.zipWithNext().all { (a, b) -> b.distanceM > a.distanceM })
        assertTrue(rows.zipWithNext().all { (a, b) -> b.riserHeightM >= a.riserHeightM })
        assertTrue(rows.all { it.riserHeightM >= 0f })
    }

    @Test
    fun `stepping toward the screen picks the next nearer row`() {
        val rows = multiplex.rowPositions()
        val next = stepRow(rows, 14.63f, towardScreen = 1)!!
        assertEquals(14.63f - 1.07f, next.distanceM, 0.001f)
    }

    @Test
    fun `stepping away from the screen picks the next further row`() {
        val rows = multiplex.rowPositions()
        val next = stepRow(rows, 14.63f, towardScreen = -1)!!
        assertEquals(14.63f + 1.07f, next.distanceM, 0.001f)
    }

    @Test
    fun `stepping stops at the first and last rows`() {
        val rows = multiplex.rowPositions()
        assertNull(stepRow(rows, rows.first().distanceM, towardScreen = 1))
        assertNull(stepRow(rows, rows.last().distanceM, towardScreen = -1))
        assertNull(stepRow(emptyList(), 10f, towardScreen = 1))
    }
}

class MenuAndSeatTest {
    @org.junit.Test
    fun `the menu offers only the modelled rooms`() {
        org.junit.Assert.assertEquals(
            listOf("Multiplex", "Night City Capsule", "Panorama"), MENU_EXPERIENCES.map { it.name })
    }

    @org.junit.Test
    fun `a remembered distance comes back as the nearest seat or row`() {
        val multiplex = MENU_EXPERIENCES.first { it.name == "Multiplex" }
        org.junit.Assert.assertEquals(14.63f, seatAt(multiplex, 14.63f).distanceM, 0.001f)
        // Row 6 of the Multiplex, reached with the thumbstick
        val row = seatAt(multiplex, 10.35f)
        org.junit.Assert.assertEquals(10.35f, row.distanceM, 0.001f)
        org.junit.Assert.assertEquals(5 * 0.2275f, row.riserHeightM, 0.001f)
    }

    @org.junit.Test
    fun `an unknown distance gives the room's usual seat`() {
        val capsule = MENU_EXPERIENCES.first { it.name == "Night City Capsule" }
        org.junit.Assert.assertEquals("Bed", seatAt(capsule, -1f).label)
    }
}

class MenuIndexTest {
    private fun screenOf(exp: TheaterExperience) = ScreenConfig(
        label = exp.name, widthM = exp.screenWidthM, heightM = exp.screenHeightM,
        distanceM = exp.seats[1].distanceM, screenBottomM = exp.screenBottomM,
    )

    @org.junit.Test
    fun `each room of the menu finds itself, even Panorama which has the Multiplex's screen`() {
        MENU_EXPERIENCES.forEachIndexed { i, exp ->
            org.junit.Assert.assertEquals(exp.name, i, menuIndexOf(screenOf(exp)))
        }
        val panorama = MENU_EXPERIENCES.first { it.name == "Panorama" }
        val multiplex = MENU_EXPERIENCES.first { it.name == "Multiplex" }
        org.junit.Assert.assertEquals(panorama.screenWidthM, multiplex.screenWidthM, 0f)   // what made them look alike
        org.junit.Assert.assertNotEquals(menuIndexOf(screenOf(panorama)), menuIndexOf(screenOf(multiplex)))
    }

    @org.junit.Test
    fun `an unknown room falls back on the screen's size`() {
        val multiplex = MENU_EXPERIENCES.first { it.name == "Multiplex" }
        val unnamed = screenOf(multiplex).copy(label = "Something else")
        org.junit.Assert.assertEquals(MENU_EXPERIENCES.indexOf(multiplex), menuIndexOf(unnamed))
    }
}
