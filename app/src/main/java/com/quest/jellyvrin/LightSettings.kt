package com.quest.jellyvrin

import android.content.SharedPreferences

/** A flash on its own (wave off) is a little brighter than the flash that rides on the wave, to be seen without it. */
private const val FLASH_ONLY_BOOST = 1.5f

/** How strong the room's ambient lights are. */
enum class LightIntensity(val label: String, val scale: Float) {
    SOFT("Soft", 0.6f),
    NORMAL("Normal", 1.0f),
    STRONG("Strong", 1.4f),
}

/**
 * How fast the film's colour travels from the screen to the back of the room, along the walls and the ceiling,
 * as a multiple of the room's own speed (24 to 30 metres a second). Slow enough, a change of colour is seen to cross the
 * room as a band of light; at [INSTANT] the whole room changes together with the picture and nothing seems to travel.
 */
enum class WaveSpeed(val label: String, val factor: Float) {
    SLOW("Slow", 0.25f),
    MEDIUM("Medium", 0.5f),
    FAST("Fast", 1f),
    INSTANT("Instant", 10f),
}

/**
 * How many times a second the film's colours are read from the picture. More makes the lights
 * follow the picture more closely and more smoothly; each reading copies the picture out of the video surface, which
 * costs the headset some work and heat.
 */
enum class ColourRefresh(val label: String, val perSecond: Int) {
    R8("8 / s", 8),
    R16("16 / s", 16),
    R30("30 / s", 30);

    val intervalMs: Long get() = 1000L / perSecond
}

/** How much the menus, the player and the web page are darkened: they are bright against a dark room. */
enum class MenuBrightness(val label: String, val dim: Float) {
    FULL("Full", 0f),
    SOFT("Soft", 0.30f),
    DIM("Dim", 0.50f),
}

/** What the user has chosen for the room's lights. */
data class LightOptions(
    /** The glow around the screen, its reflection on the stage, and the strips that follow the film. */
    val halo: Boolean = true,
    /** The colour wave that crosses the room. */
    val wave: Boolean = false,
    /** The wave also flashes on a cut of the picture and on the beat of the bass. */
    val reactToSound: Boolean = true,
    /** The house lights come back up while the film is paused. */
    val pauseLights: Boolean = true,
    val intensity: LightIntensity = LightIntensity.STRONG,
    val menuBrightness: MenuBrightness = MenuBrightness.SOFT,
    val waveSpeed: WaveSpeed = WaveSpeed.MEDIUM,
    val colourRefresh: ColourRefresh = ColourRefresh.R30,
) {
    /** What multiplies the halo: nothing when it is off. */
    val haloGain: Float get() = if (halo) intensity.scale else 0f

    /** What multiplies the wave: nothing when it is off. */
    val waveGain: Float get() = if (wave) intensity.scale else 0f

    /**
     * What multiplies the flashes of a cut or a bass beat on the walls and ceiling when the wave is off (with the wave
     * on they ride on it): nothing when the room does not react to sound.
     */
    val flashGain: Float get() = if (reactToSound) intensity.scale * FLASH_ONLY_BOOST else 0f
}

/** Remembers the [LightOptions] across launches. */
class LightSettings(private val prefs: SharedPreferences) {

    companion object {
        const val KEY_HALO = "halo"
        const val KEY_WAVE = "wave"
        const val KEY_SOUND = "react_to_sound"
        const val KEY_PAUSE = "pause_lights"
        const val KEY_INTENSITY = "intensity"
        const val KEY_MENU = "menu_brightness"
        // By name: the list of speeds has changed, and a number saved for the old list would mean another speed now
        const val KEY_WAVE_SPEED = "wave_speed_name"
        const val KEY_REFRESH = "colour_refresh"
    }

    var options: LightOptions
        get() {
            val defaults = LightOptions()
            val intensity = prefs.getInt(KEY_INTENSITY, defaults.intensity.ordinal)
            return LightOptions(
                halo = prefs.getBoolean(KEY_HALO, defaults.halo),
                wave = prefs.getBoolean(KEY_WAVE, defaults.wave),
                reactToSound = prefs.getBoolean(KEY_SOUND, defaults.reactToSound),
                pauseLights = prefs.getBoolean(KEY_PAUSE, defaults.pauseLights),
                intensity = LightIntensity.values().getOrElse(intensity) { defaults.intensity },
                menuBrightness = MenuBrightness.values()
                    .getOrElse(prefs.getInt(KEY_MENU, defaults.menuBrightness.ordinal)) { defaults.menuBrightness },
                waveSpeed = WaveSpeed.values().firstOrNull { it.name == prefs.getString(KEY_WAVE_SPEED, null) }
                    ?: defaults.waveSpeed,
                colourRefresh = ColourRefresh.values()
                    .getOrElse(prefs.getInt(KEY_REFRESH, defaults.colourRefresh.ordinal)) { defaults.colourRefresh },
            )
        }
        set(value) {
            prefs.edit()
                .putBoolean(KEY_HALO, value.halo)
                .putBoolean(KEY_WAVE, value.wave)
                .putBoolean(KEY_SOUND, value.reactToSound)
                .putBoolean(KEY_PAUSE, value.pauseLights)
                .putInt(KEY_INTENSITY, value.intensity.ordinal)
                .putInt(KEY_MENU, value.menuBrightness.ordinal)
                .putString(KEY_WAVE_SPEED, value.waveSpeed.name)
                .putInt(KEY_REFRESH, value.colourRefresh.ordinal)
                .apply()
        }
}
