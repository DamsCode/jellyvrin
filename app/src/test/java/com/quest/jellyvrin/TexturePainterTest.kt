package com.quest.jellyvrin

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TexturePainterTest {

    private fun waitFor(painter: TexturePainter, key: String): Any? {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < end) {
            painter.take(key)?.let { return it }
            Thread.sleep(2)
        }
        return null
    }

    @Test
    fun `a finished picture is handed over once`() {
        val p = TexturePainter()
        assertTrue(p.submit("wall") { "picture" })
        assertEquals("picture", waitFor(p, "wall"))
        assertNull(p.take("wall"))
    }

    @Test
    fun `a second job of the same kind is refused while the first runs, then accepted`() {
        val p = TexturePainter()
        val release = CountDownLatch(1)
        assertTrue(p.submit("wave") { release.await(5, TimeUnit.SECONDS); 1 })
        assertTrue(p.isBusy("wave"))
        assertFalse(p.submit("wave") { 2 })
        release.countDown()
        assertEquals(1, waitFor(p, "wave"))
        var accepted = false
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!accepted && System.nanoTime() < end) { accepted = p.submit("wave") { 3 }; if (!accepted) Thread.sleep(2) }
        assertTrue(accepted)
        assertEquals(3, waitFor(p, "wave"))
    }

    @Test
    fun `different kinds do not hold each other up`() {
        val p = TexturePainter()
        val release = CountDownLatch(1)
        assertTrue(p.submit("slow") { release.await(5, TimeUnit.SECONDS); "slow" })
        // the other kind is accepted at once (it waits its turn on the thread, but it is not refused)
        assertTrue(p.submit("quick") { "quick" })
        release.countDown()
        assertEquals("slow", waitFor(p, "slow"))
        assertEquals("quick", waitFor(p, "quick"))
    }

    @Test
    fun `a job that fails frees its kind`() {
        val p = TexturePainter()
        assertTrue(p.submit("floor") { throw IllegalStateException("no") })
        var accepted = false
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!accepted && System.nanoTime() < end) { accepted = p.submit("floor") { "ok" }; if (!accepted) Thread.sleep(2) }
        assertTrue(accepted)
        assertEquals("ok", waitFor(p, "floor"))
    }

    @Test
    fun `clearing forgets finished pictures`() {
        val p = TexturePainter()
        p.submit("wall") { "old" }
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (p.isBusy("wall") && System.nanoTime() < end) Thread.sleep(2)
        p.clear()
        assertNull(p.take("wall"))
    }
}
