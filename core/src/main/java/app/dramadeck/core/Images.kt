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
import java.util.concurrent.Executors

/**
 * Poster loading: memory cache, a small disk cache (posters come from many CDNs and some links
 * expire), and downsampling to the size shown, which matters on 1.5 GB TV sticks.
 */
object Images {
    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(3)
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
            val bmp = try { fetch(url, widthPx) } catch (e: Exception) { null }
            if (bmp != null) memory.put(key, bmp)
            main.post {
                if (view.tag != url) return@post
                if (bmp != null) view.setImageBitmap(bmp) else onFail?.invoke()
            }
        }
    }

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
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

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
