package com.quest.jellyquest

import com.quest.jellyquest.streaming.describeAudioTrack
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerControlsTest {

    @Test
    fun `time under an hour shows minutes and seconds`() {
        assertEquals("0:00", formatPlaybackTime(0))
        assertEquals("0:59", formatPlaybackTime(59_999))
        assertEquals("12:05", formatPlaybackTime(725_000))
    }

    @Test
    fun `time over an hour shows hours`() {
        assertEquals("1:00:00", formatPlaybackTime(3_600_000))
        assertEquals("2:03:09", formatPlaybackTime(7_389_000))
    }

    @Test
    fun `negative time is clamped to zero`() {
        assertEquals("0:00", formatPlaybackTime(-500))
    }

    @Test
    fun `audio label combines language codec and layout`() {
        // The language name follows the device locale ("English", "Anglais", ...), capitalised.
        val english = java.util.Locale("en").displayLanguage.replaceFirstChar { it.uppercase() }
        assertEquals("$english · E-AC3 5.1", describeAudioTrack("en", null, "audio/eac3", 6))
    }

    @Test
    fun `unknown language code is shown as is`() {
        assertEquals("QAA · DTS 7.1", describeAudioTrack("qaa", null, "audio/vnd.dts", 8))
    }

    @Test
    fun `undetermined language falls back to the track title`() {
        assertEquals("Commentary · AAC Stereo",
            describeAudioTrack("und", "Commentary", "audio/mp4a-latm", 2))
    }

    @Test
    fun `a track that declares nothing still gets a label`() {
        assertEquals("Audio", describeAudioTrack(null, null, null, -1))
    }
}
