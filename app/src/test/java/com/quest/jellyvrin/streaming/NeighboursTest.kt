package com.quest.jellyvrin.streaming

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NeighboursTest {
    private val ids = List(5) { UUID.randomUUID() }

    @Test
    fun `an episode in the middle has one on each side`() {
        val n = neighboursIn(ids, ids[2])
        assertEquals(ids[1], n.previous)
        assertEquals(ids[3], n.next)
    }

    @Test
    fun `the first episode has no previous one and the last has no next one`() {
        assertNull(neighboursIn(ids, ids[0]).previous)
        assertEquals(ids[1], neighboursIn(ids, ids[0]).next)
        assertEquals(ids[3], neighboursIn(ids, ids[4]).previous)
        assertNull(neighboursIn(ids, ids[4]).next)
    }

    @Test
    fun `the three episodes the server gives next to one are enough`() {
        val three = ids.subList(1, 4)
        val n = neighboursIn(three, ids[2])
        assertEquals(ids[1], n.previous)
        assertEquals(ids[3], n.next)
    }

    @Test
    fun `an episode that is not in the list, or an empty list, has no neighbours`() {
        assertEquals(Neighbours.NONE, neighboursIn(ids, UUID.randomUUID()))
        assertEquals(Neighbours.NONE, neighboursIn(emptyList(), ids[0]))
        assertEquals(Neighbours.NONE, neighboursIn(listOf(ids[0]), ids[0]))
    }
}
