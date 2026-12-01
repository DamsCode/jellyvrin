package com.quest.jellyvrin.streaming

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import org.jellyfin.sdk.Jellyfin
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.itemsApi
import org.jellyfin.sdk.api.client.extensions.playStateApi
import org.jellyfin.sdk.api.client.extensions.quickConnectApi
import org.jellyfin.sdk.api.client.extensions.systemApi
import org.jellyfin.sdk.api.client.extensions.tvShowsApi
import org.jellyfin.sdk.api.client.extensions.userApi
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import org.jellyfin.sdk.api.client.extensions.userViewsApi
import org.jellyfin.sdk.createJellyfin
import org.jellyfin.sdk.model.ClientInfo
import org.jellyfin.sdk.model.api.AuthenticateUserByName
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ItemSortBy
import org.jellyfin.sdk.model.api.MediaStreamType
import org.jellyfin.sdk.model.api.PlayMethod
import org.jellyfin.sdk.model.api.PlaybackOrder
import org.jellyfin.sdk.model.api.PlaybackProgressInfo
import org.jellyfin.sdk.model.api.PlaybackStartInfo
import org.jellyfin.sdk.model.api.PlaybackStopInfo
import org.jellyfin.sdk.model.api.QuickConnectDto
import org.jellyfin.sdk.model.api.RepeatMode
import org.jellyfin.sdk.model.api.UpdateUserItemDataDto
import java.util.UUID

enum class AuthState {
    DISCONNECTED,
    QUICK_CONNECT_PENDING,
    AUTHENTICATED,
    ERROR,
}

data class JellyfinItem(
    val id: UUID,
    val name: String,
    val type: BaseItemKind,
    val isFolder: Boolean,
    val playbackPositionTicks: Long = 0,
    val runTimeTicks: Long = 0,
) {
    fun toJson() = JSONObject().apply {
        put("id", id.toString())
        put("name", name)
        put("type", type.name)
        put("isFolder", isFolder)
        put("playbackPositionTicks", playbackPositionTicks)
        put("runTimeTicks", runTimeTicks)
    }

    companion object {
        fun fromJson(json: JSONObject) = JellyfinItem(
            id = UUID.fromString(json.getString("id")),
            name = json.getString("name"),
            type = BaseItemKind.valueOf(json.getString("type")),
            isFolder = json.getBoolean("isFolder"),
            playbackPositionTicks = json.optLong("playbackPositionTicks", 0),
            runTimeTicks = json.optLong("runTimeTicks", 0),
        )
    }
}

/**
 * Thin wrapper around the Jellyfin SDK for Quick Connect authentication,
 * library browsing, and stream URL construction.
 */
class JellyfinClient(private val context: Context) {

    companion object {
        private const val TAG = "VirtualMonitor"
        private const val PREFS_NAME = "jellyfin_credentials"
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_ACCESS_TOKEN = "access_token"
        private const val KEY_USER_ID = "user_id"

        // Fallback only — used when local network discovery finds no server.
        const val DEFAULT_SERVER_URL = "http://jellyfin.local:8096"

        // Local server discovery (SDK UDP broadcast, port 7359) timeout.
        private const val DISCOVERY_TIMEOUT_MS = 3_000

        private const val QUICK_CONNECT_POLL_MS = 5_000L

        // The server forgets a Quick Connect code after a while; asking about it longer is pointless
        private const val QUICK_CONNECT_LIFETIME_MS = 9 * 60_000L
        // Polls in a row that may fail (the network blinking, the headset waking up) before giving up
        private const val MAX_POLL_FAILURES = 24
        private const val KEY_QC_URL = "quick_connect_url"
        private const val KEY_QC_SECRET = "quick_connect_secret"
        private const val KEY_QC_CODE = "quick_connect_code"
        private const val KEY_QC_AT = "quick_connect_started_at"
        private const val KEY_CACHED_LIBRARIES = "cached_libraries"
        private const val KEY_CACHED_ITEMS = "cached_items"
    }

    private val jellyfin: Jellyfin = createJellyfin {
        clientInfo = ClientInfo("JellyVRin", com.quest.jellyvrin.BuildConfig.VERSION_NAME)
        this.context = this@JellyfinClient.context
    }

    private val clientScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var quickConnectJob: Job? = null

    @Volatile private var api: ApiClient? = null
    @Volatile private var userId: UUID? = null
    private var baseUrl: String? = null
    @Volatile private var accessToken: String? = null

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _authState = MutableStateFlow(AuthState.DISCONNECTED)
    val authState: StateFlow<AuthState> = _authState.asStateFlow()

