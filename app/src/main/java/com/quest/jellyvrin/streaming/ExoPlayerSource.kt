@file:OptIn(UnstableApi::class)

package com.quest.jellyvrin.streaming

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.common.PlaybackException
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * StreamSource backed by ExoPlayer (Media3) for HTTP/HLS/DASH video playback.
 * Uses the standard Android media stack for HTTP/HLS/DASH playback.
 */
class ExoPlayerSource(context: Context) : StreamSource {

    companion object {
        private const val TAG = "VirtualMonitor"
        private const val BUMPER_VOLUME = 0.1f
        private const val MAX_ERROR_RETRIES = 2
        private const val PROGRESS_BEFORE_RETRY_RESET_MS = 10_000L
        private const val STALL_REPORT_AFTER_S = 12L
        private const val STALL_CHECK_MS = 2_000L
    }

    /** Listens to the sound on its way to the speakers; the room's lights read the bass from it. */
    val bassMeter = BassMeter()

    // EXTENSION_RENDERER_MODE_ON keeps the platform (MediaCodec) decoders first and
    // falls back to the bundled FFmpeg audio decoder for codecs the Quest cannot
    // decode itself (AC3, E-AC3, DTS, TrueHD). Without it, direct-played files with
    // those tracks play video-only, silently.
    val player: ExoPlayer = ExoPlayer.Builder(
        context,
        object : DefaultRenderersFactory(context) {
            // The default audio path, with the bass meter added to it
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf(bassMeter))
                .build()
        }
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true),
    ).build()

    var isBumperPlaying: Boolean = false
        private set

    /** Called when ExoPlayer transitions to STATE_READY. Used by the activity
     *  to wire spatial audio and room acoustics to the player's audio session. */
    var onPlayerReady: (() -> Unit)? = null

    /** Called when real content (not a bumper) plays through to its end. */
    var onPlaybackEnded: (() -> Unit)? = null

    /** Called when real content fails and automatic recovery has been exhausted. */
    var onPlaybackFailed: (() -> Unit)? = null

    // Recovery attempts since playback last made real progress. Reaching STATE_READY is
    // not progress: a decoder that dies on its first frame gets there every time, and
    // counting from there retried for ever behind a "Loading" label.
    private var errorRetries = 0
    private var lastErrorPositionMs = Long.MIN_VALUE

    // What the video pipeline has done so far for the current film, for diagnostics
    private var bufferingSinceMs = 0L

    // A film that waits too long for its data is asked again (see StallRecovery)
    private val stallHandler = Handler(Looper.getMainLooper())
    private var stallRetries = 0
    private val stallWatch = object : Runnable {
        override fun run() {
            checkStall()
            stallHandler.postDelayed(this, STALL_CHECK_MS)
        }
    }
    private var videoDecoderName: String? = null
    private var firstFrameRendered = false
    private var videoCodecError: String? = null
    private var playerErrorCount = 0
    private var lastPlayerError: String? = null

    // Audio track to select once the tracks of the new media are known:
    // position among the file's audio tracks, or null to keep ExoPlayer's default.
    private var pendingAudioOrdinal: Int? = null

    // Same for subtitles: position among the text tracks, or null for none.
    private var pendingSubtitleOrdinal: Int? = null

    /** Subtitle to draw right now: its text, or a picture for image-based subtitles. Empty text and no picture clears it. */
    var onSubtitle: ((text: String, picture: android.graphics.Bitmap?) -> Unit)? = null

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    override val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _mediaInfo = MutableStateFlow<MediaInfo?>(null)
    override val mediaInfo: StateFlow<MediaInfo?> = _mediaInfo.asStateFlow()

    init {
        stallHandler.postDelayed(stallWatch, STALL_CHECK_MS)
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> {
                        if (bufferingSinceMs == 0L) bufferingSinceMs = android.os.SystemClock.elapsedRealtime()
                        _connectionState.value = ConnectionState.CONNECTING
                    }
                    Player.STATE_READY -> {
                        _connectionState.value = if (player.isPlaying) {
                            ConnectionState.PLAYING
                        } else {
                            ConnectionState.PAUSED
                        }
                        bufferingSinceMs = 0L
                        logStreamFormats()
                        onPlayerReady?.invoke()
                    }
                    Player.STATE_ENDED -> {
                        _connectionState.value = ConnectionState.DISCONNECTED
                        if (!isBumperPlaying) onPlaybackEnded?.invoke()
                    }
                    Player.STATE_IDLE -> {
                        _connectionState.value = ConnectionState.DISCONNECTED
                    }
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (player.playbackState == Player.STATE_READY) {
                    _connectionState.value = if (isPlaying) {
                        ConnectionState.PLAYING
                    } else {
                        ConnectionState.PAUSED
                    }
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    val currentTitle = _mediaInfo.value?.title
                        ?: player.mediaMetadata.title?.toString()
                        ?: player.currentMediaItem?.localConfiguration?.uri
                            ?.lastPathSegment
                        ?: "Unknown"
                    // Anamorphic video (DVD rips and some broadcasts) stores non-square
                    // pixels: the picture's real shape is the stored width times this ratio.
                    val pixelRatio = videoSize.pixelWidthHeightRatio.takeIf { it > 0f } ?: 1f
                    val displayWidth = Math.round(videoSize.width * pixelRatio)
                    _mediaInfo.value = MediaInfo(
                        title = currentTitle,
                        width = displayWidth,
                        height = videoSize.height,
                    )
                    Log.i(TAG, "Video size: ${videoSize.width}x${videoSize.height} " +
                        "pixelRatio=$pixelRatio -> shown as ${displayWidth}x${videoSize.height}")
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                applyPendingAudioSelection(tracks)
                applyPendingSubtitleSelection(tracks)
                val videoGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
                for (group in videoGroups) {
                    for (i in 0 until group.length) {
                        val f = group.getTrackFormat(i)
                        Log.i(TAG, "Video track: mime=${f.sampleMimeType} codecs=${f.codecs} " +
                            "${f.width}x${f.height} hdr=${f.colorInfo?.colorTransfer} " +
                            "handled=${group.isTrackSupported(i)} " +
                            "playable=${group.isTrackSupported(i, true)} selected=${group.isTrackSelected(i)} " +
                            "decoders=${describeVideoDecoders(f)}")
                    }
                }
                // A track that merely exceeds the decoder's declared limits is still played
                if (!isBumperPlaying && videoGroups.isNotEmpty() &&
                    videoGroups.none { g -> (0 until g.length).any { g.isTrackSupported(it, true) } }) {
                    val f = videoGroups.first().getTrackFormat(0)
                    Log.w(TAG, "No decoder on this device for the video track")
                    if (problem == null) {
                        problem = "No video decoder for ${f.sampleMimeType} ${f.codecs ?: ""} " +
                            "${f.width}x${f.height}. Decoders: ${describeVideoDecoders(f)}"
                    }
                }
                tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }.forEachIndexed { n, group ->
                    val f = group.getTrackFormat(0)
                    Log.i(TAG, "Text track #$n: mime=${f.sampleMimeType} codecs=${f.codecs} " +
                        "lang=${f.language} label=${f.label} supported=${group.isTrackSupported(0)} " +
                        "selected=${group.isSelected}")
                }
                val audioGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
                for (group in audioGroups) {
                    for (i in 0 until group.length) {
                        val f = group.getTrackFormat(i)
                        Log.i(TAG, "Audio track: mime=${f.sampleMimeType} codecs=${f.codecs} " +
                            "channels=${f.channelCount} lang=${f.language} " +
                            "supported=${group.isTrackSupported(i)} selected=${group.isTrackSelected(i)}")
                    }
                }
                if (audioGroups.isNotEmpty() && audioGroups.none { it.isSelected }) {
                    Log.w(TAG, "No playable audio track: none of the ${audioGroups.size} audio " +
                        "track(s) can be decoded on this device — playback will be silent")
                }
            }

            override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) {
                if (isBumperPlaying) return
                val text = cueGroup.cues.mapNotNull { it.text?.toString()?.trim() }
                    .filter { it.isNotEmpty() }.joinToString("\n")
                onSubtitle?.invoke(text, cueGroup.cues.firstNotNullOfOrNull { it.bitmap })
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.e(TAG, "ExoPlayer error: ${error.message}", error)
                val rootCause = generateSequence(error as Throwable) { it.cause }.last()
                lastPlayerError = "${error.errorCodeName}: ${rootCause.javaClass.simpleName} ${rootCause.message ?: ""}"
                playerErrorCount++
                // Only an error well past the previous one means the last recovery worked
                val positionMs = player.currentPosition
                if (positionMs > lastErrorPositionMs + PROGRESS_BEFORE_RETRY_RESET_MS) errorRetries = 0
                lastErrorPositionMs = positionMs
                // Most mid-film errors are transient (decoder lost its surface, network
                // blip). The player keeps its position, so preparing again resumes there.
                if (!isBumperPlaying && player.currentMediaItem != null &&
                    errorRetries < MAX_ERROR_RETRIES) {
                    errorRetries++
                    Log.w(TAG, "Recovering playback (attempt $errorRetries/$MAX_ERROR_RETRIES)")
                    player.prepare()
                    return
                }
                if (!isBumperPlaying && problem == null) {
                    problem = lastPlayerError
                }
                _connectionState.value = ConnectionState.ERROR
                if (!isBumperPlaying) onPlaybackFailed?.invoke()
            }
        })
    }

    private val pipelineWatcher = object : androidx.media3.exoplayer.analytics.AnalyticsListener {
        override fun onVideoDecoderInitialized(
            eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            videoDecoderName = decoderName
            Log.i(TAG, "Video decoder: $decoderName (init ${initializationDurationMs}ms)")
        }

        override fun onRenderedFirstFrame(
            eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
            output: Any,
            renderTimeMs: Long,
        ) {
            firstFrameRendered = true
        }

        override fun onVideoCodecError(
            eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
            videoCodecError: Exception,
        ) {
            Log.e(TAG, "Video codec error", videoCodecError)
            this@ExoPlayerSource.videoCodecError =
                "codec error: ${videoCodecError.javaClass.simpleName} ${videoCodecError.message ?: ""}"
        }
    }

    init {
        player.addAnalyticsListener(pipelineWatcher)
    }

    private fun applyPendingAudioSelection(tracks: Tracks) {
        val ordinal = pendingAudioOrdinal ?: return
        val audioGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        if (audioGroups.isEmpty()) return
        pendingAudioOrdinal = null
        val group = audioGroups.getOrNull(ordinal)
        if (group == null || group.length == 0 || !group.isTrackSupported(0)) {
            Log.w(TAG, "Requested audio track #$ordinal is not available; keeping the default")
            return
        }
        if (group.isSelected) return
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0))
            .build()
        Log.i(TAG, "Selected audio track #$ordinal (lang=${group.getTrackFormat(0).language})")
    }

    private fun logStreamFormats() {
        val videoFormat = player.videoFormat
        val audioFormat = player.audioFormat
        Log.i(TAG, "Stream video: ${videoFormat?.width}x${videoFormat?.height} " +
            "codec=${videoFormat?.codecs} bitrate=${videoFormat?.bitrate}")
        Log.i(TAG, "Stream audio: channels=${audioFormat?.channelCount} " +
            "sampleRate=${audioFormat?.sampleRate} codec=${audioFormat?.codecs} " +
            "bitrate=${audioFormat?.bitrate}")
    }

    /** Play bundled bumper videos in a loop at 50% volume until real content is selected. */
    fun playBumpers(context: Context, bumperResIds: List<Int>) {
        disconnect()
        if (bumperResIds.isEmpty()) return
        Log.i(TAG, "Playing ${bumperResIds.size} bumper(s) at 50% volume")
        val items = bumperResIds.map { resId ->
            val uri = Uri.parse("android.resource://${context.packageName}/$resId")
            MediaItem.fromUri(uri)
        }
        player.setMediaItems(items)
        player.repeatMode = Player.REPEAT_MODE_ALL
        player.volume = BUMPER_VOLUME
        player.prepare()
        player.play()
        isBumperPlaying = true
    }

    override fun connect(uri: String) {
        connect(uri, startPositionMs = 0, startPaused = false)
    }

    /** Connect with optional resume position. If startPaused, prepares but does not auto-play. */
    fun connect(
        uri: String,
        startPositionMs: Long,
        startPaused: Boolean,
        audioOrdinal: Int? = null,
        subtitleOrdinal: Int? = null,
        externalSubtitles: List<ExternalSubtitle> = emptyList(),
    ) {
        disconnect()
        errorRetries = 0
        lastErrorPositionMs = Long.MIN_VALUE
        bufferingSinceMs = 0L
        videoDecoderName = null
        firstFrameRendered = false
        videoCodecError = null
        playerErrorCount = 0
        lastPlayerError = null
        pendingAudioOrdinal = audioOrdinal
        pendingSubtitleOrdinal = subtitleOrdinal
        // Subtitles stay off unless one was asked for; the controls can turn them on later
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, subtitleOrdinal == null)
            .build()
        Log.i(TAG, "ExoPlayer connecting to: $uri (startAt=${startPositionMs}ms, paused=$startPaused)")
        _connectionState.value = ConnectionState.CONNECTING
        player.setMediaItem(
            MediaItem.Builder()
                .setUri(uri)
                .setSubtitleConfigurations(externalSubtitles.map { sub ->
                    MediaItem.SubtitleConfiguration.Builder(Uri.parse(sub.url))
                        .setMimeType(androidx.media3.common.MimeTypes.TEXT_VTT)
                        .setLanguage(sub.language)
                        .setLabel(sub.label)
                        .build()
                })
                .build()
        )
        if (startPositionMs > 0) {
            player.seekTo(startPositionMs)
        }
        player.repeatMode = Player.REPEAT_MODE_OFF
        player.volume = 1.0f
        player.prepare()
        if (!startPaused) {
            player.play()
        }
    }

    override fun disconnect() {
        player.stop()
        player.clearMediaItems()
        pendingAudioOrdinal = null
        pendingSubtitleOrdinal = null
        onSubtitle?.invoke("", null)
        surroundChannels = 0
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .build()
        isBumperPlaying = false
        _connectionState.value = ConnectionState.DISCONNECTED
        _mediaInfo.value = null
    }


    override fun attachSurface(surface: Surface) {
        player.setVideoSurface(surface)
    }

    override fun detachSurface() {
        player.setVideoSurface(null)
    }

    override fun play() {
        player.play()
    }

    override fun pause() {
        player.pause()
    }

    override fun togglePlayPause() {
        if (player.isPlaying) player.pause() else player.play()
    }

    override fun seekForward(seconds: Long) {
        player.seekTo(player.currentPosition + (seconds * 1000))
    }

    override fun seekBackward(seconds: Long) {
        player.seekTo((player.currentPosition - (seconds * 1000)).coerceAtLeast(0))
    }

    override fun stop() {
        disconnect()
    }

    // --- Transport state for the on-screen player controls ---

    val positionMs: Long get() = player.currentPosition.coerceAtLeast(0)

    /** Total duration, or 0 while unknown. */
    val durationMs: Long get() = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0

    val isPlaying: Boolean get() = player.playWhenReady && player.playbackState != Player.STATE_ENDED

    val isBuffering: Boolean get() = player.playbackState == Player.STATE_BUFFERING

    /**
     * First thing that went wrong with the current film, in words a bug report can
     * use. Kept through any fallback so the original cause is not overwritten.
     */
    val diagnostic: String?
        get() = problem ?: describeStall()

    private var problem: String? = null

    /** Forget the previous film's problem; call when a new film starts. */
    fun clearDiagnostic() { problem = null }

    /**
     * A film that sits on "Loading" without failing: say how far the video pipeline
     * got, which is what tells a stuck decoder from a stream that never arrives.
     */
    private fun describeStall(): String? {
        if (isBumperPlaying || bufferingSinceMs == 0L || player.playbackState != Player.STATE_BUFFERING) return null
        val stuckS = (android.os.SystemClock.elapsedRealtime() - bufferingSinceMs) / 1000
        if (stuckS < STALL_REPORT_AFTER_S) return null
        val f = player.videoFormat
        val video = if (f == null) "no video format yet"
            else "${f.sampleMimeType} ${f.codecs ?: ""} ${f.width}x${f.height} hdr=${f.colorInfo?.colorTransfer ?: "-"}"
        val bufferedS = (player.bufferedPosition - player.currentPosition).coerceAtLeast(0) / 1000
        return "Stuck ${stuckS}s. $video | decoder=${videoDecoderName ?: "none started"} " +
            "| first frame=${if (firstFrameRendered) "yes" else "no"} | buffered=${bufferedS}s " +
            "| errors=$playerErrorCount ${lastPlayerError ?: ""} ${videoCodecError ?: ""}"
    }

    /** Every couple of seconds: has the film been waiting for its data long enough to ask for it again? */
    private fun checkStall() {
        if (isBumperPlaying || player.playbackState != Player.STATE_BUFFERING || bufferingSinceMs == 0L) {
            stallRetries = 0
            return
        }
        val stuckS = (android.os.SystemClock.elapsedRealtime() - bufferingSinceMs) / 1000
        when (StallRecovery.next(stuckS, stallRetries, player.playWhenReady)) {
            StallRecovery.Action.SEEK_AGAIN -> {
                stallRetries++
                Log.w(TAG, "Waiting for data for ${stuckS}s: jumping again to ${player.currentPosition}ms (try $stallRetries)")
                player.seekTo(player.currentPosition)
            }
            StallRecovery.Action.LOAD_AGAIN -> {
                stallRetries++
                Log.w(TAG, "Still waiting after ${stuckS}s: loading the film again at ${player.currentPosition}ms (try $stallRetries)")
                val item = player.currentMediaItem
                if (item != null) {
                    player.setMediaItem(item, player.currentPosition)
                    player.prepare()
                }
            }
            StallRecovery.Action.NONE -> {}
        }
    }

    /** The headset's decoders for this format and whether each accepts it. */
    private fun describeVideoDecoders(format: androidx.media3.common.Format): String {
        val mime = format.sampleMimeType ?: return "unknown format"
        return try {
            val infos = androidx.media3.exoplayer.mediacodec.MediaCodecUtil.getDecoderInfos(mime, false, false)
            if (infos.isEmpty()) "none"
            else infos.joinToString { "${it.name}(${if (it.isFormatSupported(format)) "ok" else "refuses"})" }
        } catch (e: Exception) {
            "query failed: ${e.message}"
        }
    }

    /**
     * Channels handed to the headset's surround renderer (6 for 5.1, 8 for 7.1), or 0
     * when the sound is plain stereo or mono. Set by whoever wires the spatial audio.
     */
    @Volatile var surroundChannels: Int = 0

    /** True once playback has failed for good (recovery exhausted). */
    val hasFailed: Boolean get() = player.playerError != null

    fun seekTo(positionMs: Long) {
        val max = durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE
        player.seekTo(positionMs.coerceIn(0, max))
    }

    /** Audio tracks of the current media, in file order. */
    fun audioTracks(): List<AudioTrackInfo> =
        player.currentTracks.groups
            .filter { it.type == C.TRACK_TYPE_AUDIO && it.length > 0 }
            .mapIndexed { ordinal, group ->
                AudioTrackInfo(
                    ordinal = ordinal,
                    label = describeAudioFormat(group.getTrackFormat(0)),
                    selected = group.isSelected,
                    supported = group.isTrackSupported(0),
                )
            }

    /** Switch to the audio track at [ordinal] (as listed by [audioTracks]). False when it cannot be played. */
    fun selectAudioTrack(ordinal: Int): Boolean {
        val group = player.currentTracks.groups
            .filter { it.type == C.TRACK_TYPE_AUDIO && it.length > 0 }
            .getOrNull(ordinal) ?: return false
        if (!group.isTrackSupported(0)) return false
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0))
            .build()
        Log.i(TAG, "Audio track switched to #$ordinal: ${describeAudioFormat(group.getTrackFormat(0))}")
        return true
    }

    private fun textGroups() =
        player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT && it.length > 0 }

    private fun subtitlesDisabled() =
        player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)

    private fun applyPendingSubtitleSelection(tracks: Tracks) {
        val ordinal = pendingSubtitleOrdinal ?: return
        val groups = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT && it.length > 0 }
        if (groups.isEmpty()) return
        pendingSubtitleOrdinal = null
        val group = groups.getOrNull(ordinal)
        if (group == null || !group.isTrackSupported(0)) {
            Log.w(TAG, "Requested subtitle track #$ordinal is not available; subtitles stay off")
            selectSubtitle(null)
            return
        }
        selectSubtitle(group)
        Log.i(TAG, "Subtitle track #$ordinal selected: ${describeSubtitleFormat(group.getTrackFormat(0))}")
    }

    private fun selectSubtitle(group: Tracks.Group?) {
        val builder = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, group == null)
        if (group != null) builder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, 0))
        player.trackSelectionParameters = builder.build()
        if (group == null) onSubtitle?.invoke("", null)
    }

    /** Subtitle tracks of the current media: those in the file, then the separate files. */
    fun subtitleTracks(): List<SubtitleTrackInfo> {
        val off = subtitlesDisabled()
        return textGroups().mapIndexed { ordinal, group ->
            SubtitleTrackInfo(
                ordinal = ordinal,
                label = describeSubtitleFormat(group.getTrackFormat(0)),
                selected = !off && group.isSelected,
                supported = group.isTrackSupported(0),
            )
        }
    }

    /** Show the subtitle track at [ordinal] (as listed by [subtitleTracks]), or none when it is null. */
    fun selectSubtitleTrack(ordinal: Int?) {
        if (ordinal == null) {
            selectSubtitle(null)
            Log.i(TAG, "Subtitles: off")
            return
        }
        val group = textGroups().getOrNull(ordinal) ?: return
        if (!group.isTrackSupported(0)) return
        selectSubtitle(group)
        Log.i(TAG, "Subtitles: ${describeSubtitleFormat(group.getTrackFormat(0))}")
    }

    /** "4K · HEVC · HDR" style summary of the picture being decoded, or null before it is known. */
    fun videoSummary(): String? {
        val f = player.videoFormat ?: return null
        return describeVideo(f.width, f.height, f.sampleMimeType, f.colorInfo?.colorTransfer)
    }

    /** Release the ExoPlayer instance. Call from Activity.onDestroy(). */
    fun release() {
        player.release()
    }
}

