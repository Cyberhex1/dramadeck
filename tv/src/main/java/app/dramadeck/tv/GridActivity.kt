package app.dramadeck.tv

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.dramadeck.core.DramaCard
import app.dramadeck.core.Site
import java.util.concurrent.Executors

/** A grid of posters: a genre (loads more pages as you scroll), search results, or My List. */
class GridActivity : Activity() {

    private lateinit var mode: String
    private var arg = ""
    private lateinit var grid: LinearLayout
    private lateinit var note: TextView
    private var field: EditText? = null
    private val handler = Handler(Looper.getMainLooper())
    private val loader = Executors.newSingleThreadExecutor()
    private val shown = LinkedHashSet<String>()
    private var row: LinearLayout? = null
    private var page = 0
    private var loading = false
    private var exhausted = false
    private var searchSeq = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TvApp.init(this)
        mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_CATEGORY
        arg = intent.getStringExtra(EXTRA_ARG).orEmpty()
        val heading = intent.getStringExtra(EXTRA_TITLE).orEmpty()

        val pageView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(48), dp(28), dp(24), 0)
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(text(heading, 28f, bold = true).apply { setPadding(0, 0, dp(24), 0) })
        if (mode == MODE_SEARCH) {
            val f = EditText(this).apply {
                hint = "Type a title, an actor or a word like \"CEO\""
                setSingleLine()
                inputType = InputType.TYPE_CLASS_TEXT
                imeOptions = EditorInfo.IME_ACTION_SEARCH
                setTextColor(Pal.TEXT)
                setHintTextColor(Pal.MUTED)
                textSize = 20f
                background = getDrawable(R.drawable.tile_bg)
                setPadding(dp(18), dp(10), dp(18), dp(10))
                setOnEditorActionListener { _, actionId, event ->
                    if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE ||
                        event?.keyCode == KeyEvent.KEYCODE_ENTER
                    ) {
                        runSearch(text.toString())
                        true
                    } else {
                        false
                    }
                }
            }
            field = f
            top.addView(f, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            top.addView(tvButton("Search") { runSearch(f.text.toString()) })
        }
        pageView.addView(top)
        note = text("", 18f, color = Pal.MUTED).apply { setPadding(dp(4), dp(16), 0, 0) }
        pageView.addView(note)
        grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(0, dp(8), 0, dp(48))
        }
        pageView.addView(ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            clipChildren = false
            addView(grid)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(pageView)

        when (mode) {
            MODE_CATEGORY -> loadMore()
            MODE_SEARCH -> {
                note.text = "Press Select on the box above to type."
                field?.requestFocus()
            }
        }
    }

    private val posters = PosterWindow(this)

    override fun onStart() {
        super.onStart()
        posters.start()
    }

    override fun onStop() {
        posters.stop()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (mode == MODE_MYLIST) showMyList()
    }

    private fun showMyList() {
        clear()
        val list = Library.myList(Library.current()?.id)
        note.text = if (list.isEmpty()) "Nothing here yet. Open a drama and choose “+ My List”, or save dramas from the phone app." else ""
        note.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        add(list.map { it.card() })
    }

    private fun runSearch(q: String) {
        val query = q.trim()
        if (query.isEmpty()) return
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(field?.windowToken, 0)
        clear()
        note.visibility = View.VISIBLE
        note.text = "Searching…"
        val seq = ++searchSeq
        loader.execute {
            val res = try { Site.search(query) } catch (e: Exception) { null }
            handler.post {
                if (seq != searchSeq || isFinishing) return@post
                when {
                    res == null -> note.text = "Search failed. Check the internet connection."
                    res.isEmpty() -> note.text = "No dramas found for “$query”."
                    else -> {
                        note.visibility = View.GONE
                        add(res)
                        (grid.getChildAt(0) as? ViewGroup)?.getChildAt(0)?.requestFocus()
                    }
                }
            }
        }
    }

    private fun loadMore() {
        if (loading || exhausted) return
        loading = true
        val next = page + 1
        if (page == 0) note.text = "Loading…"
        loader.execute {
            val res = try { Site.category(arg, next) } catch (e: Exception) { null }
            handler.post {
                loading = false
                if (isFinishing) return@post
                if (res == null) {
                    if (page == 0) note.text = "Couldn't load. Check the internet connection."
                    return@post
                }
                page = next
                val fresh = res.filter { it.slug !in shown }
                if (fresh.isEmpty()) exhausted = true
                note.visibility = if (shown.isEmpty() && fresh.isEmpty()) View.VISIBLE else View.GONE
                if (shown.isEmpty() && fresh.isEmpty()) note.text = "No dramas here."
                val first = shown.isEmpty()
                add(fresh)
                if (first) (grid.getChildAt(0) as? ViewGroup)?.getChildAt(0)?.requestFocus()
            }
        }
    }

    private fun clear() {
        grid.removeAllViews()
        shown.clear()
        row = null
    }

    private fun add(cards: List<DramaCard>) {
        val w = dp(140)
        for (c in cards) {
            if (!shown.add(c.slug)) continue
            if (row == null || row!!.childCount >= COLUMNS) {
                row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    clipChildren = false
                    clipToPadding = false
                    setPadding(0, dp(12), 0, dp(12))
                }
                grid.addView(row)
            }
            val p = PosterView(this, w)
            p.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(dp(10), 0, dp(10), 0) }
            p.bind(c)
            p.setOnClickListener { startActivity(SeriesActivity.intent(this, c)) }
            // Genres: reaching the last rows loads the next page.
            if (mode == MODE_CATEGORY) {
                p.onFocusChangeListener = View.OnFocusChangeListener { v, has ->
                    focusZoom.onFocusChange(v, has)
                    if (has && grid.indexOfChild(v.parent as View) >= grid.childCount - 2) loadMore()
                }
            }
            row!!.addView(p)
        }
    }

    override fun onDestroy() {
        loader.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val COLUMNS = 6
        private const val EXTRA_MODE = "mode"
        private const val EXTRA_ARG = "arg"
        private const val EXTRA_TITLE = "title"
        private const val MODE_CATEGORY = "category"
        private const val MODE_SEARCH = "search"
        private const val MODE_MYLIST = "mylist"

        fun category(context: Context, slug: String, name: String): Intent =
            Intent(context, GridActivity::class.java).putExtra(EXTRA_MODE, MODE_CATEGORY)
                .putExtra(EXTRA_ARG, slug).putExtra(EXTRA_TITLE, name)

        fun search(context: Context): Intent =
            Intent(context, GridActivity::class.java).putExtra(EXTRA_MODE, MODE_SEARCH).putExtra(EXTRA_TITLE, "Search")

        fun myList(context: Context): Intent =
            Intent(context, GridActivity::class.java).putExtra(EXTRA_MODE, MODE_MYLIST).putExtra(EXTRA_TITLE, "My List")
    }
}

/** Every genre on the site, as big buttons. */
class GenresActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TvApp.init(this)
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(48), dp(28), dp(48), dp(48))
            clipChildren = false
            clipToPadding = false
        }
        list.addView(text("Genres", 28f, bold = true).apply { setPadding(dp(6), 0, 0, dp(12)) })
        var row: LinearLayout? = null
        for ((i, g) in Site.GENRES.withIndex()) {
            if (i % 4 == 0) {
                row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    weightSum = 4f
                }
                list.addView(row)
            }
            row!!.addView(tvButton(g.name) {
                startActivity(GridActivity.category(this, g.slug, g.name))
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(72), 1f).apply { setMargins(dp(8), dp(8), dp(8), dp(8)) }
                background = getDrawable(R.drawable.tile_bg)
                setTextColor(Pal.TEXT)
            })
        }
        setContentView(ScrollView(this).apply { addView(list) })
        (list.getChildAt(1) as? ViewGroup)?.getChildAt(0)?.requestFocus()
    }
}
