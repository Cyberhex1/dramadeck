package app.dramadeck.core

import org.json.JSONArray
import org.json.JSONObject

/** A drama as it appears in a list on the site: enough to show a poster and open it. */
data class DramaCard(val slug: String, val title: String, val cover: String) {
    fun toJson(): JSONObject = JSONObject().put("slug", slug).put("title", title).put("cover", cover)

    companion object {
        fun fromJson(o: JSONObject) = DramaCard(o.optString("slug"), o.optString("title"), o.optString("cover"))
    }
}

/** A drama's own page: title, cover, description and episode count. */
data class Series(
    val slug: String,
    val title: String,
    val cover: String,
    val description: String,
    val episodes: Int,
) {
    fun card() = DramaCard(slug, title, cover)
}

/**
 * One drama on a profile's My List. Removed entries stay as tombstones ([removed] = true) so a
 * removal on the phone wins over an older "saved" on the TV when the two sync.
 */
data class SavedDrama(
    val slug: String,
    val title: String,
    val cover: String,
    val episodes: Int,
    val savedAt: Long,
    val updatedAt: Long,
    val removed: Boolean = false,
) {
    fun card() = DramaCard(slug, title, cover)

    fun toJson(): JSONObject = JSONObject()
        .put("slug", slug).put("title", title).put("cover", cover).put("episodes", episodes)
        .put("savedAt", savedAt).put("updatedAt", updatedAt).put("removed", removed)

    companion object {
        fun fromJson(o: JSONObject) = SavedDrama(
            o.optString("slug"), o.optString("title"), o.optString("cover"), o.optInt("episodes"),
            o.optLong("savedAt"), o.optLong("updatedAt"), o.optBoolean("removed"),
        )
    }
}

/** Where a profile is in a drama: the episode, the position in it, and when that was. */
data class Progress(
    val slug: String,
    val title: String,
    val cover: String,
    val episode: Int,
    val episodes: Int,
    val positionSec: Double,
    val durationSec: Double,
    val updatedAt: Long,
) {
    fun card() = DramaCard(slug, title, cover)

    /** True once the last episode has been watched to (nearly) the end. */
    val finished: Boolean
        get() = episodes > 0 && episode >= episodes && durationSec > 0 && positionSec >= durationSec - 5

    fun toJson(): JSONObject = JSONObject()
        .put("slug", slug).put("title", title).put("cover", cover).put("episode", episode)
        .put("episodes", episodes).put("position", positionSec).put("duration", durationSec)
        .put("updatedAt", updatedAt)

    companion object {
        fun fromJson(o: JSONObject) = Progress(
            o.optString("slug"), o.optString("title"), o.optString("cover"), o.optInt("episode", 1),
            o.optInt("episodes"), o.optDouble("position", 0.0), o.optDouble("duration", 0.0),
            o.optLong("updatedAt"),
        )
    }
}

object Lists {
    /**
     * Merges two copies of a My List: per drama, the most recent change wins (a save or a removal).
     * Both the TV and the phone run this, so they end up with the same list.
     */
    fun merge(a: Collection<SavedDrama>, b: Collection<SavedDrama>): List<SavedDrama> {
        val out = LinkedHashMap<String, SavedDrama>()
        for (d in a + b) {
            val cur = out[d.slug]
            if (cur == null || d.updatedAt > cur.updatedAt) out[d.slug] = d
        }
        return out.values.sortedByDescending { it.savedAt }
    }

    fun savedToJson(list: Collection<SavedDrama>) = JSONArray().apply { list.forEach { put(it.toJson()) } }

    fun savedFromJson(a: JSONArray?): List<SavedDrama> =
        (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it)?.let(SavedDrama::fromJson) }
            .filter { it.slug.isNotEmpty() }

    fun progressToJson(list: Collection<Progress>) = JSONArray().apply { list.forEach { put(it.toJson()) } }

    fun progressFromJson(a: JSONArray?): List<Progress> =
        (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it)?.let(Progress::fromJson) }
            .filter { it.slug.isNotEmpty() }

    fun cardsToJson(list: Collection<DramaCard>) = JSONArray().apply { list.forEach { put(it.toJson()) } }

    fun cardsFromJson(a: JSONArray?): List<DramaCard> =
        (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it)?.let(DramaCard::fromJson) }
}
