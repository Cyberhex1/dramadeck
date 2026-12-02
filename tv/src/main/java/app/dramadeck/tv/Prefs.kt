package app.dramadeck.tv

import android.content.Context
import android.content.SharedPreferences
import app.dramadeck.core.Site

/** Small settings; profiles and lists live in [Library]. */
object Prefs {
    private lateinit var sp: SharedPreferences

    fun init(context: Context) {
        if (::sp.isInitialized) return
        sp = context.applicationContext.getSharedPreferences("dramadeck", Context.MODE_PRIVATE)
        Site.base = siteBase
    }

    /** The site's address; changeable in Settings in case it moves. */
    var siteBase: String
        get() = sp.getString("site_base", null) ?: Site.DEFAULT_BASE
        set(v) {
            val clean = v.trim().trimEnd('/').let { if (it.startsWith("http")) it else "https://$it" }
            sp.edit().putString("site_base", clean).apply()
            Site.base = clean
            Site.clearCache()
        }

    val siteHost: String
        get() = android.net.Uri.parse(siteBase).host.orEmpty()

    /** Ask "Who's watching?" on launch when there are several profiles. */
    var askProfileOnStart: Boolean
        get() = sp.getBoolean("ask_profile", true)
        set(v) = sp.edit().putBoolean("ask_profile", v).apply()

    var adBlock: Boolean
        get() = sp.getBoolean("ad_block", true)
        set(v) = sp.edit().putBoolean("ad_block", v).apply()

    var lastAdBlockUpdate: Long
        get() = sp.getLong("ublock_updated", 0)
        set(v) = sp.edit().putLong("ublock_updated", v).apply()

    var autoUpdateCheck: Boolean
        get() = sp.getBoolean("auto_update", true)
        set(v) = sp.edit().putBoolean("auto_update", v).apply()

    var lastUpdateCheck: Long
        get() = sp.getLong("update_checked", 0)
        set(v) = sp.edit().putLong("update_checked", v).apply()

    var availableUpdate: String?
        get() = sp.getString("update_available", null)
        set(v) = sp.edit().putString("update_available", v).apply()

    /** Pairing key the phone app must send; changing it unpairs every phone. */
    var remoteKey: String
        get() = sp.getString("remote_key", "").orEmpty()
        set(v) = sp.edit().putString("remote_key", v).apply()

    /** Names of phones that have paired, for Settings. */
    var pairedPhones: Set<String>
        get() = sp.getStringSet("paired_phones", emptySet()).orEmpty()
        set(v) = sp.edit().putStringSet("paired_phones", v).apply()
}
