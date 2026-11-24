package com.quest.jellyvrin

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.quest.jellyvrin.streaming.AudioTrackInfo
import com.quest.jellyvrin.streaming.ExoPlayerSource
import com.quest.jellyvrin.streaming.FilmDetails
import com.quest.jellyvrin.streaming.SubtitleTrackInfo
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Snapshot of the player shown by the controls; refreshed a few times per second. */
private data class TransportState(
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val failed: Boolean = false,
    val audio: List<AudioTrackInfo> = emptyList(),
    val subtitles: List<SubtitleTrackInfo> = emptyList(),
    /** What went wrong with the picture or the playback, shown in place of the title. */
    val diagnostic: String? = null,
    /** Channels rendered as surround by the headset, 0 when not surround. */
    val surroundChannels: Int = 0,
    val videoSummary: String? = null,
    val nowMs: Long = 0,
)

/** h:mm:ss, or m:ss under an hour. */
fun formatPlaybackTime(ms: Long): String {
    val total = (ms.coerceAtLeast(0) / 1000)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** Wall-clock time, "22:14", at which a film with [remainingMs] left will finish. */
fun formatEndsAt(nowMs: Long, remainingMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    DateTimeFormatter.ofPattern("HH:mm")
        .format(Instant.ofEpochMilli(nowMs + remainingMs.coerceAtLeast(0)).atZone(zone))

/**
 * What the library says about the film, what is being decoded, and when it will be
 * over, as separate pieces. Pieces that are unknown are left out.
 */
fun playerInfoParts(
    details: FilmDetails,
    videoSummary: String?,
    surroundChannels: Int,
    endsAt: String?,
): List<String> {
    val sound = when (surroundChannels) {
        0 -> null
        6 -> "Surround 5.1"
        8 -> "Surround 7.1"
        else -> "Surround"
    }
    return listOfNotNull(
        details.episode,
        details.year?.toString(),
        details.communityRating?.let { "★ %.1f".format(java.util.Locale.ROOT, it) },
        details.criticRating?.let { "Critics %d%%".format(it.toInt()) },
        details.officialRating?.takeIf { it.isNotBlank() },
        videoSummary,
        sound,
        endsAt?.let { "Ends at $it" },
    )
}

/** The same pieces as one line. */
fun playerInfoLine(
    details: FilmDetails,
    videoSummary: String?,
    surroundChannels: Int,
    endsAt: String?,
): String = playerInfoParts(details, videoSummary, surroundChannels, endsAt).joinToString("  ·  ")

/** A small outlined tag in the information line; the end time is lit. */
@Composable
private fun InfoChip(text: String, lit: Boolean) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(Color(0x66070914))
            .border(1.dp, if (lit) Neon.Cyan.copy(alpha = 0.7f) else Neon.CardLine, CircleShape)
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Text(
            text = text,
            style = TextStyle(
                color = if (lit) Neon.Cyan else Neon.Text.copy(alpha = 0.85f),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            ),
            maxLines = 1,
        )
    }
}

/** A round button with a short label ("−10", "+30"). */
@Composable
private fun RoundSkip(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(54.dp)
            .clip(CircleShape)
            .background(Color(0xCC151A3C))
            .border(1.dp, Neon.Cyan.copy(alpha = 0.4f), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = label, style = TextStyle(color = Neon.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold))
    }
}

/** A round button that skips to the previous or the next video; dimmed and dead when there is none to go to. */
@Composable
private fun RoundEpisodeSkip(next: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(54.dp)
            .clip(CircleShape)
            .background(if (enabled) Color(0xCC151A3C) else Color(0x990E1128))
            .border(1.dp, if (enabled) Neon.Cyan.copy(alpha = 0.4f) else Neon.CardLine, CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        EpisodeSkipIcon(next = next, tint = if (enabled) Neon.Text else Neon.Text.copy(alpha = 0.25f), modifier = Modifier.size(26.dp))
    }
}

