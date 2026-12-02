package app.dramadeck.phone

import android.content.Context
import app.dramadeck.core.Lists
import app.dramadeck.core.Progress
import app.dramadeck.core.SavedDrama
import app.dramadeck.core.Site
import org.json.JSONObject
import java.io.File

/** The TV this phone is paired with, and which of its profiles the phone saves to. */
data class TvPairing(
    val host: String,
    val port: Int,
    val key: String,
    val tvName: String,
    val profileId: String,
    val profileName: String,
)

/**
 * The phone's copy of My List (with removal tombstones, for syncing), the TV's watch progress as
 * of the last sync, and the pairing. One JSON file in app storage.
 */
object Store {
    private lateinit var file: File
    private val saved = LinkedHashMap<String, SavedDrama>()
    private val progress = ArrayList<Progress>()
    var pairing: TvPairing? = null
        private set
    var lastSync = 0L
        private set
    var recentSearches: List<String> = emptyList()
        private set

    @Synchronized
    fun init(context: Context) {
        if (::file.isInitialized) return
        file = File(context.filesDir, "phone.json")
        if (!file.exists()) return
        try {
            val o = JSONObject(file.readText())
            Lists.savedFromJson(o.optJSONArray("saved")).forEach { saved[it.slug] = it }
            progress += Lists.progressFromJson(o.optJSONArray("progress"))
            lastSync = o.optLong("lastSync")
            o.optString("site").takeIf { it.startsWith("http") }?.let { Site.base = it }
            o.optJSONObject("tv")?.let { t ->
                pairing = TvPairing(
                    t.optString("host"), t.optInt("port"), t.optString("key"), t.optString("name"),
                    t.optString("profileId"), t.optString("profileName"),
                )
            }
            val rs = o.optJSONArray("recentSearches")
            recentSearches = (0 until (rs?.length() ?: 0)).map { rs!!.optString(it) }.filter { it.isNotBlank() }
        } catch (e: Exception) {
            file.renameTo(File(context.filesDir, "phone.broken.json"))
        }
    }

    @Synchronized
    fun myList(): List<SavedDrama> = saved.values.filter { !it.removed }.sortedByDescending { it.savedAt }

    @Synchronized
    fun allSaved(): List<SavedDrama> = saved.values.toList()

    @Synchronized
    fun isSaved(slug: String) = saved[slug]?.removed == false

    @Synchronized
    fun setSaved(slug: String, title: String, cover: String, episodes: Int, on: Boolean) {
        val now = System.currentTimeMillis()
        val old = saved[slug]
        saved[slug] = SavedDrama(
            slug, title, cover, episodes,
            savedAt = if (on && (old == null || old.removed)) now else old?.savedAt ?: now,
            updatedAt = now,
            removed = !on,
        )
        persist()
    }

    @Synchronized
    fun refreshInfo(slug: String, title: String, cover: String, episodes: Int) {
        val d = saved[slug] ?: return
        if (d.title != title || d.cover != cover || d.episodes != episodes) {
            saved[slug] = d.copy(title = title, cover = cover, episodes = episodes)
            persist()
        }
    }

    /** Result of a sync: the TV's merged list replaces ours. */
    @Synchronized
    fun applySync(merged: List<SavedDrama>, tvProgress: List<Progress>, site: String?, profileName: String?) {
        // Keep anything changed here while the sync was in flight.
        val result = Lists.merge(merged, saved.values)
        saved.clear()
        result.forEach { saved[it.slug] = it }
        progress.clear()
        progress += tvProgress
        lastSync = System.currentTimeMillis()
        if (site != null && site.startsWith("http") && site != Site.base) Site.base = site
        val p = pairing
        if (p != null && profileName != null && profileName != p.profileName) pairing = p.copy(profileName = profileName)
        persist()
    }

    @Synchronized
    fun progress(): List<Progress> = progress.toList()

    @Synchronized
    fun progress(slug: String): Progress? = progress.firstOrNull { it.slug == slug }

    @Synchronized
    fun setPairing(p: TvPairing?) {
        pairing = p
        if (p == null) {
            progress.clear()
            lastSync = 0
        }
        persist()
    }

    @Synchronized
    fun addRecentSearch(q: String) {
        recentSearches = (listOf(q.trim()) + recentSearches.filter { !it.equals(q.trim(), ignoreCase = true) }).take(8)
        persist()
    }

    private fun persist() {
        val o = JSONObject()
            .put("saved", Lists.savedToJson(saved.values))
            .put("progress", Lists.progressToJson(progress))
            .put("lastSync", lastSync)
            .put("site", Site.base)
            .put("recentSearches", org.json.JSONArray(recentSearches))
        pairing?.let {
            o.put(
                "tv",
                JSONObject().put("host", it.host).put("port", it.port).put("key", it.key).put("name", it.tvName)
                    .put("profileId", it.profileId).put("profileName", it.profileName),
            )
        }
        val tmp = File(file.parentFile, "phone.json.tmp")
        tmp.writeText(o.toString())
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }
}
