package app.dramadeck.core

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Reads dramatip.net's pages: drama lists (categories, search) and a drama's own page. The site has
 * no public API, so this parses its HTML; the patterns are deliberately loose. Network calls: run
 * them off the main thread.
 */
object Site {
    const val DEFAULT_BASE = "https://dramatip.net"

    /** The site's address. Settings can change it if the site ever moves. */
    @Volatile
    var base = DEFAULT_BASE

    private const val UA =
        "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
    private const val CACHE_MS = 20L * 60 * 1000

    data class Category(val slug: String, val name: String)

    /** Rows on the TV home screen and the phone's Discover tab, in order. */
    val HOME_ROWS = listOf(
        Category("trending", "Trending now"),
        Category("new-releases", "New releases"),
        Category("popular", "Most watched"),
        Category("romance", "Romance & sweet love"),
        Category("ceo-billionaire", "CEO & billionaire"),
        Category("revenge", "Revenge & payback"),
        Category("hidden-identity", "Hidden identity"),
        Category("strong-women", "Strong women"),
        Category("second-chance", "Second chance & rebirth"),
        Category("fantasy", "Fantasy & supernatural"),
        Category("family-drama", "Family drama"),
        Category("historical", "Historical & period"),
    )

    /** Every genre the site lists, for the Genres screen. */
    val GENRES = listOf(
        Category("romance", "Romance & Sweet Love"),
        Category("ceo-billionaire", "CEO & Billionaire"),
        Category("revenge", "Revenge & Payback"),
        Category("hidden-identity", "Hidden Identity"),
        Category("strong-women", "Strong Women"),
        Category("second-chance", "Second Chance & Rebirth"),
        Category("marriage-love", "Marriage & Love"),
        Category("divorce-remarriage", "Divorce & Remarriage"),
        Category("enemies-to-lovers", "Enemies to Lovers"),
        Category("dark-romance", "Dark Romance"),
        Category("adored", "Adored & Pampered"),
        Category("rich-family", "Rich Family & Elite"),
        Category("family-drama", "Family Drama"),
        Category("pregnancy-babies", "Pregnancy & Babies"),
        Category("regret", "Regret & Too Late"),
        Category("reunion", "Reunion"),
        Category("rise-comeback", "Rise & Comeback"),
        Category("powerful-hero", "Powerful Hero"),
        Category("mafia", "Mafia"),
        Category("fantasy", "Fantasy & Supernatural"),
        Category("system", "System"),
        Category("historical", "Historical & Period"),
        Category("modern-drama", "Modern Drama"),
        Category("mystery-suspense", "Mystery & Suspense"),
        Category("youth-campus", "Youth & Campus"),
        Category("anime", "Anime"),
        Category("bl-lgbtq", "BL & LGBTQ+"),
        Category("harem-polyamory", "Harem & Polyamory"),
    )

    private val cache = HashMap<String, Pair<Long, Any>>()

    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> cached(key: String, load: () -> T): T {
        synchronized(cache) {
            cache[key]?.let { (at, v) -> if (System.currentTimeMillis() - at < CACHE_MS) return v as T }
        }
        val v = load()
        synchronized(cache) {
            // Searches and pages add up over a long evening: keep the newest few hundred.
            if (cache.size >= 300) cache.entries.minByOrNull { it.value.first }?.let { cache.remove(it.key) }
            cache[key] = System.currentTimeMillis() to v
        }
        return v
    }

    fun clearCache() = synchronized(cache) { cache.clear() }

    /** A genre or list page; [page] counts from 1. */
    fun category(slug: String, page: Int = 1): List<DramaCard> = cached("cat:$slug:$page") {
        val path = if (page <= 1) "/category/$slug" else "/category/$slug/page/$page"
        cards(get(base + path))
    }

