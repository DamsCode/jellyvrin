package com.quest.jellyquest

import com.meta.spatial.core.Quaternion
import org.junit.Assert.assertEquals
import org.junit.Test

class QuaternionOrderTest {
    @Test
    fun `the four-argument constructor takes w, x, y, z`() {
        val q = Quaternion(1f, 2f, 3f, 4f)
        // w first in the constructor, but x, y, z, w in the properties
        assertEquals(2f, q.x, 0f)
        assertEquals(3f, q.y, 0f)
        assertEquals(4f, q.z, 0f)
        assertEquals(1f, q.w, 0f)
    }

    @Test
    fun `no rotation is w = 1`() {
        val identity = Quaternion(1f, 0f, 0f, 0f)
        val turned = Quaternion(0f, 30f, 0f)
        val same = identity * turned
        assertEquals(1f, Math.abs(turned.dot(same)), 0.0001f)
    }

    @Test
    fun `inverse undoes a rotation`() {
        val q = Quaternion(20f, 130f, 0f)
        val back = q.inverse() * q
        assertEquals(1f, Math.abs(back.w), 0.0001f)
    }
}
