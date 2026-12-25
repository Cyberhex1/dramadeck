package app.dramadeck.tv

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import app.dramadeck.core.Progress
import app.dramadeck.core.Site
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension

/**
 * Plays a drama with the remote. Episodes play in Android's own video player (smooth, hardware
 * decoded, with subtitles); [Streams] finds each episode's video on the site, and looks up the next
 * one while the current one plays so it follows on without a pause. If an episode can't be played
 * that way, the site's own page takes over (the "web" player, reduced to the video by the built-in
 * player extension). Down or Menu opens the episode menu; Back returns to the drama.
 */
@OptIn(UnstableApi::class)
class PlayerActivity : Activity() {

    private lateinit var root: FrameLayout
    private lateinit var playerView: PlayerView
    private lateinit var info: LinearLayout
    private lateinit var infoTitle: TextView
    private lateinit var infoSub: TextView
    private lateinit var barFill: View
    private lateinit var infoNow: TextView
    private lateinit var infoDur: TextView
    private lateinit var center: TextView
    private lateinit var menu: LinearLayout
    private lateinit var menuRow: LinearLayout
    private lateinit var episodesPanel: View
    private lateinit var episodesGrid: LinearLayout
    private lateinit var episodesTitle: TextView

    private var exo: ExoPlayer? = null
    private var userPaused = false
    private var retried = -1
    private var seq = 0

    // The site's page, only when the app's player can't play an episode.
    private var web = false
    private var geckoView: GeckoView? = null
    private var session: GeckoSession? = null
    private var port: WebExtension.Port? = null

    private var slug = ""
    private var title = ""
    private var cover = ""
    private var total = 0
    private var episode = 1
    private var resumeSec = 0.0
    private var profileId = ""
    private var lastPosition = 0.0
    private var lastDuration = 0.0
    private var lastSave = 0L

    /** The whole drama plays as one film: no episode titles, one clock and bar for everything. */
    private var movie = false

