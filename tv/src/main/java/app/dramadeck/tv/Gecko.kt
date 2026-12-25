package app.dramadeck.tv

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtension.PermissionPromptResponse
import org.mozilla.geckoview.WebExtensionController

/**
 * The Gecko (Firefox) engine that plays episodes, its built-in player extension (TV video mode and
 * remote control, see assets/player), and uBlock Origin, which blocks the site's ads and pop-ups.
 */
object Gecko {
    const val UBLOCK_ID = "uBlock0@raymondhill.net"
    private const val UBLOCK_XPI = "https://addons.mozilla.org/firefox/downloads/latest/ublock-origin/latest.xpi"
    const val PLAYER_ID = "player@dramadeck.app"
    private const val PLAYER_URI = "resource://android/assets/player/"
    private const val TAG = "DramaDeck"

    private var runtime: GeckoRuntime? = null
    private var player: GeckoResult<WebExtension>? = null
    private val main = Handler(Looper.getMainLooper())

    /** What Settings shows about ad blocking. */
    @Volatile
    var adBlockStatus = "Not installed yet"
        private set
    var adBlockVersion: String? = null
        private set

    fun runtime(context: Context): GeckoRuntime {
        runtime?.let { return it }
        val settings = GeckoRuntimeSettings.Builder()
            // TV sticks have little memory: one content process, and react to memory pressure.
            .fissionEnabled(false)
            .lowMemoryDetection(true)
            .extensionsProcessEnabled(true)
            .configFilePath(lowMemoryConfig(context))
            .consoleOutput(false)
            .build()
        val rt = GeckoRuntime.create(context.applicationContext, settings)
        runtime = rt
        rt.webExtensionController.setPromptDelegate(prompts)
        return rt
    }

    /**
     * Engine settings for a 1 GB stick: keep far less video
     * buffered in memory (the site's 1080p episodes otherwise fill it until Fire OS closes the app).
     */
    private fun lowMemoryConfig(context: Context): String {
        val f = java.io.File(context.filesDir, "gecko-config.yaml")
        val text = """
            |prefs:
            |  media.mediasource.eviction_threshold.video: 20971520
            |  media.mediasource.eviction_threshold.audio: 5242880
            |  media.memory_cache_max_size: 8192
            |  media.video-queue.default-size: 3
            |  media.video-queue.send-to-compositor-size: 3
            |  media.memory_caches_combined_limit_kb: 32768
            |  browser.cache.memory.capacity: 8192
            |  browser.sessionhistory.max_total_viewers: 0
            |""".trimMargin()
        if (!f.exists() || f.readText() != text) f.writeText(text)
        return f.absolutePath
    }

    /** The built-in player extension; installs (once per app version) on first use. */
    fun playerExtension(context: Context): GeckoResult<WebExtension> =
        player ?: runtime(context).webExtensionController.ensureBuiltIn(PLAYER_URI, PLAYER_ID).also { player = it }

    /**
     * Makes sure uBlock Origin is installed and on (or off, if the user turned ad blocking off),
     * and checks for a newer uBlock Origin about once a week.
     */
    fun ensureAdBlock(context: Context, force: Boolean = false, done: (() -> Unit)? = null) {
        val controller = runtime(context).webExtensionController
        controller.list().accept({ list ->
            val ext = list.orEmpty().firstOrNull { it.id == UBLOCK_ID }
            when {
                ext == null && Prefs.adBlock -> {
                    adBlockStatus = "Installing…"
                    controller.install(UBLOCK_XPI).accept({ e ->
                        adBlockVersion = e?.metaData?.version
                        adBlockStatus = "On"
                        Prefs.lastAdBlockUpdate = System.currentTimeMillis()
                        Log.i(TAG, "uBlock Origin installed ${e?.metaData?.version}")
                        done?.let { main.post(it) }
                    }, { err ->
                        adBlockStatus = "Couldn't install (no internet?) – will retry"
                        Log.w(TAG, "uBlock Origin install failed", err)
                        done?.let { main.post(it) }
                    })
                }
                ext == null -> {
                    adBlockStatus = "Off"
                    done?.let { main.post(it) }
                }
                else -> {
                    adBlockVersion = ext.metaData.version
                    val enabled = ext.metaData.enabled
                    val step: GeckoResult<WebExtension> = when {
                        Prefs.adBlock && !enabled -> controller.enable(ext, WebExtensionController.EnableSource.USER)
                        !Prefs.adBlock && enabled -> controller.disable(ext, WebExtensionController.EnableSource.USER)
                        else -> GeckoResult.fromValue(ext)
                    }
                    step.accept({ e ->
                        adBlockStatus = if (Prefs.adBlock) "On" else "Off"
                        val week = 7L * 24 * 60 * 60 * 1000
                        if (Prefs.adBlock && e != null &&
                            (force || System.currentTimeMillis() - Prefs.lastAdBlockUpdate > week)
                        ) {
                            Prefs.lastAdBlockUpdate = System.currentTimeMillis()
                            controller.update(e).accept({ u ->
                                if (u != null) adBlockVersion = u.metaData.version
                                done?.let { main.post(it) }
                            }, { done?.let { main.post(it) } })
                        } else {
                            done?.let { main.post(it) }
                        }
                    }, { done?.let { main.post(it) } })
                }
            }
        }, { done?.let { main.post(it) } })
    }

    /** No dialogs: the app installs uBlock Origin itself and refuses anything else. */
    private val prompts = object : WebExtensionController.PromptDelegate {
        override fun onInstallPromptRequest(
            extension: WebExtension,
            permissions: Array<String>,
            origins: Array<String>,
            dataCollectionPermissions: Array<String>,
        ): GeckoResult<PermissionPromptResponse>? =
            GeckoResult.fromValue(PermissionPromptResponse(extension.id == UBLOCK_ID, false, false))

        override fun onUpdatePrompt(
            extension: WebExtension,
            newPermissions: Array<String>,
            newOrigins: Array<String>,
            newDataCollectionPermissions: Array<String>,
        ): GeckoResult<AllowOrDeny>? =
            GeckoResult.fromValue(if (extension.id == UBLOCK_ID) AllowOrDeny.ALLOW else AllowOrDeny.DENY)

        override fun onOptionalPrompt(
            extension: WebExtension,
            permissions: Array<String>,
            origins: Array<String>,
            dataCollectionPermissions: Array<String>,
        ): GeckoResult<AllowOrDeny>? = GeckoResult.fromValue(AllowOrDeny.DENY)
    }
}
