package com.quest.jellyquest

import org.junit.Assert.assertNotEquals
import org.junit.Test

class JqButtonTest {

    @Test
    fun `the label never takes the colour of its background, in any state`() {
        for (primary in listOf(false, true)) for (enabled in listOf(false, true))
            for (hovered in listOf(false, true)) for (pressed in listOf(false, true)) {
                val c = jqButtonColors(primary, enabled, hovered, pressed)
                assertNotEquals(
                    "primary=$primary enabled=$enabled hovered=$hovered pressed=$pressed",
                    c.background.copy(alpha = 1f), c.label.copy(alpha = 1f))
            }
    }

    @Test
    fun `pointing at a button changes its background so the pointer is felt`() {
        for (primary in listOf(false, true)) {
            assertNotEquals(
                jqButtonColors(primary, enabled = true, hovered = false, pressed = false).background,
                jqButtonColors(primary, enabled = true, hovered = true, pressed = false).background,
            )
        }
    }
}

class ReturnPageTest {
    @Test
    fun `the page a film was started from is the one to come back to`() {
        val details = "https://media.example/web/index.html#/details?id=abc"
        org.junit.Assert.assertEquals(details, JellyfinWebPanel.pageToReturnTo(details))
    }

    @Test
    fun `the web client's own video page is never the place to come back to`() {
        org.junit.Assert.assertNull(JellyfinWebPanel.pageToReturnTo("https://media.example/web/index.html#/video"))
        org.junit.Assert.assertNull(JellyfinWebPanel.pageToReturnTo(null))
        org.junit.Assert.assertNull(JellyfinWebPanel.pageToReturnTo("about:blank"))
    }
}