    /** Between onStart and onStop. */
    private var started = false

    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TvApp.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // A 1.5 GB stick needs the memory for the video more than for cached covers.
        app.dramadeck.core.Images.clearMemory()
        readIntent(intent)
        buildViews()
    }

    private fun readIntent(i: Intent) {
        slug = i.getStringExtra(EXTRA_SLUG).orEmpty()
        title = i.getStringExtra(EXTRA_TITLE).orEmpty()
        cover = i.getStringExtra(EXTRA_COVER).orEmpty()
        total = i.getIntExtra(EXTRA_TOTAL, 0)
        episode = i.getIntExtra(EXTRA_EPISODE, 1).coerceAtLeast(1)
        resumeSec = i.getDoubleExtra(EXTRA_RESUME, 0.0)
        movie = i.getBooleanExtra(EXTRA_MOVIE, false)
        Movie.setOn(this, slug, movie)
        profileId = Library.current()?.id.orEmpty()
        lastPosition = resumeSec
        lastDuration = 0.0
        retried = -1
    }

    /** "Play on TV" from the phone while a drama is already playing: switch to the new one. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        saveProgress(flush = true)
        readIntent(intent)
        hideMenu()
        // A different drama may play in the app's own player even if the last one needed the site's page.
        if (web) stopWeb()
        // In the background: onStart plays it when the activity comes back, so don't start it twice.
        if (!started) return
        if (exo == null) createPlayer()
        exo?.clearMediaItems()
        startEpisode(episode, resumeSec)
    }

    /** Back from the site's page to the app's own player. */
    private fun stopWeb() {
        if (!web) return
        port = null
        geckoView?.let { gv ->
            gv.releaseSession()
            root.removeView(gv)
        }
        geckoView = null
        session?.close()
        session = null
        web = false
        playerView.visibility = View.VISIBLE
    }

    // ---- Views ----

    private fun buildViews() {
        root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)

        playerView = PlayerView(this).apply {
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            setShutterBackgroundColor(Color.BLACK)
            isFocusable = false
            subtitleView?.apply {
                setStyle(CaptionStyleCompat(Color.WHITE, 0, 0, CaptionStyleCompat.EDGE_TYPE_OUTLINE, Color.BLACK, null))
                setFractionalTextSize(0.058f)
                setBottomPaddingFraction(0.07f)
            }
        }
        root.addView(playerView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // Title, episode, progress bar and times along the bottom.
        info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(72), dp(48), dp(72), dp(36))
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xD9000000.toInt(), 0x00000000))
            visibility = View.GONE
        }
        infoTitle = text("", 26f, bold = true).apply { setShadowLayer(4f, 0f, 1f, Color.BLACK) }
        infoSub = text("", 18f, color = 0xFFC9C9D6.toInt()).apply { setPadding(0, dp(4), 0, dp(14)) }
        val bar = FrameLayout(this).apply { background = rounded(0x40FFFFFF, 3) }
        barFill = View(this).apply {
            background = rounded(Pal.ACCENT, 3)
            pivotX = 0f
            scaleX = 0f
        }
        bar.addView(barFill, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val times = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        infoNow = text("", 16f, color = 0xFFC9C9D6.toInt())
        infoDur = text("", 16f, color = 0xFFC9C9D6.toInt()).apply { gravity = Gravity.END }
        times.addView(infoNow, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        times.addView(infoDur, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        info.addView(infoTitle)
        info.addView(infoSub)
        info.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6)))
        info.addView(times)
        root.addView(info, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))

        // Pause sign, "Loading…", "+10s" and the like, in the middle.
        center = text("", 28f, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(18), dp(28), dp(18))
            background = rounded(0xB3000000.toInt(), 14)
            visibility = View.GONE
        }
        root.addView(center, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        // Episode menu along the top.
        menu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(48), dp(28), dp(48), dp(36))
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xEE000000.toInt(), 0x00000000))
            visibility = View.GONE
        }
        menuRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        menu.addView(HorizontalScrollView(this).apply { addView(menuRow) })
        root.addView(menu, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        // Episode picker.
        episodesGrid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(48), dp(36), dp(48), dp(24))
            setBackgroundColor(0xF00B0B12.toInt())
            addView(text("Episodes", 26f, bold = true).also { episodesTitle = it })
            addView(ScrollView(this@PlayerActivity).apply {
                isFillViewport = false
                addView(episodesGrid)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(12) })
            visibility = View.GONE
        }
        episodesPanel = panel
        root.addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)
    }

    private fun fmt(s: Double): String {
        val t = if (s.isFinite() && s > 0) s.toInt() else 0
        val ss = (t % 60).toString().padStart(2, '0')
        return if (t >= 3600) "${t / 3600}:${(t / 60 % 60).toString().padStart(2, '0')}:$ss" else "${t / 60}:$ss"
    }

    /** Position and length of what's playing: the episode, or the whole drama as a movie. */
    private fun clock(): Pair<Double, Double> {
        val p = exo
        val t = p?.currentPosition?.div(1000.0) ?: lastPosition
        val d = p?.duration?.takeIf { it != C.TIME_UNSET }?.div(1000.0) ?: 0.0
        if (!movie) return Pair(t, d)
        val (before, length) = Movie.timeline(this, slug, total, episode)
        return Pair(before + t, length)
    }

    private fun updateInfo() {
        infoTitle.text = title
        infoSub.text = if (movie) "Watching as a movie" else "Episode $episode" + if (total > 0) " of $total" else ""
        val (t, d) = clock()
        barFill.scaleX = if (d > 0) (t / d).toFloat().coerceIn(0f, 1f) else 0f
        infoNow.text = fmt(t)
        infoDur.text = if (d > 0) (if (movie) "about " else "") + fmt(d) else ""
    }

    private val hideInfo = Runnable { if (exo?.isPlaying == true) setInfoShown(false) }

    /** The bar along the bottom; subtitles move up above it while it shows. */
    private fun setInfoShown(shown: Boolean) {
        info.visibility = if (shown) View.VISIBLE else View.GONE
        playerView.subtitleView?.setBottomPaddingFraction(if (shown) 0.27f else 0.07f)
    }

    private fun showInfo(ms: Long = 3500) {
        if (web) return
        updateInfo()
        setInfoShown(true)
        handler.removeCallbacks(hideInfo)
        if (exo?.isPlaying == true) handler.postDelayed(hideInfo, ms)
    }

    private val hideCenter = Runnable { center.visibility = View.GONE }

    /** A message in the middle; [ms] 0 keeps it up until something replaces it. */
    private fun flash(text: String, small: String = "", ms: Long = 900) {
        if (web) return
        center.text = if (small.isEmpty()) text else "$text\n$small"
        center.visibility = View.VISIBLE
        handler.removeCallbacks(hideCenter)
        if (ms > 0) handler.postDelayed(hideCenter, ms)
    }

    private fun unflash() {
        handler.removeCallbacks(hideCenter)
        center.visibility = View.GONE
    }

    // ---- The app's player ----

    private fun createPlayer() {
        if (exo != null) return
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(USER_AGENT)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(15_000)
        val selector = DefaultTrackSelector(this).apply {
            parameters = buildUponParameters()
                // Best picture the stick can decode, without hopping between qualities.
                .setForceHighestSupportedBitrate(true)
                .clearViewportSizeConstraints()
                .setSelectUndeterminedTextLanguage(true)
                .build()
        }
        val load = DefaultLoadControl.Builder()
            // Start as soon as a second is buffered; keep up to 50 s ahead.
            .setBufferDurationsMs(15_000, 50_000, 1_000, 2_000)
            .build()
        val p = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(this, http)))
            .setTrackSelector(selector)
            .setLoadControl(load)
            .build()
        p.addListener(listener)
        playerView.player = p
        exo = p
    }

    private fun releasePlayer() {
        val p = exo ?: return
        lastPosition = p.currentPosition / 1000.0
        playerView.player = null
        p.removeListener(listener)
        p.release()
        exo = null
    }

    private fun mediaItem(n: Int, s: Streams.Stream): MediaItem {
        val b = MediaItem.Builder().setUri(s.url).setMediaId(n.toString())
        if (s.url.contains(".m3u8")) b.setMimeType(MimeTypes.APPLICATION_M3U8)
        s.subtitle?.let { sub ->
            val type = if (sub.contains(".vtt")) MimeTypes.TEXT_VTT else MimeTypes.APPLICATION_SUBRIP
            b.setSubtitleConfigurations(
                listOf(
                    MediaItem.SubtitleConfiguration.Builder(Uri.parse(sub))
                        .setMimeType(type)
                        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                        .build(),
                ),
            )
        }
        return b.build()
    }

    private fun indexOfEpisode(n: Int): Int {
        val p = exo ?: return -1
        for (i in 0 until p.mediaItemCount) if (p.getMediaItemAt(i).mediaId == n.toString()) return i
        return -1
    }

    /** Plays episode [n] from [startSec]: at once if it's already lined up, else after finding it. */
    private fun startEpisode(n: Int, startSec: Double) {
        val p = exo ?: return
        episode = n
        lastPosition = startSec
        lastDuration = 0.0
        userPaused = false
        saveProgress()
        val startMs = (startSec * 1000).toLong().coerceAtLeast(0)
        val idx = indexOfEpisode(n)
        if (idx >= 0) {
            p.seekTo(idx, startMs)
            p.play()
            if (!movie) flash("Episode $n", title, 1500)
            showInfo()
            return
        }
        if (movie) {
            val at = Movie.timeline(this, slug, total, n).first + startSec
            flash(title, if (at > 3) "Resuming at ${fmt(at)}" else "", 0)
        } else {
            flash("Episode $n", if (startSec > 3) "Resuming at ${fmt(startSec)}" else title, 0)
        }
        showInfo()
        val mine = ++seq
        Streams.get(this, slug, n) { s ->
            if (mine != seq || isFinishing || exo == null) return@get
            if (s == null) {
                startWeb(n, startSec)
                return@get
            }
            p.setMediaItem(mediaItem(n, s), startMs)
            p.prepare()
            p.play()
        }
    }

    private fun goEpisode(n: Int) {
        if (n < 1 || (total > 0 && n > total)) return
        if (web) {
            send("episode") { put("n", n) }
            return
        }
        saveProgress(flush = true)
        startEpisode(n, 0.0)
    }

    /** Lines up the next episode behind the current one, so it follows without a pause. */
    private fun lineUpNext() {
        val next = episode + 1
        if (total > 0 && next > total) return
        val now = episode
        Streams.get(this, slug, next, urgent = false) { s ->
            val p = exo ?: return@get
            if (s == null || episode != now || indexOfEpisode(next) >= 0) return@get
            val last = p.mediaItemCount - 1
            if (last >= 0 && p.getMediaItemAt(last).mediaId == now.toString()) p.addMediaItem(mediaItem(next, s))
        }
        // A movie never waits between episodes: find the one after that too.
        if (movie && (total == 0 || next + 1 <= total)) Streams.prefetch(this, slug, next + 1)
    }

    private val buffering = Runnable { if (exo?.playbackState == Player.STATE_BUFFERING) flash("Loading…", "", 0) }

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            handler.removeCallbacks(buffering)
            when (state) {
                Player.STATE_BUFFERING -> handler.postDelayed(buffering, 700)
                Player.STATE_READY -> {
                    retried = -1
                    if (exo?.isPlaying == true || !userPaused) {
                        if (center.text.startsWith("Loading")) unflash()
                    }
                    lineUpNext()
                }
                Player.STATE_ENDED -> onEnded()
                else -> {}
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) {
                // Clear "Loading…", the pause sign or "Episode n"; leave a "+10s" from a skip.
                val t = center.text.toString()
                if (!t.startsWith("+") && !t.startsWith("−") && !t.startsWith("▶")) unflash()
                handler.removeCallbacks(hideInfo)
                if (info.visibility == View.VISIBLE) handler.postDelayed(hideInfo, 2500)
            }
        }

        override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
            val text = tracks.groups.count { it.type == C.TRACK_TYPE_TEXT }
            val textOn = tracks.groups.any { it.type == C.TRACK_TYPE_TEXT && it.isSelected }
            val video = tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
            val fmt = video?.let { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it) } }
            Log.i(TAG, "tracks: video ${fmt?.width}x${fmt?.height} ${fmt?.bitrate}, subtitles $text (on: $textOn)")
        }

        override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
            val n = item?.mediaId?.toIntOrNull() ?: return
            if (n == episode) return
            // Moved on to the lined-up episode by itself: the previous one was watched to the end.
            lastPosition = lastDuration
            saveProgress(flush = true)
            episode = n
            lastPosition = 0.0
            lastDuration = 0.0
            saveProgress()
            if (!movie) {
                flash("Episode $n", title, 1500)
                showInfo()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.w(TAG, "player error in episode $episode", error)
            Streams.forget(slug, episode)
            val at = exo?.currentPosition?.div(1000.0) ?: lastPosition
            if (retried != episode) {
                // The address may have expired: find it again once.
                retried = episode
                exo?.clearMediaItems()
                startEpisode(episode, at)
            } else {
                startWeb(episode, at)
            }
        }
    }

    private fun onEnded() {
        lastPosition = lastDuration
        saveProgress(flush = true)
        if (total > 0 && episode >= total) {
            flash("The end", if (movie) title else "That was the last episode", 0)
            handler.postDelayed({ if (!isFinishing) finish() }, 5000)
        } else {
            goEpisode(episode + 1)
        }
    }

    /** Twice a second: keeps the position for saving and the bar up to date. */
    private val ticker = object : Runnable {
        override fun run() {
            val p = exo
            if (p != null && !web && p.playbackState == Player.STATE_READY) {
                lastPosition = p.currentPosition / 1000.0
                if (p.duration != C.TIME_UNSET && p.currentMediaItem?.mediaId == episode.toString()) {
                    lastDuration = p.duration / 1000.0
                    Movie.setDuration(this@PlayerActivity, slug, episode, lastDuration)
                }
                if (p.isPlaying && System.currentTimeMillis() - lastSave > 5000) saveProgress()
            }
            if (info.visibility == View.VISIBLE) updateInfo()
            handler.postDelayed(this, 500)
        }
    }

    // ---- The site's own page, when the app's player can't play an episode ----

    private fun startWeb(n: Int, startSec: Double) {
        if (web) return
        Log.i(TAG, "episode $n plays in the web player")
        web = true
        releasePlayer()
        Streams.suspend()
        unflash()
        setInfoShown(false)
        playerView.visibility = View.GONE
        episode = n
        resumeSec = startSec
        val gv = GeckoView(this)
        geckoView = gv
        root.addView(gv, 1, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        openSession()
    }

    private fun openSession() {
        val gv = geckoView ?: return
        val s = GeckoSession(
            GeckoSessionSettings.Builder()
                .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
                .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
                .build(),
        )
        s.navigationDelegate = navigation
        s.contentDelegate = content
        s.permissionDelegate = permissions
        s.open(Gecko.runtime(this))
        gv.setSession(s)
        session = s
        val url = Site.episodeUrl(slug, episode)
        Gecko.playerExtension(this).accept({ ext ->
            if (ext != null && session === s) s.webExtensionController.setMessageDelegate(ext, messages, "browser")
            if (session === s) s.loadUri(url)
        }, { e ->
            Log.w(TAG, "player extension failed", e)
            if (session === s) s.loadUri(url)
        })
        gv.requestFocus()
    }

    private fun restartSession() {
        port = null
        geckoView?.releaseSession()
        session?.close()
        session = null
        resumeSec = lastPosition
        openSession()
    }

    private val messages = object : WebExtension.MessageDelegate {
        override fun onConnect(p: WebExtension.Port) {
            port = p
            p.setDelegate(portDelegate)
            sendInit()
        }
    }

    private val portDelegate = object : WebExtension.PortDelegate {
        override fun onPortMessage(message: Any, p: WebExtension.Port) {
            val m = message as? JSONObject ?: return
            handler.post { onPageMessage(m) }
        }

        override fun onDisconnect(p: WebExtension.Port) {
            if (port === p) port = null
        }
    }

    private fun send(cmd: String, extra: JSONObject.() -> Unit = {}) {
        val p = port ?: return
        try {
            p.postMessage(JSONObject().put("cmd", cmd).apply(extra))
        } catch (e: Exception) {
            Log.w(TAG, "post failed", e)
        }
    }

    private fun sendInit() {
        send("init") {
            put("mode", "play")
            put("title", title)
            put("total", total)
            if (movie) put("movie", movieJson())
            if (resumeSec > 3) put("resume", JSONObject().put("slug", slug).put("ep", episode).put("t", resumeSec))
        }
        resumeSec = 0.0
    }

    /** The movie's timeline for the site's page, so its bar and clock cover the whole drama. */
    private fun movieJson(): JSONObject {
        val (starts, length) = Movie.starts(this, slug, total)
        return JSONObject().put("starts", org.json.JSONArray(starts)).put("length", length)
    }

    private fun onPageMessage(m: JSONObject) {
        when (m.optString("type")) {
            "episode" -> {
                if (m.optString("slug") == slug) {
                    val ep = m.optInt("ep", episode)
                    if (ep != episode) {
                        episode = ep
                        lastPosition = 0.0
                        lastDuration = 0.0
                    }
                    saveProgress()
                }
            }
            "progress" -> {
                if (m.optString("slug") != slug) return
                episode = m.optInt("ep", episode)
                lastPosition = m.optDouble("t", 0.0)
                lastDuration = m.optDouble("d", 0.0)
                Movie.setDuration(this, slug, episode, lastDuration)
                saveProgress()
            }
            "finished" -> {
                lastPosition = m.optDouble("t", lastDuration)
                saveProgress(flush = true)
                handler.postDelayed({ if (!isFinishing) finish() }, 5000)
            }
        }
    }

    private val navigation = object : GeckoSession.NavigationDelegate {
        /** Stay on the drama site: ad redirects and pop-up pages are refused. */
        override fun onLoadRequest(
            session: GeckoSession,
            request: GeckoSession.NavigationDelegate.LoadRequest,
        ): GeckoResult<AllowOrDeny>? {
            val host = Uri.parse(request.uri).host.orEmpty()
            val site = Prefs.siteHost
            val ok = request.uri.startsWith("about:") || request.uri.startsWith("resource:") ||
                host == site || host.endsWith(".$site")
            if (!ok) Log.i(TAG, "blocked navigation to ${request.uri}")
            return GeckoResult.fromValue(if (ok) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
        }

        override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
            Log.i(TAG, "blocked pop-up $uri")
            return null
        }
    }

    private val content = object : GeckoSession.ContentDelegate {
        override fun onCrash(session: GeckoSession) = restartSession()
        override fun onKill(session: GeckoSession) = restartSession()
    }

    /** Episodes start without a click. */
    private val permissions = object : GeckoSession.PermissionDelegate {
        override fun onContentPermissionRequest(
            session: GeckoSession,
            perm: GeckoSession.PermissionDelegate.ContentPermission,
        ): GeckoResult<Int>? {
            val autoplay = perm.permission == GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE ||
                perm.permission == GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE
            return GeckoResult.fromValue(
                if (autoplay) GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
                else GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY,
            )
        }
    }

    // ---- Progress ----

    private fun saveProgress(flush: Boolean = false) {
        if (slug.isEmpty() || profileId.isEmpty()) return
        lastSave = System.currentTimeMillis()
        Library.recordProgress(
            profileId,
            Progress(slug, title, cover, episode, total, lastPosition, lastDuration, System.currentTimeMillis()),
            flush,
        )
    }

    // ---- Remote control ----

    private fun togglePlay() {
        if (web) return send("toggle")
        val p = exo ?: return
        if (p.isPlaying || (p.playWhenReady && p.playbackState == Player.STATE_BUFFERING)) {
            userPaused = true
            p.pause()
            saveProgress(flush = true)
            flash("❚❚", "", 0) // stays up while paused, so it's clear why nothing moves
            showInfo()
        } else {
            userPaused = false
            if (p.playbackState == Player.STATE_ENDED) p.seekTo(0)
            p.play()
            flash("▶", "", 600)
            showInfo()
        }
    }

    private fun seekBy(sec: Int) {
        if (web) return send("seek") { put("by", sec) }
        val p = exo ?: return
        val d = p.duration.takeIf { it != C.TIME_UNSET } ?: return
        val want = p.currentPosition + sec * 1000L
        if (!movie || !crossSeek(p, want, d)) p.seekTo(want.coerceIn(0, (d - 500).coerceAtLeast(0)))
        val label = (if (sec > 0) "+" else "−") + kotlin.math.abs(sec) + "s"
        if (movie) {
            // The clock catches up with the seek on the next tick; show where it's going.
            val (before, length) = Movie.timeline(this, slug, total, episode)
            val at = (before + want / 1000.0).coerceIn(0.0, length)
            flash(label, fmt(at) + " / " + fmt(length), 700)
        } else {
            val to = want.coerceIn(0, d)
            flash(label, fmt(to / 1000.0) + " / " + fmt(d / 1000.0), 700)
        }
        showInfo()
    }

    /**
     * In a movie a skip can run past either end of an episode: carry on into the next or previous
     * one. Returns false when the skip stays inside this episode.
     */
    private fun crossSeek(p: ExoPlayer, wantMs: Long, durMs: Long): Boolean {
        if (wantMs in 0 until durMs) return false
        if (wantMs >= durMs) {
            if (total > 0 && episode >= total) return false
            val idx = indexOfEpisode(episode + 1)
            val into = wantMs - durMs
            saveProgress(flush = true)
            if (idx >= 0) p.seekTo(idx, into) else startEpisode(episode + 1, into / 1000.0)
            return true
        }
        if (episode <= 1) return false
        val prevSec = Movie.duration(this, slug, episode - 1)
        if (prevSec <= 0) return false
        val into = (prevSec * 1000 + wantMs).toLong().coerceAtLeast(0)
        saveProgress(flush = true)
        val idx = indexOfEpisode(episode - 1)
        if (idx >= 0) p.seekTo(idx, into) else startEpisode(episode - 1, into / 1000.0)
        return true
    }

    private fun restartEpisode() {
        if (web) return send("restart")
        exo?.seekTo(0)
        showInfo()
    }

    private fun infoKey() {
        if (web) send("info") else showInfo(5000)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        val code = event.keyCode
        if (code == KeyEvent.KEYCODE_BACK) {
            if (!down) onBackKey()
            return true
        }
        if (code == KeyEvent.KEYCODE_MENU) {
            if (!down) if (menu.visibility == View.VISIBLE || episodesPanel.visibility == View.VISIBLE) hideMenu() else showMenu()
            return true
        }
        // Menus use normal focus movement.
        if (menu.visibility == View.VISIBLE || episodesPanel.visibility == View.VISIBLE) {
            if (down) handler.removeCallbacks(autoHideMenu).also { handler.postDelayed(autoHideMenu, MENU_TIMEOUT_MS) }
            return super.dispatchKeyEvent(event)
        }
        if (!down) return true
        when (code) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_SPACE,
            -> if (event.repeatCount == 0) togglePlay()
            KeyEvent.KEYCODE_DPAD_LEFT -> seekBy(-seekStep(event))
            KeyEvent.KEYCODE_DPAD_RIGHT -> seekBy(seekStep(event))
            KeyEvent.KEYCODE_MEDIA_REWIND -> seekBy(-30)
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> seekBy(30)
            KeyEvent.KEYCODE_DPAD_UP -> if (event.repeatCount == 0) infoKey()
            KeyEvent.KEYCODE_DPAD_DOWN -> if (event.repeatCount == 0) showMenu()
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_DOWN ->
                if (event.repeatCount == 0) goEpisode(episode + 1)
            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_UP ->
                if (event.repeatCount == 0) goEpisode(episode - 1)
            else -> return super.dispatchKeyEvent(event)
        }
        return true
    }

    /** 10 s per press; holding the button speeds up. */
    private fun seekStep(e: KeyEvent): Int = when {
        e.repeatCount > 12 -> 30
        e.repeatCount > 4 -> 20
        else -> 10
    }

    private fun onBackKey() {
        when {
            episodesPanel.visibility == View.VISIBLE -> {
                episodesPanel.visibility = View.GONE
                showMenu()
            }
            menu.visibility == View.VISIBLE -> hideMenu()
            else -> {
                if (web) send("report")
                saveProgress(flush = true)
                finish()
            }
        }
    }

    private val autoHideMenu = Runnable { hideMenu() }

    private fun showMenu() {
        menuRow.removeAllViews()
        val saved = Library.isSaved(profileId, slug)
        val first = tvButton("Play / Pause", primary = true) { togglePlay() }
        menuRow.addView(first)
        if (movie) {
            menuRow.addView(tvButton("Jump to part") { showEpisodes() })
            menuRow.addView(tvButton("Start from the beginning") { hideMenu(); saveProgress(flush = true); if (web) goEpisode(1) else startEpisode(1, 0.0) })
            menuRow.addView(tvButton("Watch as episodes") { setMovie(false) })
        } else {
            menuRow.addView(tvButton("Episodes") { showEpisodes() })
            if (episode > 1) menuRow.addView(tvButton("Previous episode") { hideMenu(); goEpisode(episode - 1) })
            if (total == 0 || episode < total) menuRow.addView(tvButton("Next episode") { hideMenu(); goEpisode(episode + 1) })
            menuRow.addView(tvButton("Restart episode") { hideMenu(); restartEpisode() })
            menuRow.addView(tvButton("Watch as a movie") { setMovie(true) })
        }
        menuRow.addView(tvButton(if (saved) "✓ In My List" else "+ My List") {
            Library.setSaved(profileId, slug, title, cover, total, !saved)
            toast(if (saved) "Removed from My List" else "Added to My List")
            showMenu()
        })
        menu.visibility = View.VISIBLE
        infoKey()
        first.requestFocus()
        handler.removeCallbacks(autoHideMenu)
        handler.postDelayed(autoHideMenu, MENU_TIMEOUT_MS)
    }

    private fun setMovie(on: Boolean) {
        movie = on
        Movie.setOn(this, slug, on)
        hideMenu()
        if (on) lineUpNext()
        if (web) {
            send("movie") { put("movie", if (on) movieJson() else JSONObject.NULL) }
            return
        }
        flash(if (on) "Watching as a movie" else "Watching episode by episode", if (on) "" else "Episode $episode", 1500)
        showInfo()
    }

    private fun hideMenu() {
        handler.removeCallbacks(autoHideMenu)
        menu.visibility = View.GONE
        episodesPanel.visibility = View.GONE
        (geckoView ?: root).requestFocus()
    }

    private fun showEpisodes() {
        menu.visibility = View.GONE
        handler.removeCallbacks(autoHideMenu)
        episodesGrid.removeAllViews()
        episodesTitle.text = if (movie) "Jump to part" else "Episodes"
        val count = if (total > 0) total else episode + 20
        var row: LinearLayout? = null
        var focus: View? = null
        for (n in 1..count) {
            if ((n - 1) % 10 == 0) {
                row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                episodesGrid.addView(row)
            }
            val b: Button = tvButton(n.toString(), primary = n == episode) {
                hideMenu()
                goEpisode(n)
            }
            b.layoutParams = LinearLayout.LayoutParams(dp(76), dp(56)).apply { setMargins(dp(5), dp(5), dp(5), dp(5)) }
            b.setPadding(0, 0, 0, 0)
            row!!.addView(b)
            if (n == episode) focus = b
        }
        episodesPanel.visibility = View.VISIBLE
        (focus ?: episodesGrid).requestFocus()
    }

    // ---- Lifecycle ----

    override fun onStart() {
        super.onStart()
        started = true
        if (!web) {
            createPlayer()
            startEpisode(episode, lastPosition)
        }
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    override fun onResume() {
        super.onResume()
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION)
        session?.setActive(true)
        (geckoView ?: root).requestFocus()
    }

    override fun onPause() {
        if (web) send("report")
        exo?.let { lastPosition = it.currentPosition / 1000.0 }
        saveProgress(flush = true)
        session?.setActive(false)
        super.onPause()
    }

    override fun onStop() {
        started = false
        handler.removeCallbacks(ticker)
        seq++
        releasePlayer()
        super.onStop()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        geckoView?.releaseSession()
        session?.close()
        session = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "DramaDeck"
        private const val MENU_TIMEOUT_MS = 8000L
        const val USER_AGENT =
            "Mozilla/5.0 (Android 7.1.2; Mobile; rv:144.0) Gecko/144.0 Firefox/144.0"
        const val EXTRA_SLUG = "slug"
        const val EXTRA_TITLE = "title"
        const val EXTRA_COVER = "cover"
        const val EXTRA_TOTAL = "total"
        const val EXTRA_EPISODE = "episode"
        const val EXTRA_RESUME = "resume"
        const val EXTRA_MOVIE = "movie"

        fun intent(
            context: Context, slug: String, title: String, cover: String, total: Int, episode: Int, resumeSec: Double,
            movie: Boolean = false,
        ): Intent =
            Intent(context, PlayerActivity::class.java)
                .putExtra(EXTRA_SLUG, slug).putExtra(EXTRA_TITLE, title).putExtra(EXTRA_COVER, cover)
                .putExtra(EXTRA_TOTAL, total).putExtra(EXTRA_EPISODE, episode).putExtra(EXTRA_RESUME, resumeSec)
                .putExtra(EXTRA_MOVIE, movie)

        /** Where to pick up a drama: the saved episode and position, or episode 1. */
        fun resumePoint(slug: String, total: Int): Pair<Int, Double> {
            val g = Library.progress(Library.current()?.id, slug)
            return if (g != null && !g.finished) {
                val atEnd = g.durationSec > 0 && g.positionSec >= g.durationSec - 5
                if (atEnd && (total == 0 || g.episode < total)) Pair(g.episode + 1, 0.0)
                else Pair(g.episode, g.positionSec)
            } else {
                Pair(1, 0.0)
            }
        }

        /** Picks up where the drama was left; [movie] null keeps the way it was last watched. */
        fun resumeIntent(context: Context, slug: String, title: String, cover: String, total: Int, movie: Boolean? = null): Intent {
            val (ep, at) = resumePoint(slug, total)
            return intent(context, slug, title, cover, total, ep, at, movie ?: Movie.isOn(context, slug))
        }
    }
}