/** The button that opens a track menu: what it is, what it is set to, and a caret. */
@Composable
private fun TrackChip(kind: String, value: String, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(if (enabled) Color(0xCC151A3C) else Color(0x990E1128))
            .border(1.dp, if (enabled) Neon.Cyan.copy(alpha = 0.4f) else Neon.CardLine, CircleShape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = kind.uppercase(),
            style = TextStyle(
                color = if (enabled) Neon.Cyan else Neon.TextDim,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.4.sp,
            ),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = value,
            style = TextStyle(
                color = if (enabled) Neon.Text else Neon.TextDim,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (enabled) {
            Spacer(modifier = Modifier.width(6.dp))
            Text(text = "▾", style = TextStyle(color = Neon.Cyan, fontSize = 15.sp))
        }
    }
}

/** One line of a track menu. */
private class MenuEntry(val label: String, val selected: Boolean, val enabled: Boolean, val onPick: () -> Unit)

/**
 * A menu that opens over the panel, anchored above the track buttons. It is drawn here
 * rather than as a popup: a popup is a window of its own, which a VR panel cannot open.
 */
@Composable
private fun BoxScope.TrackMenu(title: String, entries: List<MenuEntry>, onClose: () -> Unit) {
    val noRipple = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xB3050612))
            .clickable(interactionSource = noRipple, indication = null, onClick = onClose),
        contentAlignment = Alignment.BottomCenter,
    ) {
        val shape = RoundedCornerShape(22.dp)
        Column(
            modifier = Modifier
                .padding(start = 20.dp, end = 20.dp, bottom = 84.dp)
                .fillMaxWidth()
                .heightIn(max = 250.dp)
                .clip(shape)
                .background(Neon.Card)
                .border(1.5.dp, Neon.Cyan.copy(alpha = 0.7f), shape)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .padding(vertical = 8.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = title.uppercase(), style = Neon.Label, modifier = Modifier.weight(1f))
                Text(
                    text = "✕",
                    style = TextStyle(color = Neon.TextDim, fontSize = 18.sp),
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable(onClick = onClose)
                        .padding(horizontal = 10.dp, vertical = 2.dp),
                )
            }
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                entries.forEach { entry ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp)
                            .background(if (entry.selected) Color(0xFF12274A) else Color.Transparent)
                            .clickable(enabled = entry.enabled) {
                                entry.onPick()
                                onClose()
                            }
                            .padding(horizontal = 20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = entry.label,
                            style = TextStyle(
                                color = if (entry.enabled) Neon.Text else Neon.TextDim,
                                fontSize = 16.sp,
                                fontWeight = if (entry.selected) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (entry.selected) Text(text = "✓", style = TextStyle(color = Neon.Cyan, fontSize = 18.sp))
                    }
                }
            }
        }
    }
}

/** Downloads the first of [urls] that is an image, shrunk so that it comes out soft. */
private fun loadFirstImage(urls: List<String>): Bitmap? {
    for (address in urls) {
        try {
            val connection = URL(address).openConnection() as HttpURLConnection
            connection.connectTimeout = 5_000
            connection.readTimeout = 8_000
            if (connection.responseCode != 200) {
                connection.disconnect()
                continue
            }
            val bytes = connection.inputStream.use { it.readBytes() }
            // A quarter of the size, stretched back up by the panel: a cheap blur
            val options = BitmapFactory.Options().apply { inSampleSize = 4 }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.let { return it }
        } catch (e: Exception) {
            // Not available from this address: try the next one
        }
    }
    return null
}

/** The film's artwork, soft and darkened, behind the controls. Nothing shows until it has loaded. */
@Composable
private fun BoxScope.FilmBackdrop(urls: List<String>) {
    val image by produceState<Bitmap?>(null, urls) {
        value = if (urls.isEmpty()) null else withContext(Dispatchers.IO) { loadFirstImage(urls) }
    }
    image?.let {
        Image(
            bitmap = it.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            alpha = 0.6f,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(listOf(Neon.PanelFill.copy(alpha = 0.45f), Neon.PanelFill.copy(alpha = 0.88f))),
                ),
        )
    }
}

private enum class OpenMenu { Audio, Subtitles }

