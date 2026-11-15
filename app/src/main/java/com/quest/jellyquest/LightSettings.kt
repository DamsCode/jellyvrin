package com.quest.jellyquest

import android.content.SharedPreferences

/** How strong the room's ambient lights are. */
enum class LightIntensity(val label: String, val scale: Float) {
    SOFT("Soft", 0.6f),
    NORMAL("Normal", 1.0f),
    STRONG("Strong", 1.4f),
}

/** How much the menus, the player and the controllers are darkened: they are bright against a dark room. */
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
    val wave: Boolean = true,
    /** The wave also flashes on a cut of the picture and on the beat of the bass. */
    val reactToSound: Boolean = true,
    /** The house lights come back up while the film is paused. */
    val pauseLights: Boolean = true,
    val intensity: LightIntensity = LightIntensity.NORMAL,
    val menuBrightness: MenuBrightness = MenuBrightness.SOFT,
) {
    /** What multiplies the halo: nothing when it is off. */
    val haloGain: Float get() = if (halo) intensity.scale else 0f

    /** What multiplies the wave: nothing when it is off. */
    val waveGain: Float get() = if (wave) intensity.scale else 0f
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
                .apply()
        }
}
