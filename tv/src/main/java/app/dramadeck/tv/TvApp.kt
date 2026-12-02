package app.dramadeck.tv

import android.app.Application
import android.content.Context
import app.dramadeck.core.Images
import java.io.File

class TvApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Gecko's content processes run this class too; only the app's own process does the setup.
        if (isMainProcess()) init(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) Images.clearMemory()
    }

    private fun isMainProcess(): Boolean {
        val name = try {
            File("/proc/self/cmdline").readText().trim('\u0000', ' ', '\n')
        } catch (e: Exception) {
            packageName
        }
        return name == packageName
    }

    companion object {
        private var ready = false

        fun init(context: Context) {
            if (ready) return
            ready = true
            val app = context.applicationContext
            Prefs.init(app)
            Library.init(app)
            Images.init(app)
            RemoteServer.get(app).start()
        }

        /** The release file this build updates from, e.g. DramaDeck-TV-legacy-armeabi-v7a.apk. */
        fun updateAssetName(context: Context): String {
            val abi = if (context.applicationInfo.nativeLibraryDir.orEmpty().contains("arm64")) "arm64-v8a" else "armeabi-v7a"
            return context.getString(R.string.update_asset_prefix) + abi + ".apk"
        }
    }
}
