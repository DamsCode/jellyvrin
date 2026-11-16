package com.quest.jellyvrin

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
    fun `the wave speed is x10 by default, is remembered, and an unknown one falls back to it`() {
        assertEquals(WaveSpeed.X10, LightSettings(prefs).options.waveSpeed)
        assertEquals(10f, WaveSpeed.X10.factor, 0f)
        assertEquals(20f, WaveSpeed.X20.factor, 0f)
        val settings = LightSettings(prefs)
        settings.options = LightOptions(waveSpeed = WaveSpeed.X20)
        assertEquals(WaveSpeed.X20, LightSettings(prefs).options.waveSpeed)
        // a choice saved when the list was longer (x1, x2, x4...) may be out of range now
        store[LightSettings.KEY_WAVE_SPEED] = 99
        assertEquals(WaveSpeed.X10, LightSettings(prefs).options.waveSpeed)
        // slowest to fastest
        assertTrue(WaveSpeed.values().map { it.factor }.zipWithNext().all { (a, b) -> a < b })
    }

    @Test
    fun `the colours are read sixteen times a second by default, and the choice is remembered`() {
        assertEquals(ColourRefresh.R16, LightSettings(prefs).options.colourRefresh)
        assertEquals(125L, ColourRefresh.R8.intervalMs)
        assertEquals(62L, ColourRefresh.R16.intervalMs)
        assertEquals(33L, ColourRefresh.R30.intervalMs)
        LightSettings(prefs).options = LightOptions(colourRefresh = ColourRefresh.R30)
        assertEquals(ColourRefresh.R30, LightSettings(prefs).options.colourRefresh)
        store[LightSettings.KEY_REFRESH] = 77
        assertEquals(ColourRefresh.R16, LightSettings(prefs).options.colourRefresh)
    }

    @Test
    fun `flashes on the walls need only the reaction to sound, not the wave`() {
        val waveOff = LightOptions(wave = false, reactToSound = true)
        assertEquals(0f, waveOff.waveGain, 0f)
        assertTrue(waveOff.flashGain > 0f)
        assertEquals(0f, LightOptions(wave = false, reactToSound = false).flashGain, 0f)
        assertEquals(0f, LightOptions(wave = true, reactToSound = false).flashGain, 0f)
        assertTrue(LightOptions(reactToSound = true, intensity = LightIntensity.STRONG).flashGain >
            LightOptions(reactToSound = true, intensity = LightIntensity.SOFT).flashGain)
    }

    @Test
    fun `the side screens show colours by default, and the choice is remembered`() {
        assertEquals(SideScreens.COLOURS, LightSettings(prefs).options.sideScreens)
        LightSettings(prefs).options = LightOptions(sideScreens = SideScreens.PICTURE)
        assertEquals(SideScreens.PICTURE, LightSettings(prefs).options.sideScreens)
        store[LightSettings.KEY_SIDE_SCREENS] = 9
        assertEquals(SideScreens.COLOURS, LightSettings(prefs).options.sideScreens)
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

class MenuBrightnessTest {

    private val store = mutableMapOf<String, Any>()

    private val editor = io.mockk.mockk<android.content.SharedPreferences.Editor>(relaxed = true).apply {
        io.mockk.every { putBoolean(any(), any()) } answers { store[firstArg()] = secondArg<Boolean>(); this@apply }
        io.mockk.every { putInt(any(), any()) } answers { store[firstArg()] = secondArg<Int>(); this@apply }
    }

    private val prefs = io.mockk.mockk<android.content.SharedPreferences>().apply {
        io.mockk.every { getBoolean(any(), any()) } answers { store[firstArg()] as? Boolean ?: secondArg() }
        io.mockk.every { getInt(any(), any()) } answers { store[firstArg()] as? Int ?: secondArg() }
        io.mockk.every { edit() } returns editor
    }

    @Test
    fun `the menus are softly dimmed by default`() {
        assertEquals(MenuBrightness.SOFT, LightSettings(prefs).options.menuBrightness)
    }

    @Test
    fun `the menu brightness is remembered`() {
        LightSettings(prefs).options = LightOptions(menuBrightness = MenuBrightness.DIM)
        assertEquals(MenuBrightness.DIM, LightSettings(prefs).options.menuBrightness)
    }

    @Test
    fun `an unknown menu brightness falls back to the default`() {
        store[LightSettings.KEY_MENU] = 42
        assertEquals(MenuBrightness.SOFT, LightSettings(prefs).options.menuBrightness)
    }

    @Test
    fun `the menu dims go from none to half`() {
        assertEquals(0f, MenuBrightness.FULL.dim, 0f)
        assertTrue(MenuBrightness.SOFT.dim > 0f && MenuBrightness.SOFT.dim < MenuBrightness.DIM.dim)
    }
}