    private val _quickConnectCode = MutableStateFlow<String?>(null)
    val quickConnectCode: StateFlow<String?> = _quickConnectCode.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    // Active/discovered Jellyfin server URL, surfaced to the UI. Null until a
    // saved session is restored or local discovery finds a server.
    private val _serverUrl = MutableStateFlow<String?>(null)
    val serverUrl: StateFlow<String?> = _serverUrl.asStateFlow()

    private val _cachedLibraries = MutableStateFlow<List<JellyfinItem>?>(null)
    val cachedLibraries: StateFlow<List<JellyfinItem>?> = _cachedLibraries.asStateFlow()

    private val _cachedItems = MutableStateFlow<Map<UUID, List<JellyfinItem>>>(emptyMap())
    val cachedItems: StateFlow<Map<UUID, List<JellyfinItem>>> = _cachedItems.asStateFlow()

    init {
        // Restore saved credentials if available
        val savedUrl = prefs.getString(KEY_BASE_URL, null)
        val savedToken = prefs.getString(KEY_ACCESS_TOKEN, null)
        val savedUserId = prefs.getString(KEY_USER_ID, null)
        if (savedUrl != null && savedToken != null && savedUserId != null) {
            baseUrl = savedUrl
            _serverUrl.value = savedUrl
            accessToken = savedToken
            userId = UUID.fromString(savedUserId)
            api = jellyfin.createApi(baseUrl = savedUrl, accessToken = savedToken)
            _authState.value = AuthState.AUTHENTICATED
            Log.i(TAG, "Restored Jellyfin session for $savedUrl")

            // Restore cached library data from disk for instant browsing
            restoreCacheFromDisk()
        }
    }

    /**
     * Scan the local network for a Jellyfin server and remember the first one
     * found, so the UI can display it before the user connects. Safe to call
     * repeatedly (e.g. when the connect prompt appears). Keeps any previously
     * known URL if this scan finds nothing.
     */
    suspend fun discoverServer() {
        _serverUrl.value = discoverServerUrl() ?: _serverUrl.value
    }

    /**
     * Discover a Jellyfin server on the local network via the SDK's UDP
     * broadcast (LocalServerDiscovery.DISCOVERY_PORT, 7359). Returns the first
     * responding server's address, or null if none answer within [timeoutMs].
     */
    suspend fun discoverServerUrl(timeoutMs: Int = DISCOVERY_TIMEOUT_MS): String? =
        withContext(Dispatchers.IO) {
            try {
                val server = jellyfin.discovery.discoverLocalServers(timeoutMs, 1).firstOrNull()
                if (server != null) {
                    Log.i(TAG, "Discovered Jellyfin server: ${server.name} @ ${server.address}")
                } else {
                    Log.w(TAG, "No Jellyfin server found on the local network")
                }
                server?.address
            } catch (e: Exception) {
                Log.w(TAG, "Local server discovery failed", e)
                null
            }
        }

    /**
     * Initiate Quick Connect authentication.
     * Displays a code for the user to enter at their Jellyfin server's Quick Connect page,
     * then polls until authorized.
     *
     * When [serverUrl] is null, resolves the server from a prior discovery, then
     * scans the local network, falling back to [DEFAULT_SERVER_URL] only if
     * nothing is found.
     */
    suspend fun startQuickConnect(serverUrl: String? = null) {
        _authState.value = AuthState.QUICK_CONNECT_PENDING
        _errorMessage.value = null
        _quickConnectCode.value = null

        // The wait for the code to be entered belongs to the client, not to whoever asked: the panel that shows the code
        // can be closed, and the wait must go on (see [resumePendingQuickConnect] for when the app itself is stopped).
        quickConnectJob?.cancel()
        val job = clientScope.launch {
            // Resolve the server: explicit arg > already-discovered > discover now > fallback.
            val url = serverUrl ?: _serverUrl.value ?: discoverServerUrl() ?: DEFAULT_SERVER_URL
            _serverUrl.value = url
            try {
                val client = jellyfin.createApi(baseUrl = url)

                // Check if Quick Connect is enabled
                val enabledResponse = withContext(Dispatchers.IO) {
                    client.quickConnectApi.getQuickConnectEnabled()
                }
                if (!enabledResponse.content) {
                    _errorMessage.value = "Quick Connect is not enabled on this server"
                    _authState.value = AuthState.ERROR
                    return@launch
                }

                // Initiate Quick Connect session
                val qcResult = withContext(Dispatchers.IO) {
                    client.quickConnectApi.initiateQuickConnect()
                }.content
                _quickConnectCode.value = qcResult.code
                Log.i(TAG, "Quick Connect code: ${qcResult.code}")
                // Written down so that the wait survives the app being stopped (the headset going to sleep)
                prefs.edit()
                    .putString(KEY_QC_URL, url)
                    .putString(KEY_QC_SECRET, qcResult.secret)
                    .putString(KEY_QC_CODE, qcResult.code)
                    .putLong(KEY_QC_AT, System.currentTimeMillis())
                    .apply()

                completeQuickConnect(client, url, qcResult, System.currentTimeMillis())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failQuickConnect(e)
            }
        }
        quickConnectJob = job
        job.join()
    }

