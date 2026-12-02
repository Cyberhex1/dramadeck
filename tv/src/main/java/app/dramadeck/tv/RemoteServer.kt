package app.dramadeck.tv

import android.content.Context
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import app.dramadeck.core.Lists
import app.dramadeck.core.Site
import app.dramadeck.core.Sync
import app.dramadeck.core.Updater
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.Executors

/**
 * The phone companion: a tiny HTTP server on the home network that serves a web app
 * (assets/web/index.html) and the calls it uses: browse, search, save to My List, play on the TV.
 * A phone gets in by scanning the QR code in Settings → Phone, which carries the TV's key.
 * Runs while the app's process is alive.
 */
class RemoteServer private constructor(private val app: Context) {
    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())
    private var server: ServerSocket? = null
    @Volatile private var running = false
    private var nsdListener: NsdManager.RegistrationListener? = null

    /** Runs on the main thread when a phone pairs, so Settings can close the code dialog. */
    @Volatile var onPaired: ((String) -> Unit)? = null

    fun key(): String {
        var k = Prefs.remoteKey
        if (k.length < 16) k = newKey()
        return k
    }

    /** Unpairs every phone. */
    fun newKey(): String {
        val b = ByteArray(16)
        SecureRandom().nextBytes(b)
        val k = b.joinToString("") { "%02x".format(it) }
        Prefs.remoteKey = k
        Prefs.pairedPhones = emptySet()
        return k
    }

    // ---- One-time pairing code ----

    private var code: String? = null
    private var codeAt = 0L
    private var wrong = 0

    /** 6 digits, good for 10 minutes and one phone. */
    @Synchronized
    fun pairCode(): String {
        if (code == null || System.currentTimeMillis() - codeAt > CODE_LIFE_MS) {
            code = "%06d".format(SecureRandom().nextInt(1_000_000))
            codeAt = System.currentTimeMillis()
            wrong = 0
        }
        return code!!
    }

    /** The key for a correct code (which is then used up), else null. 5 wrong tries burn the code. */
    @Synchronized
    private fun redeem(c: String?): String? {
        val cur = code ?: return null
        if (System.currentTimeMillis() - codeAt > CODE_LIFE_MS) return null
        if (c?.trim() != cur) {
            if (++wrong >= 5) code = null
            return null
        }
        code = null
        return key()
    }

    /** This TV's address on the home network, for Settings and for typing into the phone. */
    fun address(): String? = localIp()?.let { "$it:${Sync.PORT}" }

    @Synchronized
    fun start() {
        if (running) return
        running = true
        Thread({ loop() }, "DramaDeckSync").start()
    }

    private fun loop() {
        try {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(Sync.PORT))
            server = ss
            register()
            while (running) {
                val s = ss.accept()
                pool.execute { handle(s) }
            }
        } catch (e: Exception) {
            Log.w(TAG, "sync server stopped", e)
            running = false
        }
    }

    private fun register() {
        try {
            val nsd = app.getSystemService(Context.NSD_SERVICE) as NsdManager
            val info = NsdServiceInfo().apply {
                serviceName = "DramaDeck on " + deviceName()
                serviceType = Sync.SERVICE_TYPE
                port = Sync.PORT
            }
            val l = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(i: NsdServiceInfo) { Log.i(TAG, "announced as ${i.serviceName}") }
                override fun onRegistrationFailed(i: NsdServiceInfo, err: Int) { Log.w(TAG, "mDNS failed $err") }
                override fun onServiceUnregistered(i: NsdServiceInfo) {}
                override fun onUnregistrationFailed(i: NsdServiceInfo, err: Int) {}
            }
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l)
            nsdListener = l
        } catch (e: Exception) {
            Log.w(TAG, "mDNS unavailable", e)
        }
    }

    // ---- HTTP ----

    private class Request(val method: String, val path: String, val headers: Map<String, String>, val body: String)

    private fun handle(s: Socket) {
        s.use { sock ->
            try {
                sock.soTimeout = 15000
                if (!fromHome(sock)) return
                val req = read(BufferedInputStream(sock.getInputStream())) ?: return
                var type = "application/json; charset=utf-8"
                val (status, body) = if (req.method == "GET" && (req.path == "/" || req.path == "/index.html")) {
                    // The phone web app: opened by scanning the QR code in Settings → Phone.
                    type = "text/html; charset=utf-8"
                    200 to app.assets.open("web/index.html").use { it.readBytes() }
                } else {
                    val (st, json) = try {
                        route(req)
                    } catch (e: Exception) {
                        Log.w(TAG, "request failed ${req.path}", e)
                        500 to JSONObject().put("error", "Something went wrong on the TV")
                    }
                    st to json.toString().toByteArray()
                }
                val head = "HTTP/1.1 $status ${if (status == 200) "OK" else "Error"}\r\n" +
                    "Content-Type: $type\r\nCache-Control: no-store\r\n" +
                    "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                sock.getOutputStream().apply {
                    write(head.toByteArray())
                    write(body)
                    flush()
                }
            } catch (e: Exception) {
                // Phone went away mid-request.
            }
        }
    }

    private fun read(input: InputStream): Request? {
        val head = ByteArrayOutputStream()
        var last4 = 0
        while (true) {
            val b = input.read()
            if (b < 0) return null
            head.write(b)
            last4 = (last4 shl 8) or b
            if (last4 == 0x0D0A0D0A) break
            if (head.size() > 16 * 1024) return null
        }
        val lines = head.toString("UTF-8").split("\r\n")
        val parts = lines.first().split(" ")
        if (parts.size < 2) return null
        val headers = HashMap<String, String>()
        for (l in lines.drop(1)) {
            val i = l.indexOf(':')
            if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
        }
        val len = headers["content-length"]?.toIntOrNull() ?: 0
        if (len > 2 * 1024 * 1024) return null
        val body = ByteArray(len)
        var off = 0
        while (off < len) {
            val n = input.read(body, off, len - off)
            if (n < 0) break
            off += n
        }
        return Request(parts[0], parts[1].substringBefore('?'), headers, String(body, 0, off, Charsets.UTF_8))
    }

    private fun route(r: Request): Pair<Int, JSONObject> {
        if (r.path == "/api/hello") {
            return 200 to JSONObject().put("app", Sync.APP).put("name", deviceName())
                .put("version", Updater.installedVersion(app))
        }
        if (r.path == "/api/pair" && r.method == "POST") {
            val o = JSONObject(r.body.ifEmpty { "{}" })
            val k = redeem(o.optString("code")) ?: return 403 to JSONObject().put("error", "Wrong or expired code")
            val phone = o.optString("phone").ifEmpty { "Phone" }.take(40)
            Prefs.pairedPhones = Prefs.pairedPhones + phone
            main.post { onPaired?.invoke(phone) }
            return 200 to JSONObject().put("key", k).put("name", deviceName())
        }
        if (r.headers["x-key"] != key()) return 401 to JSONObject().put("error", "Not paired")

        return when (r.path) {
            "/api/profiles" -> 200 to JSONObject().put("profiles", JSONArray().apply {
                Library.profiles().forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("color", it.color)) }
            })
            "/api/sync" -> {
                val o = JSONObject(r.body.ifEmpty { "{}" })
                val id = o.optString("profile")
                val merged = Library.mergeSaved(id, Lists.savedFromJson(o.optJSONArray("saved")))
                    ?: return 404 to JSONObject().put("error", "That profile is gone from the TV")
                200 to JSONObject()
                    .put("saved", Lists.savedToJson(merged))
                    .put("progress", Lists.progressToJson(Library.allProgress(id).take(40)))
                    .put("site", Prefs.siteBase)
                    .put("profileName", Library.profile(id)?.name)
            }
            "/api/play" -> {
                val o = JSONObject(r.body.ifEmpty { "{}" })
                val slug = o.optString("slug")
                if (slug.isEmpty()) return 400 to JSONObject().put("error", "No drama")
                val id = o.optString("profile")
                if (Library.profile(id) != null) Library.select(id)
                val s = try { Site.series(slug) } catch (e: Exception) { null }
                val title = s?.title ?: o.optString("title")
                val cover = s?.cover ?: o.optString("cover")
                val total = s?.episodes ?: o.optInt("episodes")
                val ep = o.optInt("episode", 0)
                // "movie": true plays the whole drama as one film (from where it was left).
                val movie = if (o.has("movie")) o.optBoolean("movie") else null
                val intent = if (ep > 0) {
                    PlayerActivity.intent(app, slug, title, cover, total, ep, 0.0, movie == true)
                } else {
                    PlayerActivity.resumeIntent(app, slug, title, cover, total, movie)
                }
                main.post {
                    app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                }
                200 to JSONObject().put("ok", true).put("title", title)
            }
            // ---- For the phone web app ----
            "/api/home" -> {
                val rows = JSONArray()
                for (c in Site.HOME_ROWS.take(6)) {
                    val cards = try { Site.category(c.slug) } catch (e: Exception) { emptyList() }
                    if (cards.isNotEmpty()) {
                        rows.put(JSONObject().put("slug", c.slug).put("name", c.name).put("cards", Lists.cardsToJson(cards.take(18))))
                    }
                }
                200 to JSONObject().put("rows", rows)
                    .put("genres", JSONArray().apply { Site.GENRES.forEach { put(JSONObject().put("slug", it.slug).put("name", it.name)) } })
            }
            "/api/category" -> {
                val o = JSONObject(r.body.ifEmpty { "{}" })
                val cards = Site.category(o.optString("slug"), o.optInt("page", 1).coerceAtLeast(1))
                200 to JSONObject().put("cards", Lists.cardsToJson(cards))
            }
            "/api/search" -> {
                val o = JSONObject(r.body.ifEmpty { "{}" })
                200 to JSONObject().put("cards", Lists.cardsToJson(Site.search(o.optString("q"))))
            }
            "/api/series" -> {
                val o = JSONObject(r.body.ifEmpty { "{}" })
                val slug = o.optString("slug")
                val id = o.optString("profile")
                val s = Site.series(slug)
                Library.refreshInfo(slug, s.title, s.cover, s.episodes)
                val g = Library.progress(id, slug)
                200 to JSONObject().put("slug", slug).put("title", s.title).put("cover", s.cover)
                    .put("description", s.description).put("episodes", s.episodes)
                    .put("saved", Library.isSaved(id, slug))
                    .put("progress", g?.toJson() ?: JSONObject.NULL)
            }
            "/api/save" -> {
                val o = JSONObject(r.body.ifEmpty { "{}" })
                val id = o.optString("profile")
                if (Library.profile(id) == null) return 404 to JSONObject().put("error", "That profile is gone from the TV")
                Library.setSaved(id, o.optString("slug"), o.optString("title"), o.optString("cover"), o.optInt("episodes"), o.optBoolean("saved", true))
                200 to JSONObject().put("ok", true)
            }
            "/api/library" -> {
                val o = JSONObject(r.body.ifEmpty { "{}" })
                val id = o.optString("profile")
                if (Library.profile(id) == null) return 404 to JSONObject().put("error", "That profile is gone from the TV")
                200 to JSONObject()
                    .put("saved", JSONArray().apply { Library.myList(id).forEach { put(it.toJson()) } })
                    .put("continue", Lists.progressToJson(Library.continueWatching(id).take(20)))
            }
            else -> 404 to JSONObject().put("error", "Unknown call")
        }
    }

    /** What the TV's QR code opens on a phone: this web app, with the key that lets it in. */
    fun phoneUrl(): String? = address()?.let { "http://$it/#k=${key()}" }

    companion object {
        private const val TAG = "DramaDeck"
        private const val CODE_LIFE_MS = 10 * 60 * 1000L
        private var instance: RemoteServer? = null

        @Synchronized
        fun get(context: Context): RemoteServer =
            instance ?: RemoteServer(context.applicationContext).also { instance = it }

        fun deviceName(): String = Build.MODEL.let {
            // Fire TV model codes are cryptic (AFTMM); show a friendly name for them.
            if (it.startsWith("AFT")) "Fire TV" else it
        }

        /** Home network only: private, link-local or this device. */
        private fun fromHome(s: Socket): Boolean {
            val a = s.inetAddress ?: return false
            return a.isSiteLocalAddress || a.isLinkLocalAddress || a.isLoopbackAddress
        }

        fun localIp(): String? = try {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { it.isSiteLocalAddress }?.hostAddress
        } catch (e: Exception) {
            null
        }
    }
}
