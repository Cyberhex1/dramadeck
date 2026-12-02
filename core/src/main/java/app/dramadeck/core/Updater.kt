package app.dramadeck.core

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * In-app updates from the GitHub releases page: finds this app's APK in the newest release,
 * downloads it and hands it to Android's installer, which updates the app in place (every release
 * is signed with the same key). Network calls: run them off the main thread.
 */
object Updater {
    const val REPO = "Cyberhex1/dramadeck"
    private const val LATEST = "https://api.github.com/repos/$REPO/releases/latest"
    const val RELEASES_PAGE = "https://github.com/$REPO/releases"

    /** [apkUrl] is empty when the release has no file for this app. */
    data class Release(val version: String, val apkUrl: String, val sizeBytes: Long, val notes: String)

    /** "1.0.2" for both "1.0.2" and "1.0.2-legacy". */
    fun installedVersion(context: Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty().substringBefore('-')

    fun isNewer(a: String, b: String): Boolean {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
            if (d != 0) return d > 0
        }
        return false
    }

    /** The newest release and the file named [assetName] in it, or null if there is no release. */
    fun fetchLatest(assetName: String): Release? {
        val conn = URL(LATEST).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 15000
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        try {
            if (conn.responseCode == 404) return null
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val version = json.optString("tag_name").removePrefix("v")
            if (version.isEmpty()) return null
            val notes = plainNotes(json.optString("body"))
            val assets = json.optJSONArray("assets")
            for (i in 0 until (assets?.length() ?: 0)) {
                val a = assets!!.getJSONObject(i)
                if (a.optString("name") == assetName) {
                    return Release(version, a.optString("browser_download_url"), a.optLong("size"), notes)
                }
            }
            return Release(version, "", 0, notes)
        } finally {
            conn.disconnect()
        }
    }

    /** Release notes as plain text for a dialog. */
    private fun plainNotes(markdown: String): String =
        markdown.lines()
            .filterNot { it.trimStart().startsWith("|") }
            .joinToString("\n") { line ->
                line.replace(Regex("^#+\\s*"), "")
                    .replace(Regex("\\[([^]]+)]\\([^)]*\\)"), "$1")
                    .replace("**", "").replace("`", "")
                    .replace(Regex("^\\s*[-*]\\s+"), "• ")
            }
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
            .let { if (it.length > 700) it.take(697) + "…" else it }

    fun canInstall(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 26) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            @Suppress("DEPRECATION")
            Settings.Secure.getInt(context.contentResolver, Settings.Secure.INSTALL_NON_MARKET_APPS, 0) == 1
        }

    /** Deletes downloaded update files; call on launch, after the installer has run. */
    fun cleanup(context: Context) {
        updateDir(context).listFiles()?.forEach { it.delete() }
    }

    /** Downloads the APK, reporting progress 0–100. */
    fun download(context: Context, release: Release, progress: (Int) -> Unit): File {
        val dir = updateDir(context).apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, "update-${release.version}.apk")
        val conn = URL(release.apkUrl).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        val total = conn.contentLengthLong.takeIf { it > 0 } ?: release.sizeBytes
        conn.inputStream.use { input ->
            file.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                var done = 0L
                var lastPct = -1
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    val pct = if (total > 0) (done * 100 / total).toInt() else 0
                    if (pct != lastPct) {
                        lastPct = pct
                        progress(pct)
                    }
                }
            }
        }
        if (release.sizeBytes > 0 && file.length() != release.sizeBytes) {
            file.delete()
            throw java.io.IOException("Download incomplete")
        }
        return file
    }

    /** Opens Android's installer. False (after opening the settings page) if permission is needed first. */
    fun install(activity: Activity, apk: File): Boolean {
        if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
            openInstallPermission(activity)
            return false
        }
        val uri = if (Build.VERSION.SDK_INT >= 24) {
            FileProvider.getUriForFile(activity, "${activity.packageName}.updates", apk)
        } else {
            Uri.fromFile(apk)
        }
        activity.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        return true
    }

    fun openInstallPermission(activity: Activity) {
        if (Build.VERSION.SDK_INT >= 26) {
            activity.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")),
            )
        }
    }

    private fun updateDir(context: Context): File =
        if (Build.VERSION.SDK_INT >= 24) {
            File(context.cacheDir, "updates")
        } else {
            File(context.getExternalFilesDir(null) ?: context.cacheDir, "updates")
        }
}
