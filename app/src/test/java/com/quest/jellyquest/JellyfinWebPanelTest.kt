package com.quest.jellyquest

import com.quest.jellyquest.streaming.WebSession
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class JellyfinWebPanelTest {

    private val session = WebSession(
        baseUrl = "http://192.168.1.9:8096",
        accessToken = "tok123",
        userId = "0123456789abcdef0123456789abcdef",
        serverId = "srv42",
        serverName = "Home </script> Server",
        deviceId = "device-1",
    )

    @Test
    fun `parseItemId accepts the 32 digit form Jellyfin sends`() {
        assertEquals(
            UUID.fromString("f27caa37-e5f4-4a8b-9c1d-0123456789ab"),
            JellyfinWebPanel.parseItemId("f27caa37e5f44a8b9c1d0123456789ab"),
        )
    }

    @Test
    fun `parseItemId accepts the dashed form`() {
        assertEquals(
            UUID.fromString("f27caa37-e5f4-4a8b-9c1d-0123456789ab"),
            JellyfinWebPanel.parseItemId("f27caa37-e5f4-4a8b-9c1d-0123456789ab"),
        )
    }

    @Test
    fun `parseItemId rejects anything else`() {
        assertNull(JellyfinWebPanel.parseItemId("abc"))
        assertNull(JellyfinWebPanel.parseItemId("zz7caa37e5f44a8b9c1d0123456789ab"))
    }

    @Test
    fun `token is read from the MediaBrowser authorization header`() {
        val headers = mapOf(
            "Accept" to "application/json",
            "Authorization" to
                "MediaBrowser Client=\"Jellyfin Web\", Device=\"Chrome\", DeviceId=\"abc\", " +
                "Version=\"10.10.3\", Token=\"secret-token\"",
        )
        assertEquals("secret-token", JellyfinWebPanel.tokenFromHeaders(headers))
    }

    @Test
    fun `token is read from legacy headers whatever their case`() {
        assertEquals("t1", JellyfinWebPanel.tokenFromHeaders(mapOf("x-emby-token" to "t1")))
        assertEquals(
            "t2",
            JellyfinWebPanel.tokenFromHeaders(
                mapOf("X-Emby-Authorization" to "MediaBrowser Token=\"t2\"")),
        )
    }

    @Test
    fun `no token when the request carries none`() {
        assertNull(JellyfinWebPanel.tokenFromHeaders(mapOf("Accept" to "*/*")))
        assertNull(
            JellyfinWebPanel.tokenFromHeaders(
                mapOf("Authorization" to "MediaBrowser Client=\"Jellyfin Web\"")),
        )
    }

    @Test
    fun `bootstrap page seeds the web client login and enters the app`() {
        val html = JellyfinWebPanel.bootstrapHtml(session)
        val json = html.substringAfter("var creds = ").substringBefore(";\n")
        val server = JSONObject(json).getJSONArray("Servers").getJSONObject(0)
        assertEquals("http://192.168.1.9:8096", server.getString("ManualAddress"))
        assertEquals("tok123", server.getString("AccessToken"))
        assertEquals("0123456789abcdef0123456789abcdef", server.getString("UserId"))
        assertEquals("srv42", server.getString("Id"))
        assertTrue(html.contains("localStorage.setItem('_deviceId2', \"device-1\")"))
        assertTrue(html.contains("location.replace('index.html')"))
    }

    @Test
    fun `bootstrap page cannot be broken out of by a hostile server name`() {
        val html = JellyfinWebPanel.bootstrapHtml(session)
        val script = html.substringAfter("<script>").substringBeforeLast("</script>")
        assertFalse(script.contains("</script>"))
    }
}

class StartPositionTest {
    private val hour = 36_000_000_000L          // ticks
    private val film = 2 * hour

    @org.junit.Test
    fun `a position asked for by the page is used as it is`() {
        val start = JellyfinWebPanel.resolveStartPosition(requestedMs = 600_000, savedTicks = hour, runTimeTicks = film)
        org.junit.Assert.assertEquals(600_000L, start.positionMs)
        org.junit.Assert.assertFalse(start.resumed)
    }

    @org.junit.Test
    fun `a play button that asks for zero resumes from where the server says the film was stopped`() {
        val start = JellyfinWebPanel.resolveStartPosition(requestedMs = 0, savedTicks = hour, runTimeTicks = film)
        org.junit.Assert.assertEquals(3_600_000L, start.positionMs)
        org.junit.Assert.assertTrue(start.resumed)
    }

    @org.junit.Test
    fun `a film never started, or finished, starts from the beginning`() {
        org.junit.Assert.assertEquals(0L,
            JellyfinWebPanel.resolveStartPosition(0, 0, film).positionMs)
        val nearEnd = JellyfinWebPanel.resolveStartPosition(0, film - 10_000_000L, film)
        org.junit.Assert.assertEquals(0L, nearEnd.positionMs)
        org.junit.Assert.assertFalse(nearEnd.resumed)
    }
}
