package app.dramadeck.tv

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.dramadeck.core.DramaCard
import app.dramadeck.core.Site
import app.dramadeck.core.Updater
import java.util.concurrent.Executors

/**
 * Home: Continue watching and My List for the current profile, then rows of dramas from the site.
 * Select opens a drama; on Continue watching it resumes playback straight away.
 */
class HomeActivity : Activity() {

    private lateinit var rows: LinearLayout
    private lateinit var profileButton: TextView
    private lateinit var updateButton: View
    private lateinit var continueRow: Row
    private lateinit var listRow: Row
    private val siteRows = ArrayList<Pair<Site.Category, Row>>()
    private val handler = Handler(Looper.getMainLooper())
    private val loader = Executors.newFixedThreadPool(2)
    private var shownProfile: String? = null
    private val posters = PosterWindow(this)

    override fun onStart() {
        super.onStart()
        posters.start()
    }

    override fun onStop() {
        // Behind the player: give the covers' memory to the video.
        posters.stop()
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TvApp.init(this)
        buildViews()

        Updater.cleanup(this)
        backgroundUpdateCheck()
        // Start Gecko early (it takes a few seconds on a TV stick) and make sure uBlock Origin is in.
        handler.postDelayed({ if (!isFinishing) Gecko.ensureAdBlock(this) }, 1500)

        if (Library.profiles().isEmpty() || (Library.profiles().size > 1 && Prefs.askProfileOnStart)) {
            startActivity(Intent(this, ProfilesActivity::class.java))
        }
    }