/**
 * Transport bar for the film in progress: title, film information, seek bar, time,
 * play/pause, skip, audio and subtitle menus and a way back to the library. Lives on a
 * small panel in front of the viewer, below the sight line to the screen, with the film's
 * artwork behind it.
 *
 * [onInteraction] fires on every use so the owner can postpone auto-hiding.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlayerControlsPanel(
    player: ExoPlayerSource,
    title: String,
    details: FilmDetails,
    artworkUrls: List<String>,
    resumedFromMs: Long = 0,
    onStartOver: () -> Unit = {},
    onPlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSkip: (seconds: Long) -> Unit,
    /** The video before and after this one (an episode's neighbours), and the way to play each; none for a film. */
    hasPrevious: Boolean = false,
    hasNext: Boolean = false,
    onPrevious: () -> Unit = {},
    onNext: () -> Unit = {},
    onSelectAudioTrack: (ordinal: Int) -> Unit,
    onSelectSubtitleTrack: (ordinal: Int?) -> Unit,
    onStop: () -> Unit,
    onMovePanel: (dxFraction: Float, dyFraction: Float) -> Unit = { _, _ -> },
    onInteraction: () -> Unit,
) {
    var state by remember { mutableStateOf(TransportState()) }
    // While the user drags the bar, show their target instead of the live position.
    var scrubFraction by remember { mutableStateOf<Float?>(null) }
    var openMenu by remember { mutableStateOf<OpenMenu?>(null) }

    LaunchedEffect(player) {
        while (true) {
            state = TransportState(
                positionMs = player.positionMs,
                durationMs = player.durationMs,
                playing = player.isPlaying,
                buffering = player.isBuffering,
                failed = player.hasFailed,
                audio = player.audioTracks(),
                subtitles = player.subtitleTracks(),
                diagnostic = player.diagnostic,
                surroundChannels = player.surroundChannels,
                videoSummary = player.videoSummary(),
                nowMs = System.currentTimeMillis(),
            )
            delay(250)
        }
    }
    // The controls hide themselves after a quiet spell: an open menu is not a quiet spell
    LaunchedEffect(openMenu) {
        while (openMenu != null) {
            onInteraction()
            delay(2_000)
        }
    }

    val duration = state.durationMs
    val liveFraction = if (duration > 0) (state.positionMs.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val shownMs = scrubFraction?.let { (it * duration).toLong() } ?: state.positionMs
    val endsAt = if (duration > 0) formatEndsAt(state.nowMs, duration - state.positionMs) else null
    val info = playerInfoParts(details, state.videoSummary, state.surroundChannels, endsAt)
    val audioCount = state.audio.count { it.supported }
    val subtitleCount = state.subtitles.count { it.supported }

    NeonPanel(
        onDragBy = { dx, dy ->
            onInteraction()
            onMovePanel(dx, dy)
        },
        backdrop = { FilmBackdrop(artworkUrls) },
        overlay = {
            when (openMenu) {
                OpenMenu.Audio -> TrackMenu(
                    title = "Audio",
                    entries = state.audio.map { track ->
                        MenuEntry(
                            label = if (track.supported) track.label else track.label + " (not supported)",
                            selected = track.selected,
                            enabled = track.supported,
                            onPick = { onSelectAudioTrack(track.ordinal) },
                        )
                    },
                    onClose = { openMenu = null },
                )
                OpenMenu.Subtitles -> TrackMenu(
                    title = "Subtitles",
                    entries = listOf(
                        MenuEntry("Off", state.subtitles.none { it.selected }, true) { onSelectSubtitleTrack(null) },
                    ) + state.subtitles.map { track ->
                        MenuEntry(
                            label = if (track.supported) track.label else track.label + " (not supported)",
                            selected = track.selected,
                            enabled = track.supported,
                            onPick = { onSelectSubtitleTrack(track.ordinal) },
                        )
                    },
                    onClose = { openMenu = null },
                )
                null -> {}
            }
        },
    ) {
        // Title and clock
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = state.diagnostic ?: title,
                style = if (state.diagnostic != null) {
                    TextStyle(color = Neon.Bad, fontSize = 14.sp)
                } else {
                    TextStyle(color = Neon.Text, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
                },
                maxLines = if (state.diagnostic != null) 4 else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(14.dp))
            Text(
                text = buildString {
                    if (state.failed) append("Playback error  ")
                    else if (state.buffering) append("Loading…  ")
                    append(formatPlaybackTime(shownMs))
                    if (duration > 0) append(" / ").append(formatPlaybackTime(duration))
                },
                style = TextStyle(color = Neon.Text.copy(alpha = 0.8f), fontSize = 15.sp, fontWeight = FontWeight.Medium),
                maxLines = 1,
            )
        }

        // Film information, wrapping onto a second line when the panel is narrow
        if (info.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                maxLines = 2,
            ) {
                info.forEach { part -> InfoChip(part, lit = part.startsWith("Ends at")) }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        NeonSeekBar(
            fraction = scrubFraction ?: liveFraction,
            enabled = duration > 0,
            onScrub = {
                scrubFraction = it
                onInteraction()
            },
            onScrubEnd = {
                scrubFraction?.let { fraction -> if (duration > 0) onSeekTo((fraction * duration).toLong()) }
                scrubFraction = null
            },
        )

        // Transport: skip back, play or pause, skip forward, and the way out
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            RoundEpisodeSkip(next = false, enabled = hasPrevious, onClick = {
                onInteraction()
                onPrevious()
            })
            RoundSkip("−10", onClick = { onSkip(-10) })
            Box(
                modifier = Modifier
                    .size(68.dp)
                    .clip(CircleShape)
                    .background(Neon.Cyan)
                    .clickable(onClick = onPlayPause),
                contentAlignment = Alignment.Center,
            ) {
                PlayPauseIcon(playing = state.playing, tint = Neon.Ink, modifier = Modifier.size(34.dp))
            }
            RoundSkip("+30", onClick = { onSkip(30) })
            RoundEpisodeSkip(next = true, enabled = hasNext, onClick = {
                onInteraction()
                onNext()
            })
            Spacer(modifier = Modifier.weight(1f))
            // For a minute after the app has resumed the film by itself, a way to start it over
            if (resumedFromMs > 0 && state.positionMs < resumedFromMs + 60_000L) {
                JvButton(label = "↺ Start over", onClick = {
                    onInteraction()
                    onStartOver()
                })
            }
            JvButton(label = "← Library", onClick = onStop)
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Track menus
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            TrackChip(
                kind = "Audio",
                value = state.audio.firstOrNull { it.selected }?.label ?: "—",
                enabled = audioCount > 1,
                onClick = { openMenu = OpenMenu.Audio },
                modifier = Modifier.weight(1f),
            )
            TrackChip(
                kind = "Subtitles",
                value = when {
                    subtitleCount == 0 -> "none"
                    else -> state.subtitles.firstOrNull { it.selected }?.label ?: "off"
                },
                enabled = subtitleCount > 0,
                onClick = { openMenu = OpenMenu.Subtitles },
                modifier = Modifier.weight(1f),
            )
        }
    }
}
