package app.dramadeck.tv

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.dramadeck.core.DramaCard
import app.dramadeck.core.Images
import app.dramadeck.core.Series
import app.dramadeck.core.Site

/** A drama: cover, summary, Play/Resume, My List, and every episode. */
class SeriesActivity : Activity() {

    private lateinit var slug: String
    private var series: Series? = null
    private var loaded = false
    private var title = ""
    private var cover = ""

    private lateinit var poster: ImageView
    private lateinit var posterTitle: TextView
    private lateinit var titleView: TextView
    private lateinit var meta: TextView
    private lateinit var desc: TextView
    private lateinit var actions: LinearLayout
    private lateinit var episodes: LinearLayout
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TvApp.init(this)
        slug = intent.getStringExtra(EXTRA_SLUG).orEmpty()
        title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        cover = intent.getStringExtra(EXTRA_COVER).orEmpty()
        buildViews()
        load()
    }

    private fun buildViews() {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(56), dp(40), dp(40), dp(24))
        }
        val posterW = dp(250)
        poster = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
        }
        // The title shows through when the cover won't load (some image hosts refuse the app).
        posterTitle = coverPlaceholder(this).apply { textSize = 24f; text = title }
        val coverBox = FrameLayout(this).apply {
            background = rounded(Pal.SURFACE, 10)
            clipToOutline = true
            addView(posterTitle, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(poster, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        page.addView(coverBox, LinearLayout.LayoutParams(posterW, posterW * 3 / 2))

        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(40), 0, 0, 0)
            clipChildren = false
            clipToPadding = false
        }
        titleView = text(title, 34f, bold = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        meta = text("", 18f, color = Pal.ACCENT).apply { setPadding(0, dp(6), 0, 0) }
        desc = text("", 17f, color = Pal.MUTED).apply {
            maxLines = 4
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(10), 0, dp(10))
            setLineSpacing(0f, 1.15f)
        }
        actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
        }
        episodes = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(0, dp(4), 0, dp(24))
        }
        right.addView(titleView)
        right.addView(meta)
        right.addView(desc)
        // Scrolls sideways if the buttons need more room than the page has, rather than squeezing them.
        right.addView(android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipChildren = false
            clipToPadding = false
            addView(actions)
        })
        right.addView(text("Episodes", 20f, bold = true).apply { setPadding(dp(6), dp(16), 0, dp(4)) })
        right.addView(ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            clipChildren = false
            addView(episodes)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        page.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        setContentView(page)
        Images.load(poster, cover, posterW)
        meta.text = "Loading…"
    }

    private fun load() {
        Thread {
            val s = try { Site.series(slug) } catch (e: Exception) { null }
            handler.post {
                if (isFinishing) return@post
                loaded = true
                if (s == null) {
                    meta.text = "Couldn't load this drama. Check the internet connection."
                    render()
                    return@post
                }
                series = s
                title = s.title
                if (s.cover.isNotEmpty() && s.cover != cover) {
                    cover = s.cover
                    Images.load(poster, cover, dp(250))
                }
                Library.refreshInfo(slug, s.title, s.cover, s.episodes)
                render()
                // Find the episode Play/Resume would start while the user reads, so it starts at once.
                Streams.prefetch(this, slug, PlayerActivity.resumePoint(slug, s.episodes).first)
            }
        }.start()
    }

    override fun onStart() {
        super.onStart()
        if (poster.tag == null) Images.load(poster, cover, dp(250))
    }

    override fun onStop() {
        // Behind the player: give the cover's memory to the video.
        Images.clear(poster)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (loaded) render()
    }

    private fun render() {
        val s = series
        val total = s?.episodes ?: 0
        titleView.text = title
        posterTitle.text = title
        if (s != null) {
            meta.text = if (total > 0) "$total episodes" else ""
            desc.text = s.description
            desc.visibility = if (s.description.isEmpty()) View.GONE else View.VISIBLE
        }
        val profileId = Library.current()?.id
        val g = Library.progress(profileId, slug)?.takeIf { !it.finished }
        val focusedId = currentFocus?.id ?: View.NO_ID

        actions.removeAllViews()
        val started = g != null && (g.episode > 1 || g.positionSec > 5)
        val asMovie = Movie.isOn(this, slug)
        // Two ways to watch, always both on offer: episode by episode, or all of it as one film.
        // The way it was last watched comes first and is highlighted.
        fun open(movie: Boolean) = startActivity(
            if (started) PlayerActivity.resumeIntent(this, slug, title, cover, total, movie = movie)
            else PlayerActivity.intent(this, slug, title, cover, total, 1, 0.0, movie = movie),
        )
        val byEpisode = tvButton(
            if (started) "▶  Resume episode ${g!!.episode}" else "▶  Play episodes",
            primary = !asMovie,
        ) { open(false) }.apply { id = ID_PLAY }
        val film = tvButton(
            if (started) "🎬  Resume movie" else "🎬  Play as a movie",
            primary = asMovie,
        ) { open(true) }.apply { id = ID_MOVIE }
        if (asMovie) {
            actions.addView(film)
            actions.addView(byEpisode)
        } else {
            actions.addView(byEpisode)
            actions.addView(film)
        }
        if (started) {
            actions.addView(tvButton("Start over") {
                startActivity(PlayerActivity.intent(this, slug, title, cover, total, 1, 0.0, movie = asMovie))
            }.apply { id = ID_RESTART })
        }
        val saved = Library.isSaved(profileId, slug)
        actions.addView(tvButton(if (saved) "✓  In My List" else "+  My List") {
            val p = Library.current() ?: return@tvButton
            Library.setSaved(p.id, slug, title, cover, total, !saved)
            toast(if (saved) "Removed from My List" else "Added to My List")
            render()
            findViewById<View>(ID_LIST)?.requestFocus()
        }.apply { id = ID_LIST })

        // Episode grid, 10 to a row; the one in progress is highlighted.
        episodes.removeAllViews()
        if (total > 0) {
            var row: LinearLayout? = null
            for (n in 1..total) {
                if ((n - 1) % 10 == 0) {
                    row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        clipChildren = false
                        clipToPadding = false
                    }
                    episodes.addView(row)
                }
                val current = g?.episode == n
                val b: Button = tvButton(n.toString(), primary = current) {
                    val resume = if (g?.episode == n) g.positionSec else 0.0
                    startActivity(PlayerActivity.intent(this, slug, title, cover, total, n, resume, movie = asMovie))
                }
                b.layoutParams = LinearLayout.LayoutParams(dp(68), dp(52)).apply { setMargins(dp(5), dp(5), dp(5), dp(5)) }
                b.setPadding(0, 0, 0, 0)
                row!!.addView(b)
            }
        }
        val refocus = findViewById<View>(focusedId)
        if (refocus != null && refocus.isShown) refocus.requestFocus() else (if (asMovie) film else byEpisode).requestFocus()
    }

    companion object {
        private const val EXTRA_SLUG = "slug"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_COVER = "cover"
        private const val ID_PLAY = 0x7d0001
        private const val ID_RESTART = 0x7d0002
        private const val ID_LIST = 0x7d0003
        private const val ID_MOVIE = 0x7d0004

        fun intent(context: Context, card: DramaCard): Intent =
            Intent(context, SeriesActivity::class.java)
                .putExtra(EXTRA_SLUG, card.slug).putExtra(EXTRA_TITLE, card.title).putExtra(EXTRA_COVER, card.cover)
    }
}
