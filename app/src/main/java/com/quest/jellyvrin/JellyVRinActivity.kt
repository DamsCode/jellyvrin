package com.quest.jellyvrin

import android.os.Bundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import android.util.Log
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.core.net.toUri
import androidx.media3.common.Player
import com.meta.spatial.castinputforward.CastInputForwardFeature
import com.meta.spatial.compose.ComposeFeature
import com.meta.spatial.compose.ComposeViewPanelRegistration
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.meta.spatial.core.Color4
import com.meta.spatial.core.Entity
import com.meta.spatial.core.Pose
import com.meta.spatial.core.Quaternion
import com.meta.spatial.core.Query
import com.meta.spatial.core.SpatialFeature
import com.meta.spatial.core.Vector3
import com.meta.spatial.toolkit.AvatarAttachment
import com.meta.spatial.datamodelinspector.DataModelInspectorFeature
import com.meta.spatial.debugtools.HotReloadFeature
import com.meta.spatial.ovrmetrics.OVRMetricsDataModel
import com.meta.spatial.ovrmetrics.OVRMetricsFeature
import com.meta.spatial.runtime.ReferenceSpace
import com.meta.spatial.runtime.ButtonBits
import com.meta.spatial.toolkit.AppSystemActivity
import com.meta.spatial.toolkit.CylinderShapeOptions
import com.meta.spatial.toolkit.DpPerMeterDisplayOptions
import com.meta.spatial.toolkit.Grabbable
import com.meta.spatial.toolkit.GrabbableType
import com.meta.spatial.toolkit.Material
import com.meta.spatial.runtime.SceneMaterial
import com.meta.spatial.toolkit.MediaPanelRenderOptions
import com.meta.spatial.toolkit.MediaPanelSettings
import com.meta.spatial.toolkit.Mesh
import com.meta.spatial.toolkit.MeshCollision
import com.meta.spatial.toolkit.PanelInputOptions
import com.meta.spatial.toolkit.PanelRegistration
import com.meta.spatial.toolkit.PanelStyleOptions
import com.meta.spatial.toolkit.PixelDisplayOptions
import com.meta.spatial.toolkit.QuadShapeOptions
import com.meta.spatial.toolkit.Box
import com.meta.spatial.toolkit.Scale
import com.meta.spatial.toolkit.Transform
import com.meta.spatial.toolkit.UIPanelSettings
import com.meta.spatial.toolkit.VideoSurfacePanelRegistration
import com.meta.spatial.toolkit.ViewPanelRegistration
import com.meta.spatial.toolkit.Visible
import com.meta.spatial.toolkit.createPanelEntity
import com.meta.spatial.spatialaudio.AudioSessionId
import com.meta.spatial.spatialaudio.AudioSessionStereoOffsets
import com.meta.spatial.spatialaudio.AudioType
import com.meta.spatial.spatialaudio.SoundfieldOrientation
import com.meta.spatial.spatialaudio.SoundfieldOrientationType
import com.meta.spatial.spatialaudio.SpatialAudioFeature
import com.meta.spatial.vr.VRFeature
import com.quest.jellyvrin.audio.AudioSettings
import com.quest.jellyvrin.audio.RoomAcousticsController
import com.quest.jellyvrin.streaming.AuthState
import com.quest.jellyvrin.streaming.ExoPlayerSource
import com.quest.jellyvrin.streaming.JellyfinClient
import com.quest.jellyvrin.streaming.PlaybackReporter
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * Orchestrator for the VR theater experience. Owns entity lifecycle, event wiring,
 * and SDK panel registration. Delegates ALL positioning math to layout classes:
 *
 *  - [TheaterLayout] — world-anchored objects (screen, environment). Placed once
 *    in world space, fixed unless the anchor resets on recenter.
 *  - [ViewerLayout] — viewer-relative objects (browse panel). Positioned relative
 *    to the user's seated location, follows seat elevation changes.
 *
 * [Anchor] captures the user's position and facing direction at startup/recenter.
 * [TheaterState] is the single source of truth for screen config + riser height.
 *
 * See issues/002-theater-positioning-architecture.md for the full design rationale.
 */
class JellyVRinActivity : AppSystemActivity() {

  companion object {
    private const val TAG = "VirtualMonitor"
    private const val WEB_UI_WIDTH_DP = 1600f
    private const val CONTROLS_AUTO_HIDE_MS = 6_000L
    // Curved screen: radius as a multiple of the screen width. 1.5x is a clearly visible arc
    // (about one metre of depth across the 12 m Multiplex screen; 3x was too subtle to notice).
    private const val SCREEN_CURVE_RADIUS_RATIO = 1.5f
    private const val DISPLAY_PREFS = "display_settings"
    private const val KEY_SCREEN_CURVED = "screen_curved"
    // How much of the pointer's offset a dragged panel covers per step
    private const val PANEL_DRAG_GAIN = 0.6f
    // How long a film stays paused before the house lights come up
    private const val PAUSE_LIGHTS_DELAY_MS = 2_500L
    private const val KEY_THEATER = "theater"
    private const val KEY_SEAT_DISTANCE = "seat_distance"
    private const val RESUME_PREFS = "resume_after_restart"
    // A film interrupted by a restart is offered again only if it was this recent
    private const val RESUME_MAX_AGE_MS = 12L * 60 * 60 * 1000
    private const val KEY_ENLARGE_NARROW = "enlarge_narrow_video"
    // An enlarged picture stands this far in front of the screen, clear of the drapes above the frame
    private const val ENLARGED_FORWARD_M = 0.45f

    /** The poster shown on the side screens is fetched this many pixels wide (the screens show it much smaller). */
    private const val POSTER_MAX_WIDTH = 480

    /** A new room is shown after this long even if it is not all ready, so that a model that fails to load does not leave the old room for ever. */
    private const val REVEAL_TIMEOUT_MS = 15_000L

    /** The dark ground the server's logo is laid on (a logo is mostly transparent). */
    private const val SERVER_LOGO_GROUND = 0xFF08080E.toInt()

    /**
     * The lights read the bass this much ahead of the position being heard: measured on a recording, they came about
     * 60 ms after the sound, which is a little late.
     */
    private const val SOUND_LIGHT_LEAD_MS = 40L
  }

  private val activityScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

  val theaterState = mutableStateOf(TheaterState())

  private var screenEntity: Entity? = null
  private var browsePanelEntity: Entity? = null
  val browsePanelVisible = mutableStateOf(false)

  // Jellyfin's own web client, shown on the cinema screen whenever nothing is playing.
  private lateinit var jellyfinWeb: JellyfinWebPanel
  private var webPanelEntity: Entity? = null
  private var webUiShown = false

  // Transport controls for the film in progress (B button). Shown on demand,
  // hidden again after a few seconds of playback so they never sit over the film.
  private var playerPanelEntity: Entity? = null
  private var controlsHideJob: Job? = null
  private var filmActive = false
  private val nowPlayingTitle = mutableStateOf("")
  private var nowPlayingItemId: java.util.UUID? = null
  // Set once the activity has been stopped (headset asleep, app sent to the background)
  private var wasStopped = false
  private val nowPlayingDetails = mutableStateOf(com.quest.jellyvrin.streaming.FilmDetails())
  private val nowPlayingArtwork = mutableStateOf<List<String>>(emptyList())
  // Where the film was picked up from when the app resumed it by itself, 0 otherwise
  private val nowPlayingResumedFromMs = mutableStateOf(0L)

  /** The videos before and after the one playing, for the player's skip buttons (none for a film). */
  private val nowPlayingNeighbours = mutableStateOf(com.quest.jellyvrin.streaming.Neighbours.NONE)

  // Subtitle of the film in progress, drawn on a strip over the bottom of the screen
  private val subtitleText = mutableStateOf("")
  private val subtitlePicture = mutableStateOf<android.graphics.Bitmap?>(null)
  private var subtitlePanelEntity: Entity? = null

  val screenCurved = mutableStateOf(true)
  // Videos less wide than the screen (16:9 on a scope screen) are enlarged to its full width
  val enlargeNarrowVideo = mutableStateOf(true)
  private var audioEmitterEntity: Entity? = null

  private var skyboxEntity: Entity? = null
  private var floorEntity: Entity? = null
  private var wallEntities: List<Entity> = emptyList()
  private var armrestEntities: List<Entity> = emptyList()
  private var environmentModelEntity: Entity? = null

  // While a Quick Connect code is showing the viewer sees the room around them (front cameras) instead of the cinema, so
  // that the code can be typed on a phone without taking the headset off
  private var passthroughActive = false

  // A new room is shown only once it has loaded and its lights are painted; until then the room being left stays on show
  private var revealPending = false
  private var revealStartedMs = 0L
  private var retiringModels: List<Entity> = emptyList()
  // Same room baked with the house lights down, shown instead while a film plays
  private var movieModelEntity: Entity? = null
  // Flying cars outside the window of rooms that have them: one list of boxes per car
  private var trafficCars: List<TrafficCar> = emptyList()
  private var trafficEntities: List<List<Entity>> = emptyList()

  // Jellyfin + ExoPlayer
  lateinit var exoPlayerSource: ExoPlayerSource
  lateinit var jellyfinClient: JellyfinClient
  private lateinit var playbackReporter: PlaybackReporter

  // Audio: spatial positioning and room acoustics
  private val spatialAudioFeature = SpatialAudioFeature()
  private lateinit var audioSettings: AudioSettings
  private val roomAcousticsController = RoomAcousticsController()
  val spatialAudioEnabled = mutableStateOf(true)
  val roomAcousticsEnabled = mutableStateOf(true)

  // The room's lights (see LightOptions), kept across launches
  private lateinit var lightSettings: LightSettings
  val lightOptions = mutableStateOf(LightOptions())

  // Current video dimensions for aspect-ratio fitting. Updated when ExoPlayer
  // reports a new video size; triggers screen respawn so the panel reshapes.
  private var videoWidth: Int = 0
  private var videoHeight: Int = 0

  // The surface the film is drawn on, read a couple of times a second for the room's glow
  @Volatile private var videoSurface: android.view.Surface? = null
  private val filmWatcher = FilmWatcher({ videoSurface }) { colors -> roomLights.setFilmColors(colors) }

  // Anchor: immutable snapshot of the user's position and facing direction.
  // Captured at startup and on recenter. All placement is relative to this point.
  private var anchor: Anchor? = null

