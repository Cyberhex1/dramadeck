package app.dramadeck.tv

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import app.dramadeck.core.Site
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebExtension

/**
 * Finds the video of an episode: opens the site's episode page in a hidden Gecko tab (no picture,
 * no sound), lets the site's own player work out where the episode streams from, and hands that
 * address to the app's video player. Results are kept for a few hours, and the next episode is
 * looked up while the current one plays, so starting, resuming and moving on are quick.
 */
object Streams {
    data class Stream(val url: String, val subtitle: String?, val foundAt: Long)

    private const val TAG = "DramaDeck"
    private const val TIMEOUT_MS = 25_000L
    private const val KEEP_MS = 24L * 60 * 60 * 1000

    private class Job(
        val slug: String,
        val ep: Int,
        val callbacks: MutableList<(Stream?) -> Unit>,
        var urgent: Boolean,
        /** Only a guess at what may be watched next (nobody waits for it): dropped when too many pile up. */
        val guess: Boolean = false,
    ) {
        val key get() = key(slug, ep)
        val tried = LinkedHashSet<String>()
        var checks = 0
        var sawPlaying = false
        /** Some address couldn't be reached at all (rather than refusing). */
        var unreachable = false

        fun reset() {
            tried.clear()
            checks = 0
            sawPlaying = false
            unreachable = false
        }
    }

    /** Checks addresses off the main thread. */
    private val checker = java.util.concurrent.Executors.newSingleThreadExecutor()

    /** Dramas whose videos only play inside the site's page; they go straight to the web player for a while. */
    private val webOnly = HashMap<String, Long>()
    private const val WEB_ONLY_MS = 6L * 60 * 60 * 1000

    fun isWebOnly(slug: String): Boolean {
        load()
        return webOnly[slug]?.let { System.currentTimeMillis() - it < WEB_ONLY_MS } == true
    }

    /**
     * How an address answered. MASTER is a playlist that lists the video and the sound together;
     * VIDEO is a single stream, which may be picture only when the site keeps the sound apart.
     */
    private enum class Answer { MASTER, VIDEO, REFUSED, NO_ANSWER }

