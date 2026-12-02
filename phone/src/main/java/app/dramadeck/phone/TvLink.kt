package app.dramadeck.phone

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import app.dramadeck.core.Lists
import app.dramadeck.core.Sync
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** Talks to the DramaDeck TV app on the home network (see [Sync]). */
object TvLink {
    data class FoundTv(val name: String, val host: String, val port: Int)
    data class TvProfile(val id: String, val name: String, val color: Int)

    class TvError(message: String) : Exception(message)

    private val io = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    /** Runs [work] off the main thread and hands the result (or the error) back on it. */
    fun <T> async(work: () -> T, done: (Result<T>) -> Unit) {
        io.execute {
            val r = runCatching(work)
            main.post { done(r) }
        }
    }

    private fun call(host: String, port: Int, path: String, key: String?, body: JSONObject? = null, timeoutMs: Int = 6000): JSONObject {
        val conn = URL("http://$host:$port$path").openConnection() as HttpURLConnection
        conn.connectTimeout = timeoutMs
        conn.readTimeout = 20000
        if (key != null) conn.setRequestProperty("X-Key", key)
        try {
            if (body != null) {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = try { JSONObject(text) } catch (e: Exception) { JSONObject() }
            if (code == 401) throw TvError("The TV doesn't recognise this phone any more. Pair again in the TV tab.")
            if (code !in 200..299) throw TvError(json.optString("error").ifEmpty { "The TV answered with an error ($code)" })
            return json
        } catch (e: TvError) {
            throw e
        } catch (e: Exception) {
            throw TvError("Can't reach the TV. Make sure DramaDeck is open on it and both are on the same Wi-Fi.")
        } finally {
            conn.disconnect()
        }
    }

    // ---- Pairing ----

    fun hello(host: String, port: Int): String {
        val o = call(host, port, "/api/hello", null, timeoutMs = 4000)
        if (o.optString("app") != Sync.APP) throw TvError("That address isn't a DramaDeck TV.")
        return o.optString("name", "TV")
    }

    /** Exchanges the code shown on the TV for this phone's key. */
    fun pair(host: String, port: Int, code: String): Pair<String, String> {
        val o = call(host, port, "/api/pair", null, JSONObject().put("code", code.filter { it.isDigit() }).put("phone", Build.MODEL))
        return o.getString("key") to o.optString("name", "TV")
    }

    fun profiles(host: String, port: Int, key: String): List<TvProfile> {
        val a = call(host, port, "/api/profiles", key).optJSONArray("profiles")
        return (0 until (a?.length() ?: 0)).map {
            val p = a!!.getJSONObject(it)
            TvProfile(p.getString("id"), p.optString("name"), p.optInt("color"))
        }
    }

    // ---- Sync ----

    /** Sends the phone's list, takes back the merged one. Throws [TvError] when the TV is away. */
    fun sync() {
        val p = Store.pairing ?: throw TvError("Not paired with a TV yet.")
        val o = call(p.host, p.port, "/api/sync", p.key, JSONObject().put("profile", p.profileId).put("saved", Lists.savedToJson(Store.allSaved())))
        Store.applySync(
            Lists.savedFromJson(o.optJSONArray("saved")),
            Lists.progressFromJson(o.optJSONArray("progress")),
            o.optString("site").ifEmpty { null },
            o.optString("profileName").ifEmpty { null },
        )
    }

    /** Starts a drama on the TV; [episode] 0 resumes where the profile left off. */
    fun play(slug: String, title: String, cover: String, episodes: Int, episode: Int) {
        val p = Store.pairing ?: throw TvError("Pair with your TV first (TV tab).")
        call(
            p.host, p.port, "/api/play", p.key,
            JSONObject().put("profile", p.profileId).put("slug", slug).put("title", title).put("cover", cover)
                .put("episodes", episodes).put("episode", episode),
        )
    }

    // ---- Finding TVs ----

    /**
     * Looks for DramaDeck TVs on the Wi-Fi for a few seconds, calling [found] for each one.
     * Returns a function that stops looking.
     */
    fun discover(context: Context, found: (FoundTv) -> Unit, finished: () -> Unit): () -> Unit {
        val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val lock = wifi.createMulticastLock("dramadeck").apply { setReferenceCounted(false); acquire() }
        val queue = ArrayDeque<NsdServiceInfo>()
        var resolving = false
        var stopped = false

        fun resolveNext() {
            if (resolving || stopped) return
            val s = queue.removeFirstOrNull() ?: return
            resolving = true
            @Suppress("DEPRECATION")
            nsd.resolveService(s, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, err: Int) {
                    main.post { resolving = false; resolveNext() }
                }

                override fun onServiceResolved(info: NsdServiceInfo) {
                    val host = info.host?.hostAddress
                    main.post {
                        resolving = false
                        if (host != null && !stopped) found(FoundTv(info.serviceName.removePrefix("DramaDeck on "), host, info.port))
                        resolveNext()
                    }
                }
            })
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                main.post {
                    if (!stopped) {
                        stopped = true
                        if (lock.isHeld) lock.release()
                        finished()
                    }
                }
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                main.post {
                    queue.addLast(info)
                    resolveNext()
                }
            }

        }
        try {
            nsd.discoverServices(Sync.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (e: Exception) {
            lock.release()
            finished()
            return {}
        }
        val stop = {
            if (!stopped) {
                stopped = true
                try { nsd.stopServiceDiscovery(listener) } catch (e: Exception) {}
                if (lock.isHeld) lock.release()
            }
        }
        main.postDelayed({ if (!stopped) { stop(); finished() } }, 8000)
        return stop
    }
}
