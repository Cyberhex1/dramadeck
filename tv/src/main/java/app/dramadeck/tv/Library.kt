package app.dramadeck.tv

import android.content.Context
import app.dramadeck.core.Lists
import app.dramadeck.core.Progress
import app.dramadeck.core.SavedDrama
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

/** A person watching on this TV: their My List and where they are in each drama. */
class Profile(
    val id: String,
    var name: String,
    var color: Int,
    val saved: LinkedHashMap<String, SavedDrama> = LinkedHashMap(),
    val progress: LinkedHashMap<String, Progress> = LinkedHashMap(),
)

/**
 * The "account" store: profiles, each with its saved dramas and watch progress, kept in one JSON
 * file in app storage. Used from the UI and from the phone-sync server thread, so every access
 * locks on this object.
 */
object Library {
    val COLORS = intArrayOf(
        0xFFFF4F8B.toInt(), 0xFF4FC3F7.toInt(), 0xFFFFB74D.toInt(), 0xFF81C784.toInt(),
        0xFFBA68C8.toInt(), 0xFFF06292.toInt(), 0xFF4DB6AC.toInt(), 0xFFFFD54F.toInt(),
    )

    private lateinit var file: File
    private val profiles = ArrayList<Profile>()
    private var currentId: String? = null
    private val writer = Executors.newSingleThreadExecutor()

    /** Runs on the main thread after any change, e.g. a phone added a drama. */
    var onChanged: (() -> Unit)? = null

    @Synchronized
    fun init(context: Context) {
        if (::file.isInitialized) return
        file = File(context.filesDir, "library.json")
        if (!file.exists()) return
        try {
            val root = JSONObject(file.readText())
            val arr = root.optJSONArray("profiles") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val p = Profile(o.getString("id"), o.optString("name", "Me"), o.optInt("color", COLORS[0]))
                Lists.savedFromJson(o.optJSONArray("saved")).forEach { p.saved[it.slug] = it }
                Lists.progressFromJson(o.optJSONArray("progress")).forEach { p.progress[it.slug] = it }
                profiles += p
            }
            currentId = root.optString("current").takeIf { id -> profiles.any { it.id == id } }
        } catch (e: Exception) {
            // A damaged file: keep a copy for recovery and start fresh.
            file.renameTo(File(context.filesDir, "library.broken.json"))
        }
    }

    @Synchronized
    fun profiles(): List<Profile> = profiles.toList()

    @Synchronized
    fun profile(id: String?): Profile? = profiles.firstOrNull { it.id == id }

    /** The profile watching now; null until one has been made. */
    @Synchronized
    fun current(): Profile? = profile(currentId) ?: profiles.firstOrNull()

    @Synchronized
    fun select(id: String) {
        if (profiles.any { it.id == id }) {
            currentId = id
            persist()
        }
    }

    @Synchronized
    fun create(name: String): Profile {
        val color = COLORS[profiles.size % COLORS.size]
        val p = Profile(UUID.randomUUID().toString().substring(0, 8), name.trim().ifEmpty { "Me" }.take(24), color)
        profiles += p
        if (currentId == null) currentId = p.id
        persist()
        return p
    }

    @Synchronized
    fun rename(id: String, name: String) {
        profile(id)?.name = name.trim().ifEmpty { "Me" }.take(24)
        persist()
    }

    @Synchronized
    fun delete(id: String) {
        profiles.removeAll { it.id == id }
        if (currentId == id) currentId = profiles.firstOrNull()?.id
        persist()
    }

    // ---- My List ----

    @Synchronized
    fun isSaved(profileId: String?, slug: String): Boolean =
        profile(profileId)?.saved?.get(slug)?.let { !it.removed } == true

    @Synchronized
    fun setSaved(profileId: String, slug: String, title: String, cover: String, episodes: Int, saved: Boolean) {
        val p = profile(profileId) ?: return
        val now = System.currentTimeMillis()
        val old = p.saved[slug]
        p.saved[slug] = SavedDrama(
            slug, title, cover, episodes,
            savedAt = if (saved && (old == null || old.removed)) now else old?.savedAt ?: now,
            updatedAt = now,
            removed = !saved,
        )
        persist()
    }

    /** Fresh title/cover/episode count from the site, without counting as a change for syncing. */
    @Synchronized
    fun refreshInfo(slug: String, title: String, cover: String, episodes: Int) {
        var changed = false
        for (p in profiles) {
            p.saved[slug]?.let { d ->
                if (d.cover != cover || d.title != title || d.episodes != episodes) {
                    p.saved[slug] = d.copy(title = title, cover = cover, episodes = episodes)
                    changed = true
                }
            }
            p.progress[slug]?.let { g ->
                if (g.cover != cover || g.title != title || g.episodes != episodes) {
                    p.progress[slug] = g.copy(title = title, cover = cover, episodes = episodes)
                    changed = true
                }
            }
        }
        if (changed) persist()
    }

    @Synchronized
    fun myList(profileId: String?): List<SavedDrama> =
        profile(profileId)?.saved?.values?.filter { !it.removed }?.sortedByDescending { it.savedAt }.orEmpty()

    /** Phone sync: merges the phone's copy into the profile's list and returns the result. */
    @Synchronized
    fun mergeSaved(profileId: String, incoming: List<SavedDrama>): List<SavedDrama>? {
        val p = profile(profileId) ?: return null
        val merged = Lists.merge(p.saved.values, incoming)
        val changed = merged.toSet() != p.saved.values.toSet()
        p.saved.clear()
        merged.forEach { p.saved[it.slug] = it }
        if (changed) persist()
        return merged
    }

    // ---- Progress ----

    @Synchronized
    fun progress(profileId: String?, slug: String): Progress? = profile(profileId)?.progress?.get(slug)

    @Synchronized
    fun recordProgress(profileId: String, g: Progress, flush: Boolean = false) {
        val p = profile(profileId) ?: return
        p.progress.remove(g.slug)
        p.progress[g.slug] = g
        // Keep the file small: the 100 most recent dramas.
        while (p.progress.size > 100) p.progress.remove(p.progress.keys.first())
        persist(notify = flush)
    }

    @Synchronized
    fun forgetProgress(profileId: String, slug: String) {
        profile(profileId)?.progress?.remove(slug)
        persist()
    }

    @Synchronized
    fun continueWatching(profileId: String?): List<Progress> =
        profile(profileId)?.progress?.values?.filter { !it.finished }?.sortedByDescending { it.updatedAt }.orEmpty()

    @Synchronized
    fun allProgress(profileId: String?): List<Progress> =
        profile(profileId)?.progress?.values?.sortedByDescending { it.updatedAt }.orEmpty()

    // ---- Storage ----

    private fun persist(notify: Boolean = true) {
        val json = JSONObject().put("current", currentId ?: "").put(
            "profiles",
            JSONArray().apply {
                for (p in profiles) {
                    put(
                        JSONObject().put("id", p.id).put("name", p.name).put("color", p.color)
                            .put("saved", Lists.savedToJson(p.saved.values))
                            .put("progress", Lists.progressToJson(p.progress.values)),
                    )
                }
            },
        ).toString()
        writer.execute {
            val tmp = File(file.parentFile, "library.json.tmp")
            tmp.writeText(json)
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
        if (notify) onChanged?.let { cb -> android.os.Handler(android.os.Looper.getMainLooper()).post(cb) }
    }
}