    fun search(query: String): List<DramaCard> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        return cached("search:${q.lowercase()}") {
            cards(get(base + "/search?q=" + URLEncoder.encode(q, "UTF-8")))
        }
    }

    fun series(slug: String): Series = cached("series:$slug") { parseSeries(slug, get("$base/series/$slug")) }

    fun seriesUrl(slug: String) = "$base/series/$slug"

    fun episodeUrl(slug: String, episode: Int) = "$base/series/$slug/episode-$episode"

    /** "countdown-to-goodbye" and 3 from an episode address, else null. */
    fun parseEpisodeUrl(url: String): Pair<String, Int>? {
        val m = Regex("/series/([^/?#]+)/episode-(\\d+)").find(url) ?: return null
        return m.groupValues[1] to (m.groupValues[2].toIntOrNull() ?: return null)
    }

    // ---- HTML parsing ----

    private val CARD = Regex(
        "<a\\b[^>]*href=\"/series/([^\"/?#]+)\"[^>]*>\\s*<img\\b([^>]*)>",
        RegexOption.IGNORE_CASE,
    )

    /** Every poster link on a list page, in page order, each drama once. */
    fun cards(html: String): List<DramaCard> {
        val out = LinkedHashMap<String, DramaCard>()
        for (m in CARD.findAll(html)) {
            val slug = m.groupValues[1]
            if (slug in out) continue
            val img = m.groupValues[2]
            val title = unescape(attr(img, "alt")).trim()
            val cover = pickImage(img)
            if (title.isNotEmpty() && cover.isNotEmpty()) out[slug] = DramaCard(slug, title, cover)
        }
        return out.values.toList()
    }

    private fun parseSeries(slug: String, html: String): Series {
        val ld = Regex("<script type=\"application/ld\\+json\">(.*?)</script>", RegexOption.DOT_MATCHES_ALL)
            .findAll(html).map { it.groupValues[1] }.firstOrNull { it.contains("\"TVSeries\"") }.orEmpty()
        val ldName = jsonString(ld, "name")
        val ldImage = jsonString(ld, "image")
        val ldEpisodes = Regex("\"numberOfEpisodes\":(\\d+)").find(ld)?.groupValues?.get(1)?.toIntOrNull()
        val h1 = Regex("<h1[^>]*>(.*?)</h1>", RegexOption.DOT_MATCHES_ALL).find(html)?.groupValues?.get(1)
            ?.replace(Regex("<[^>]+>"), "")?.let(::unescape)?.trim()
        val title = ldName.ifEmpty { h1.orEmpty() }.ifEmpty { slug.replace('-', ' ') }
        val cover = ldImage.ifEmpty { unescape(meta(html, "og:image")) }

        // Episode links, in case the page has no structured count.
        val epLinks = Regex("href=\"/series/${Regex.escape(slug)}/episode-(\\d+)\"").findAll(html)
            .mapNotNull { it.groupValues[1].toIntOrNull() }.maxOrNull() ?: 0
        val episodes = ldEpisodes ?: epLinks

        // The meta description is often junk ("第01集"); fall back to the page's own summary line.
        val metaDesc = unescape(meta(html, "description")).trim()
        val summary = Regex("<p[^>]*>([^<]{60,1200})</p>").findAll(html).map { unescape(it.groupValues[1]).trim() }
            .firstOrNull { it.startsWith(title, ignoreCase = true) }.orEmpty()
        val description = if (metaDesc.length >= 40 && !metaDesc.startsWith("第")) metaDesc else summary

        return Series(slug, title, cover, description, episodes)
    }

    private fun meta(html: String, name: String): String =
        Regex("<meta (?:name|property)=\"${Regex.escape(name)}\" content=\"([^\"]*)\"").find(html)?.groupValues?.get(1).orEmpty()

    private fun attr(tag: String, name: String): String =
        Regex("\\b${Regex.escape(name)}=\"([^\"]*)\"", RegexOption.IGNORE_CASE).find(tag)?.groupValues?.get(1).orEmpty()

    /** The srcset candidate closest to 384 px wide (sharp on a TV, small to download), else src. */
    private fun pickImage(img: String): String {
        val srcset = unescape(attr(img, "srcset"))
        if (srcset.isNotEmpty()) {
            val best = srcset.split(Regex(",\\s+(?=https?://)"))
                .mapNotNull { part ->
                    val bits = part.trim().split(Regex("\\s+"))
                    val w = bits.getOrNull(1)?.removeSuffix("w")?.toIntOrNull() ?: return@mapNotNull null
                    bits[0] to w
                }
                .minByOrNull { (_, w) -> if (w >= 384) w - 384 else (384 - w) * 2 }
            if (best != null) return absolute(best.first)
        }
        return absolute(unescape(attr(img, "src")))
    }

    private fun absolute(u: String): String = when {
        u.isEmpty() -> ""
        u.startsWith("//") -> "https:$u"
        u.startsWith("/") -> base + u
        else -> u
    }

    /** A string field from a JSON blob, without parsing all of it (the blobs are large). */
    private fun jsonString(json: String, key: String): String {
        val m = Regex("\"${Regex.escape(key)}\":\"((?:[^\"\\\\]|\\\\.)*)\"").find(json) ?: return ""
        return try {
            org.json.JSONObject("{\"v\":\"${m.groupValues[1]}\"}").getString("v")
        } catch (e: Exception) {
            m.groupValues[1]
        }
    }

    fun unescape(s: String): String {
        if (!s.contains('&')) return s
        return Regex("&(#x[0-9a-fA-F]+|#\\d+|amp|lt|gt|quot|apos|nbsp);").replace(s) { m ->
            val e = m.groupValues[1]
            when {
                e.startsWith("#x") -> e.substring(2).toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: m.value
                e.startsWith("#") -> e.substring(1).toIntOrNull()?.let { String(Character.toChars(it)) } ?: m.value
                e == "amp" -> "&"
                e == "lt" -> "<"
                e == "gt" -> ">"
                e == "quot" -> "\""
                e == "apos" -> "'"
                else -> " "
            }
        }
    }

    // ---- HTTP ----

    fun get(url: String): String {
        var lastError: Exception? = null
        repeat(2) { attempt ->
            try {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 15000
                conn.readTimeout = 30000
                conn.setRequestProperty("User-Agent", UA)
                conn.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
                try {
                    val code = conn.responseCode
                    if (code !in 200..299) throw java.io.IOException("HTTP $code for $url")
                    return conn.inputStream.bufferedReader().use { it.readText() }
                } finally {
                    conn.disconnect()
                }
            } catch (e: Exception) {
                lastError = e
                if (attempt == 0) Thread.sleep(600)
            }
        }
        throw lastError!!
    }
}
