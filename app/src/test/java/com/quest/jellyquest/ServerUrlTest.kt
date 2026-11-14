package com.quest.jellyquest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServerUrlTest {

    @Test
    fun `a full address is kept as it is`() {
        assertEquals("https://media.example.com", normalizeServerUrl("https://media.example.com"))
        assertEquals("http://192.168.1.10:8096", normalizeServerUrl("http://192.168.1.10:8096"))
    }

    @Test
    fun `a trailing slash and spaces are dropped`() {
        assertEquals("https://media.example.com", normalizeServerUrl("  https://media.example.com/ "))
    }

    @Test
    fun `local addresses without a scheme are http`() {
        assertEquals("http://192.168.1.10:8096", normalizeServerUrl("192.168.1.10:8096"))
        assertEquals("http://192.168.1.10", normalizeServerUrl("192.168.1.10"))
        assertEquals("http://nas.local:8096", normalizeServerUrl("nas.local:8096"))
        assertEquals("http://localhost:8096", normalizeServerUrl("localhost:8096"))
    }

    @Test
    fun `other addresses without a scheme are https`() {
        assertEquals("https://media.example.com", normalizeServerUrl("media.example.com"))
    }

    @Test
    fun `an address copied from the browser loses its web page path`() {
        assertEquals("https://media.example.com",
            normalizeServerUrl("https://media.example.com/web/index.html#/home"))
        assertEquals("https://media.example.com/jellyfin",
            normalizeServerUrl("https://media.example.com/jellyfin/web/"))
    }

    @Test
    fun `things that cannot be a server are refused`() {
        assertNull(normalizeServerUrl(""))
        assertNull(normalizeServerUrl("   "))
        assertNull(normalizeServerUrl("two words"))
        assertNull(normalizeServerUrl("ftp://media.example.com"))
        assertNull(normalizeServerUrl("https://"))
        assertNull(normalizeServerUrl("http:///path"))
    }
}
