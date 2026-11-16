# JellyVRin

A VR cinema app for Meta Quest that streams your [Jellyfin](https://jellyfin.org) media library in a virtual theater environment.

JellyVRin is a fork of [JellyQuest](https://github.com/JoeCotellese/JellyQuest) by Joe Cotellese (MIT licence, see `LICENSE`).

Built with the [Meta Spatial SDK](https://developers.meta.com/horizon/documentation/spatial-sdk/) and Kotlin.

## Features

- **Jellyfin Integration** -- Connect to your Jellyfin server via Quick Connect (no typing in VR). The server's own Jellyfin web interface is shown on the cinema screen: point at it with a controller and pull the trigger to browse. Pressing Play hands the film to the native player.
- **Theater Experiences** -- Choose from curated cinema presets: Screening Room, Multiplex, Premium Large Format, and IMAX. Each theater offers Front, Middle, and Back seat positions.
- **Virtual Environment** -- The Multiplex is a fully modelled auditorium (stepped seating, velvet drapes, sconces, coved ceiling) with lighting baked into 4K textures. The other theaters are still plain dark rooms.
- **Native Playback** -- Video plays through ExoPlayer on a compositor layer for full sharpness, with a bundled FFmpeg audio decoder for AC3, E-AC3, DTS and TrueHD tracks the headset cannot decode itself.

## Controls

| Button | Action |
|--------|--------|
| **X** (left controller) | Toggle settings panel (server, theater and seat, audio) |
| **A** (right controller) | Play / Pause |
| **B** (right controller) | During a film: show / hide the player controls. In the Jellyfin interface: go back one page |
| **Right thumbstick** up / down | Move one row closer to / further from the screen |
| **Trigger** | Click in the Jellyfin interface and panels |

## Screen Presets

The app includes screen sizes from desktop monitors to IMAX:

| Category | Sizes |
|----------|-------|
| Home displays | 32" Monitor, 55" TV, 65" TV, 75" TV, 100" Projector |
| Theater screens | Small Theater (7m), Mid Theater (10m), Large Theater (14m), PLF/Dolby (18m), IMAX (22m) |

Viewing distances range from 0.7m (desk) to 30m (balcony).

## Architecture

```
JellyVRinActivity          -- VR activity, panel lifecycle, anchor positioning
  |
  +-- JellyfinClient        -- Jellyfin SDK wrapper, Quick Connect auth, library cache
  +-- ExoPlayerSource       -- ExoPlayer streaming with CylinderLayer
  +-- ControllerInputSystem -- Controller button input handling
  |
  +-- BrowsePanel           -- Jellyfin library browser (Compose)
  +-- TheaterPickerPanel    -- Theater experience selector (Compose + UISet)
  +-- MonitorPanel          -- Main video display panel (Compose)
  +-- TheaterExperiences    -- Theater preset data model
  +-- Theme                 -- Dracula color scheme for SpatialTheme
```

## Requirements

- Meta Quest 2, 3, 3S, or Pro
- Android SDK 35 (compile) and a JDK between 17 and 22 (Gradle 8.9 does not run on newer ones)
- A Jellyfin server on your local network with [Quick Connect](https://jellyfin.org/docs/general/server/quick-connect/) enabled

## Building

```bash
# Clone the repository
git clone <the URL of this repository>
cd JellyVRin

# Build debug APK
./gradlew assembleDebug

# Install to connected Quest device
./gradlew installDebug
```

**Note:** The server is discovered on the local network at runtime. `DEFAULT_SERVER_URL` in `JellyfinClient.kt` is only the fallback when discovery finds nothing; set it for a server outside your LAN.

## Configuration

### Fallback server URL

Edit `app/src/main/java/com/quest/jellyvrin/streaming/JellyfinClient.kt`:

```kotlin
const val DEFAULT_SERVER_URL = "http://YOUR_SERVER_IP:8096"
```

### Theater Presets

Theater experiences are defined in `TheaterExperiences.kt`. Each preset specifies a screen size, stage height, and available seat positions.

### Multiplex environment

The Multiplex model is generated, baked and exported by one Blender script (Blender 5.x):

```bash
blender --background --factory-startup --python scripts/build_theater.py -- --bake --verify screen,left
```

Add `--preview screen,left,back` for quick live renders while tuning geometry or `LIGHT_LEVELS`. The baked atlases land in `assets/theater_v2/` and the GLB in `app/src/main/assets/`.

## Tech Stack

- **Meta Spatial SDK** -- VR rendering, panels, controller input, UISet components
- **Jellyfin SDK** -- Media server API, Quick Connect authentication
- **ExoPlayer (Media3)** -- Hardware-accelerated video playback
- **Jetpack Compose** -- UI panels with Meta's SpatialTheme
- **Kotlin Coroutines** -- Async networking and background pre-fetching

## License

[MIT](LICENSE)