/** One audio track of the playing media, as offered by the player controls. */
data class AudioTrackInfo(
    val ordinal: Int,
    val label: String,
    val selected: Boolean,
    val supported: Boolean,
)

/** "French · E-AC3 5.1" style label from the pieces a track declares. */
fun describeAudioTrack(language: String?, title: String?, mimeType: String?, channels: Int): String {
    val lang = language?.takeIf { it.isNotBlank() && it != "und" }?.let { code ->
        val name = java.util.Locale(code).displayLanguage
        if (name.isBlank() || name.equals(code, ignoreCase = true)) code.uppercase()
        else name.replaceFirstChar { it.uppercase() }
    }
    val codec = when (mimeType) {
        "audio/ac3" -> "AC3"
        "audio/eac3", "audio/eac3-joc" -> "E-AC3"
        "audio/vnd.dts" -> "DTS"
        "audio/vnd.dts.hd" -> "DTS-HD"
        "audio/true-hd" -> "TrueHD"
        "audio/mp4a-latm" -> "AAC"
        "audio/mpeg" -> "MP3"
        "audio/opus" -> "Opus"
        "audio/flac" -> "FLAC"
        "audio/vorbis" -> "Vorbis"
        null -> null
        else -> mimeType.substringAfter('/').uppercase()
    }
    val layout = when (channels) {
        1 -> "Mono"
        2 -> "Stereo"
        6 -> "5.1"
        8 -> "7.1"
        else -> if (channels > 0) "$channels ch" else null
    }
    val format = listOfNotNull(codec, layout).joinToString(" ")
    val parts = listOfNotNull(lang ?: title?.takeIf { it.isNotBlank() }, format.takeIf { it.isNotBlank() })
    return parts.joinToString(" · ").ifBlank { "Audio" }
}

