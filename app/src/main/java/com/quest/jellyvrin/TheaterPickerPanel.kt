package com.quest.jellyvrin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Room, screen and audio options, for the settings panel: three cards, one under the
 * other. No outer wrapper or background: the host provides them.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TheaterPickerContent(
    currentScreen: ScreenConfig,
    onTheaterSelected: (theater: TheaterExperience, seat: SeatPosition) -> Unit,
    spatialAudioEnabled: Boolean = true,
    onSpatialAudioToggled: (Boolean) -> Unit = {},
    roomAcousticsEnabled: Boolean = true,
    onRoomAcousticsToggled: (Boolean) -> Unit = {},
    screenCurved: Boolean = true,
    enlargeNarrowVideo: Boolean = true,
    onEnlargeNarrowVideoToggled: (Boolean) -> Unit = {},
    onScreenCurvedToggled: (Boolean) -> Unit = {},
    lightOptions: LightOptions = LightOptions(),
    onLightOptionsChanged: (LightOptions) -> Unit = {},
) {
    // Find which theater and seat are currently active based on screen dimensions
    var activeTheaterIndex by remember {
        mutableIntStateOf(
            menuIndexOf(currentScreen)
        )
    }
    var activeSeatIndices by remember {
        mutableStateOf(
            MENU_EXPERIENCES.map { theater ->
                theater.seats.indexOfFirst { it.distanceM == currentScreen.distanceM }
                    .let { if (it >= 0) it else 1 }
            }
        )
    }

    SectionCard(title = "Theater") {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            MENU_EXPERIENCES.forEachIndexed { theaterIdx, theater ->
                RoomCard(
                    name = theater.name,
                    description = theater.description,
                    active = theaterIdx == activeTheaterIndex,
                    seats = theater.seats.map { it.label },
                    activeSeat = activeSeatIndices[theaterIdx],
                    onPick = { seatIdx ->
                        activeTheaterIndex = theaterIdx
                        activeSeatIndices = activeSeatIndices.toMutableList().apply { this[theaterIdx] = seatIdx }
                        onTheaterSelected(theater, theater.seats[seatIdx])
                    },
                )
            }
        }
    }

    Spacer(modifier = Modifier.height(18.dp))

    SectionCard(title = "Screen") {
        NeonSwitchRow(
            label = "Curved screen",
            hint = "Bends the picture around you",
            checked = screenCurved,
            onChange = onScreenCurvedToggled,
        )
        NeonSwitchRow(
            label = "Enlarge 16:9 video",
            hint = "Fills the full width of a wide screen",
            checked = enlargeNarrowVideo,
            onChange = onEnlargeNarrowVideoToggled,
        )
    }

    Spacer(modifier = Modifier.height(18.dp))

    SectionCard(title = "Lights") {
        NeonSwitchRow(
            label = "Screen glow",
            hint = "Light in the colours of the film around the screen",
            checked = lightOptions.halo,
            onChange = { onLightOptionsChanged(lightOptions.copy(halo = it)) },
        )
        NeonSwitchRow(
            label = "Colour wave",
            hint = "The colour crosses the room, from the screen to the back",
            checked = lightOptions.wave,
            onChange = { onLightOptionsChanged(lightOptions.copy(wave = it)) },
        )
        NeonSwitchRow(
            label = "React to sound and cuts",
            hint = "The walls and ceiling flash on a cut or a bass beat, even with the wave off",
            checked = lightOptions.reactToSound,
            onChange = { onLightOptionsChanged(lightOptions.copy(reactToSound = it)) },
        )
        NeonSwitchRow(
            label = "House lights on pause",
            hint = "The room lights come back while the film is paused",
            checked = lightOptions.pauseLights,
            onChange = { onLightOptionsChanged(lightOptions.copy(pauseLights = it)) },
        )
        Spacer(modifier = Modifier.height(10.dp))
        Text(text = "Menus", style = Neon.Body)
        Text(text = "How much they are darkened", style = Neon.Hint)
        Spacer(modifier = Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MenuBrightness.values().forEach { level ->
                SegChip(
                    label = level.label,
                    selected = lightOptions.menuBrightness == level,
                    onClick = { onLightOptionsChanged(lightOptions.copy(menuBrightness = level)) },
                )
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        Text(text = "Side screens", style = Neon.Body)
        Text(text = "Colours, or the picture's edges carried on as an image (Wide: a bigger piece of it)", style = Neon.Hint)
        Spacer(modifier = Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SideScreens.values().forEach { mode ->
                SegChip(
                    label = mode.label,
                    selected = lightOptions.sideScreens == mode,
                    onClick = { onLightOptionsChanged(lightOptions.copy(sideScreens = mode)) },
                )
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        Text(text = "Wave speed", style = Neon.Body)
        Text(text = "How fast the film's colour travels along the walls and side screens", style = Neon.Hint)
        Spacer(modifier = Modifier.height(8.dp))
        // Six choices: they wrap onto a second line when the panel is narrow
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            WaveSpeed.values().forEach { speed ->
                SegChip(
                    label = speed.label,
                    selected = lightOptions.waveSpeed == speed,
                    onClick = { onLightOptionsChanged(lightOptions.copy(waveSpeed = speed)) },
                )
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        Text(text = "Colour refresh", style = Neon.Body)
        Text(text = "How often the picture's colours are read: smoother, but warmer headset", style = Neon.Hint)
        Spacer(modifier = Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ColourRefresh.values().forEach { refresh ->
                SegChip(
                    label = refresh.label,
                    selected = lightOptions.colourRefresh == refresh,
                    onClick = { onLightOptionsChanged(lightOptions.copy(colourRefresh = refresh)) },
                )
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        Text(text = "Intensity", style = Neon.Body)
        Spacer(modifier = Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            LightIntensity.values().forEach { level ->
                SegChip(
                    label = level.label,
                    selected = lightOptions.intensity == level,
                    onClick = { onLightOptionsChanged(lightOptions.copy(intensity = level)) },
                )
            }
        }
    }

    Spacer(modifier = Modifier.height(18.dp))

    SectionCard(title = "Audio") {
        NeonSwitchRow(
            label = "Spatial audio",
            hint = "Places the sound at the screen",
            checked = spatialAudioEnabled,
            onChange = onSpatialAudioToggled,
        )
        NeonSwitchRow(
            label = "Room acoustics",
            hint = "Adds the echo of the room",
            checked = roomAcousticsEnabled,
            onChange = onRoomAcousticsToggled,
        )
    }
}