    private fun buildViews() {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(48), dp(24), dp(24), 0)
        }

        // Top bar: app name, profile, search, genres, settings.
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        bar.addView(text("DramaDeck", 30f, bold = true, color = Pal.ACCENT).apply {
            setPadding(0, 0, dp(28), 0)
        })
        profileButton = tvButton("Profile") { startActivity(Intent(this, ProfilesActivity::class.java)) }
        bar.addView(profileButton)
        bar.addView(tvButton("Search") { startActivity(GridActivity.search(this)) })
        bar.addView(tvButton("Genres") { startActivity(Intent(this, GenresActivity::class.java)) })
        bar.addView(tvButton("My List") { startActivity(GridActivity.myList(this)) })
        bar.addView(tvButton("Phone") { showPhoneQr(this) })
        bar.addView(tvButton("Settings") { startActivity(Intent(this, SettingsActivity::class.java)) })
        updateButton = tvButton("Update ready", primary = true) {
            startActivity(Intent(this, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_UPDATE, true))
        }.apply { visibility = View.GONE }
        bar.addView(updateButton)
        page.addView(bar)

        rows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(0, dp(8), 0, dp(48))
        }
        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            clipChildren = false
            addView(rows)
        }
        page.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        continueRow = Row("Continue watching")
        listRow = Row("My List")
        rows.addView(continueRow.view)
        rows.addView(listRow.view)
        for (c in Site.HOME_ROWS) {
            val r = Row(c.name)
            r.setLoading()
            siteRows += c to r
            rows.addView(r.view)
        }
        setContentView(page)
        loadSiteRows()
        // Resting on a poster for a moment starts finding its video, so choosing it plays sooner.
        page.viewTreeObserver.addOnGlobalFocusChangeListener { _, now ->
            handler.removeCallbacks(guessNext)
            guessed = (now as? PosterView)?.card
            if (guessed != null) handler.postDelayed(guessNext, 900)
        }
    }

    private var guessed: DramaCard? = null
    private val guessNext = Runnable {
        val c = guessed ?: return@Runnable
        if (isFinishing) return@Runnable
        val total = Library.progress(Library.current()?.id, c.slug)?.episodes ?: 0
        Streams.prefetch(this, c.slug, PlayerActivity.resumePoint(c.slug, total).first, guess = true)
    }

    override fun onResume() {
        super.onResume()
        Library.onChanged = { refreshLocalRows() }
        refreshLocalRows()
        updateButton.visibility = if (pendingUpdate() != null) View.VISIBLE else View.GONE
    }

    override fun onPause() {
        Library.onChanged = null
        super.onPause()
    }

    private fun refreshLocalRows() {
        val p = Library.current()
        profileButton.text = p?.name ?: "Profile"
        if (shownProfile != p?.id) {
            shownProfile = p?.id
        }
        val cont = Library.continueWatching(p?.id)
        continueRow.view.visibility = if (cont.isEmpty()) View.GONE else View.VISIBLE
        continueRow.setItems(cont.map { it.card() }) { poster, card ->
            val g = cont.first { it.slug == card.slug }
            val frac = if (g.durationSec > 0) (g.positionSec / g.durationSec).toFloat() else 0f
            poster.bind(card, "Episode ${g.episode}" + if (g.episodes > 0) " of ${g.episodes}" else "", frac) {
                refreshCover(card.slug)
            }
            poster.setOnClickListener {
                startActivity(PlayerActivity.resumeIntent(this, g.slug, g.title, g.cover, g.episodes))
            }
        }
        // The drama most likely to be resumed starts at once if its video is already found.
        cont.firstOrNull()?.let { g -> Streams.prefetch(this, g.slug, PlayerActivity.resumePoint(g.slug, g.episodes).first) }
        val mine = Library.myList(p?.id)
        listRow.view.visibility = if (mine.isEmpty()) View.GONE else View.VISIBLE
        listRow.setItems(mine.map { it.card() }) { poster, card ->
            poster.bind(card) { refreshCover(card.slug) }
            poster.setOnClickListener { openSeries(card) }
        }
    }

    /** Some covers are signed links that expire; fetch the drama's page again for a fresh one. */
    private val refreshing = HashSet<String>()

    private fun refreshCover(slug: String) {
        if (!refreshing.add(slug)) return
        loader.execute {
            try {
                Site.clearCache()
                val s = Site.series(slug)
                Library.refreshInfo(slug, s.title, s.cover, s.episodes)
            } catch (e: Exception) {
                // Offline: keep the old cover.
            }
        }
    }

    private fun loadSiteRows() {
        for ((cat, row) in siteRows) {
            loader.execute {
                val cards = try { Site.category(cat.slug) } catch (e: Exception) { null }
                handler.post {
                    if (isFinishing) return@post
                    if (cards == null) {
                        row.setMessage("Couldn't load. Check the internet connection.")
                    } else {
                        row.setItems(cards.take(20), seeAll = { startActivity(GridActivity.category(this, cat.slug, cat.name)) }) { poster, card ->
                            poster.bind(card)
                            poster.setOnClickListener { openSeries(card) }
                        }
                    }
                }
            }
        }
    }

    private fun openSeries(card: DramaCard) = startActivity(SeriesActivity.intent(this, card))

    private fun pendingUpdate(): String? =
        Prefs.availableUpdate?.takeIf { Updater.isNewer(it, Updater.installedVersion(this)) }

    private fun backgroundUpdateCheck() {
        val now = System.currentTimeMillis()
        if (!Prefs.autoUpdateCheck || now - Prefs.lastUpdateCheck < 24L * 60 * 60 * 1000) return
        Prefs.lastUpdateCheck = now
        loader.execute {
            try {
                val latest = Updater.fetchLatest(TvApp.updateAssetName(this))
                Prefs.availableUpdate = latest?.version?.takeIf { latest.apkUrl.isNotEmpty() }
                handler.post { updateButton.visibility = if (pendingUpdate() != null) View.VISIBLE else View.GONE }
            } catch (e: Exception) {
                // Offline: try again tomorrow.
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Menu on a poster opens the drama's page (Select on Continue watching plays it).
        if (event.keyCode == KeyEvent.KEYCODE_MENU && event.action == KeyEvent.ACTION_UP) {
            (currentFocus as? PosterView)?.card?.let { openSeries(it); return true }
        }
        return super.dispatchKeyEvent(event)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        tvDialog(this)
            .setMessage("Exit DramaDeck?")
            .setPositiveButton("Exit") { _, _ -> finish() }
            .setNegativeButton("Stay", null)
            .show()
    }

    override fun onDestroy() {
        loader.shutdownNow()
        super.onDestroy()
    }

    /** One titled, horizontally scrolling row of posters. */
    inner class Row(title: String) {
        val view = LinearLayout(this@HomeActivity).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        private val strip = LinearLayout(this@HomeActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(4), dp(14), dp(48), dp(14))
        }
        private val note = text("", 16f, color = Pal.MUTED).apply { setPadding(dp(4), dp(8), 0, dp(16)) }
        private var shown: List<String> = emptyList()

        init {
            view.addView(text(title, 22f, bold = true).apply { setPadding(dp(4), dp(18), 0, 0) })
            view.addView(HorizontalScrollView(this@HomeActivity).apply {
                isHorizontalScrollBarEnabled = false
                clipChildren = false
                clipToPadding = false
                addView(strip)
            })
            view.addView(note)
            note.visibility = View.GONE
        }

        fun setLoading() = setMessage("Loading…")

        fun setMessage(msg: String) {
            note.text = msg
            note.visibility = View.VISIBLE
        }

        fun setItems(cards: List<DramaCard>, seeAll: (() -> Unit)? = null, bind: (PosterView, DramaCard) -> Unit) {
            note.visibility = View.GONE
            val slugs = cards.map { it.slug + it.cover }
            val focusedSlug = (currentFocus as? PosterView)?.takeIf { it.parent === strip }?.card?.slug
            if (slugs == shown && strip.childCount > 0) {
                // Same dramas: just rebind (progress may have moved).
                for (i in cards.indices) (strip.getChildAt(i) as? PosterView)?.let { bind(it, cards[i]) }
                return
            }
            shown = slugs
            strip.removeAllViews()
            val w = dp(150)
            for (c in cards) {
                val p = PosterView(this@HomeActivity, w)
                p.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { setMargins(dp(10), 0, dp(10), 0) }
                bind(p, c)
                strip.addView(p)
                if (c.slug == focusedSlug) p.post { p.requestFocus() }
            }
            if (seeAll != null && cards.isNotEmpty()) {
                strip.addView(tvButton("See all") { seeAll() }.apply {
                    layoutParams = LinearLayout.LayoutParams(dp(150), w * 3 / 2).apply { setMargins(dp(10), 0, dp(10), 0) }
                    background = getDrawable(R.drawable.tile_bg)
                    setTextColor(Pal.TEXT)
                    onFocusChangeListener = focusZoom
                })
            }
        }
    }
}
