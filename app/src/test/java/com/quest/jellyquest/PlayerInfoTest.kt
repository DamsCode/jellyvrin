package com.quest.jellyquest

import com.quest.jellyquest.streaming.FilmDetails
import com.quest.jellyquest.streaming.describeSubtitleTrack
import com.quest.jellyquest.streaming.describeVideo
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerInfoTest {

    private val utc = ZoneId.of("UTC")

    @Test
    fun `end time is now plus what is left of the film`() {
        // 1970-01-01 20:00 UTC, 2 h 14 min left
        val now = 20L * 3600_000
        assertEquals("22:14", formatEndsAt(now, (2 * 3600 + 14 * 60) * 1000L, utc))
    }

    @Test
    fun `end time rolls over midnight`() {
        val now = 23L * 3600_000 + 30 * 60_000
        assertEquals("00:45", formatEndsAt(now, 75 * 60_000L, utc))
    }

    @Test
    fun `a film past its end finishes now`() {
        assertEquals("20:00", formatEndsAt(20L * 3600_000, -5_000, utc))
    }

    @Test
    fun `info line lists what is known in a fixed order`() {
        val details = FilmDetails(
            communityRating = 7.84f, criticRating = 91f, officialRating = "PG-13", year = 2021)
        assertEquals(
            "2021  ·  ★ 7.8  ·  Critics 91%  ·  PG-13  ·  4K · HEVC · HDR  ·  Surround 5.1  ·  Ends at 22:14",
            playerInfoLine(details, "4K · HEVC · HDR", 6, "22:14"),
        )
    }

    @Test
    fun `info line leaves out what is unknown`() {
        assertEquals("Ends at 22:14", playerInfoLine(FilmDetails(), null, 0, "22:14"))
        assertEquals("", playerInfoLine(FilmDetails(), null, 0, null))
    }

    @Test
    fun `an episode shows its series and number first`() {
        val line = playerInfoLine(FilmDetails(episode = "Severance S02E03", year = 2025), null, 0, null)
        assertEquals("Severance S02E03  ·  2025", line)
    }

    @Test
    fun `picture summary names size, codec and HDR`() {
        assertEquals("4K · HEVC · HDR", describeVideo(3840, 2160, "video/hevc", 6))
        assertEquals("4K · AV1", describeVideo(3840, 1600, "video/av01", 3))
        assertEquals("1080p · H.264", describeVideo(1920, 1080, "video/avc", null))
        assertEquals("1080p · H.264", describeVideo(1920, 800, "video/avc", null))
        assertEquals("720p · VP9", describeVideo(1280, 720, "video/x-vnd.on2.vp9", null))
    }

    @Test
    fun `picture summary is empty before the format is known`() {
        assertNull(describeVideo(0, 0, null, null))
    }

    @Test
    fun `subtitle label names the format and falls back gracefully`() {
        assertEquals("SRT", describeSubtitleTrack(null, null, "application/x-subrip"))
        assertEquals("Subtitles", describeSubtitleTrack("und", "", null))
        assertEquals("Forced · PGS", describeSubtitleTrack(null, "Forced", "application/pgs"))
    }

    @Test
    fun `subtitle strip sits just above the bottom of the screen`() {
        // 5 m tall screen centred 3.5 m up: bottom edge at 1.0 m
        val y = SubtitleLayout.centreY(3.5f, 5f)
        val bottom = y - 5f * SubtitleLayout.HEIGHT_RATIO / 2f
        assertEquals(1.0f + 5f * SubtitleLayout.BOTTOM_MARGIN_RATIO, bottom, 0.0001f)
    }
}

class ArtworkUrlsTest {
    @org.junit.Test
    fun `artwork is the backdrop first and the main image as a fallback`() {
        val id = java.util.UUID.fromString("11111111-2222-3333-4444-555555555555")
        val urls = com.quest.jellyquest.streaming.artworkUrls("https://media.example.com", id, "tok")
        org.junit.Assert.assertEquals(2, urls.size)
        org.junit.Assert.assertTrue(urls[0].contains("/Items/$id/Images/Backdrop/0"))
        org.junit.Assert.assertTrue(urls[1].contains("/Items/$id/Images/Primary"))
        org.junit.Assert.assertTrue(urls.all { it.startsWith("https://media.example.com/") && it.endsWith("api_key=tok") })
    }
}
