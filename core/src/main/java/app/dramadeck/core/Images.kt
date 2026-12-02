package app.dramadeck.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Poster loading: memory cache, a small disk cache (posters come from many CDNs and some links
 * expire), and downsampling to the size shown, which matters on 1.5 GB TV sticks.
 */
object Images {
    private val main = Handler(Looper.getMainLooper())
    // Newest request first: what's on screen now beats what was queued for rows scrolled past
    // or a screen the user already left.
    private val pool = ThreadPoolExecutor(3, 3, 30, TimeUnit.SECONDS, object : LinkedBlockingDeque<Runnable>() {
        override fun offer(e: Runnable) = offerFirst(e)
    })
    private val memory = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 10).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private var diskDir: File? = null
    private const val DISK_LIMIT = 60L * 1024 * 1024

    fun init(context: Context) {
        if (diskDir != null) return
        diskDir = File(context.cacheDir, "posters").apply { mkdirs() }
        pool.execute { trimDisk() }
    }

    /**
     * Shows [url] in [view], decoded to about [widthPx] wide. [onFail] runs (on the main thread)
     * when the image can't be loaded, e.g. an expired link, so the caller can refresh it.
     */
    fun load(view: ImageView, url: String, widthPx: Int, onFail: (() -> Unit)? = null) {
        view.tag = url
        if (url.isEmpty()) {
            view.setImageDrawable(null)
            onFail?.invoke()
            return
        }
        val key = "$widthPx|$url"
        memory.get(key)?.let { view.setImageBitmap(it); return }
        view.setImageDrawable(null)
        pool.execute {
            // The view was reused for another poster while this waited: skip the download.
            if (view.tag != url) return@execute
            val bmp = try {
                fetch(url, widthPx) ?: fallback(url)?.let { fetch(it, widthPx) }
            } catch (e: Throwable) {
                null
            }
            if (bmp != null) memory.put(key, bmp)
            main.post {
                if (view.tag != url) return@post
                if (bmp != null) view.setImageBitmap(bmp) else onFail?.invoke()
            }
        }
    }

    /** Some image hosts reject the site's resize suffix (e.g. "...jpg@w=3840"): try the plain file. */
    private fun fallback(url: String): String? =
        url.substringBefore("@w=").takeIf { it != url }

    /** Network/disk call: the decoded image, or null. */
    fun fetch(url: String, widthPx: Int): Bitmap? {
        val file = diskDir?.let { File(it, hash(url)) }
        val bytes = if (file != null && file.length() > 0) {
            file.setLastModified(System.currentTimeMillis())
            file.readBytes()
        } else {
            download(url)?.also { b -> file?.let { runCatching { it.writeBytes(b) } } }
        } ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) {
            file?.delete()
            return null
        }
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= widthPx) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        // Shrink to the size shown: a 540 px cover in a 300 px slot costs three times the memory.
        if (bmp.width <= widthPx * 11 / 10) return bmp
        val scaled = Bitmap.createScaledBitmap(bmp, widthPx, maxOf(1, bmp.height * widthPx / bmp.width), true)
        if (scaled !== bmp) bmp.recycle()
        return scaled
    }

    /** Empties [view] and cancels its pending load. */
    fun clear(view: ImageView) {
        view.tag = null
        view.setImageDrawable(null)
    }

    /** Drops decoded images kept in memory (they stay on disk). For when video needs the memory. */
    fun clearMemory() = memory.evictAll()

    private fun download(url: String): ByteArray? {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 12000
        conn.readTimeout = 20000
        // No Referer: several of the site's image hosts refuse hotlinks that carry one.
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36")
        return try {
            if (conn.responseCode !in 200..299) null else conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    private fun trimDisk() {
        val files = diskDir?.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        var total = 0L
        for (f in files) {
            total += f.length()
            if (total > DISK_LIMIT) f.delete()
        }
    }

    private fun hash(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
