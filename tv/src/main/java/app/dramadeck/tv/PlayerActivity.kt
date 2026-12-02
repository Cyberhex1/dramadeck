package app.dramadeck.tv

import android.app.Activity
import android.content.Context
import android.content.Intent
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
 * Plays a drama: the site's episode page in Gecko, reduced to the video by the built-in player
 * extension, driven by the remote. Down or Menu opens the episode menu; Back returns to the drama.
 */
class PlayerActivity : Activity() {

    private lateinit var root: FrameLayout
    private lateinit var geckoView: GeckoView
    private lateinit var menu: LinearLayout
    private lateinit var menuRow: LinearLayout
    private lateinit var episodesPanel: View
    private lateinit var episodesGrid: LinearLayout
    private lateinit var status: TextView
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

    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        readIntent(intent)
        buildViews()
        openSession()
    }

    private fun readIntent(i: Intent) {
        slug = i.getStringExtra(EXTRA_SLUG).orEmpty()
        title = i.getStringExtra(EXTRA_TITLE).orEmpty()
        cover = i.getStringExtra(EXTRA_COVER).orEmpty()
        total = i.getIntExtra(EXTRA_TOTAL, 0)
        episode = i.getIntExtra(EXTRA_EPISODE, 1).coerceAtLeast(1)
        resumeSec = i.getDoubleExtra(EXTRA_RESUME, 0.0)
        profileId = Library.current()?.id.orEmpty()
        lastPosition = resumeSec
        lastDuration = 0.0
    }

    /** "Play on TV" from the phone while a drama is already playing: switch to the new one. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        saveProgress(flush = true)
        readIntent(intent)
        hideMenu()
        status.visibility = View.VISIBLE
        sendInit()
        session?.loadUri(Site.episodeUrl(slug, episode))
    }

    private fun buildViews() {
        root = FrameLayout(this)
        root.setBackgroundColor(0xFF000000.toInt())
        geckoView = GeckoView(this)
        root.addView(geckoView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        status = text("Loading episode…", 22f, color = Pal.MUTED).apply { gravity = Gravity.CENTER }
        root.addView(status, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        // Episode menu along the bottom.
        menu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(48), dp(20), dp(48), dp(28))
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(0xEE000000.toInt(), 0x00000000),
            )
            visibility = View.GONE
        }
        menuRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        menu.addView(HorizontalScrollView(this).apply { addView(menuRow) })
        root.addView(menu, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))

        // Episode picker.
        episodesGrid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(48), dp(36), dp(48), dp(24))
            setBackgroundColor(0xF00B0B12.toInt())
            addView(text("Episodes", 26f, bold = true))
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

    private fun openSession() {
        val runtime = Gecko.runtime(this)
        val s = GeckoSession(
            GeckoSessionSettings.Builder()
                .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
                .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
                .build(),
        )
        s.navigationDelegate = navigation
        s.contentDelegate = content
        s.progressDelegate = progressDelegate
        s.permissionDelegate = permissions
        s.open(runtime)
        geckoView.setSession(s)
        session = s
        val url = Site.episodeUrl(slug, episode)
        Gecko.playerExtension(this).accept({ ext ->
            if (ext != null && session === s) s.webExtensionController.setMessageDelegate(ext, messages, "browser")
            if (session === s) s.loadUri(url)
        }, { e ->
            Log.w(TAG, "player extension failed", e)
            if (session === s) s.loadUri(url)
        })
    }

    private fun restartSession() {
        port = null
        geckoView.releaseSession()
        session?.close()
        session = null
        resumeSec = lastPosition
        openSession()
    }

    // ---- Messages from the page ----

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
            put("title", title)
            put("total", total)
            if (resumeSec > 3) put("resume", JSONObject().put("slug", slug).put("ep", episode).put("t", resumeSec))
        }
        resumeSec = 0.0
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
                status.visibility = View.GONE
                episode = m.optInt("ep", episode)
                lastPosition = m.optDouble("t", 0.0)
                lastDuration = m.optDouble("d", 0.0)
                saveProgress()
            }
            "finished" -> {
                lastPosition = m.optDouble("t", lastDuration)
                saveProgress(flush = true)
                handler.postDelayed({ if (!isFinishing) finish() }, 5000)
            }
            "error" -> status.visibility = View.GONE
        }
    }

    private fun saveProgress(flush: Boolean = false) {
        if (slug.isEmpty() || profileId.isEmpty()) return
        Library.recordProgress(
            profileId,
            Progress(slug, title, cover, episode, total, lastPosition, lastDuration, System.currentTimeMillis()),
            flush,
        )
    }

    // ---- Remote control ----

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
            -> if (event.repeatCount == 0) send("toggle")
            KeyEvent.KEYCODE_DPAD_LEFT -> send("seek") { put("by", -seekStep(event)) }
            KeyEvent.KEYCODE_DPAD_RIGHT -> send("seek") { put("by", seekStep(event)) }
            KeyEvent.KEYCODE_MEDIA_REWIND -> send("seek") { put("by", -30) }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> send("seek") { put("by", 30) }
            KeyEvent.KEYCODE_DPAD_UP -> if (event.repeatCount == 0) send("info")
            KeyEvent.KEYCODE_DPAD_DOWN -> if (event.repeatCount == 0) showMenu()
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_DOWN ->
                if (event.repeatCount == 0) send("next")
            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_UP ->
                if (event.repeatCount == 0) send("prev")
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
                send("report")
                saveProgress(flush = true)
                finish()
            }
        }
    }

    private val autoHideMenu = Runnable { hideMenu() }

    private fun showMenu() {
        menuRow.removeAllViews()
        val saved = Library.isSaved(profileId, slug)
        val first = tvButton("Play / Pause", primary = true) { send("toggle") }
        menuRow.addView(first)
        menuRow.addView(tvButton("Episodes") { showEpisodes() })
        if (episode > 1) menuRow.addView(tvButton("Previous episode") { hideMenu(); send("prev") })
        if (total == 0 || episode < total) menuRow.addView(tvButton("Next episode") { hideMenu(); send("next") })
        menuRow.addView(tvButton("Restart episode") { hideMenu(); send("restart") })
        menuRow.addView(tvButton(if (saved) "✓ In My List" else "+ My List") {
            Library.setSaved(profileId, slug, title, cover, total, !saved)
            toast(if (saved) "Removed from My List" else "Added to My List")
            showMenu()
        })
        menu.visibility = View.VISIBLE
        send("info")
        first.requestFocus()
        handler.removeCallbacks(autoHideMenu)
        handler.postDelayed(autoHideMenu, MENU_TIMEOUT_MS)
    }

    private fun hideMenu() {
        handler.removeCallbacks(autoHideMenu)
        menu.visibility = View.GONE
        episodesPanel.visibility = View.GONE
        geckoView.requestFocus()
    }

    private fun showEpisodes() {
        menu.visibility = View.GONE
        handler.removeCallbacks(autoHideMenu)
        episodesGrid.removeAllViews()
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
                send("episode") { put("n", n) }
            }
            b.layoutParams = LinearLayout.LayoutParams(dp(76), dp(56)).apply { setMargins(dp(5), dp(5), dp(5), dp(5)) }
            b.setPadding(0, 0, 0, 0)
            row!!.addView(b)
            if (n == episode) focus = b
        }
        episodesPanel.visibility = View.VISIBLE
        (focus ?: episodesGrid).requestFocus()
    }

    // ---- Gecko delegates ----

    private val navigation = object : GeckoSession.NavigationDelegate {
        /** Stay on the drama site: ad redirects and pop-up pages are refused. */
        override fun onLoadRequest(
            session: GeckoSession,
            request: GeckoSession.NavigationDelegate.LoadRequest,
        ): GeckoResult<AllowOrDeny>? {
            val host = android.net.Uri.parse(request.uri).host.orEmpty()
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

    private val progressDelegate = object : GeckoSession.ProgressDelegate {
        override fun onPageStop(session: GeckoSession, success: Boolean) {
            if (!success) status.text = "Couldn't load the episode. Check the internet connection and press Back."
        }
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

    override fun onResume() {
        super.onResume()
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION)
        session?.setActive(true)
        geckoView.requestFocus()
    }

    override fun onPause() {
        send("report")
        saveProgress(flush = true)
        session?.setActive(false)
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        geckoView.releaseSession()
        session?.close()
        session = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "DramaDeck"
        private const val MENU_TIMEOUT_MS = 8000L
        const val EXTRA_SLUG = "slug"
        const val EXTRA_TITLE = "title"
        const val EXTRA_COVER = "cover"
        const val EXTRA_TOTAL = "total"
        const val EXTRA_EPISODE = "episode"
        const val EXTRA_RESUME = "resume"

        fun intent(context: Context, slug: String, title: String, cover: String, total: Int, episode: Int, resumeSec: Double): Intent =
            Intent(context, PlayerActivity::class.java)
                .putExtra(EXTRA_SLUG, slug).putExtra(EXTRA_TITLE, title).putExtra(EXTRA_COVER, cover)
                .putExtra(EXTRA_TOTAL, total).putExtra(EXTRA_EPISODE, episode).putExtra(EXTRA_RESUME, resumeSec)

        /** Where to pick up a drama: the saved episode and position, or episode 1. */
        fun resumeIntent(context: Context, slug: String, title: String, cover: String, total: Int): Intent {
            val g = Library.progress(Library.current()?.id, slug)
            return if (g != null && !g.finished) {
                val atEnd = g.durationSec > 0 && g.positionSec >= g.durationSec - 5
                if (atEnd && (total == 0 || g.episode < total)) intent(context, slug, title, cover, total, g.episode + 1, 0.0)
                else intent(context, slug, title, cover, total, g.episode, g.positionSec)
            } else {
                intent(context, slug, title, cover, total, 1, 0.0)
            }
        }
    }
}
