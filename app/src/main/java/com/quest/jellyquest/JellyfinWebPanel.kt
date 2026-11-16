package com.quest.jellyquest

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.quest.jellyquest.streaming.JellyfinClient
import com.quest.jellyquest.streaming.JellyfinItem
import com.quest.jellyquest.streaming.WebSession
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.UUID

/** A video the user asked the Jellyfin web UI to play; handed to the native player. */
data class WebPlayRequest(
    val item: JellyfinItem,
    val startPositionMs: Long,
    /** Position of the wanted audio track among the file's audio tracks, or null for default. */
    val audioOrdinal: Int?,
    /** Position of the wanted subtitle track among those the player sees, or null for none. */
    val subtitleOrdinal: Int? = null,
    val externalSubtitles: List<com.quest.jellyquest.streaming.ExternalSubtitle> = emptyList(),
    val details: com.quest.jellyquest.streaming.FilmDetails = com.quest.jellyquest.streaming.FilmDetails(),
    /** The film was started from its saved position, not from one the page asked for. */
    val resumedAutomatically: Boolean = false,
)

/**
 * Hosts the server's own Jellyfin web client (`<server>/web/`) in a WebView so
 * the user browses with the stock Jellyfin interface on the cinema screen.
 *
 * Browsing is entirely the web client's job. Video playback is not: when the web
 * client asks the server how to play a video (`POST /Items/{id}/PlaybackInfo`),
 * that request is answered locally and the item is handed to [onPlay], so the
 * film runs in ExoPlayer on the compositor video layer (sharper, direct play,
 * spatial audio) instead of inside the page. Non-video items (music, theme
 * songs) are left alone and play in the page as usual.
 *
 * This hooks the HTTP API contract rather than jellyfin-web internals, so it
 * does not depend on a particular web client version.
 */