    /**
     * The headset went to sleep while a Quick Connect code was showing and the app was started afresh: pick the wait up
     * again with the code it had (still valid for a few minutes on the server), so that a code entered on the phone in the
     * meantime signs in. Returns false when there was nothing to pick up.
     */
    fun resumePendingQuickConnect(): Boolean {
        val url = prefs.getString(KEY_QC_URL, null)
        val secret = prefs.getString(KEY_QC_SECRET, null)
        val code = prefs.getString(KEY_QC_CODE, null)
        val startedAt = prefs.getLong(KEY_QC_AT, 0L)
        if (url == null || secret == null || code == null) return false
        if (_authState.value != AuthState.DISCONNECTED || System.currentTimeMillis() - startedAt > QUICK_CONNECT_LIFETIME_MS) {
            if (_authState.value == AuthState.DISCONNECTED) clearPendingQuickConnect()
            return false
        }
        Log.i(TAG, "Picking up the Quick Connect that was waiting (code $code)")
        _errorMessage.value = null
        _serverUrl.value = url
        _quickConnectCode.value = code
        _authState.value = AuthState.QUICK_CONNECT_PENDING
        quickConnectJob?.cancel()
        quickConnectJob = clientScope.launch {
            try {
                val client = jellyfin.createApi(baseUrl = url)
                val state = withContext(Dispatchers.IO) {
                    client.quickConnectApi.getQuickConnectState(secret = secret)
                }.content
                completeQuickConnect(client, url, state, startedAt)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failQuickConnect(e)
            }
        }
        return true
    }

    /** Wait until the code has been entered on another device, then trade the secret for a session. */
    private suspend fun completeQuickConnect(
        client: ApiClient,
        url: String,
        first: org.jellyfin.sdk.model.api.QuickConnectResult,
        startedAt: Long,
    ) {
        var qcResult = first
        var failures = 0
        while (!qcResult.authenticated) {
            delay(QUICK_CONNECT_POLL_MS)
            if (System.currentTimeMillis() - startedAt > QUICK_CONNECT_LIFETIME_MS) {
                throw IllegalStateException("The Quick Connect code has expired: press Connect again")
            }
            try {
                qcResult = withContext(Dispatchers.IO) {
                    client.quickConnectApi.getQuickConnectState(secret = qcResult.secret)
                }.content
                failures = 0
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A network that blinks must not lose the code: give up only if it keeps failing
                if (++failures > MAX_POLL_FAILURES) throw e
                Log.w(TAG, "Quick Connect poll failed ($failures), trying again", e)
            }
        }

        // Exchange secret for access token
        val authResult = withContext(Dispatchers.IO) {
            client.userApi.authenticateWithQuickConnect(
                data = QuickConnectDto(secret = qcResult.secret),
            )
        }.content

        client.update(accessToken = authResult.accessToken)
        api = client
        baseUrl = url
        accessToken = authResult.accessToken
        userId = authResult.user?.id
        _quickConnectCode.value = null

        // Persist for next launch
        prefs.edit()
            .putString(KEY_BASE_URL, url)
            .putString(KEY_ACCESS_TOKEN, authResult.accessToken)
            .putString(KEY_USER_ID, authResult.user?.id.toString())
            .remove(KEY_QC_URL).remove(KEY_QC_SECRET).remove(KEY_QC_CODE).remove(KEY_QC_AT)
            .apply()

        _authState.value = AuthState.AUTHENTICATED
        Log.i(TAG, "Quick Connect authenticated: ${authResult.user?.name} @ $url")
        prefetchLibraryContent()
    }