private fun describeAudioFormat(format: androidx.media3.common.Format): String =
    describeAudioTrack(format.language, format.label, format.sampleMimeType, format.channelCount)

/** One subtitle track of the playing media, as offered by the player controls. */
data class SubtitleTrackInfo(
    val ordinal: Int,
    val label: String,
    val selected: Boolean,
    val supported: Boolean,
)

/** "French · SRT" style label for a subtitle track. */
fun describeSubtitleTrack(language: String?, title: String?, mimeType: String?): String {
    val lang = language?.takeIf { it.isNotBlank() && it != "und" }?.let { code ->
        val name = java.util.Locale(code).displayLanguage
        if (name.isBlank() || name == code) code.uppercase()
        else name.replaceFirstChar { it.uppercase() }
    }
    val kind = when (mimeType) {
        "application/x-subrip" -> "SRT"
        "text/x-ssa" -> "ASS"
        "text/vtt" -> "VTT"
        "application/pgs" -> "PGS"
        "application/vobsub" -> "VobSub"
        "application/dvbsubs" -> "DVB"
        "application/ttml+xml" -> "TTML"
        else -> null
    }
    val name = listOfNotNull(lang, title?.takeIf { it.isNotBlank() && it != lang }).joinToString(" ")
    return listOfNotNull(name.takeIf { it.isNotBlank() }, kind).joinToString(" · ").ifBlank { "Subtitles" }
}