class JellyfinWebPanel(
    private val jellyfinClient: JellyfinClient,
    private val onPlay: (WebPlayRequest) -> Unit,
) {

    companion object {
        private const val TAG = "VirtualMonitor"
        private const val BOOTSTRAP_PAGE = "jellyquest-bootstrap.html"

        // Desktop UA: jellyfin-web otherwise detects "Android" and picks its phone layout.
        private const val DESKTOP_USER_AGENT =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/124.0.0.0 Safari/537.36 JellyQuest/1.0"

        private val PLAYBACK_INFO_PATH =
            Regex("/Items/([0-9a-fA-F]{32}|[0-9a-fA-F-]{36})/PlaybackInfo/?$", RegexOption.IGNORE_CASE)
        private val ITEM_ID_IN_PATH =
            Regex("/?Items/([0-9a-fA-F]{32}|[0-9a-fA-F-]{36})/PlaybackInfo", RegexOption.IGNORE_CASE)
        private val TOKEN_IN_HEADER = Regex("Token=\"([^\"]+)\"")
        private const val TICKS_PER_MS = 10_000L

        /** A request body older than this is not the one of the playback being answered. */
        private const val PAGE_CHOICE_MAX_AGE_MS = 15_000L

        /**
         * The page to show again after a film: wherever the user pressed Play, unless
         * the web client had already moved on to its own video player page.
         */
        fun pageToReturnTo(currentUrl: String?): String? =
            currentUrl?.takeIf { it.startsWith("http") && !it.substringAfter("#", "").startsWith("/video") }

        /** Where a film starts, and whether that is the app's own doing. */
        data class StartPosition(val positionMs: Long, val resumed: Boolean)

        /**
         * The web client only asks for a start position when its Resume button is used; its
         * Play buttons ask for 0 even when the film was left half-watched. A film is started
         * from where the server says it was stopped unless the page asked for a position
         * itself (the app then offers to start over).
         */
        fun resolveStartPosition(requestedMs: Long, savedTicks: Long, runTimeTicks: Long): StartPosition {
            if (requestedMs > 0) return StartPosition(requestedMs, resumed = false)
            val saved = com.quest.jellyquest.streaming.PlaybackReporter.computeResumePositionMs(savedTicks, runTimeTicks)
            return StartPosition(saved, resumed = saved > 0)
        }

        /** Jellyfin sends ids as 32 hex digits; java.util.UUID wants the dashed form. */
        fun parseItemId(raw: String): UUID? = try {
            val hex = raw.replace("-", "")
            if (hex.length != 32) null
            else UUID.fromString(
                "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-" +
                    "${hex.substring(16, 20)}-${hex.substring(20)}"
            )
        } catch (e: IllegalArgumentException) {
            null
        }

        /** Extract the access token the web client attached to a request, if any. */
        fun tokenFromHeaders(headers: Map<String, String>): String? {
            for ((name, value) in headers) {
                when (name.lowercase()) {
                    "authorization", "x-emby-authorization" ->
                        TOKEN_IN_HEADER.find(value)?.let { return it.groupValues[1] }
                    "x-emby-token", "x-mediabrowser-token" -> if (value.isNotBlank()) return value
                }
            }
            return null
        }

        /**
         * Page served at the server's own origin that seeds the web client's
         * saved login, then enters the real app. Keeps an existing web login.
         */
        fun bootstrapHtml(session: WebSession): String {
            val server = JSONObject().apply {
                put("ManualAddress", session.baseUrl)
                put("manualAddressOnly", true)
                put("Id", session.serverId)
                put("Name", session.serverName)
                put("AccessToken", session.accessToken)
                put("UserId", session.userId)
                put("LastConnectionMode", 2)
            }
            val credentials = JSONObject().put("Servers", JSONArray().put(server))
            // "</" must not appear inside an inline <script>
            val json = credentials.toString().replace("</", "<\\/")
            val deviceId = JSONObject.quote(session.deviceId)
            return """
                <!DOCTYPE html><html><head><meta charset="utf-8"></head>
                <body style="background:#101010"><script>
                (function () {
                  try {
                    var current = null;
                    try { current = JSON.parse(localStorage.getItem('jellyfin_credentials')); } catch (e) {}
                    var loggedIn = current && current.Servers &&
                      current.Servers.some(function (s) { return s.AccessToken; });
                    if (!loggedIn) {
                      var creds = $json;
                      creds.Servers[0].DateLastAccessed = Date.now();
                      localStorage.setItem('jellyfin_credentials', JSON.stringify(creds));
                      localStorage.setItem('_deviceId2', $deviceId);
                    }
                  } catch (e) { console.log('JellyQuest bootstrap failed: ' + e); }
                  location.replace('index.html');
                })();
                </script></body></html>
            """.trimIndent()
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var webView: WebView? = null
    @Volatile private var bootstrapPage: String? = null
    private var needsReload = false
    // Page the current film was started from, to come back to after playback
    private var returnUrl: String? = null
    private var pauseWhenLoaded = false
    // Adjustments to the web page for a VR panel: in-page drop-down lists, keyboard handling (assets/page_tweaks.js)
    private var pageTweaksScript: String? = null

    // How much the page is darkened (0 = not at all): it is bright against a dark room
    private var dimAmount = 0f

    /** The tracks the page asked for, read from the body of its playback request. */
    private data class PageChoice(val itemId: String, val audio: Int?, val subtitle: Int?, val at: Long)

    @Volatile private var pageChoice: PageChoice? = null

    /** Receives the body of the page's playback request (see assets/page_tweaks.js). */
    private inner class PageBridge {
        @android.webkit.JavascriptInterface
        fun playbackInfo(url: String, body: String) {
            try {
                val json = JSONObject(body)
                fun index(key: String) = if (json.has(key) && !json.isNull(key)) json.optInt(key, Int.MIN_VALUE)
                    .takeIf { it != Int.MIN_VALUE } else null
                val audio = index("AudioStreamIndex")
                val subtitle = index("SubtitleStreamIndex")
                Log.i(TAG, "Jellyfin web UI: the page asks for audio=$audio subtitle=$subtitle")
                // The address may be relative: the item's id is what identifies the request
                val id = ITEM_ID_IN_PATH.find(url)?.groupValues?.get(1)?.replace("-", "")?.lowercase() ?: return
                pageChoice = PageChoice(id, audio, subtitle, System.currentTimeMillis())
            } catch (e: Exception) {
                Log.w(TAG, "Jellyfin web UI: unreadable playback request body: ${e.message}")
            }
        }
    }

    /** Darken the web page by [dim] (0..1); remembered for a page that is created later. */
    fun setDim(dim: Float) {
        dimAmount = dim
        webView?.let { applyDim(it) }
    }

    private fun applyDim(view: View) {
        if (dimAmount <= 0f) {
            view.setLayerType(View.LAYER_TYPE_NONE, null)
            return
        }
        val scale = 1f - dimAmount
        val paint = android.graphics.Paint().apply {
            colorFilter = android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix().apply { setScale(scale, scale, scale, 1f) })
        }
        view.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun createView(context: Context): View {
        destroy()
        val view = PanelWebView(context)
        applyDim(view)
        pageTweaksScript = try {
            context.assets.open("page_tweaks.js").bufferedReader().use { it.readText() }
        } catch (e: java.io.IOException) {
            Log.e(TAG, "page_tweaks.js missing: drop-down lists will use the native popup", e)
            null
        }
        view.setBackgroundColor(Color.rgb(16, 16, 16))
        view.addJavascriptInterface(PageBridge(), "JQBridge")
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = true
            userAgentString = DESKTOP_USER_AGENT
            useWideViewPort = true
            loadWithOverviewMode = true
        }
        view.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ): WebResourceResponse? = intercept(request)

            override fun onPageFinished(view: WebView, url: String?) {
                pageTweaksScript?.let { view.evaluateJavascript(it, null) }
                // A page loaded while hidden may focus its search box: keep the keyboard shut
                if (view is PanelWebView && !view.isFocusable) view.hideKeyboard()
                if (pauseWhenLoaded) {
                    pauseWhenLoaded = false
                    view.onPause()
                }
            }
        }
        webView = view
        return view
    }

    /** Load the web client for the current session. Call after [createView]. */
    suspend fun load() {
        val view = webView ?: return
        val session = jellyfinClient.webSession()
        if (session == null) {
            Log.w(TAG, "Jellyfin web UI: no session available, nothing to load")
            return
        }
        bootstrapPage = bootstrapHtml(session)
        val url = "${session.baseUrl}/web/$BOOTSTRAP_PAGE"
        Log.i(TAG, "Jellyfin web UI: loading ${session.baseUrl}/web/")
        view.loadUrl(url)
    }

    /**
     * Called when the panel is hidden for playback.
     *
     * The page was just told there is nothing for it to play, so it is about to show
     * a playback error and wander off to its home page. While nobody can see it, it
     * is put back on the page the film was started from and reloaded, which drops
     * the error; it is paused once that reload has finished.
     */
    fun onHidden() {
        val view = webView ?: return
        needsReload = true
        // Nobody is typing into a page that is hidden behind the film: close the keyboard and
        // keep the page from asking for it again when its reload focuses the search box
        (view as? PanelWebView)?.setTypingAllowed(false)
        view.evaluateJavascript("if (document.activeElement) document.activeElement.blur();", null)
        val url = returnUrl
        if (url == null) {
            view.onPause()
            return
        }
        pauseWhenLoaded = true
        view.evaluateJavascript(
            "window.location.href = ${JSONObject.quote(url)}; window.location.reload();", null)
    }

    /** Called when the panel comes back; refreshes the page so progress and state are current. */
    fun onShown() {
        val view = webView ?: return
        pauseWhenLoaded = false
        (view as? PanelWebView)?.setTypingAllowed(true)
        view.onResume()
        if (needsReload) {
            needsReload = false
            view.reload()
        }
    }

    fun reload() {
        webView?.reload()
    }

    /** Debug aid: run [js] in the page and hand back its JSON-encoded result. */
    fun evaluate(js: String, onResult: (String) -> Unit) {
        val view = webView
        if (view == null) {
            onResult("no web view")
            return
        }
        mainHandler.post { view.evaluateJavascript(js) { onResult(it ?: "null") } }
    }

    /** Debug aid: a real finger tap on the page at view pixel ([x], [y]), as the pointer would make. */
    fun tapAt(x: Float, y: Float) {
        val view = webView ?: return
        mainHandler.post {
            val t = android.os.SystemClock.uptimeMillis()
            val down = android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, x, y, 0)
            down.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            view.dispatchTouchEvent(down)
            down.recycle()
            mainHandler.postDelayed({
                val up = android.view.MotionEvent.obtain(
                    t, android.os.SystemClock.uptimeMillis(), android.view.MotionEvent.ACTION_UP, x, y, 0)
                up.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                view.dispatchTouchEvent(up)
                up.recycle()
            }, 80)
        }
    }

    /** Browser-style Back in the web client. Returns false when there is nowhere to go back to. */
    fun goBack(): Boolean {
        val view = webView ?: return false
        if (!view.canGoBack()) return false
        view.goBack()
        return true
    }

    fun destroy() {
        webView?.let {
            it.stopLoading()
            it.destroy()
        }
        webView = null
    }

    // Runs on a WebView network thread, never the main thread.
    private fun intercept(request: WebResourceRequest): WebResourceResponse? {
        val url = request.url
        val path = url.path ?: return null

        if (path.endsWith("/$BOOTSTRAP_PAGE")) {
            val page = bootstrapPage ?: return null
            return WebResourceResponse("text/html", "utf-8", ByteArrayInputStream(page.toByteArray()))
        }

        val match = PLAYBACK_INFO_PATH.find(path) ?: return null
        Log.i(TAG, "Jellyfin web UI: PlaybackInfo ${request.method} " +
            (url.query ?: "").replace(Regex("(?i)(api_key|apikey)=[^&]*"), "$1=…"))
        if (!request.method.equals("POST", ignoreCase = true)) return null
        if (queryParam(url, "IsPlayback").equals("false", ignoreCase = true)) return null
        val itemId = parseItemId(match.groupValues[1]) ?: return null

        return try {
            // The web client may be signed in as someone else than the app (it has its
            // own login screen). Follow it, so streaming and progress use that account.
            tokenFromHeaders(request.requestHeaders)?.let { token ->
                jellyfinClient.adoptSession(token, queryParam(url, "UserId"))
            }
            // Recent web clients put the chosen tracks in the request body, not in its address
            val fromBody = pageChoice?.takeIf {
                it.itemId == itemId.toString().replace("-", "").lowercase() &&
                    System.currentTimeMillis() - it.at < PAGE_CHOICE_MAX_AGE_MS
            }
            pageChoice = null
            val target = runBlocking {
                jellyfinClient.resolvePlayback(
                    itemId,
                    queryParam(url, "AudioStreamIndex")?.toIntOrNull() ?: fromBody?.audio,
                    queryParam(url, "SubtitleStreamIndex")?.toIntOrNull() ?: fromBody?.subtitle,
                )
            }
            if (target == null || !target.isVideo) return null

            val start = resolveStartPosition(
                requestedMs = (queryParam(url, "StartTimeTicks")?.toLongOrNull() ?: 0L) / TICKS_PER_MS,
                savedTicks = target.item.playbackPositionTicks,
                runTimeTicks = target.item.runTimeTicks,
            )
            val startMs = start.positionMs
            Log.i(TAG, "Jellyfin web UI: play '${target.item.name}' at ${startMs}ms " +
                "audioOrdinal=${target.audioOrdinal} -> native player")
            mainHandler.post {
                returnUrl = pageToReturnTo(webView?.url) ?: returnUrl
                onPlay(WebPlayRequest(target.item, startMs, target.audioOrdinal,
                    target.subtitleOrdinal, target.externalSubtitles, target.details, start.resumed))
            }

            // Tell the page there is nothing for it to play; the panel is hidden
            // right away and reloaded when the user comes back.
            val body = """{"MediaSources":[],"PlaySessionId":"jellyquest"}"""
            WebResourceResponse(
                "application/json", "utf-8", 200, "OK",
                mapOf("Cache-Control" to "no-store"),
                ByteArrayInputStream(body.toByteArray()),
            )
        } catch (e: Exception) {
            Log.e(TAG, "Jellyfin web UI: playback interception failed, letting the page handle it", e)
            null
        }
    }

    private fun queryParam(url: Uri, name: String): String? {
        val key = url.queryParameterNames.firstOrNull { it.equals(name, ignoreCase = true) } ?: return null
        return url.getQueryParameter(key)
    }
}