    private fun failQuickConnect(e: Exception) {
        Log.e(TAG, "Quick Connect failed", e)
        clearPendingQuickConnect()
        _quickConnectCode.value = null
        _errorMessage.value = "${e.javaClass.simpleName}: ${e.message}"
        _authState.value = AuthState.ERROR
    }

    private fun clearPendingQuickConnect() {
        prefs.edit().remove(KEY_QC_URL).remove(KEY_QC_SECRET).remove(KEY_QC_CODE).remove(KEY_QC_AT).apply()
    }

    /** Disconnect and clear saved credentials. */
    fun disconnect() {
        quickConnectJob?.cancel()
        quickConnectJob = null
        api = null
        userId = null
        baseUrl = null
        accessToken = null
        prefs.edit().clear().apply()
        _quickConnectCode.value = null
        _authState.value = AuthState.DISCONNECTED
        _errorMessage.value = null
        _cachedLibraries.value = null
        _cachedItems.value = emptyMap()
        prefs.edit()
            .remove(KEY_CACHED_LIBRARIES)
            .remove(KEY_CACHED_ITEMS)
            .apply()
        Log.i(TAG, "Jellyfin disconnected")
    }

    /**
     * Pre-fetch top-level libraries and their immediate children in the background.
     * Called after authentication so the browse panel can display content instantly.
     */
    suspend fun prefetchLibraryContent() {
        Log.i(TAG, "Prefetching library content...")
        val libraries = getLibraries()
        if (libraries.isEmpty()) {
            Log.w(TAG, "Prefetch: no libraries found")
            return
        }
        _cachedLibraries.value = libraries
        Log.i(TAG, "Prefetch: cached ${libraries.size} libraries")

        val items = mutableMapOf<UUID, List<JellyfinItem>>()
        for (library in libraries) {
            val children = getItems(library.id)
            items[library.id] = children
            Log.i(TAG, "Prefetch: cached ${children.size} items for '${library.name}'")
        }
        _cachedItems.value = items
        saveCacheToDisk(libraries, items)
        Log.i(TAG, "Prefetch complete: ${libraries.size} libraries, ${items.values.sumOf { it.size }} total items")
    }

