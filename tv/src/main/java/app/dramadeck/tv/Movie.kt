package app.dramadeck.tv

import android.content.Context

/**
 * "Watch as a movie": a drama's episodes play back to back as one film, with one clock and one
 * progress bar for the whole drama. Episode lengths are learned as they play, and the length of
 * the episodes not seen yet is estimated from them.
 */
object Movie {
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("movie", Context.MODE_PRIVATE)

    /** Whether this drama was last watched as a movie, so resuming keeps it that way. */
    fun isOn(c: Context, slug: String) = prefs(c).getBoolean("on:$slug", false)

    fun setOn(c: Context, slug: String, on: Boolean) {
        if (isOn(c, slug) != on) prefs(c).edit().putBoolean("on:$slug", on).apply()
    }

    fun duration(c: Context, slug: String, ep: Int): Double = prefs(c).getFloat("d:$slug:$ep", 0f).toDouble()

    fun setDuration(c: Context, slug: String, ep: Int, sec: Double) {
        if (sec <= 1 || kotlin.math.abs(duration(c, slug, ep) - sec) < 0.5) return
        prefs(c).edit().putFloat("d:$slug:$ep", sec.toFloat()).apply()
    }

    /** Where episode [ep] starts in the movie, and how long the whole movie is (estimated where unknown). */
    fun timeline(c: Context, slug: String, total: Int, ep: Int): Pair<Double, Double> {
        val lengths = lengths(c, slug, if (total > 0) total else ep)
        return Pair(lengths.take(ep - 1).sum(), lengths.sum())
    }

    /** Where every episode starts in the movie (index 0 is episode 1), and the movie's length. */
    fun starts(c: Context, slug: String, total: Int): Pair<List<Double>, Double> {
        val lengths = lengths(c, slug, total.coerceAtLeast(1))
        var at = 0.0
        val starts = lengths.map { l -> at.also { at += l } }
        return Pair(starts, at)
    }

    private fun lengths(c: Context, slug: String, count: Int): List<Double> {
        val known = (1..count).map { duration(c, slug, it) }
        val seen = known.filter { it > 0 }
        val guess = if (seen.isEmpty()) 90.0 else seen.average()
        return known.map { if (it > 0) it else guess }
    }
}