  override fun registerFeatures(): List<SpatialFeature> {
    val features =
        mutableListOf<SpatialFeature>(
            VRFeature(this),
            ComposeFeature(),
            spatialAudioFeature,
        )
    if (BuildConfig.DEBUG) {
      features.add(CastInputForwardFeature(this))
      features.add(HotReloadFeature(this))
      features.add(OVRMetricsFeature(this, OVRMetricsDataModel() { numberOfMeshes() }))
      features.add(DataModelInspectorFeature(spatial, this.componentManager))
    }
    return features
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    exoPlayerSource = ExoPlayerSource(this)
    panelPlacements = PanelPlacementStore(getSharedPreferences("panel_placements", MODE_PRIVATE))
    registerDebugReceiver()
    jellyfinClient = JellyfinClient(this)
    playbackReporter = PlaybackReporter(
        jellyfinClient = jellyfinClient,
        positionProvider = { exoPlayerSource.player.currentPosition },
        scope = activityScope,
        isPausedProvider = { !exoPlayerSource.player.playWhenReady },
    )
    Log.i(TAG, "ExoPlayer, Jellyfin client, and playback reporter initialized")

    // Audio settings
    audioSettings = AudioSettings(getSharedPreferences("audio_settings", MODE_PRIVATE))
    lightSettings = LightSettings(getSharedPreferences("light_settings", MODE_PRIVATE))
    lightOptions.value = lightSettings.options
    applyLightOptions()
    spatialAudioEnabled.value = audioSettings.spatialAudioEnabled
    roomAcousticsEnabled.value = audioSettings.roomAcousticsEnabled
    screenCurved.value =
        getSharedPreferences(DISPLAY_PREFS, MODE_PRIVATE).getBoolean(KEY_SCREEN_CURVED, true)
    restoreTheater()
    enlargeNarrowVideo.value =
        getSharedPreferences(DISPLAY_PREFS, MODE_PRIVATE).getBoolean(KEY_ENLARGE_NARROW, true)

    // Wire spatial audio and room acoustics to ExoPlayer's audio session
    exoPlayerSource.onPlayerReady = { wireSpatialAudio() }

    // The house lights follow the film's play / pause
    activityScope.launch {
      exoPlayerSource.connectionState.collect { state -> onPlayStateChanged(state) }
    }

    // Reshape screen panel when video dimensions change (aspect-ratio masking)
    activityScope.launch {
      exoPlayerSource.mediaInfo.collect { info ->
        val w = info?.width ?: 0
        val h = info?.height ?: 0
        if (w > 0 && h > 0 && (w != videoWidth || h != videoHeight)) {
          videoWidth = w
          videoHeight = h
          Log.i(TAG, "Video size changed to ${w}x${h}, reshaping screen panel")
          respawnScreen()
        }
      }
    }

    jellyfinWeb = JellyfinWebPanel(jellyfinClient) { request -> startPlayback(request) }
    jellyfinWeb.setDim(lightOptions.value.menuBrightness.dim)

    // A film that plays through to the end hands the screen back to the Jellyfin UI.
    // Playback died and could not be restarted: bring the controls up so the way
    // back to the library is in front of the viewer, not a black screen.
    exoPlayerSource.onPlaybackFailed = { showPlayerControls() }
    exoPlayerSource.onSubtitle = { text, picture -> showSubtitle(text, picture) }

    exoPlayerSource.onPlaybackEnded = {
      val positionMs = exoPlayerSource.player.currentPosition
      activityScope.launch { playbackReporter.stopReportingAtPosition(positionMs) }
      returnToMenu()
    }

    // Signing in puts the Jellyfin UI on the screen; signing out brings the connection panel back.
    activityScope.launch {
      jellyfinClient.authState.drop(1).collect { state ->
        if (anchor == null) return@collect
        // The cinema gives way to the real room while a code waits to be entered on a phone
        setPassthrough(state == AuthState.QUICK_CONNECT_PENDING)
        when (state) {
          AuthState.AUTHENTICATED -> {
            exoPlayerSource.disconnect()
            dismissBrowsePanel()
            showWebUi()
          }
          AuthState.DISCONNECTED -> {
            roomLights.clearPoster()
            destroyWebPanel()
            if (screenEntity == null) spawnScreen()
            if (!browsePanelVisible.value) {
              browsePanelVisible.value = true
              spawnBrowsePanel()
            }
          }
          else -> {}
        }
      }
    }

    // The headset went to sleep while a code was waiting and the app started afresh: carry on with that code
    jellyfinClient.resumePendingQuickConnect()
  }

  override fun onPause() {
    // The headset was taken off or a system menu opened: save the position, but keep
    // the session so reporting picks up again in onResume. NonCancellable lets the
    // network call finish even if onDestroy cancels the scope.
    activityScope.launch {
      withContext(NonCancellable) { playbackReporter.pauseReporting() }
    }
    super.onPause()
  }

  override fun onStop() {
    wasStopped = true
    // Asleep or in the background: nobody is watching. Hold the film and remember
    // where it was, so that the restart in onStart can pick it up again.
    val itemId = nowPlayingItemId
    if (filmActive && itemId != null) {
      exoPlayerSource.pause()
      getSharedPreferences(RESUME_PREFS, MODE_PRIVATE).edit()
          .putString("itemId", itemId.toString())
          .putLong("positionMs", exoPlayerSource.positionMs)
          .putLong("savedAt", System.currentTimeMillis())
          .apply()
    }
    super.onStop()
  }

  override fun onStart() {
    super.onStart()
    // Spatial SDK 0.11.1 does not survive being stopped: its OpenXR session stays in
    // STOPPING for ever and the headset shows black until the app is closed. Coming
    // back from a stop therefore starts the app afresh; a film in progress is resumed.
    if (wasStopped) restartApp()
  }

  private fun restartApp() {
    Log.w(TAG, "Back from a stop: restarting the app, the VR session cannot be revived")
    val intent = packageManager.getLaunchIntentForPackage(packageName)
    if (intent == null) {
      Log.e(TAG, "No launch intent: cannot restart")
      return
    }
    intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
    startActivity(intent)
    finishAffinity()
    // The start request is already with the system; this process must not linger
    android.os.Process.killProcess(android.os.Process.myPid())
  }

  private fun clearPendingResume() {
    getSharedPreferences(RESUME_PREFS, MODE_PRIVATE).edit().clear().apply()
  }

  /** After a restart: put the interrupted film back on screen, paused where it was. */
  private fun resumePendingFilm() {
    val prefs = getSharedPreferences(RESUME_PREFS, MODE_PRIVATE)
    val rawId = prefs.getString("itemId", null) ?: return
    val positionMs = prefs.getLong("positionMs", 0L)
    val age = System.currentTimeMillis() - prefs.getLong("savedAt", 0L)
    clearPendingResume()
    if (age < 0 || age > RESUME_MAX_AGE_MS) return
    val itemId = try { java.util.UUID.fromString(rawId) } catch (e: IllegalArgumentException) { return }
    activityScope.launch {
      val target = jellyfinClient.resolvePlayback(itemId, null) ?: return@launch
      if (!target.isVideo) return@launch
      Log.i(TAG, "Resuming the film interrupted by the restart at ${positionMs}ms")
      startPlayback(
          WebPlayRequest(target.item, positionMs, target.audioOrdinal, details = target.details,
              externalSubtitles = target.externalSubtitles),
          startPaused = true,
      )
    }
  }

  override fun onResume() {
    super.onResume()
    if (filmActive) activityScope.launch { playbackReporter.resumeReporting() }
  }

  private var debugReceiver: android.content.BroadcastReceiver? = null

  // Where the user has left the menu and the player bar by grabbing them
  private lateinit var panelPlacements: PanelPlacementStore
  private val browseWatcher = PanelMoveWatcher()
  private val playerWatcher = PanelMoveWatcher()