    /** Whether the address answers with a playlist or video (some players try dead addresses first). */
    private fun answers(url: String): Answer {
        var c: java.net.HttpURLConnection? = null
        return try {
            c = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                setRequestProperty("User-Agent", PlayerActivity.USER_AGENT)
                setRequestProperty("Range", "bytes=0-8191")
            }
            val code = c.responseCode
            if (code !in 200..299) return Answer.REFUSED.also { Log.i(TAG, "skip $url: $code") }
            val type = c.contentType.orEmpty().lowercase()
            if (type.startsWith("video/")) return Answer.VIDEO
            // A single read can return only a few bytes: keep reading until there are enough to tell.
            val head = c.inputStream.use { s ->
                val b = ByteArray(8192)
                var n = 0
                while (n < b.size) {
                    val r = s.read(b, n, b.size - n)
                    if (r < 0) break
                    n += r
                }
                String(b, 0, n)
            }
            val text = head.trimStart('\uFEFF', ' ', '\r', '\n')
            if (!text.startsWith("#EXTM3U")) return Answer.REFUSED.also { Log.i(TAG, "skip $url: not a playlist ($type)") }
            if (text.contains("#EXT-X-STREAM-INF")) Answer.MASTER else Answer.VIDEO
        } catch (e: Exception) {
            Log.i(TAG, "skip $url: ${e.message}")
            Answer.NO_ANSWER
        } finally {
            c?.disconnect()
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val cache = HashMap<String, Stream>()
    private val queue = ArrayDeque<Job>()
    private var current: Job? = null
    private var session: GeckoSession? = null
    private var port: WebExtension.Port? = null
    private var appContext: Context? = null

    private fun key(slug: String, ep: Int) = "$slug#$ep"

    fun cached(slug: String, ep: Int): Stream? {
        load()
        val now = System.currentTimeMillis()
        return cache[key(slug, ep)]?.takeIf { now - it.foundAt < KEEP_MS && now < expiresAt(it.url) - 60_000 }
    }

    /** Some providers sign their addresses with an expiry time (…?verify=<unix seconds>-<signature>). */
    private fun expiresAt(url: String): Long =
        Regex("[?&]verify=(\\d{10})-").find(url)?.groupValues?.get(1)?.toLongOrNull()?.times(1000) ?: Long.MAX_VALUE

    /** Forget an address that didn't play (it may have expired). */
    fun forget(slug: String, ep: Int) {
        cache.remove(key(slug, ep))
        save()
    }

    // Found addresses are kept across app restarts (a day), so resuming tomorrow is quick too.
    private var loaded = false

    /** Versioned: addresses saved before 1.1.1 could be picture-only streams, so they are dropped. */
    private const val CACHE_KEY = "cache2"

    /** Likewise: dramas sent to the web player by 1.1.0 or earlier get another try in the app's player. */
    private const val WEB_ONLY_KEY = "webOnly2"

    private fun prefs() = appContext?.getSharedPreferences("streams", Context.MODE_PRIVATE)

    private fun load() {
        if (loaded) return
        val p = prefs() ?: return
        loaded = true
        try {
            val o = JSONObject(p.getString(CACHE_KEY, "{}") ?: "{}")
            for (k in o.keys()) {
                val e = o.getJSONObject(k)
                cache[k] = Stream(e.getString("u"), e.optString("s").takeIf { it.isNotEmpty() }, e.getLong("t"))
            }
            val w = JSONObject(p.getString(WEB_ONLY_KEY, "{}") ?: "{}")
            for (k in w.keys()) webOnly[k] = w.getLong(k)
        } catch (e: Exception) {
            Log.w(TAG, "stream cache unreadable", e)
        }
    }

    private fun save() {
        val p = prefs() ?: return
        val now = System.currentTimeMillis()
        cache.entries.removeAll { now - it.value.foundAt > KEEP_MS }
        val o = JSONObject()
        for ((k, s) in cache) o.put(k, JSONObject().put("u", s.url).put("s", s.subtitle.orEmpty()).put("t", s.foundAt))
        webOnly.entries.removeAll { now - it.value > WEB_ONLY_MS }
        val w = JSONObject()
        for ((k, t) in webOnly) w.put(k, t)
        p.edit().remove("cache").putString(CACHE_KEY, o.toString()).remove("webOnly").putString(WEB_ONLY_KEY, w.toString()).apply()
    }

    /** Looks up an episode's video; [urgent] puts it ahead of background look-ups. Main thread only. */
    fun get(context: Context, slug: String, ep: Int, urgent: Boolean = true, done: (Stream?) -> Unit) {
        appContext = context.applicationContext
        cached(slug, ep)?.let { s -> main.post { done(s) }; return }
        if (isWebOnly(slug)) { main.post { done(null) }; return }
        enqueue(slug, ep, urgent, guess = false, done)
    }

    private fun enqueue(slug: String, ep: Int, urgent: Boolean, guess: Boolean, done: (Stream?) -> Unit) {
        val k = key(slug, ep)
        current?.takeIf { it.key == k }?.let { job ->
            job.callbacks += done
            if (urgent) job.urgent = true
            return
        }
        queue.firstOrNull { it.key == k }?.let { job ->
            job.callbacks += done
            if (urgent) { job.urgent = true; queue.remove(job); queue.addFirst(job); preempt() }
            return
        }
        val job = Job(slug, ep, mutableListOf(done), urgent, guess)
        if (urgent) {
            queue.addFirst(job)
            preempt()
        } else {
            if (guess) {
                // Guesses from moving around Home: only the latest few are worth looking up.
                queue.filter { it.guess }.dropLast(MAX_GUESSES - 1).forEach { queue.remove(it) }
            }
            queue.addLast(job)
        }
        pump()
    }

    /** Someone is waiting: a background look-up in progress steps aside and runs again later. */
    private fun preempt() {
        val running = current ?: return
        if (running.urgent) return
        Log.i(TAG, "pausing background look-up of ${running.key}")
        main.removeCallbacks(timeout)
        current = null
        running.reset()
        if (!running.guess) queue.add(minOf(1, queue.size), running)
    }

    /** Looks up an episode in the background, so it starts at once when chosen. */
    fun prefetch(context: Context, slug: String, ep: Int, guess: Boolean = false) {
        appContext = context.applicationContext
        if (slug.isEmpty() || ep < 1 || cached(slug, ep) != null || isWebOnly(slug)) return
        enqueue(slug, ep, urgent = false, guess = guess) {}
    }

    private const val MAX_GUESSES = 2

    private fun pump() {
        if (current != null) return
        val job = queue.removeFirstOrNull()
        if (job == null) {
            // Nothing left to look up: empty the hidden tab so the site's page doesn't use memory.
            session?.loadUri("about:blank")
            return
        }
        current = job
        ensureSession() ?: return finish(job, null)
        main.removeCallbacks(timeout)
        main.postDelayed(timeout, TIMEOUT_MS)
        if (extensionReady) load(job)
    }

    private fun load(job: Job) {
        session?.loadUri(Site.episodeUrl(job.slug, job.ep))
    }

    private var extensionReady = false

    private val timeout = Runnable {
        current?.let {
            Log.w(TAG, "no video found for ${it.key} (tried ${it.tried.size}, unreachable ${it.unreachable})")
            // The page offered addresses and every one refused this app: its videos only play
            // inside the site's page, so skip the wait next time.
            if (it.tried.isNotEmpty() && !it.unreachable && it.checks == 0) {
                webOnly[it.slug] = System.currentTimeMillis()
                save()
            }
            finish(it, null)
        }
    }

    /**
     * The site's page is about to play on screen: close the hidden tab and drop pending look-ups,
     * because a TV stick hasn't the memory for two pages at once.
     */
    fun suspend() {
        main.removeCallbacks(timeout)
        val pending = listOfNotNull(current) + queue
        current = null
        queue.clear()
        port = null
        try { session?.close() } catch (e: Exception) { /* already gone */ }
        session = null
        extensionReady = false
        pending.forEach { job -> job.callbacks.forEach { cb -> try { cb(null) } catch (e: Exception) { Log.w(TAG, "stream callback", e) } } }
    }

    private fun finish(job: Job, stream: Stream?) {
        main.removeCallbacks(timeout)
        if (current === job) current = null
        if (stream != null) {
            cache[job.key] = stream
            save()
        }
        send("stop")
        job.callbacks.forEach { cb -> try { cb(stream) } catch (e: Exception) { Log.w(TAG, "stream callback", e) } }
        pump()
    }

    private fun ensureSession(): GeckoSession? {
        session?.let { return it }
        val ctx = appContext ?: return null
        val s = GeckoSession(
            GeckoSessionSettings.Builder()
                .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
                .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
                .suspendMediaWhenInactive(false)
                .build(),
        )
        s.navigationDelegate = navigation
        s.permissionDelegate = permissions
        s.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onCrash(session: GeckoSession) = reset()
            override fun onKill(session: GeckoSession) = reset()
        }
        s.open(Gecko.runtime(ctx))
        s.setActive(true)
        session = s
        extensionReady = false
        // The page can only report the video once the player extension listens to this tab.
        Gecko.playerExtension(ctx).accept({ ext ->
            main.post {
                if (session !== s) return@post
                if (ext != null) s.webExtensionController.setMessageDelegate(ext, messages, "browser")
                extensionReady = true
                current?.let { load(it) }
            }
        }, { e ->
            Log.w(TAG, "player extension failed", e)
            main.post { current?.let { finish(it, null) } }
        })
        return s
    }

