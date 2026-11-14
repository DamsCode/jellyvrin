package com.quest.jellyquest

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.quest.jellyquest.streaming.AuthState
import com.quest.jellyquest.streaming.JellyfinClient
import kotlinx.coroutines.launch

/**
 * Holds the panel's content. While the system keyboard is up, the headset moves window focus to
 * it, and a text field that is told it lost the window's focus closes its connection to
 * the keyboard: typing then goes nowhere. The panel is what is typed into, so it is told
 * that it keeps its focus.
 */
class FocusKeepingFrame(context: Context, content: android.view.View) : android.widget.FrameLayout(context) {
    init {
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    override fun dispatchWindowFocusChanged(hasFocus: Boolean) {
        super.dispatchWindowFocusChanged(true)
    }
}

/**
 * The settings panel (X button): one page with the server connection, then the room,
 * screen and audio options.
 */
@Composable
fun BrowsePanel(
    jellyfinClient: JellyfinClient,
    onReloadWebUi: () -> Unit,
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
    onResetPanelPosition: () -> Unit = {},
    onMovePanel: (dxFraction: Float, dyFraction: Float) -> Unit = { _, _ -> },
) {
    NeonPanel(onDragBy = onMovePanel) {
        Text(text = "CONFIGURATION", style = Neon.Title)
        Spacer(modifier = Modifier.height(10.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.dp)
                .background(Brush.horizontalGradient(listOf(Neon.Cyan, Neon.Violet, Neon.Magenta.copy(alpha = 0f)))),
        )
        Spacer(modifier = Modifier.height(20.dp))

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        ) {
            ServerSection(jellyfinClient = jellyfinClient, onReloadWebUi = onReloadWebUi)

            Spacer(modifier = Modifier.height(18.dp))

            TheaterPickerContent(
                currentScreen = currentScreen,
                onTheaterSelected = onTheaterSelected,
                spatialAudioEnabled = spatialAudioEnabled,
                onSpatialAudioToggled = onSpatialAudioToggled,
                roomAcousticsEnabled = roomAcousticsEnabled,
                onRoomAcousticsToggled = onRoomAcousticsToggled,
                screenCurved = screenCurved,
                enlargeNarrowVideo = enlargeNarrowVideo,
                onEnlargeNarrowVideoToggled = onEnlargeNarrowVideoToggled,
                onScreenCurvedToggled = onScreenCurvedToggled,
                lightOptions = lightOptions,
                onLightOptionsChanged = onLightOptionsChanged,
            )

            Spacer(modifier = Modifier.height(18.dp))

            SectionCard(title = "Menu") {
                Text(text = "Move it", style = Neon.Body)
                Text(
                    text = "Drag the bar at the top of the menu, or of the player, to put it where you like. It stays there.",
                    style = Neon.Hint,
                )
                Spacer(modifier = Modifier.height(14.dp))
                JqButton(label = "Reset position", onClick = onResetPanelPosition)
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

/** Green when the app is signed in to the server, red otherwise, with a soft halo. */
@Composable
fun StatusLed(connected: Boolean, modifier: Modifier = Modifier) {
    val colour = if (connected) Neon.Good else Neon.Bad
    Box(
        modifier = modifier
            .size(28.dp)
            .background(colour.copy(alpha = 0.14f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(20.dp)
                .background(colour.copy(alpha = 0.3f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Box(modifier = Modifier
                .size(12.dp)
                .background(colour, CircleShape))
        }
    }
}

/** What the LED says in words. */
fun connectionLabel(state: AuthState): String = when (state) {
    AuthState.AUTHENTICATED -> "Connected"
    AuthState.QUICK_CONNECT_PENDING -> "Waiting for authorization…"
    else -> "Not connected"
}

@Composable
private fun ServerSection(
    jellyfinClient: JellyfinClient,
    onReloadWebUi: () -> Unit,
) {
    val authState by jellyfinClient.authState.collectAsState()
    val errorMessage by jellyfinClient.errorMessage.collectAsState()
    val serverUrl by jellyfinClient.serverUrl.collectAsState()
    val code by jellyfinClient.quickConnectCode.collectAsState()
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current

    var address by remember { mutableStateOf(serverUrl ?: "") }
    var edited by remember { mutableStateOf(false) }
    // A server found on the network or restored from the saved session fills the field
    // until the user types something of their own
    LaunchedEffect(serverUrl) { if (!edited) address = serverUrl ?: "" }
    LaunchedEffect(authState) {
        if (authState == AuthState.DISCONNECTED || authState == AuthState.ERROR) {
            jellyfinClient.discoverServer()
        }
    }

    val connected = authState == AuthState.AUTHENTICATED
    val pending = authState == AuthState.QUICK_CONNECT_PENDING
    val typed = normalizeServerUrl(address)

    SectionCard(
        title = "Server",
        trailing = {
            StatusLed(connected = connected)
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = connectionLabel(authState),
                style = TextStyle(
                    color = if (connected) Neon.Good else Neon.TextDim,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                ),
            )
        },
    ) {
        OutlinedTextField(
            value = address,
            onValueChange = {
                address = it
                edited = true
            },
            enabled = !pending,
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            textStyle = TextStyle(color = Neon.Text, fontSize = 17.sp),
            label = { Text("Server address") },
            placeholder = { Text("http://192.168.1.10:8096") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Neon.Text,
                unfocusedTextColor = Neon.Text,
                disabledTextColor = Neon.TextDim,
                focusedBorderColor = Neon.Cyan,
                unfocusedBorderColor = Neon.CardLine,
                disabledBorderColor = Neon.CardLine,
                cursorColor = Neon.Cyan,
                focusedLabelColor = Neon.Cyan,
                unfocusedLabelColor = Neon.TextDim,
                disabledLabelColor = Neon.TextDim,
                focusedPlaceholderColor = Neon.TextDim,
                unfocusedPlaceholderColor = Neon.TextDim,
                focusedContainerColor = Neon.Ink,
                unfocusedContainerColor = Neon.Ink,
                disabledContainerColor = Neon.Ink,
            ),
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(modifier = Modifier.height(16.dp))

        when {
            pending -> {
                if (code != null) {
                    Text(
                        text = "Enter this code in your Jellyfin dashboard",
                        style = Neon.Hint,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = code!!,
                        style = TextStyle(
                            color = Neon.Good,
                            fontSize = 40.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 10.sp,
                        ),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Text(text = "Connecting to server…", style = Neon.Hint)
                }
                Spacer(modifier = Modifier.height(14.dp))
                JqButton(label = "Cancel", onClick = { jellyfinClient.disconnect() })
            }
            connected && typed == serverUrl -> {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    JqButton(label = "Reload Jellyfin", onClick = onReloadWebUi)
                    JqButton(label = "Disconnect", danger = true, onClick = { jellyfinClient.disconnect() })
                }
            }
            else -> {
                JqButton(
                    label = if (connected) "Switch server" else "Connect",
                    primary = true,
                    enabled = typed != null,
                    onClick = {
                        focus.clearFocus()
                        edited = false
                        scope.launch {
                            if (connected) jellyfinClient.disconnect()
                            jellyfinClient.startQuickConnect(typed)
                        }
                    },
                )
            }
        }

        if (authState == AuthState.ERROR && errorMessage != null) {
            Spacer(modifier = Modifier.height(12.dp))
            Text(text = errorMessage!!, style = TextStyle(color = Neon.Bad, fontSize = 14.sp))
        }
    }
}

/**
 * The lifecycle and saved-state owners Compose looks for in the view tree. A panel made
 * with a plain view registration has none of its own, so this one stands in: always resumed.
 */
class PanelOwner : androidx.lifecycle.LifecycleOwner, androidx.savedstate.SavedStateRegistryOwner {
    private val registry = androidx.lifecycle.LifecycleRegistry(this)
    private val controller = androidx.savedstate.SavedStateRegistryController.create(this)

    init {
        controller.performAttach()
        controller.performRestore(null)
        registry.currentState = androidx.lifecycle.Lifecycle.State.RESUMED
    }

    override val lifecycle: androidx.lifecycle.Lifecycle get() = registry
    override val savedStateRegistry: androidx.savedstate.SavedStateRegistry get() = controller.savedStateRegistry
}
