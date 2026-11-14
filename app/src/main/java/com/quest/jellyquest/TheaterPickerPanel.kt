package com.quest.jellyquest

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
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
) {
    // Find which theater and seat are currently active based on screen dimensions
    var activeTheaterIndex by remember {
        mutableIntStateOf(
            MENU_EXPERIENCES.indexOfFirst {
                it.screenWidthM == currentScreen.widthM && it.screenHeightM == currentScreen.heightM
            }.coerceAtLeast(0)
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
