package com.quest.jellyquest

import android.content.SharedPreferences
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LightSettingsTest {

    private val store = mutableMapOf<String, Any>()

    private val editor = mockk<SharedPreferences.Editor>(relaxed = true).apply {
        every { putBoolean(any(), any()) } answers { store[firstArg()] = secondArg<Boolean>(); this@apply }
        every { putInt(any(), any()) } answers { store[firstArg()] = secondArg<Int>(); this@apply }
    }

    private val prefs = mockk<SharedPreferences>().apply {
        every { getBoolean(any(), any()) } answers { store[firstArg()] as? Boolean ?: secondArg() }
        every { getInt(any(), any()) } answers { store[firstArg()] as? Int ?: secondArg() }
        every { edit() } returns editor
    }

    @Test
    fun `everything is on and normal by default`() {
        val options = LightSettings(prefs).options
        assertTrue(options.halo && options.wave && options.reactToSound && options.pauseLights)
        assertEquals(LightIntensity.NORMAL, options.intensity)
    }

    @Test
    fun `options are remembered`() {
        val settings = LightSettings(prefs)
        settings.options = LightOptions(halo = false, wave = true, reactToSound = false,
            pauseLights = false, intensity = LightIntensity.STRONG)
        val back = LightSettings(prefs).options
        assertFalse(back.halo)
        assertTrue(back.wave)
        assertFalse(back.reactToSound)
        assertFalse(back.pauseLights)
        assertEquals(LightIntensity.STRONG, back.intensity)
    }

    @Test
    fun `an unknown intensity falls back to normal`() {
        store[LightSettings.KEY_INTENSITY] = 42
        assertEquals(LightIntensity.NORMAL, LightSettings(prefs).options.intensity)
    }

    @Test
    fun `an effect that is off has no gain, and one that is on follows the intensity`() {
        val off = LightOptions(halo = false, wave = true, intensity = LightIntensity.SOFT)
        assertEquals(0f, off.haloGain, 0f)
        assertEquals(LightIntensity.SOFT.scale, off.waveGain, 0f)
        assertTrue(LightIntensity.SOFT.scale < LightIntensity.NORMAL.scale)
        assertTrue(LightIntensity.NORMAL.scale < LightIntensity.STRONG.scale)
    }
}