    /** The hidden tab crashed or was closed for memory: start again with a new one. */
    private fun reset() {
        main.post {
            port = null
            try { session?.close() } catch (e: Exception) { /* already gone */ }
            session = null
            val job = current
            current = null
            if (job != null) queue.addFirst(job)
            pump()
        }
    }

    private val messages = object : WebExtension.MessageDelegate {
        override fun onConnect(p: WebExtension.Port) {
            port = p
            p.setDelegate(portDelegate)
            send("init") { put("mode", "resolve") }
        }
    }

    private val portDelegate = object : WebExtension.PortDelegate {
        override fun onPortMessage(message: Any, p: WebExtension.Port) {
            val m = message as? JSONObject ?: return
            if (m.optString("type") != "stream") return
            main.post {
                val job = current ?: return@post
                if (m.optString("slug") != job.slug || m.optInt("ep") != job.ep) return@post
                val list = m.optJSONArray("urls")
                val urls = (0 until (list?.length() ?: 0)).map { direct(list!!.optString(it)) }
                    .filter { it.isNotEmpty() && it !in job.tried }
                val sub = m.optString("sub").takeIf { it.isNotEmpty() }?.let { direct(it) }
                if (m.optBoolean("playing")) job.sawPlaying = true
                job.tried += urls
                job.checks++
                checker.execute {
                    // The playlist that lists picture and sound together wins. A single stream is
                    // only a fallback: some sites keep the sound in a separate one, and playing just
                    // the picture stream means no sound at all.
                    var master: String? = null
                    val single = ArrayList<String>()
                    var unreachable = false
                    for (u in urls) {
                        when (answers(u)) {
                            Answer.MASTER -> { master = u; break }
                            Answer.VIDEO -> single += u
                            Answer.NO_ANSWER -> unreachable = true
                            Answer.REFUSED -> {}
                        }
                    }
                    // A sound-only stream is never the answer: it would play without a picture.
                    val soundOnly = Regex("(?i)[._/-](aac|audio|mp4a)[._/-]")
                    val good = master ?: single.firstOrNull { !soundOnly.containsMatchIn(it) }
                    main.post {
                        job.checks--
                        if (unreachable) job.unreachable = true
                        if (current !== job) return@post
                        if (good != null) {
                            Log.i(TAG, "video for ${job.key}: $good subtitles: $sub")
                            finish(job, Stream(good, sub, System.currentTimeMillis()))
                        } else if (job.sawPlaying && job.checks == 0) {
                            // The site plays a video this app can't open directly: the web player will do.
                            Log.w(TAG, "no direct video for ${job.key} (tried ${job.tried})")
                            // Only remembered when the addresses really refused: a network hiccup
                            // shouldn't send the drama to the slower web player for hours.
                            if (!job.unreachable) {
                                webOnly[job.slug] = System.currentTimeMillis()
                                save()
                            }
                            finish(job, null)
                        }
                    }
                }
            }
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

    /**
     * The site fetches videos through a relay that only answers its own pages
     * (https://relay/https/provider/path); the provider's own address works anywhere.
     */
    fun direct(url: String): String {
        val m = Regex("^https?://[^/]+/(https?)/(.+)$").find(url) ?: return url
        return "${m.groupValues[1]}://${m.groupValues[2]}"
    }

    private val navigation = object : GeckoSession.NavigationDelegate {
        override fun onLoadRequest(
            session: GeckoSession,
            request: GeckoSession.NavigationDelegate.LoadRequest,
        ): GeckoResult<AllowOrDeny>? {
            val host = Uri.parse(request.uri).host.orEmpty()
            val site = Prefs.siteHost
            val ok = request.uri.startsWith("about:") || host == site || host.endsWith(".$site")
            return GeckoResult.fromValue(if (ok) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
        }

        override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? = null
    }

    private val permissions = object : GeckoSession.PermissionDelegate {
        override fun onContentPermissionRequest(
            session: GeckoSession,
            perm: GeckoSession.PermissionDelegate.ContentPermission,
        ): GeckoResult<Int>? {
            // The hidden tab may only play silently, so it never takes the sound away from what's on screen.
            val autoplay = perm.permission == GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE
            return GeckoResult.fromValue(
                if (autoplay) GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
                else GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY,
            )
        }
    }
}