    /** Fetch top-level library views (Movies, TV Shows, etc.). */
    suspend fun getLibraries(): List<JellyfinItem> {
        val client = api ?: return emptyList()
        return try {
            withContext(Dispatchers.IO) {
                val response = client.userViewsApi.getUserViews()
                response.content.items?.map { it.toJellyfinItem() } ?: emptyList()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to fetch libraries", e)
            emptyList()
        }
    }

    /** Fetch items within a parent container (library, series, season, folder). */
    suspend fun getItems(parentId: UUID): List<JellyfinItem> {
        val client = api ?: return emptyList()
        return try {
            withContext(Dispatchers.IO) {
                val response = client.itemsApi.getItems(
                    userId = userId,
                    parentId = parentId,
                    sortBy = listOf(ItemSortBy.SORT_NAME),
                    includeItemTypes = listOf(
                        BaseItemKind.MOVIE,
                        BaseItemKind.SERIES,
                        BaseItemKind.SEASON,
                        BaseItemKind.EPISODE,
                        BaseItemKind.FOLDER,
                        BaseItemKind.COLLECTION_FOLDER,
                        BaseItemKind.BOX_SET,
                    ),
                )
                response.content.items?.map { it.toJellyfinItem() } ?: emptyList()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to fetch items for $parentId", e)
            emptyList()
        }
    }

    /** Construct a direct stream URL for a playable item. */
    fun getStreamUrl(itemId: UUID): String {
        return "${baseUrl}/Videos/$itemId/stream?static=true&api_key=$accessToken"
    }

    /** Where to find the artwork of an item (see [artworkUrls]); empty when not signed in. */
    fun getArtworkUrls(itemId: UUID): List<String> =
        baseUrl?.let { artworkUrls(it, itemId, accessToken) } ?: emptyList()

    /**
     * The URL of the poster to show for [itemId], at most [maxWidth] wide: the item's own, or its series' for an
     * episode (an episode's own picture is a still from the film, not a poster). Null while not signed in.
     */
    suspend fun getPosterUrl(itemId: UUID, maxWidth: Int): String? {
        val base = baseUrl ?: return null
        var posterId = itemId
        val client = api
        if (client != null) {
            try {
                val item = withContext(Dispatchers.IO) { client.userLibraryApi.getItem(itemId, userId).content }
                if (item.type == BaseItemKind.EPISODE) item.seriesId?.let { posterId = it }
            } catch (e: Exception) {
                Log.w(TAG, "Poster: could not look up $itemId, using its own picture: ${e.message}")
            }
        }
        return posterUrl(base, posterId, accessToken, maxWidth)
    }

    /**
     * The episodes before and after [itemId] in its series, across seasons: the server returns the episode with those next to
     * it. None for a film, for anything that is not an episode, or when the server cannot be asked.
     */
    suspend fun neighboursOf(itemId: UUID): Neighbours {
        val client = api ?: return Neighbours.NONE
        return try {
            withContext(Dispatchers.IO) {
                val dto = client.userLibraryApi.getItem(itemId, userId).content
                val seriesId = dto.seriesId
                if (dto.type != BaseItemKind.EPISODE || seriesId == null) return@withContext Neighbours.NONE
                val episodes = client.tvShowsApi.getEpisodes(seriesId = seriesId, userId = userId, adjacentTo = itemId).content.items
                neighboursIn(episodes.map { it.id }, itemId)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not look up the neighbours of $itemId: ${e.message}")
            Neighbours.NONE
        }
    }

    /** Construct a poster image URL for an item. */
    fun getImageUrl(itemId: UUID): String? {
        val url = baseUrl ?: return null
        return "${url}/Items/$itemId/Images/Primary?maxWidth=300&quality=80&api_key=$accessToken"
    }

    /** Fetch a single item with fresh userData from the server. */
    suspend fun getItemFresh(itemId: UUID): JellyfinItem? {
        val client = api ?: return null
        return try {
            withContext(Dispatchers.IO) {
                val response = client.userLibraryApi.getItem(itemId, userId)
                val item = response.content.toJellyfinItem()
                Log.i(TAG, "Fresh item '${item.name}': positionTicks=${item.playbackPositionTicks} runTimeTicks=${item.runTimeTicks}")
                item
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to fetch fresh item $itemId", e)
            null
        }
    }

    // --- Web client session + playback hand-off ---

    /**
     * Everything the Jellyfin web client needs to start already signed in with
     * the app's session. Null when not authenticated or the server is unreachable.
     */
    suspend fun webSession(): WebSession? {
        val client = api ?: return null
        val url = baseUrl ?: return null
        val token = accessToken ?: return null
        val uid = userId ?: return null
        return try {
            withContext(Dispatchers.IO) {
                val info = client.systemApi.getPublicSystemInfo().content
                val serverId = info.id ?: return@withContext null
                WebSession(
                    baseUrl = url.trimEnd('/'),
                    accessToken = token,
                    userId = uid.toString().replace("-", ""),
                    serverId = serverId,
                    serverName = info.serverName ?: "Jellyfin",
                    deviceId = client.deviceInfo.id,
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to build web session", e)
            null
        }
    }

    /**
     * Switch the app to the account the web client is using, when it differs
     * (the web client has its own login screen). No-op when already in sync.
     */
    @Synchronized
    fun adoptSession(token: String, userIdRaw: String?) {
        val url = baseUrl ?: return
        val newUserId = userIdRaw?.let { parseUuid(it) } ?: userId ?: return
        if (token == accessToken && newUserId == userId) return
        api = jellyfin.createApi(baseUrl = url, accessToken = token)
        accessToken = token
        userId = newUserId
        prefs.edit()
            .putString(KEY_BASE_URL, url)
            .putString(KEY_ACCESS_TOKEN, token)
            .putString(KEY_USER_ID, newUserId.toString())
            .apply()
        Log.i(TAG, "Adopted the web client's session (user $newUserId)")
    }

    /**
     * Look up what a play request refers to: the item, whether it is a video the
     * native player should take, and which audio track to select. [requestedAudioIndex]
     * is Jellyfin's stream index; when null the server's per-user default is used.
     */
    suspend fun resolvePlayback(
        itemId: UUID,
        requestedAudioIndex: Int?,
        requestedSubtitleIndex: Int? = null,
    ): PlaybackTarget? {
        val client = api ?: return null
        return try {
            withContext(Dispatchers.IO) {
                val dto = client.userLibraryApi.getItem(itemId, userId).content
                val source = dto.mediaSources?.firstOrNull()
                val streams = source?.mediaStreams ?: dto.mediaStreams ?: emptyList()
                val audio = streams
                    .filter { it.type == MediaStreamType.AUDIO && !it.isExternal }
                    .sortedBy { it.index }
                val wanted = requestedAudioIndex ?: source?.defaultAudioStreamIndex
                val ordinal = audio.indexOfFirst { it.index == wanted }.takeIf { it >= 0 }
                // Subtitles the player will see, in its order: those inside the file first,
                // then the separate text files, which are handed to it one by one.
                val subs = streams.filter { it.type == MediaStreamType.SUBTITLE }.sortedBy { it.index }
                val internalSubs = subs.filter { !it.isExternal }
                val externalSubs = subs.filter { it.isExternal && it.isTextSubtitleStream }
                val sourceId = source?.id ?: itemId.toString().replace("-", "")
                val sideloaded = externalSubs.map { s ->
                    ExternalSubtitle(
                        url = "${baseUrl}/Videos/$itemId/$sourceId/Subtitles/${s.index}/0/Stream.vtt?api_key=$accessToken",
                        language = s.language,
                        label = s.title ?: s.displayTitle,
                    )
                }
                // When the web client names no track, the server's choice for this user applies
                // (their subtitle mode and language, or the file's default track), as for audio.
                // -1 is the web client's way of saying "no subtitles"
                val wantedSubtitle = requestedSubtitleIndex ?: source?.defaultSubtitleStreamIndex
                val subtitleOrdinal = wantedSubtitle?.takeIf { it >= 0 }?.let { index ->
                    val inFile = internalSubs.indexOfFirst { it.index == index }
                    val beside = externalSubs.indexOfFirst { it.index == index }
                    when {
                        inFile >= 0 -> inFile
                        beside >= 0 -> internalSubs.size + beside
                        else -> null
                    }
                }
                Log.i(TAG, "Subtitles of '${dto.name}': requested=$requestedSubtitleIndex serverDefault=${source?.defaultSubtitleStreamIndex} -> ordinal=$subtitleOrdinal; " +
                    "${subs.size} stream(s): " + subs.joinToString(" | ") { s ->
                        "#${s.index} ${s.codec} lang=${s.language} title=${s.title} " +
                            "ext=${s.isExternal} text=${s.isTextSubtitleStream} default=${s.isDefault} forced=${s.isForced}"
                    })
                val episode = if (dto.seriesName != null) {
                    val number = listOfNotNull(
                        dto.parentIndexNumber?.let { "S%02d".format(it) },
                        dto.indexNumber?.let { "E%02d".format(it) },
                    ).joinToString("")
                    listOf(dto.seriesName, number).filter { !it.isNullOrBlank() }.joinToString(" ")
                } else null
                PlaybackTarget(
                    item = dto.toJellyfinItem(),
                    isVideo = dto.type in NATIVE_VIDEO_KINDS,
                    audioOrdinal = ordinal,
                    subtitleOrdinal = subtitleOrdinal,
                    externalSubtitles = sideloaded,
                    details = FilmDetails(
                        communityRating = dto.communityRating,
                        criticRating = dto.criticRating,
                        officialRating = dto.officialRating,
                        year = dto.productionYear,
                        episode = episode,
                    ),
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to resolve playback for $itemId", e)
            null
        }
    }

    private fun parseUuid(raw: String): UUID? = try {
        val hex = raw.replace("-", "")
        if (hex.length != 32) null
        else UUID.fromString(
            "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-" +
                "${hex.substring(16, 20)}-${hex.substring(20)}"
        )
    } catch (e: IllegalArgumentException) {
        null
    }

    // --- Playback State Reporting ---

    var currentPlaybackItemId: UUID? = null
        private set

    /** Report that playback has started for an item. */
    suspend fun reportPlaybackStart(itemId: UUID, positionTicks: Long = 0) {
        val client = api ?: return
        currentPlaybackItemId = itemId
        try {
            withContext(Dispatchers.IO) {
                client.playStateApi.reportPlaybackStart(
                    PlaybackStartInfo(
                        itemId = itemId,
                        positionTicks = positionTicks,
                        canSeek = true,
                        isPaused = false,
                        isMuted = false,
                        playMethod = PlayMethod.DIRECT_PLAY,
                        repeatMode = RepeatMode.REPEAT_NONE,
                        playbackOrder = PlaybackOrder.DEFAULT,
                    ),
                )
            }
            Log.i(TAG, "Reported playback start: $itemId at ${positionTicks / 10_000}ms")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to report playback start", e)
        }
    }

    /** Report current playback progress (call periodically and on pause). */
    suspend fun reportPlaybackProgress(itemId: UUID, positionTicks: Long, isPaused: Boolean = false) {
        val client = api ?: run { Log.w(TAG, "Playback progress not reported: no session"); return }
        try {
            withContext(Dispatchers.IO) {
                client.playStateApi.reportPlaybackProgress(
                    PlaybackProgressInfo(
                        itemId = itemId,
                        positionTicks = positionTicks,
                        canSeek = true,
                        isPaused = isPaused,
                        isMuted = false,
                        playMethod = PlayMethod.DIRECT_PLAY,
                        repeatMode = RepeatMode.REPEAT_NONE,
                        playbackOrder = PlaybackOrder.DEFAULT,
                    ),
                )
            }
            Log.i(TAG, "Reported playback progress: $itemId at ${positionTicks / 10_000}ms, paused=$isPaused")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to report playback progress", e)
        }
    }

    /** Report that playback has stopped and persist position to UserData. */
    suspend fun reportPlaybackStopped(itemId: UUID, positionTicks: Long) {
        val client = api ?: return
        currentPlaybackItemId = null
        try {
            withContext(Dispatchers.IO) {
                // Session-based report (updates "Now Playing" on dashboard)
                client.playStateApi.reportPlaybackStopped(
                    PlaybackStopInfo(
                        itemId = itemId,
                        positionTicks = positionTicks,
                        failed = false,
                    ),
                )
                // Directly persist position to UserData for resume support.
                // The session-based endpoint may not save position without a WebSocket session.
                client.itemsApi.updateItemUserData(
                    itemId = itemId,
                    userId = userId,
                    data = UpdateUserItemDataDto(
                        playbackPositionTicks = positionTicks,
                    ),
                )
            }
            // Update local cache so browse panel shows current progress without re-fetching.
            val (updatedItems, updatedLibraries) = updateCachedItemPosition(
                cachedItems = _cachedItems.value,
                cachedLibraries = _cachedLibraries.value,
                itemId = itemId,
                positionTicks = positionTicks,
            )
            _cachedItems.value = updatedItems
            _cachedLibraries.value = updatedLibraries
            saveCacheToDisk(updatedLibraries ?: emptyList(), updatedItems)
            Log.i(TAG, "Reported playback stopped: $itemId at ${positionTicks / 10_000}ms")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to report playback stopped", e)
        }
    }

    private fun saveCacheToDisk(
        libraries: List<JellyfinItem>,
        items: Map<UUID, List<JellyfinItem>>,
    ) {
        try {
            val librariesJson = JSONArray().apply {
                libraries.forEach { put(it.toJson()) }
            }
            val itemsJson = JSONObject().apply {
                items.forEach { (parentId, children) ->
                    put(parentId.toString(), JSONArray().apply {
                        children.forEach { put(it.toJson()) }
                    })
                }
            }
            prefs.edit()
                .putString(KEY_CACHED_LIBRARIES, librariesJson.toString())
                .putString(KEY_CACHED_ITEMS, itemsJson.toString())
                .apply()
            Log.i(TAG, "Library cache saved to disk")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save library cache", e)
        }
    }

    private fun restoreCacheFromDisk() {
        try {
            val librariesStr = prefs.getString(KEY_CACHED_LIBRARIES, null)
            val itemsStr = prefs.getString(KEY_CACHED_ITEMS, null)
            if (librariesStr != null) {
                val arr = JSONArray(librariesStr)
                val libraries = (0 until arr.length()).map { JellyfinItem.fromJson(arr.getJSONObject(it)) }
                _cachedLibraries.value = libraries
                Log.i(TAG, "Restored ${libraries.size} libraries from disk cache")
            }
            if (itemsStr != null) {
                val obj = JSONObject(itemsStr)
                val items = mutableMapOf<UUID, List<JellyfinItem>>()
                for (key in obj.keys()) {
                    val arr = obj.getJSONArray(key)
                    items[UUID.fromString(key)] = (0 until arr.length()).map {
                        JellyfinItem.fromJson(arr.getJSONObject(it))
                    }
                }
                _cachedItems.value = items
                Log.i(TAG, "Restored ${items.values.sumOf { it.size }} items from disk cache")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to restore library cache", e)
        }
    }

    private fun BaseItemDto.toJellyfinItem() = JellyfinItem(
        id = id,
        name = name ?: "Unknown",
        type = type ?: BaseItemKind.FOLDER,
        isFolder = this.isFolder ?: (type in listOf(
            BaseItemKind.SERIES,
            BaseItemKind.SEASON,
            BaseItemKind.FOLDER,
            BaseItemKind.COLLECTION_FOLDER,
            BaseItemKind.BOX_SET,
            BaseItemKind.USER_VIEW,
        )),
        playbackPositionTicks = this.userData?.playbackPositionTicks ?: 0,
        runTimeTicks = this.runTimeTicks ?: 0,
    )
}

/**
 * Pure function that returns updated cache maps with the given item's position replaced.
 * Searches all library lists in [cachedItems] and [cachedLibraries] for the item by ID.
 */
fun updateCachedItemPosition(
    cachedItems: Map<UUID, List<JellyfinItem>>,
    cachedLibraries: List<JellyfinItem>?,
    itemId: UUID,
    positionTicks: Long,
): Pair<Map<UUID, List<JellyfinItem>>, List<JellyfinItem>?> {
    val updatedItems = cachedItems.mapValues { (_, items) ->
        items.map { item ->
            if (item.id == itemId) item.copy(playbackPositionTicks = positionTicks) else item
        }
    }
    val updatedLibraries = cachedLibraries?.map { item ->
        if (item.id == itemId) item.copy(playbackPositionTicks = positionTicks) else item
    }
    return updatedItems to updatedLibraries
}

/** Item kinds handed to the native player; anything else stays in the web client. */
private val NATIVE_VIDEO_KINDS = setOf(
    BaseItemKind.MOVIE,
    BaseItemKind.EPISODE,
    BaseItemKind.VIDEO,
    BaseItemKind.MUSIC_VIDEO,
    BaseItemKind.TRAILER,
    BaseItemKind.RECORDING,
)

/** Saved-login data for the Jellyfin web client. [userId] is 32 hex digits, as the web client stores it. */
data class WebSession(
    val baseUrl: String,
    val accessToken: String,
    val userId: String,
    val serverId: String,
    val serverName: String,
    val deviceId: String,
)

/** Result of [JellyfinClient.resolvePlayback]. */
data class PlaybackTarget(
    val item: JellyfinItem,
    val isVideo: Boolean,
    val audioOrdinal: Int?,
    /** Position of the wanted subtitle track among those the player sees, or null for none. */
    val subtitleOrdinal: Int? = null,
    val externalSubtitles: List<ExternalSubtitle> = emptyList(),
    val details: FilmDetails = FilmDetails(),
)

/** A subtitle file that lives beside the film on the server, served as WebVTT. */
data class ExternalSubtitle(val url: String, val language: String?, val label: String?)

/** What the library knows about a film, for the player's information line. */
data class FilmDetails(
    val communityRating: Float? = null,
    val criticRating: Float? = null,
    val officialRating: String? = null,
    val year: Int? = null,
    /** "Series name S01E02" for an episode, null for a film. */
    val episode: String? = null,
)

/**
 * Artwork for an item, best first: its wide backdrop, then its main image. Used as the
 * panel background of the film in progress.
 */
fun artworkUrls(baseUrl: String, itemId: UUID, accessToken: String?): List<String> = listOf(
    "$baseUrl/Items/$itemId/Images/Backdrop/0?maxWidth=960&quality=70&api_key=$accessToken",
    "$baseUrl/Items/$itemId/Images/Primary?maxWidth=960&quality=70&api_key=$accessToken",
)

/** The URL of an item's poster (its Primary image), scaled to at most [maxWidth] pixels wide. */
fun posterUrl(baseUrl: String, itemId: UUID, accessToken: String?, maxWidth: Int): String =
    "$baseUrl/Items/$itemId/Images/Primary?maxWidth=$maxWidth&quality=85&api_key=$accessToken"

/**
 * Where a Jellyfin server keeps its logo, best first: the icon of its web page, which an administrator changes to put the
 * server's own branding there (a default server has the Jellyfin logo).
 */
fun serverLogoUrls(baseUrl: String): List<String> = listOf(
    "$baseUrl/web/touchicon512.png",
    "$baseUrl/web/touchicon.png",
)

/** The videos before and after another in its series; null at either end of it, and for anything that is not an episode. */
data class Neighbours(val previous: UUID?, val next: UUID?) {
    companion object {
        val NONE = Neighbours(null, null)
    }
}

/** The neighbours of [current] among [ids], the episodes of its series in order (they may be only the ones next to it). */
fun neighboursIn(ids: List<UUID>, current: UUID): Neighbours {
    val at = ids.indexOf(current)
    if (at < 0) return Neighbours.NONE
    return Neighbours(previous = ids.getOrNull(at - 1), next = ids.getOrNull(at + 1))
}