  /**
   * Debug builds only: lets a developer at the PC poke the web UI over adb, e.g.
   *   adb shell am broadcast -a com.quest.jellyvrin.DEBUG -p com.quest.jellyvrin --es cmd js --es js "document.title"
   * Commands: js (run a script, result in logcat), jsfile (run files/debug.js), tap (touch an element by CSS selector).
   */
  private fun registerDebugReceiver() {
    if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0) return
    val receiver = object : android.content.BroadcastReceiver() {
      override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
        when (intent.getStringExtra("cmd")) {
          "js" -> jellyfinWeb.evaluate(intent.getStringExtra("js") ?: return) { Log.i(TAG, "DEBUG js -> $it") }
          "menu" -> { browsePanelVisible.value = !browsePanelVisible.value; if (browsePanelVisible.value) spawnBrowsePanel() else dismissBrowsePanel() }
          "jsfile" -> {
            val file = java.io.File(getExternalFilesDir(null), "debug.js")
            if (!file.exists()) { Log.w(TAG, "DEBUG jsfile: ${file.path} not found"); return }
            jellyfinWeb.evaluate(file.readText()) { Log.i(TAG, "DEBUG jsfile -> $it") }
          }
          "tap" -> {
            val selector = intent.getStringExtra("sel") ?: return
            val find = "(function(){var e=document.querySelector(" + org.json.JSONObject.quote(selector) + ");" +
                "if(!e)return null;e.scrollIntoView({block:'center'});var r=e.getBoundingClientRect();" +
                "return [(r.left+r.width/2)*devicePixelRatio,(r.top+r.height/2)*devicePixelRatio];})()"
            jellyfinWeb.evaluate(find) { result ->
              val point = try { org.json.JSONArray(result) } catch (e: Exception) { null }
              if (point == null) {
                Log.w(TAG, "DEBUG tap: '$selector' not found ($result)")
              } else {
                Log.i(TAG, "DEBUG tap: '$selector' at $result")
                jellyfinWeb.tapAt(point.getDouble(0).toFloat(), point.getDouble(1).toFloat())
              }
            }
          }
          "subtitle" -> {
            // A line on the subtitle strip, to see whether it shows at all (pause the film first)
            val text = intent.getStringExtra("text") ?: "TEST SOUS-TITRE"
            Log.i(TAG, "DEBUG subtitle: '$text' filmActive=$filmActive")
            showSubtitle(text, null)
          }
          else -> Log.w(TAG, "DEBUG: unknown cmd")
        }
      }
    }
    registerReceiver(receiver, android.content.IntentFilter("com.quest.jellyvrin.DEBUG"), RECEIVER_EXPORTED)
    debugReceiver = receiver
    Log.i(TAG, "Debug receiver ready (com.quest.jellyvrin.DEBUG)")
  }

  override fun onDestroy() {
    filmWatcher.stop()
    debugReceiver?.let { unregisterReceiver(it) }
    jellyfinWeb.destroy()
    roomAcousticsController.disable()
    activityScope.cancel()
    exoPlayerSource.disconnect()
    exoPlayerSource.release()
    super.onDestroy()
  }

  override fun onSceneReady() {
    super.onSceneReady()
    Log.i(TAG, "onSceneReady called")

    scene.setReferenceSpace(ReferenceSpace.LOCAL_FLOOR)

    scene.setLightingEnvironment(
        ambientColor = Vector3(8.0f),
        sunColor = Vector3(0.0f, 0.0f, 0.0f),
        sunDirection = -Vector3(1.0f, 3.0f, -2.0f),
        environmentIntensity = 0.0f,
    )

    scene.setViewOrigin(0.0f, theaterState.value.riserHeightM, 0.0f)

    // Try to capture the anchor now; if head tracking isn't ready yet,
    // the AnchorCaptureSystem will keep trying each frame until it succeeds.
    if (!captureAnchor()) {
      systemManager.registerSystem(AnchorCaptureSystem(this))
    } else {
      startExperience()
    }

    systemManager.registerSystem(FlyingTrafficSystem {
      updateTraffic()
      updateRoomLights()
      trackPanelMoves()
    })
    systemManager.registerSystem(
        ControllerInputSystem(
            onBrowseToggle = {
              Log.i(TAG, "onBrowseToggle: visible=${browsePanelVisible.value}")
              if (!browsePanelVisible.value) {
                browsePanelVisible.value = true
                spawnBrowsePanel()
              } else {
                dismissBrowsePanel()
              }
            },
            // A: play / pause (and bring the controls up so the state is visible)
            onPlayPauseToggle = {
              if (filmActive) {
                togglePlayPause()
                showPlayerControls()
              }
            },
            // B: show / hide the transport controls. Stopping is a button on them,
            // so a stray press never throws the viewer out of the film.
            onControlsToggle = {
              if (filmActive) {
                if (playerPanelEntity == null) showPlayerControls() else hidePlayerControls()
              } else if (webUiShown) {
                // Nothing playing: B is the browser's Back button
                jellyfinWeb.goBack()
              }
            },
            // Right thumbstick up / down: one row closer to / further from the screen
            onMoveCloser = { moveRows(1) },
            onMoveBack = { moveRows(-1) },
        )
    )
  }

  fun captureAnchor(): Boolean {
    anchor = Anchor.capture() ?: return false
    return true
  }

  fun spawnScreenFromSystem() {
    startExperience()
  }

  /** First scene setup once the anchor is known. */
  private fun startExperience() {
    spawnEnvironment()
    if (jellyfinClient.authState.value == AuthState.AUTHENTICATED) {
      showWebUi()
      resumePendingFilm()
    } else {
      // Not signed in yet: the connection panel is at hand.
      spawnScreen()
      browsePanelVisible.value = true
      spawnBrowsePanel()
    }
    // A code that was waiting when the app was started afresh (the headset slept) shows in the real room again
    if (jellyfinClient.authState.value == AuthState.QUICK_CONNECT_PENDING) {
      setPassthrough(true)
      applyPassthroughVisibility()
    }
  }

  /**
   * Put the Jellyfin web UI on the cinema screen. The video panel is a compositor
   * layer that does not depth-test against other panels, so it is removed while
   * the web UI is up and respawned when playback starts.
   */
  private fun showWebUi() {
    val a = anchor ?: return
    if (jellyfinClient.authState.value != AuthState.AUTHENTICATED) return
    screenEntity?.destroy()
    screenEntity = null
    val pose = videoPanelPose(a)
    val existing = webPanelEntity
    if (existing == null) {
      webPanelEntity = Entity.createPanelEntity(R.id.web_panel, Transform(pose))
    } else {
      existing.setComponent(Transform(pose))
      existing.setComponent(Visible(true))
      jellyfinWeb.onShown()
    }
    webUiShown = true
    Log.i(TAG, "Jellyfin web UI shown on screen")
  }

  /** Hide the web UI (kept alive so the page state survives playback). */
  private fun hideWebUi() {
    val entity = webPanelEntity ?: return
    entity.setComponent(Visible(false))
    // Also park it out of reach so the hidden panel cannot catch the pointer.
    val a = anchor
    if (a != null) {
      val pose = currentScreenPose(a)
      entity.setComponent(Transform(Pose(Vector3(pose.t.x, -200f, pose.t.z), pose.q)))
    }
    jellyfinWeb.onHidden()
    webUiShown = false
  }

  private fun destroyWebPanel() {
    webPanelEntity?.destroy()
    webPanelEntity = null
    webUiShown = false
    jellyfinWeb.destroy()
  }

  /** Nothing is playing any more: back to the Jellyfin UI, or the connection panel if signed out. */
  private fun returnToMenu() {
    filmActive = false
    filmWatcher.stop()
    roomLights.setFilmColors(null)
    roomLights.clearPoster()
    showServerLogo()
    nowPlayingItemId = null
    clearPendingResume()
    setHouseLights(on = true)
    hidePlayerControls()
    destroySubtitlePanel()
    if (jellyfinClient.authState.value == AuthState.AUTHENTICATED) {
      showWebUi()
    } else if (!browsePanelVisible.value) {
      browsePanelVisible.value = true
      spawnBrowsePanel()
    }
  }

  /** The user pressed Play in the Jellyfin web UI: run the film in the native player. */
  private fun startPlayback(request: WebPlayRequest, startPaused: Boolean = false) {
    nowPlayingItemId = request.item.id
    exoPlayerSource.clearDiagnostic()
    activityScope.launch {
      playbackReporter.stopReporting()
      hideWebUi()
      if (screenEntity == null) spawnScreen()
      val url = jellyfinClient.getStreamUrl(request.item.id)
      Log.i(TAG, "Playing '${request.item.name}' from ${request.startPositionMs}ms")
      // Reset spatial audio so it re-wires with the film's audio session
      lastWiredAudioSessionId = 0
      roomAcousticsController.disable()
      exoPlayerSource.connect(
          url,
          request.startPositionMs,
          startPaused = startPaused,
          audioOrdinal = request.audioOrdinal,
          subtitleOrdinal = request.subtitleOrdinal,
          externalSubtitles = request.externalSubtitles,
      )
      playbackReporter.startReporting(request.item.id)
      dismissBrowsePanel()
      nowPlayingTitle.value = request.item.name
      nowPlayingDetails.value = request.details
      nowPlayingArtwork.value = jellyfinClient.getArtworkUrls(request.item.id)
      nowPlayingResumedFromMs.value = if (request.resumedAutomatically) request.startPositionMs else 0L
      nowPlayingNeighbours.value = com.quest.jellyvrin.streaming.Neighbours.NONE
      activityScope.launch {
        val neighbours = jellyfinClient.neighboursOf(request.item.id)
        if (nowPlayingItemId == request.item.id) nowPlayingNeighbours.value = neighbours
      }
      filmActive = true
      setHouseLights(on = false)
      if (currentExperience()?.glow != null) filmWatcher.start()
      roomLights.clearPoster()   // the server's logo makes way for the film's poster
      showFilmPoster(request.item.id)
      showPlayerControls()
    }
  }


  /** Play another video of the series (the one before or after this one) from its start, in place of the one playing. */
  private fun playNeighbour(id: java.util.UUID?) {
    if (id == null) return
    activityScope.launch {
      val target = jellyfinClient.resolvePlayback(id, null) ?: return@launch
      if (!target.isVideo) return@launch
      Log.i(TAG, "Skipping to '${target.item.name}'")
      startPlayback(
          WebPlayRequest(target.item, 0L, target.audioOrdinal, target.subtitleOrdinal,
              target.externalSubtitles, target.details),
      )
    }
  }

  /**
   * The film's poster on the side screens of a room that has them, once it has been fetched: it shows as the film
   * starts, at the dim level; it comes up to full brightness while the film is paused (see [PosterLevels]).
   */
  private fun showFilmPoster(itemId: java.util.UUID) {
    val panels = currentExperience()?.glow?.panels ?: return
    activityScope.launch {
      val url = jellyfinClient.getPosterUrl(itemId, POSTER_MAX_WIDTH) ?: return@launch
      val poster = com.quest.jellyvrin.streaming.PosterLoader.load(url) ?: return@launch
      val (plus, minus) = withContext(Dispatchers.Default) {
        val pixels = IntArray(poster.width * poster.height)
        poster.getPixels(pixels, 0, poster.width, 0, 0, poster.width, poster.height)
        PanelWall.posterPixels(pixels, poster.width, poster.height, panels, PanelWall.FLIP_PLUS_WALL) to
            PanelWall.posterPixels(pixels, poster.width, poster.height, panels, PanelWall.FLIP_MINUS_WALL)
      }
      // The film may have ended while the poster was on its way
      if (filmActive && nowPlayingItemId == itemId) {
        Log.i(TAG, "Poster ${poster.width}x${poster.height} on the side screens")
        roomLights.showPoster(plus, minus, panels)
      }
    }
  }

  /** The connected server's logo as the pixels of the side screens' two walls, and the server it belongs to. */
  private class ServerLogo(val server: String, val plus: IntArray, val minus: IntArray)

  private var serverLogo: ServerLogo? = null

  /**
   * What the side screens show now: the film's poster during a film, otherwise the logo of the server the user is
   * signed in to. Called when the room is built, since the screens only exist in some rooms.
   */
  private fun refreshWindowPictures() {
    val id = nowPlayingItemId
    if (filmActive && id != null) showFilmPoster(id) else showServerLogo()
  }

  /**
   * The logo of the connected server on the side screens of a room that has them, while no film plays: the icon of the
   * server's web page (an administrator's own branding, or the Jellyfin logo), laid on a dark ground and shown at full
   * brightness. Fetched once for each server.
   */
  private fun showServerLogo() {
    val panels = currentExperience()?.glow?.panels ?: return
    if (filmActive) return
    val server = jellyfinClient.serverUrl.value ?: return
    serverLogo?.takeIf { it.server == server }?.let {
      roomLights.posterBright = true
      roomLights.showPoster(it.plus, it.minus, panels)
      return
    }
    activityScope.launch {
      var bitmap: android.graphics.Bitmap? = null
      for (url in com.quest.jellyvrin.streaming.serverLogoUrls(server)) {
        bitmap = com.quest.jellyvrin.streaming.PosterLoader.load(url)
        if (bitmap != null) break
      }
      val logo = bitmap ?: run { Log.i(TAG, "No logo found on the server"); return@launch }
      val (plus, minus) = withContext(Dispatchers.Default) {
        val pixels = IntArray(logo.width * logo.height)
        logo.getPixels(pixels, 0, logo.width, 0, 0, logo.width, logo.height)
        val flat = PanelWall.flattened(pixels, SERVER_LOGO_GROUND)
        PanelWall.posterPixels(flat, logo.width, logo.height, panels, PanelWall.FLIP_PLUS_WALL) to
            PanelWall.posterPixels(flat, logo.width, logo.height, panels, PanelWall.FLIP_MINUS_WALL)
      }
      serverLogo = ServerLogo(server, plus, minus)
      // A film may have started, or the user signed out, while the logo was on its way
      if (!filmActive && jellyfinClient.serverUrl.value == server) {
        Log.i(TAG, "Server logo ${logo.width}x${logo.height} on the side screens")
        roomLights.posterBright = true
        roomLights.showPoster(plus, minus, panels)
      }
    }
  }

  // --- Subtitles ---

  /** Where the subtitle strip goes: over the bottom of the picture, just in front of it. */
  private fun subtitlePose(a: Anchor): Pose {
    val screen = theaterState.value.screen
    // Curved: same axis as the screen, the strip's smaller radius brings it forward
    val base = filmPanelPose(a)
    val t = if (screenCurved.value) base.t else base.t - a.forward * SubtitleLayout.GAP_M
    return Pose(Vector3(t.x, SubtitleLayout.centreY(screen.screenCenterY, screen.heightM), t.z), base.q)
  }

  /** Draw (or clear) the current subtitle. The strip only exists while there is one to show. */
  private fun showSubtitle(text: String, picture: android.graphics.Bitmap?) {
    subtitleText.value = text
    subtitlePicture.value = picture
    val show = filmActive && (text.isNotEmpty() || picture != null)
    val a = anchor
    if (show && subtitlePanelEntity == null && a != null) {
      subtitlePanelEntity = Entity.createPanelEntity(R.id.subtitle_panel, Transform(subtitlePose(a)))
    }
    subtitlePanelEntity?.setComponent(Visible(show))
  }

  private fun destroySubtitlePanel() {
    subtitlePanelEntity?.destroy()
    subtitlePanelEntity = null
  }

  /** Stop the film for good, save the position, and go back to the Jellyfin UI. */
  private fun stopPlayback() {
    // Capture position before stopping the player (stop resets position to 0)
    val positionMs = exoPlayerSource.player.currentPosition
    exoPlayerSource.stop()
    lastWiredAudioSessionId = 0
    roomAcousticsController.disable()
    activityScope.launch { playbackReporter.stopReportingAtPosition(positionMs) }
    returnToMenu()
  }

  private fun togglePlayPause() {
    exoPlayerSource.togglePlayPause()
    activityScope.launch { playbackReporter.reportCurrentPosition() }
  }

  /** Show the transport controls; they hide themselves once the film has run a few seconds. */
  private fun showPlayerControls() {
    val a = anchor ?: return
    if (!filmActive) return
    if (playerPanelEntity == null) {
      val pose = panelPlacements.get("player")?.poseFor(a, theaterState.value.riserHeightM)
          ?: ViewerLayout.playerControlsPose(a, theaterState.value.riserHeightM)
      playerWatcher.reset(pose)
      playerPanelEntity =
          Entity.createPanelEntity(
              R.id.player_panel,
              Transform(pose),
              Grabbable(type = GrabbableType.PIVOT_Y),
          )
    }
    keepPlayerControls()
  }

  /** A panel about to go away keeps the place the user just gave it, even if it had not settled yet. */
  private fun rememberMovedPanels() {
    val a = anchor ?: return
    val riser = theaterState.value.riserHeightM
    browsePanelEntity?.let { entity ->
      browseWatcher.flush(entity.getComponent<Transform>().transform)?.let {
        panelPlacements.set("browse", PanelPlacement.of(a, riser, it))
      }
    }
    playerPanelEntity?.let { entity ->
      playerWatcher.flush(entity.getComponent<Transform>().transform)?.let {
        panelPlacements.set("player", PanelPlacement.of(a, riser, it))
      }
    }
  }

  /** Every frame: when the user has grabbed a panel and let go, remember where it now is. */
  private fun trackPanelMoves() {
    val a = anchor ?: return
    val riser = theaterState.value.riserHeightM
    browsePanelEntity?.let { entity ->
      val moved = browseWatcher.update(entity.getComponent<Transform>().transform)
      if (moved != null) {
        panelPlacements.set("browse", PanelPlacement.of(a, riser, moved))
        Log.i(TAG, "Menu moved: remembered its new place")
      }
    }
    playerPanelEntity?.let { entity ->
      // Holding the bar must not let it hide itself
      if (entity.getComponent<Grabbable>().isGrabbed) keepPlayerControls()
      val moved = playerWatcher.update(entity.getComponent<Transform>().transform)
      if (moved != null) {
        panelPlacements.set("player", PanelPlacement.of(a, riser, moved))
        Log.i(TAG, "Player bar moved: remembered its new place")
      }
    }
  }

  /**
   * Moves a panel the user is dragging by its handle. The pointer reports how far it has
   * strayed from the point it took hold of ([dxFraction], [dyFraction] of the panel's width);
   * moving the panel by that much (a bit less, so that it settles instead of overshooting)
   * brings the grabbed point back under the pointer. The panel then turns to face you,
   * keeping its tilt.
   */
  private fun dragPanel(entity: Entity?, widthM: Float, tiltDeg: Float, dxFraction: Float, dyFraction: Float) {
    val panel = entity ?: return
    val a = anchor ?: return
    val pose = panel.getComponent<Transform>().transform
    val right = pose.q * Vector3(1f, 0f, 0f)
    val up = pose.q * Vector3(0f, 1f, 0f)
    val reach = widthM * PANEL_DRAG_GAIN
    val dragged = pose.t + right * (dxFraction * reach) + up * (-dyFraction * reach)
    // Never let it leave the area around the viewer where it can be reached again
    val riser = theaterState.value.riserHeightM
    val p = PanelPlacement.of(a, riser, Pose(dragged, pose.q)).clamped().poseFor(a, riser).t
    val yaw = Math.toDegrees(Math.atan2((p.x - a.position.x).toDouble(), (p.z - a.position.z).toDouble())).toFloat()
    panel.setComponent(Transform(Pose(p, Quaternion(tiltDeg, yaw, 0f))))
  }

  /** Put the menu and the player bar back where the app places them. */
  private fun resetPanelPlacements() {
    panelPlacements.clear("browse")
    panelPlacements.clear("player")
    // Drop the panels first: one removed now must not hand back the place it was just taken from
    browsePanelEntity?.destroy()
    browsePanelEntity = null
    if (browsePanelVisible.value) spawnBrowsePanel()
    if (playerPanelEntity != null) {
      playerPanelEntity?.destroy()
      playerPanelEntity = null
      showPlayerControls()
    }
    Log.i(TAG, "Menu positions reset")
  }

  /** Restart the auto-hide countdown (called on every interaction with the controls). */
  private fun keepPlayerControls() {
    controlsHideJob?.cancel()
    controlsHideJob =
        activityScope.launch {
          // Never hide while paused or loading: wait for a full quiet period of playback.
          do {
            delay(CONTROLS_AUTO_HIDE_MS)
          } while (!exoPlayerSource.player.isPlaying)
          hidePlayerControls()
        }
  }

  private fun hidePlayerControls() {
    rememberMovedPanels()
    controlsHideJob?.cancel()
    controlsHideJob = null
    playerPanelEntity?.destroy()
    playerPanelEntity = null
  }



  // --- Flying traffic outside the window ---

  private fun spawnTraffic() {
    destroyTraffic()
    trafficCars = FlyingTraffic.cars()
    trafficEntities = trafficCars.map { car ->
      val nose = FlyingTraffic.noseSign(car)
      val ship = Entity.create(listOf(
          Mesh(
              mesh = FlyingTraffic.MODELS[car.kind].toUri(),
              hittable = MeshCollision.NoCollision,
              defaultShaderOverride = SceneMaterial.UNLIT_SHADER,
          ),
          Scale(Vector3(car.lengthM, car.lengthM, car.lengthM)),
          Transform(Pose(Vector3(0f, -500f, 0f))),
      ))
      // The light streak behind it is a plain box; the vehicle itself is a baked model
      val streak = FlyingTraffic.parts(car, nose).map { p ->
        Entity.create(listOf(
            Box(Vector3(p.minX, p.minY, p.minZ), Vector3(p.maxX, p.maxY, p.maxZ)),
            Mesh("mesh://box".toUri(), hittable = MeshCollision.NoCollision),
            Material().apply {
              baseColor = Color4(p.r, p.g, p.b, 1f)
              unlit = true
            },
            Transform(Pose(Vector3(0f, -500f, 0f))),
        ))
      }
      listOf(ship) + streak
    }
    Log.i(TAG, "Flying traffic: ${trafficCars.size} vehicles")
  }

  private fun destroyTraffic() {
    trafficEntities.forEach { parts -> parts.forEach { it.destroy() } }
    trafficEntities = emptyList()
    trafficCars = emptyList()
  }


  /** Whether the room is lit as it is between films; false while the dimmed version shows. */
  private var houseLightsOn = true

  /** The user's light options, handed to the lights; also settles the house lights on a pause. */
  private fun applyLightOptions() {
    val options = lightOptions.value
    // The menus, the player and the web page are darkened together
    MenuDim.alpha = options.menuBrightness.dim
    if (::jellyfinWeb.isInitialized) jellyfinWeb.setDim(options.menuBrightness.dim)
    roomLights.haloGain = options.haloGain
    roomLights.waveGain = options.waveGain
    roomLights.flashGain = options.flashGain
    roomLights.waveSpeed = options.waveSpeed.factor
    filmWatcher.intervalMs = options.colourRefresh.intervalMs
    roomLights.easePerSecond = options.colourRefresh.perSecond.toFloat()
    roomLights.reactToSound = options.reactToSound
    // Turned off while paused: bring the room back to its film lighting; turned on: re-evaluate
    if (!options.pauseLights && filmActive) setHouseLights(on = false)
    else onPlayStateChanged(exoPlayerSource.connectionState.value)
  }

  private var pauseLightsJob: Job? = null

  /** The house lights come back a moment after the film is paused, and go down again when it plays. */
  private fun onPlayStateChanged(state: com.quest.jellyvrin.streaming.ConnectionState) {
    // The posters on the side screens come up while the film is paused, and are dim while it plays
    if (filmActive) when (state) {
      com.quest.jellyvrin.streaming.ConnectionState.PAUSED -> roomLights.posterBright = true
      com.quest.jellyvrin.streaming.ConnectionState.PLAYING -> roomLights.posterBright = false
      else -> {}
    }
    pauseLightsJob?.cancel()
    if (!filmActive || !lightOptions.value.pauseLights) return
    when (state) {
      com.quest.jellyvrin.streaming.ConnectionState.PAUSED ->
        pauseLightsJob = activityScope.launch {
          delay(PAUSE_LIGHTS_DELAY_MS)
          if (filmActive) setHouseLights(on = true)
        }
      com.quest.jellyvrin.streaming.ConnectionState.PLAYING -> setHouseLights(on = false)
      else -> {}
    }
  }

  // What the room's lights cost each frame, logged every ten seconds in debug builds
  private var lightsCostNs = 0L
  private var lightsCostMaxNs = 0L
  private var lightsCostFrames = 0
  private var lightsCostSince = 0L
  private var lightsBassMax = 0f

  private fun logLightsCost(ns: Long) {
    lightsCostNs += ns
    if (ns > lightsCostMaxNs) lightsCostMaxNs = ns
    lightsCostFrames++
    val now = android.os.SystemClock.elapsedRealtime()
    if (lightsCostSince == 0L) lightsCostSince = now
    if (now - lightsCostSince >= 10_000L && lightsCostFrames > 0) {
      Log.i(TAG, "Room lights: ${"%.2f".format(lightsCostNs / 1e6 / lightsCostFrames)} ms per frame on average, " +
          "${"%.2f".format(lightsCostMaxNs / 1e6)} ms at worst, $lightsCostFrames frames in ${(now - lightsCostSince) / 1000} s; " +
          "bass peaked at ${"%.2f".format(lightsBassMax)}, sound queued ${exoPlayerSource.bassMeter.lastAheadMs} ms ahead; repaints: ${roomLights.costReport()}")
      lightsCostNs = 0; lightsCostMaxNs = 0; lightsCostFrames = 0; lightsCostSince = now; lightsBassMax = 0f
    }
  }

  /** The animated lights (neon, blades, indicators) of the room being shown. */
  private val roomLights = RoomLights {
    try {
      systemManager.findSystem<com.meta.spatial.toolkit.SceneObjectSystem>()
    } catch (e: Exception) {
      null
    }
  }

  /** Every frame: let the room's lights play. Only the version of the room that is showing. */
  private fun updateRoomLights() {
    val started = System.nanoTime()
    // The lights of whichever version of the room is showing: the dimmed one unless the house lights are up
    val shown = if (!houseLightsOn && movieModelEntity != null) movieModelEntity else environmentModelEntity
    val seconds = (android.os.SystemClock.elapsedRealtime() % 3_600_000L) / 1000f
    val spec = currentExperience()?.glow ?: ScreenGlow.NIGHT_CITY
    if (revealPending) {
      prepareReveal(seconds, spec)
      return
    }
    // The bass of what is being heard now: the meter sees the sound a few hundred milliseconds before it is played
    val bass = if (filmActive) exoPlayerSource.bassMeter.levelAt(exoPlayerSource.positionMs + SOUND_LIGHT_LEAD_MS) else 0f
    if (filmActive) {
      roomLights.setBassLevel(bass)
      roomLights.setBassPan(exoPlayerSource.bassMeter.pan)
    }
    roomLights.update(shown, seconds, spec) { filmPicture(spec) }
    if (BuildConfig.DEBUG) {
      lightsBassMax = maxOf(lightsBassMax, bass)
      logLightsCost(System.nanoTime() - started)
    }
  }

  /** Where the film's picture is on the wall, so the glow starts from its real edge. */
  private fun filmPicture(spec: ScreenGlow.Spec): ScreenGlow.Picture {
    val a = anchor ?: return spec.nominal
    if (videoWidth <= 0 || videoHeight <= 0) return spec.nominal
    val (w, h) = pictureSize()
    // A curved screen is a cylinder: its half-width, seen from the front, is the chord of the arc
    val halfW = if (screenCurved.value) {
      val r = screenCurveRadius()
      r * Math.sin((w / 2f / r).toDouble()).toFloat()
    } else w / 2f
    return ScreenGlow.Picture(halfW, h / 2f, filmPanelPose(a).t.y)
  }

  /** Every frame: move each vehicle to where it is now along its lane. */
  private fun updateTraffic() {
    if (trafficCars.isEmpty()) return
    val a = anchor ?: return
    val origin = TheaterLayout.glbEnvironmentPose(a, theaterState.value.screen, glbLateralOffset()).t
    val seconds = (android.os.SystemClock.elapsedRealtime() % 3_600_000L) / 1000f
    val yaw = Math.toDegrees(Math.atan2(a.forward.x.toDouble(), a.forward.z.toDouble())).toFloat()
    trafficCars.forEachIndexed { i, car ->
      val along = FlyingTraffic.alongAt(car, seconds)
      // The glass is on the viewer's left: models are loaded with their x axis reversed,
      // so the room's +x (toward the window) is the anchor's left.
      val p = origin + a.left * car.outM - a.forward * along
      val at = Vector3(p.x, car.heightM, p.z)
      val parts = trafficEntities[i]
      // The model's nose is +z: turn it around for vehicles driving away from the screen
      val turn = if (FlyingTraffic.noseSign(car) < 0f) 180f else 0f
      parts[0].setComponent(Transform(Pose(at, Quaternion(0f, yaw + turn, 0f))))
      val streakTransform = Transform(Pose(at, a.rotation))
      for (k in 1 until parts.size) parts[k].setComponent(streakTransform)
    }
  }


  /** Show the real room (front cameras) in place of the cinema, or the cinema again. */
  private fun setPassthrough(on: Boolean) {
    if (passthroughActive == on) return
    passthroughActive = on
    scene.enablePassthrough(on)
    applyPassthroughVisibility()
    Log.i(TAG, "Passthrough ${if (on) "on" else "off"}")
  }

  /** Hide everything of the cinema while the front cameras are on, and bring it back after. */
  private fun applyPassthroughVisibility() {
    val show = !passthroughActive
    skyboxEntity?.setComponent(Visible(show))
    floorEntity?.setComponent(Visible(show))
    wallEntities.forEach { it.setComponent(Visible(show)) }
    armrestEntities.forEach { it.setComponent(Visible(show)) }
    trafficEntities.forEach { parts -> parts.forEach { it.setComponent(Visible(show)) } }
    screenEntity?.setComponent(Visible(show))
    // The models of a room that is still loading are shown by prepareReveal, once it has finished
    if (!revealPending) {
      environmentModelEntity?.setComponent(Visible(show && (movieModelEntity == null || houseLightsOn)))
      movieModelEntity?.setComponent(Visible(show && !houseLightsOn))
    }
  }

  /** Destroy the models of the room that was left: the new one is ready to be shown, or does not need them. */
  private fun finishRetiring() {
    retiringModels.forEach {
      roomLights.forget(it)
      it.destroy()
    }
    retiringModels = emptyList()
  }

  /**
   * While a new room loads: ask each of its models to get its lights found and painted black as soon as it has loaded, and
   * show the room only then, replacing the old one in one step. Shown earlier it would be a white room, its lights being
   * white until they are painted.
   */
  private fun prepareReveal(seconds: Float, spec: ScreenGlow.Spec) {
    val dark = roomLights.prime(movieModelEntity, seconds, spec)
    val lit = roomLights.prime(environmentModelEntity, seconds, spec)
    val waited = android.os.SystemClock.elapsedRealtime() - revealStartedMs
    if (!(dark && lit) && waited < REVEAL_TIMEOUT_MS) return
    finishRetiring()
    environmentModelEntity?.setComponent(Visible(!passthroughActive && (movieModelEntity == null || houseLightsOn)))
    movieModelEntity?.setComponent(Visible(!passthroughActive && !houseLightsOn))
    revealPending = false
    Log.i(TAG, "Room shown ${waited} ms after it was asked for" + if (dark && lit) "" else " (not all of it was ready)")
  }
  /** House lights: swap the lit room for its dimmed twin while a film plays. */
  private fun setHouseLights(on: Boolean) {
    val movie = movieModelEntity ?: return // this room has no dimmed version
    houseLightsOn = on
    roomLights.houseLightsUp = on
    // Which version shows is settled when the room is shown
    if (revealPending) return
    environmentModelEntity?.setComponent(Visible(on && !passthroughActive))
    movie.setComponent(Visible(!on && !passthroughActive))
  }

  // --- Seat changes within the current theater ---

  /** Right thumbstick: step one row toward (+1) or away from (-1) the screen. */
  private fun moveRows(towardScreen: Int) {
    val experience = currentExperience() ?: return
    val seat = stepRow(experience.rowPositions(), theaterState.value.screen.distanceM, towardScreen)
        ?: return
    Log.i(TAG, "Row change: ${seat.label} at ${seat.distanceM}m, riser ${seat.riserHeightM}m")
    changeSeat(seat)
  }

  /**
   * Sit somewhere else in the same theater. Nothing is rebuilt: the room and the
   * screen slide to their new place relative to the viewer, so a film keeps playing.
   */
  private fun changeSeat(seat: SeatPosition) {
    val state = theaterState.value
    theaterState.value = state.copy(
        screen = state.screen.copy(distanceM = seat.distanceM),
        riserHeightM = seat.riserHeightM + VIEWER_LIFT_M,
    )
    scene.setViewOrigin(0.0f, theaterState.value.riserHeightM, 0.0f)
    moveTheaterToAnchor()
    rememberTheater()
  }

  // --- Curved screen ---

  /** Cylinder radius for the current theater's screen. */
  private fun screenCurveRadius(): Float = theaterState.value.screen.widthM * SCREEN_CURVE_RADIUS_RATIO

  /**
   * Pose of the video panel entity. A flat panel sits at the screen position. A
   * cylinder panel is anchored at the cylinder's axis, so it is pulled back toward
   * the viewer by the radius to leave the middle of its surface at the screen position.
   */
  private fun videoPanelPose(a: Anchor): Pose {
    val pose = currentScreenPose(a)
    if (!screenCurved.value) return pose
    val centre = pose.t - a.forward * screenCurveRadius()
    return Pose(Vector3(centre.x, pose.t.y, centre.z), pose.q)
  }

  /** Width and height of the film's picture in metres, for the current screen. */
  private fun pictureSize(): Pair<Float, Float> {
    val screen = theaterState.value.screen
    return if (enlargeNarrowVideo.value) {
      enlargeVideoToScreen(screen.widthM, screen.heightM, videoWidth, videoHeight)
    } else {
      fitVideoToScreen(screen.widthM, screen.heightM, videoWidth, videoHeight)
    }
  }

  /**
   * Pose of the film's picture. Same as [videoPanelPose] while the picture fits the
   * screen. A picture enlarged beyond the screen's height keeps its bottom edge on the
   * screen's (so the seats in front never hide it), grows upward, and steps forward
   * so that the drapes above the frame do not cut into it.
   */
  private fun filmPanelPose(a: Anchor): Pose {
    val base = videoPanelPose(a)
    val screen = theaterState.value.screen
    val (_, h) = pictureSize()
    if (h <= screen.heightM + 0.001f) return base
    val t = base.t - a.forward * ENLARGED_FORWARD_M
    return Pose(Vector3(t.x, screen.screenCenterY + (h - screen.heightM) / 2f, t.z), base.q)
  }

  private fun setEnlargeNarrowVideo(enabled: Boolean) {
    if (enlargeNarrowVideo.value == enabled) return
    enlargeNarrowVideo.value = enabled
    getSharedPreferences(DISPLAY_PREFS, MODE_PRIVATE).edit().putBoolean(KEY_ENLARGE_NARROW, enabled).apply()
    Log.i(TAG, "Enlarge narrow video: $enabled")
    destroySubtitlePanel()
    respawnScreen()
  }

  /**
   * Entity the film's sound is attached to. With a flat screen that is the screen
   * itself. A curved panel's origin is far behind the viewer (see [videoPanelPose]),
   * so the sound gets its own invisible emitter at the real screen position.
   */
  private fun audioEmitter(a: Anchor): Entity? {
    if (!screenCurved.value) {
      audioEmitterEntity?.destroy()
      audioEmitterEntity = null
      return screenEntity
    }
    val pose = currentScreenPose(a)
    val existing = audioEmitterEntity
    if (existing != null) {
      existing.setComponent(Transform(pose))
      return existing
    }
    return Entity.create(listOf(Transform(pose))).also { audioEmitterEntity = it }
  }

  private fun setScreenCurved(curved: Boolean) {
    if (screenCurved.value == curved) return
    screenCurved.value = curved
    getSharedPreferences(DISPLAY_PREFS, MODE_PRIVATE).edit().putBoolean(KEY_SCREEN_CURVED, curved).apply()
    Log.i(TAG, "Curved screen: $curved")
    destroySubtitlePanel()
    // The panel shape is fixed at creation: rebuild whichever panel is on the screen
    if (webUiShown) {
      destroyWebPanel()
      showWebUi()
      return
    }
    respawnScreen()
  }

  private fun spawnScreen() {
    val a = anchor ?: return
    val screen = theaterState.value.screen
    val pose = filmPanelPose(a)

    Log.i(TAG, "Spawning screen at pos=${pose.t} rot=${pose.q} dist=${screen.distanceM}m height=${screen.screenCenterY}m")
    screenEntity =
        Entity.createPanelEntity(
            R.id.screen_panel,
            Transform(pose),
        )
    // The screen wall cutout provides a natural masking border around the video.
    // Separate frame entities are not used because VideoSurfacePanelRegistration renders
    // as a compositor layer, which doesn't share depth testing with regular mesh entities.
  }

  private fun respawnScreen() {
    // While the web UI owns the screen there is no video panel to reshape.
    if (webUiShown) return
    // Hand the decoder a placeholder before its surface dies with the panel;
    // the new panel's surface is attached as soon as it exists.
    exoPlayerSource.detachSurface()
    screenEntity?.destroy()
    screenEntity = null
    spawnScreen()
    // The AudioSessionId component lived on the destroyed entity. Re-attach it to the
    // new one, otherwise the session stays registered for spatialization with no
    // emitter in the scene (the screen is respawned on every video-size change and
    // theater/seat switch, i.e. right after most playback starts).
    if (exoPlayerSource.player.playbackState == Player.STATE_READY) {
      lastWiredAudioSessionId = 0
      wireSpatialAudio()
    }
  }

  private fun spawnBrowsePanel() {
    val a = anchor ?: return
    Log.i(TAG, "spawnBrowsePanel: creating entity")
    rememberMovedPanels()
    browsePanelEntity?.destroy()

    val pose = panelPlacements.get("browse")?.poseFor(a, theaterState.value.riserHeightM)
        ?: ViewerLayout.browsePanelPose(a, theaterState.value.riserHeightM)
    browseWatcher.reset(pose)
    browsePanelEntity =
        Entity.createPanelEntity(
            R.id.browse_panel,
            Transform(pose),
            // Grab it with the grip while pointing at it, and put it where you like
            Grabbable(type = GrabbableType.PIVOT_Y),
        )
  }

  private fun dismissBrowsePanel() {
    Log.i(TAG, "dismissBrowsePanel: visible=${browsePanelVisible.value}, entity=${browsePanelEntity?.id}")
    rememberMovedPanels()
    browsePanelVisible.value = false
    browsePanelEntity?.destroy()
    browsePanelEntity = null
  }

  private fun currentExperience(): TheaterExperience? {
    return THEATER_EXPERIENCES.firstOrNull { it.name == theaterState.value.screen.label }
  }

  /** Screen pose for the current theater, centred on the room when the room is a GLB. */
  private fun currentScreenPose(a: Anchor): Pose =
      TheaterLayout.screenPose(a, theaterState.value.screen, glbLateralOffset())

  /** Sideways shift of the current room's model, 0 for rooms built around the viewer. */
  private fun glbLateralOffset(): Float =
      currentExperience()?.takeIf { it.hasGlbEnvironment }?.glbLateralOffsetM ?: 0f

  private fun spawnEnvironment() {
    val a = anchor ?: return
    skyboxEntity?.destroy()
    floorEntity?.destroy()
    wallEntities.forEach { it.destroy() }
    wallEntities = emptyList()
    armrestEntities.forEach { it.destroy() }
    armrestEntities = emptyList()
    // The room being left stays on show until the new one has loaded and its lights are painted. Destroyed at once, it would
    // leave an empty dark hall for the seconds a model takes to load, and then a white one while the new lights are unpainted.
    finishRetiring()
    retiringModels = listOfNotNull(environmentModelEntity, movieModelEntity)
    environmentModelEntity = null
    movieModelEntity = null
    roomLights.resetState()
    destroyTraffic()

    val envPos = TheaterLayout.environmentPosition(a)
    val screen = theaterState.value.screen
    val room = theaterState.value.room
    val experience = currentExperience()

    // Skybox: near-black sphere centered on the user
    skyboxEntity = Entity.create(listOf(
        Mesh("mesh://skybox".toUri(), hittable = MeshCollision.NoCollision),
        Material().apply {
          baseColor = Color4(0.05f, 0.05f, 0.07f, 1f)
          unlit = true
        },
        Transform(Pose(envPos)),
    ))

    val asset = experience?.environmentAsset
    if (asset != null) {
      // GLB environment — baked 3D model replaces procedural walls, floor, and ceiling
      val glbPose = TheaterLayout.glbEnvironmentPose(a, screen, glbLateralOffset())
      environmentModelEntity = Entity.create(listOf(
          Mesh(
              mesh = asset.toUri(),
              hittable = MeshCollision.NoCollision,
              defaultShaderOverride = SceneMaterial.UNLIT_SHADER,
          ),
          Transform(Pose(glbPose.t, glbPose.q)),
          Visible(false),   // shown once it has loaded and its lights are painted (see prepareReveal)
      ))
      // Both versions stay loaded so that dimming is an instant swap, with no reload
      val movieAsset = experience?.movieEnvironmentAsset
      if (movieAsset != null) {
        movieModelEntity = Entity.create(listOf(
            Mesh(
                mesh = movieAsset.toUri(),
                hittable = MeshCollision.NoCollision,
                defaultShaderOverride = SceneMaterial.UNLIT_SHADER,
            ),
            Transform(Pose(glbPose.t, glbPose.q)),
            Visible(false),
        ))
        houseLightsOn = !filmActive
        roomLights.houseLightsUp = !filmActive
      }
      revealPending = true
      revealStartedMs = android.os.SystemClock.elapsedRealtime()
      if (experience?.flyingTraffic == true) spawnTraffic()
      Log.i(TAG, "GLB environment loaded: $asset pos=${glbPose.t} rot=${glbPose.q}")
      Log.i(TAG, "  Anchor pos=${a.position} fwd=${a.forward}")
      Log.i(TAG, "  Model origin at screen wall, extends -Z toward viewer (30m deep)")
      Log.i(TAG, "  Viewer should be ~${screen.distanceM}m from screen wall inside model")
    } else {
      // Procedural box environment — flat-colored walls, floor, and ceiling
      spawnProceduralEnvironment(a, envPos, screen, room)
      revealPending = false
      finishRetiring()
    }

    // Armrests: only for procedural environments (GLB model has its own)
    if (asset == null) {
      val c = TheaterEnvironment.colors
      val armrestBox = Box(
          Vector3(-ViewerLayout.ARMREST_WIDTH / 2f, -ViewerLayout.ARMREST_HEIGHT / 2f, -ViewerLayout.ARMREST_LENGTH / 2f),
          Vector3(ViewerLayout.ARMREST_WIDTH / 2f, ViewerLayout.ARMREST_HEIGHT / 2f, ViewerLayout.ARMREST_LENGTH / 2f),
      )
      armrestEntities = listOf(
          createBoxEntity(armrestBox, c.armrest, ViewerLayout.armrestPose(a, theaterState.value.riserHeightM, isLeft = true)),
          createBoxEntity(armrestBox, c.armrest, ViewerLayout.armrestPose(a, theaterState.value.riserHeightM, isLeft = false)),
      )
    }
    refreshWindowPictures()
    if (passthroughActive) applyPassthroughVisibility()
  }

  private fun spawnProceduralEnvironment(a: Anchor, envPos: Vector3, screen: ScreenConfig, room: RoomGeometry) {
    // Floor: dark charcoal ground plane centered on the user
    val floorHalfW = room.widthBack / 2f
    val floorHalfD = room.depth / 2f
    floorEntity = Entity.create(listOf(
        Box(Vector3(-floorHalfW, -0.005f, -floorHalfD), Vector3(floorHalfW, 0.005f, floorHalfD)),
        Mesh("mesh://box".toUri(), hittable = MeshCollision.NoCollision),
        Material().apply {
          baseColor = Color4(0.08f, 0.08f, 0.08f, 1f)
          unlit = true
        },
        Transform(Pose(envPos)),
    ))

    // Walls and ceiling
    val wallLength = TheaterLayout.wallLength(screen, room)
    val t = TheaterEnvironment.WALL_THICKNESS

    // Screen wall splits around the screen opening — left flank, right flank, and top strip
    val screenHalfW = screen.widthM / 2f
    val screenTop = screen.screenBottomM + screen.heightM
    val screenWallPose = TheaterLayout.screenWallPose(a, screen, room)

    val c = TheaterEnvironment.colors

    wallEntities = listOf(
        // Screen wall — left flank (extends along local X, thin along Z)
        createBoxEntity(
            Box(Vector3(-room.widthFront / 2f, 0f, -t / 2f), Vector3(-screenHalfW, room.ceilingHeight, t / 2f)),
            c.screenWall,
            screenWallPose,
        ),
        // Screen wall — right flank
        createBoxEntity(
            Box(Vector3(screenHalfW, 0f, -t / 2f), Vector3(room.widthFront / 2f, room.ceilingHeight, t / 2f)),
            c.screenWall,
            screenWallPose,
        ),
        // Screen wall — strip above screen
        createBoxEntity(
            Box(Vector3(-screenHalfW, screenTop, -t / 2f), Vector3(screenHalfW, room.ceilingHeight, t / 2f)),
            c.screenWall,
            screenWallPose,
        ),
        // Screen wall — strip below screen
        createBoxEntity(
            Box(Vector3(-screenHalfW, 0f, -t / 2f), Vector3(screenHalfW, screen.screenBottomM, t / 2f)),
            c.screenWall,
            screenWallPose,
        ),
        // Back wall (extends along local X, thin along Z)
        createBoxEntity(
            Box(Vector3(-room.widthBack / 2f, 0f, -t / 2f), Vector3(room.widthBack / 2f, room.ceilingHeight, t / 2f)),
            c.backWall,
            TheaterLayout.backWallPose(a, room),
        ),
        // Left wall — extends along local Z (front-to-back), thin along local X
        createBoxEntity(
            Box(Vector3(-t / 2f, 0f, -wallLength / 2f), Vector3(t / 2f, room.ceilingHeight, wallLength / 2f)),
            c.sideWall,
            TheaterLayout.leftWallPose(a, screen, room),
        ),
        // Right wall — extends along local Z (front-to-back), thin along local X
        createBoxEntity(
            Box(Vector3(-t / 2f, 0f, -wallLength / 2f), Vector3(t / 2f, room.ceilingHeight, wallLength / 2f)),
            c.sideWall,
            TheaterLayout.rightWallPose(a, screen, room),
        ),
        // Ceiling (extends along local X and Z, thin along Y)
        createBoxEntity(
            Box(Vector3(-room.widthBack / 2f, -t / 2f, -wallLength / 2f), Vector3(room.widthBack / 2f, t / 2f, wallLength / 2f)),
            c.ceiling,
            TheaterLayout.ceilingPose(a, screen, room),
        ),
    )
  }

  private fun createBoxEntity(box: Box, color: Color4, pose: Pose): Entity {
    return Entity.create(listOf(
        box,
        Mesh("mesh://box".toUri(), hittable = MeshCollision.NoCollision),
        Material().apply {
          baseColor = color
          unlit = true
        },
        Transform(Pose(pose.t, pose.q)),
    ))
  }

  /** Keep the room and seat for the next launch. */
  private fun rememberTheater() {
    val screen = theaterState.value.screen
    getSharedPreferences(DISPLAY_PREFS, MODE_PRIVATE).edit()
        .putString(KEY_THEATER, screen.label)
        .putFloat(KEY_SEAT_DISTANCE, screen.distanceM)
        .apply()
  }

  /** Start in the room and seat used last time, if that room is still offered. */
  private fun restoreTheater() {
    val prefs = getSharedPreferences(DISPLAY_PREFS, MODE_PRIVATE)
    val name = prefs.getString(KEY_THEATER, null) ?: return
    val theater = MENU_EXPERIENCES.firstOrNull { it.name == name } ?: return
    val seat = seatAt(theater, prefs.getFloat(KEY_SEAT_DISTANCE, -1f))
    theaterState.value = TheaterState(
        screen = ScreenConfig(
            label = theater.name,
            widthM = theater.screenWidthM,
            heightM = theater.screenHeightM,
            distanceM = seat.distanceM,
            screenBottomM = theater.screenBottomM,
        ),
        riserHeightM = seat.riserHeightM + VIEWER_LIFT_M,
        room = TheaterEnvironment.computeRoom(theater),
    )
    Log.i(TAG, "Restored ${theater.name}, seat at ${seat.distanceM}m")
  }

  private fun applyTheaterPreset(theater: TheaterExperience, seat: SeatPosition) {
    // Same theater, other seat: slide instead of rebuilding (keeps a film playing)
    if (theater.name == theaterState.value.screen.label) {
      changeSeat(seat)
      return
    }
    theaterState.value = TheaterState(
        screen = ScreenConfig(
            label = theater.name,
            widthM = theater.screenWidthM,
            heightM = theater.screenHeightM,
            distanceM = seat.distanceM,
            screenBottomM = theater.screenBottomM,
        ),
        riserHeightM = seat.riserHeightM + VIEWER_LIFT_M,
        room = TheaterEnvironment.computeRoom(theater),
    )
    scene.setViewOrigin(0.0f, theaterState.value.riserHeightM, 0.0f)
    Log.i(TAG, "Seat riser height: ${theaterState.value.riserHeightM}m")
    logScreenPosition()
    repositionTheater()
    rememberTheater()

    // Cross-fade room acoustics to match the new theater size
    if (roomAcousticsEnabled.value) {
      roomAcousticsController.applyRoom(theaterState.value.room, activityScope)
    }
  }

  // Track the audio session ID that spatial audio was last wired for.
  // Re-wires when session changes (new content).
  private var lastWiredAudioSessionId = 0

  /** Wire spatial audio and room acoustics to the current ExoPlayer audio session. */
  private fun wireSpatialAudio() {
    val a = anchor ?: return
    val screenEnt = audioEmitter(a) ?: return
    val currentSessionId = exoPlayerSource.player.audioSessionId

    // Layer 1: Spatial audio — anchor sound to screen position via Dolby Atmos
    if (spatialAudioEnabled.value && currentSessionId != lastWiredAudioSessionId) {
      val regId = 1
      spatialAudioFeature.registerAudioSessionId(regId, currentSessionId)

      val audioFormat = exoPlayerSource.player.audioFormat
      val channelCount = audioFormat?.channelCount ?: 2

      when {
        channelCount > 2 -> {
          // Multichannel (5.1/7.1/Atmos) — native SOUNDFIELD rendering
          screenEnt.setComponent(AudioSessionId(regId, AudioType.SOUNDFIELD))
          // The virtual speakers face the screen and stay level, even though the screen
          // centre sits above or below the viewer's head depending on the row.
          screenEnt.setComponent(SoundfieldOrientation(SoundfieldOrientationType.POSITION_Y_LOCKED))
        }
        channelCount == 2 -> {
          // Stereo — position L/R channels in screen's local space
          screenEnt.setComponent(AudioSessionId(regId, AudioType.STEREO))
          screenEnt.setComponent(AudioSessionStereoOffsets(
              left = Vector3(-1f, 0f, 0f),
              right = Vector3(1f, 0f, 0f),
          ))
        }
        else -> {
          // Mono
          screenEnt.setComponent(AudioSessionId(regId, AudioType.MONO))
        }
      }

      exoPlayerSource.surroundChannels = if (channelCount > 2) channelCount else 0
      lastWiredAudioSessionId = currentSessionId
      Log.i(TAG, "Spatial audio wired: channels=$channelCount sessionId=$currentSessionId")
    }

    // Layer 2: Room acoustics — reverb matched to theater size
    if (roomAcousticsEnabled.value) {
      roomAcousticsController.enable(currentSessionId)
      roomAcousticsController.applyRoom(theaterState.value.room, activityScope)
      Log.i(TAG, "Room acoustics enabled for ${theaterState.value.screen.label}")
    }
  }

  /** Respawn all positioned entities using current anchor and theater state. */
  private fun repositionTheater() {
    // Sized for the previous screen: rebuilt with the next subtitle line
    destroySubtitlePanel()
    spawnEnvironment()
    // The web panel is sized for the previous screen: drop it so it is rebuilt.
    val webWasShown = webUiShown
    destroyWebPanel()
    if (webWasShown) showWebUi() else respawnScreen()
    if (browsePanelVisible.value) {
      spawnBrowsePanel()
    }
  }

  /**
   * Recenter: same theater, new anchor. Everything that already exists is moved
   * rather than rebuilt. Rebuilding would reload the 4K environment and, worse,
   * destroy the video panel whose surface the decoder is rendering into.
   */
  private fun moveTheaterToAnchor() {
    val a = anchor ?: return
    val model = environmentModelEntity
    if (model != null) {
      val glbPose = TheaterLayout.glbEnvironmentPose(a, theaterState.value.screen, glbLateralOffset())
      model.setComponent(Transform(Pose(glbPose.t, glbPose.q)))
      movieModelEntity?.setComponent(Transform(Pose(glbPose.t, glbPose.q)))
      skyboxEntity?.setComponent(Transform(Pose(TheaterLayout.environmentPosition(a))))
    } else {
      // Procedural rooms are a handful of boxes: cheap to rebuild
      spawnEnvironment()
    }
    val pose = currentScreenPose(a)
    screenEntity?.setComponent(Transform(filmPanelPose(a)))
    if (screenCurved.value && audioEmitterEntity != null) audioEmitter(a)
    if (webUiShown) webPanelEntity?.setComponent(Transform(videoPanelPose(a)))
    subtitlePanelEntity?.setComponent(Transform(subtitlePose(a)))
    if (browsePanelVisible.value) spawnBrowsePanel()
    if (playerPanelEntity != null) {
      rememberMovedPanels()
      playerPanelEntity?.destroy()
      playerPanelEntity = null
      showPlayerControls()
    }
  }

  override fun onRecenter(isUserInitiated: Boolean) {
    super.onRecenter(isUserInitiated)
    Log.i(TAG, "onRecenter: userInitiated=$isUserInitiated")
    // Preserve current riser height — recenter reorients but keeps seat elevation
    scene.setViewOrigin(0.0f, theaterState.value.riserHeightM, 0.0f)
    if (!captureAnchor()) {
      Log.w(TAG, "onRecenter: failed to capture anchor, retaining previous")
    }
    moveTheaterToAnchor()
  }

  private fun logScreenPosition() {
    val a = anchor ?: return
    val headPose =
        Query.where { has(AvatarAttachment.id) }
            .eval()
            .filter { it.isLocal() && it.getComponent<AvatarAttachment>().type == "head" }
            .firstOrNull()
            ?.getComponent<Transform>()
            ?.transform

    val screen = theaterState.value.screen
    val screenPose = currentScreenPose(a)
    val screenPos = screenPose.t

    val headPos = headPose?.t ?: Vector3(0f, 0f, 0f)
    val relativePos = Vector3(
        screenPos.x - headPos.x,
        screenPos.y - headPos.y,
        screenPos.z - headPos.z,
    )
    val distToScreen = Math.sqrt(
        (relativePos.x * relativePos.x + relativePos.y * relativePos.y + relativePos.z * relativePos.z).toDouble()
    ).toFloat()

    Log.i(TAG, "Screen: ${screen.label} at ${screen.distanceM}m")
    Log.i(TAG, "  Screen world pos: $screenPos")
    Log.i(TAG, "  Head world pos: $headPos")
    Log.i(TAG, "  Relative to head: $relativePos")
    Log.i(TAG, "  Distance from head: ${String.format("%.2f", distToScreen)}m")
    Log.i(TAG, "  Screen size: ${screen.widthM}m x ${screen.heightM}m, Screen center: ${screen.screenCenterY}m")
  }

  override fun registerPanels(): List<PanelRegistration> {
    return listOf(
        // Main screen panel — direct-to-surface video rendering via compositor layer.
        // ExoPlayer renders directly to the surface provided by the SDK, bypassing the
        // Android View system for significantly sharper video output.
        VideoSurfacePanelRegistration(
            R.id.screen_panel,
            surfaceConsumer = { _, surface ->
              videoSurface = surface
              exoPlayerSource.attachSurface(surface)
            },
            settingsCreator = {
              val screen = theaterState.value.screen
              val (fitW, fitH) = pictureSize()
              val pixW = if (videoWidth > 0) videoWidth else 1920
              val pixH = if (videoHeight > 0) videoHeight else 1080
              MediaPanelSettings(
                  shape =
                      if (screenCurved.value) {
                        CylinderShapeOptions(radius = screenCurveRadius(), width = fitW, height = fitH)
                      } else {
                        QuadShapeOptions(width = fitW, height = fitH)
                      },
                  display = PixelDisplayOptions(width = pixW, height = pixH),
                  rendering = MediaPanelRenderOptions(isDRM = false, zIndex = 0),
                  style = PanelStyleOptions(themeResourceId = R.style.PanelAppThemeTransparent),
              )
            },
        ),
        // Jellyfin web client, the same size and place as the cinema screen.
        ViewPanelRegistration(
            R.id.web_panel,
            { _, ctx ->
              jellyfinWeb.createView(ctx).also { activityScope.launch { jellyfinWeb.load() } }
            },
            {
              val screen = theaterState.value.screen
              UIPanelSettings(
                  shape =
                      if (screenCurved.value) {
                        CylinderShapeOptions(radius = screenCurveRadius(), width = screen.widthM, height = screen.heightM)
                      } else {
                        QuadShapeOptions(width = screen.widthM, height = screen.heightM)
                      },
                  style = PanelStyleOptions(themeResourceId = R.style.PanelAppThemeTransparent),
                  // Fixed logical width whatever the theater: the page lays out like a
                  // 1600-px-wide desktop window, its height following the screen's shape.
                  display = DpPerMeterDisplayOptions(dpPerMeter = WEB_UI_WIDTH_DP / screen.widthM),
                  input = PanelInputOptions(
                      ButtonBits.ButtonTriggerL or ButtonBits.ButtonTriggerR
                  ),
              )
            },
        ),
        // Transport controls for the film in progress (B button)
        ComposeViewPanelRegistration(
            R.id.player_panel,
            composeViewCreator = { _, ctx ->
              ComposeView(ctx).apply {
                setContent {
                  PlayerControlsPanel(
                      player = exoPlayerSource,
                      title = nowPlayingTitle.value,
                      details = nowPlayingDetails.value,
                      artworkUrls = nowPlayingArtwork.value,
                      resumedFromMs = nowPlayingResumedFromMs.value,
                      onStartOver = {
                        exoPlayerSource.seekTo(0)
                        nowPlayingResumedFromMs.value = 0L
                        keepPlayerControls()
                      },
                      onPlayPause = {
                        togglePlayPause()
                        keepPlayerControls()
                      },
                      onSeekTo = { positionMs ->
                        exoPlayerSource.seekTo(positionMs)
                        keepPlayerControls()
                      },
                      hasPrevious = nowPlayingNeighbours.value.previous != null,
                      hasNext = nowPlayingNeighbours.value.next != null,
                      onPrevious = { playNeighbour(nowPlayingNeighbours.value.previous) },
                      onNext = { playNeighbour(nowPlayingNeighbours.value.next) },
                      onSkip = { seconds ->
                        exoPlayerSource.seekTo(exoPlayerSource.positionMs + seconds * 1000)
                        keepPlayerControls()
                      },
                      onSelectSubtitleTrack = { ordinal ->
                        exoPlayerSource.selectSubtitleTrack(ordinal)
                        keepPlayerControls()
                      },
                      onSelectAudioTrack = { ordinal ->
                        // The new track may have another channel layout: re-wire spatial audio
                        if (exoPlayerSource.selectAudioTrack(ordinal)) lastWiredAudioSessionId = 0
                        keepPlayerControls()
                      },
                      onStop = { stopPlayback() },
                      onMovePanel = { dx, dy ->
                        dragPanel(playerPanelEntity, ViewerLayout.PLAYER_WIDTH, ViewerLayout.PLAYER_TILT_DEG, dx, dy)
                      },
                      onInteraction = { keepPlayerControls() },
                  )
                }
              }
            },
            settingsCreator = {
              UIPanelSettings(
                  shape = QuadShapeOptions(width = ViewerLayout.PLAYER_WIDTH, height = ViewerLayout.PLAYER_HEIGHT),
                  style = PanelStyleOptions(themeResourceId = R.style.PanelAppThemeTransparent),
                  display = DpPerMeterDisplayOptions(dpPerMeter = ViewerLayout.PLAYER_DP_PER_METER),
                  input = PanelInputOptions(
                      ButtonBits.ButtonTriggerL or ButtonBits.ButtonTriggerR
                  ),
              )
            },
        ),
        // Subtitles of the film in progress, on a transparent strip over the picture
        ComposeViewPanelRegistration(
            R.id.subtitle_panel,
            composeViewCreator = { _, ctx ->
              ComposeView(ctx).apply {
                setContent { SubtitleOverlay(subtitleText.value, subtitlePicture.value) }
              }
            },
            settingsCreator = {
              val screen = theaterState.value.screen
              val width = screen.widthM * SubtitleLayout.WIDTH_RATIO
              val height = screen.heightM * SubtitleLayout.HEIGHT_RATIO
              val strip = UIPanelSettings(
                  shape =
                      if (screenCurved.value) {
                        CylinderShapeOptions(
                            radius = screenCurveRadius() - SubtitleLayout.GAP_M, width = width, height = height)
                      } else {
                        QuadShapeOptions(width = width, height = height)
                      },
                  style = PanelStyleOptions(themeResourceId = R.style.PanelAppThemeTransparent),
                  display = DpPerMeterDisplayOptions(
                      dpPerMeter = SubtitleLayout.WIDTH_DP / width, resolutionScale = SubtitleLayout.RESOLUTION_SCALE),
                  rendering = com.meta.spatial.toolkit.UIPanelRenderOptions(
                      if (SubtitleLayout.DRAW_IN_SCENE) {
                        // Drawn in the scene: always above the film, but resampled, so soft edges
                        com.meta.spatial.toolkit.PanelRenderMode.Mesh()
                      } else {
                        com.meta.spatial.toolkit.PanelRenderMode.Layer(
                            com.meta.spatial.runtime.PanelShapeLayerBlendType.ALPHA_BLEND, false, null)
                      }),
              )
              if (SubtitleLayout.DRAW_IN_SCENE) strip else AboveFilm(strip)
            },
        ),
        // Settings panel: server connection, theater and seat, audio (X button)
        ViewPanelRegistration(
            R.id.browse_panel,
            { _, ctx ->
              val content = ComposeView(ctx).apply {
                setContent {
                  BrowsePanel(
                      jellyfinClient = jellyfinClient,
                      onReloadWebUi = { jellyfinWeb.reload() },
                      onResetPanelPosition = { resetPanelPlacements() },
                      onMovePanel = { dx, dy ->
                        dragPanel(browsePanelEntity, 0.62f, ViewerLayout.BROWSE_TILT_DEG, dx, dy)
                      },
                      currentScreen = theaterState.value.screen,
                      onTheaterSelected = { theater, seat ->
                        applyTheaterPreset(theater, seat)
                      },
                      spatialAudioEnabled = spatialAudioEnabled.value,
                      onSpatialAudioToggled = { enabled ->
                        spatialAudioEnabled.value = enabled
                        audioSettings.spatialAudioEnabled = enabled
                        Log.i(TAG, "Spatial audio toggled: $enabled")
                        // Takes effect on next STATE_READY
                      },
                      screenCurved = screenCurved.value,
                      enlargeNarrowVideo = enlargeNarrowVideo.value,
                      onEnlargeNarrowVideoToggled = { enabled -> setEnlargeNarrowVideo(enabled) },
                      onScreenCurvedToggled = { curved -> setScreenCurved(curved) },
                      lightOptions = lightOptions.value,
                      onLightOptionsChanged = { options ->
                        lightOptions.value = options
                        lightSettings.options = options
                        applyLightOptions()
                      },
                      roomAcousticsEnabled = roomAcousticsEnabled.value,
                      onRoomAcousticsToggled = { enabled ->
                        roomAcousticsEnabled.value = enabled
                        audioSettings.roomAcousticsEnabled = enabled
                        if (enabled) {
                          roomAcousticsController.enable(exoPlayerSource.player.audioSessionId)
                          roomAcousticsController.applyRoom(theaterState.value.room, activityScope)
                        } else {
                          roomAcousticsController.disable()
                        }
                        Log.i(TAG, "Room acoustics toggled: $enabled")
                      },
                  )
                }
              }
              // A plain view panel does not provide the owners Compose looks for in the view tree
              FocusKeepingFrame(ctx, content).also { frame ->
                val owner = PanelOwner()
                frame.setViewTreeLifecycleOwner(owner)
                frame.setViewTreeSavedStateRegistryOwner(owner)
              }
            },
            {
              UIPanelSettings(
                  shape = QuadShapeOptions(width = 0.62f, height = 0.85f),
                  style = PanelStyleOptions(themeResourceId = R.style.PanelAppThemeTransparent),
                  display = DpPerMeterDisplayOptions(dpPerMeter = 800f),
                  input = PanelInputOptions(
                      ButtonBits.ButtonTriggerL or ButtonBits.ButtonTriggerR
                  ),
              )
            },
        ),
    )
  }
}