/**
 * The web page inside a VR panel.
 *
 * While the system keyboard is up, the headset moves window focus to it. Chromium answers
 * a focus loss by resetting its text connection, so the keyboard is left typing into a
 * connection that is already closed ("commitText on inactive InputConnection" in the
 * log) and nothing reaches the search box. The panel is what is being typed into, so it
 * is told that it keeps its focus.
 */
private class PanelWebView(context: Context) : WebView(context) {
    @Volatile private var typingAllowed = true

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        Log.i("VirtualMonitor", "Web panel window focus: $hasWindowFocus (kept as true)")
        super.onWindowFocusChanged(true)
    }

    /**
     * Whether the page may bring up the keyboard. Turned off while the page is hidden
     * behind a film, where nobody can see what would be typed.
     */
    fun setTypingAllowed(allowed: Boolean) {
        typingAllowed = allowed
        isFocusable = allowed
        isFocusableInTouchMode = allowed
        if (!allowed) {
            clearFocus()
            hideKeyboard()
        }
    }

    fun hideKeyboard() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.hideSoftInputFromWindow(windowToken, 0)
    }

    override fun onCheckIsTextEditor(): Boolean = typingAllowed && super.onCheckIsTextEditor()

    override fun onCreateInputConnection(outAttrs: android.view.inputmethod.EditorInfo): android.view.inputmethod.InputConnection? =
        if (typingAllowed) super.onCreateInputConnection(outAttrs) else null
}