private fun describeSubtitleFormat(format: androidx.media3.common.Format): String =
    describeSubtitleTrack(
        format.language,
        format.label,
        // Tracks parsed while reading the file report a generic type and keep the real one in codecs
        format.codecs?.takeIf { it.contains("/") } ?: format.sampleMimeType,
    )

/** "4K · HEVC · HDR" from what the decoder reports. [colorTransfer] is a C.COLOR_TRANSFER_* value. */
fun describeVideo(width: Int, height: Int, mimeType: String?, colorTransfer: Int?): String? {
    val size = when {
        width <= 0 || height <= 0 -> null
        width >= 3800 || height >= 2000 -> "4K"
        width >= 2500 || height >= 1400 -> "1440p"
        width >= 1900 || height >= 1000 -> "1080p"
        width >= 1200 || height >= 700 -> "720p"
        else -> "${height}p"
    }
    val codec = when (mimeType) {
        "video/hevc" -> "HEVC"
        "video/avc" -> "H.264"
        "video/av01" -> "AV1"
        "video/x-vnd.on2.vp9" -> "VP9"
        "video/dolby-vision" -> "Dolby Vision"
        "video/mpeg2" -> "MPEG-2"
        null -> null
        else -> mimeType.substringAfter("/").uppercase()
    }
    // 6 = SMPTE ST 2084 (HDR10), 7 = HLG
    val hdr = when (colorTransfer) { 6 -> "HDR"; 7 -> "HLG"; else -> null }
    return listOfNotNull(size, codec, hdr).joinToString(" · ").ifBlank { null }
}
