# JellyVRin

A virtual cinema for Meta Quest that plays your [Jellyfin](https://jellyfin.org) library on a giant screen, in a
modelled auditorium whose lights follow the film.

Sit in a multiplex, a neon-lit capsule above a night city, or a hall whose walls carry the film's poster: browse your
server on the cinema screen, press Play, and the room dims, the screen's light spills onto the walls, and the walls and
ceiling flash with the film's cuts and the weight of its bass.

## About this project

JellyVRin is a fork of [JellyQuest](https://github.com/JoeCotellese/JellyQuest) by Joe Cotellese (MIT licence). The first
55 commits of this repository's history are his, and the history is kept. What came after goes far beyond the original: the
rooms, the lights, the sound reactions, the subtitles and most of the player are new.

**This project was imagined and directed by Dams, and written entirely with AI.** Every line of code and every
3D room was produced by AI ([Claude](https://www.anthropic.com/claude), through Claude Code), step by step, under Dams's
supervision: he decided what to build, tried each version on a Quest headset, and said what to change. Nothing here
was written by hand. It is a one-person project made with a lot of headset testing, so expect rough edges.

This project is not affiliated with Jellyfin, Meta or Anthropic. Jellyfin, Meta and Quest are their owners' trademarks.

## Download

**[Download JellyVRin.apk](https://github.com/DamsCode/jellyvrin/releases/latest/download/JellyVRin.apk)** (about 215 MB,
the latest release). The file is signed with the project's own key; its certificate fingerprint (SHA-256) is
`dd933a72ad82f60b6c839169062114acba598bf6c6ba6958336a92468ffc6c55`.

It has only been tested on a Quest 3, not on the Quest 3S or the Quest 2 (see [Requirements](#requirements)).

To install it, turn on developer mode on the Quest, connect it by USB and run:

```bash
adb install JellyVRin.apk
```

All releases are on the [Releases page](https://github.com/DamsCode/jellyvrin/releases). If you had installed a build
signed with a different key (for instance one built from source with `installDebug`), uninstall it first with
`adb uninstall com.quest.jellyvrin`: Android refuses to update an app signed with another key, and you will have to
sign in to your server again.

## Features

### Your Jellyfin library
- **The server's own web interface on the cinema screen.** Point at it with a controller and pull the trigger to browse.
  Sign in once with [Quick Connect](https://jellyfin.org/docs/general/server/quick-connect/), so there is no typing in VR.
  Pressing Play hands the film to the native player.
- **Resume and reporting.** Playback position, pause and stop are reported to the server, so your progress follows you to
  your other devices. A film interrupted by the app restarting picks up where it was.
- **Series.** Previous and next episode buttons in the player (across seasons).

### Playback
- **Sharp video.** ExoPlayer draws straight to a compositor layer, so the picture is not resampled by the scene. 4K,
  HEVC, AV1 and Dolby Vision play where the headset's decoders allow it.
- **All the audio tracks.** A bundled FFmpeg decoder handles AC3, E-AC3, DTS and TrueHD, which the headset cannot decode.
- **Subtitles.** Text subtitles (including styled ASS) and image subtitles (PGS) are drawn on a layer above the film.
- **Curved screen** and an option to **enlarge a narrow picture** to the screen's width.
- **Stalls.** A film that sits on "Loading" without failing asks the server again after 15 s.

### The rooms
| Room | What it is |
|------|------------|
| **Multiplex** | A modelled auditorium: stepped seating, curved screen wall, wall lights, a coved ceiling. |
| **Night City Capsule** | A bedroom above a neon city, with flying traffic outside the window. |
| **Panorama** | The Multiplex's screen and seats in a dark hall. Its side walls carry 14 windows that show the film's poster (the connected server's logo between films), and a curved screen wall with a backlit fin panel above the picture. |

Each room has a lit version (menus, pauses) and a dark one (while a film plays), baked from a Blender script. Choose a seat
in the settings, or step through the rows with the right thumbstick.

### Lights that follow the film
- **Halo.** The screen's colours spill onto the wall, the stage and the sides of the room.
- **Wave.** The film's colour crosses the room from the screen to the back, on the walls and ceiling.
- **Flashes.** The room flashes with the film's cuts and with the bass of its sound, harder on the side the sound comes
  from (stereo, 5.1 and 7.1 are told apart). The lights read the sound as it is heard, not as it is queued.
- **House lights** come back up when you pause, and the posters in the windows come up with them.
- Everything can be tuned or switched off in the settings.

### Sound
- **Spatial audio** attached to the screen, and **room acoustics** (a reverb computed from the room's size).

## Controls

| Button | Action |
|--------|--------|
| **X** (left controller) | Settings: server, room and seat, lights, audio, screen |
| **A** (right controller) | Play / pause |
| **B** (right controller) | During a film: show / hide the player controls. In the Jellyfin interface: back one page |
| **Right thumbstick** up / down | One row closer to / further from the screen |
| **Trigger** | Click in the Jellyfin interface and the panels |

The player panel has −10 s and +30 s skips, a seek bar, audio and subtitle menus, and the previous and next episode
buttons. Panels can be grabbed and moved.

## Requirements

- A Meta Quest 3. The app has **only been tested on the Quest 3**. It has not been tested on the **Quest 3S** or on the
  **Quest 2**, so it may run badly or not at all there (the 3D rooms and the live lights are demanding), and I cannot
  help with problems on those models.
- A Jellyfin server you can reach from the headset, with Quick Connect enabled.
- To build: Android SDK 35 and a JDK between 17 and 22 (Gradle 8.9 does not run on newer ones).

## Building

```bash
git clone <the URL of this repository>
cd JellyVRin

# Build and install on a Quest connected over USB (developer mode on)
./gradlew installDebug

# Run the unit tests
./gradlew testDebugUnitTest
```

Create `local.properties` with your Android SDK path (`sdk.dir=...`) if Android Studio has not.

The app looks for a server on the local network. `DEFAULT_SERVER_URL` in
`app/src/main/java/com/quest/jellyvrin/streaming/JellyfinClient.kt` is the address it offers when it finds none: set it to
yours.

## The 3D rooms

The rooms are generated and baked by Blender scripts (Blender 5.x), then exported as GLB files into
`app/src/main/assets/`. The app draws them unlit: the lighting is baked into texture atlases, and only a few materials
(the glows, the walls' waves, the windows) are painted live by the app.

```bash
# The Multiplex
blender --background --factory-startup --python scripts/build_theater.py -- --bake --verify screen,left

# The Panorama: the lit version, then the dark one that shows during a film
blender --background --factory-startup --python scripts/build_panorama.py -- --variant lit
blender --background --factory-startup --python scripts/build_panorama.py -- --variant movie

# The Night City Capsule
blender --background --factory-startup --python scripts/build_capsule.py
```

Add `--verify OUT_DIR` to the Panorama script to render check images. A few dimensions in the scripts must agree with the
app (`ScreenGlow.kt`, `LightWave.kt`, `PanelWall.kt`): each script says which ones.

## Layout of the code

```
app/src/main/java/com/quest/jellyvrin/
  JellyVRinActivity.kt        the VR activity: panels, rooms, playback, lights wiring
  streaming/                  JellyfinClient, ExoPlayerSource, PlaybackReporter, BassMeter, StallRecovery
  RoomLights.kt               paints a room's live lights (with TexturePainter, off the main thread)
  ScreenGlow.kt, LightWave.kt the halo, the wave, the flashes
  PanelWall.kt                the posters and logo in the Panorama's windows
  TheaterExperiences.kt       the rooms' definitions
  PlayerControlsPanel.kt, BrowsePanel.kt, TheaterPickerPanel.kt, SubtitlePanel.kt   the panels
  audio/                      spatial audio and room acoustics
scripts/                      the Blender scripts that build the rooms
roadmap.md, LEARNINGS.md, issues/   notes on the project's history and design
```

## Tech stack

- [Meta Spatial SDK](https://developers.meta.com/horizon/documentation/spatial-sdk/): VR rendering, panels, controllers
- [Jellyfin SDK](https://github.com/jellyfin/jellyfin-sdk-kotlin): the server's API and Quick Connect
- [Media3 / ExoPlayer](https://developer.android.com/media/media3): playback, with its FFmpeg audio decoder extension
- Jetpack Compose: the panels
- Kotlin and coroutines; Blender (Python) for the rooms

## Licence

[MIT](LICENSE). Copyright (c) 2026 Dams, and Copyright (c) 2026 Joe Cotellese for the original work this project
is forked from.
