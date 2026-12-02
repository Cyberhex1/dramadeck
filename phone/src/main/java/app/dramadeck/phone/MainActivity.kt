package app.dramadeck.phone

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.text.format.DateUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.dramadeck.core.DramaCard
import app.dramadeck.core.Site
import app.dramadeck.core.Updater

/** Four tabs: Discover, Search, My List, TV. */
class MainActivity : Activity() {

    private lateinit var content: FrameLayout
    private lateinit var status: TextView
    private val tabs = LinkedHashMap<String, TextView>()
    private var tab = TAB_DISCOVER

    private var discoverView: View? = null
    private var searchView: View? = null
    private var searchAdapter: PosterAdapter? = null
    private var searchNote: TextView? = null
    private var searchField: EditText? = null
    private var listAdapter: PosterAdapter? = null
    private var listNote: TextView? = null
    private var stopDiscovery: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PhoneApp.init(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(Pal.GROUND)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
        }
        header.addView(text("DramaDeck", 22f, bold = true, color = Pal.ACCENT))
        status = text("", 12f, color = Pal.MUTED).apply {
            gravity = Gravity.END
            setOnClickListener { syncNow(showErrors = true) }
        }
        header.addView(status, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(header)

        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Pal.SURFACE)
        }
        for (name in listOf(TAB_DISCOVER, TAB_SEARCH, TAB_LIST, TAB_TV)) {
            val t = text(name, 14f, bold = true, color = Pal.MUTED).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(14), 0, dp(14))
                setOnClickListener { show(name) }
            }
            tabs[name] = t
            bar.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(bar)
        setContentView(root)

        show(savedInstanceState?.getString("tab") ?: if (Store.pairing == null && Store.myList().isEmpty()) TAB_DISCOVER else TAB_LIST)
        Updater.cleanup(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("tab", tab)
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        if (tab == TAB_LIST) renderList()
        if (tab == TAB_TV) show(TAB_TV)
        syncNow(showErrors = false)
    }

    override fun onPause() {
        stopDiscovery?.invoke()
        stopDiscovery = null
        super.onPause()
    }

    private fun show(name: String) {
        stopDiscovery?.invoke()
        stopDiscovery = null
        tab = name
        for ((n, t) in tabs) t.setTextColor(if (n == name) Pal.ACCENT else Pal.MUTED)
        content.removeAllViews()
        val v = when (name) {
            TAB_DISCOVER -> discoverView ?: buildDiscover().also { discoverView = it }
            TAB_SEARCH -> searchView ?: buildSearch().also { searchView = it }
            TAB_LIST -> buildList()
            else -> buildTv()
        }
        (v.parent as? ViewGroup)?.removeView(v)
        content.addView(v)
        if (name == TAB_LIST) renderList()
    }

    private fun refreshStatus() {
        val p = Store.pairing
        status.text = when {
            p == null -> "Not paired with a TV"
            Store.lastSync == 0L -> "${p.tvName} · ${p.profileName}"
            else -> "${p.tvName} · ${p.profileName} · synced " +
                DateUtils.getRelativeTimeSpanString(Store.lastSync, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
        }
    }

    private fun syncNow(showErrors: Boolean) {
        if (Store.pairing == null) {
            if (showErrors) show(TAB_TV)
            return
        }
        if (showErrors) status.text = "Syncing…"
        TvLink.async({ TvLink.sync() }) { r ->
            refreshStatus()
            if (tab == TAB_LIST) renderList()
            r.exceptionOrNull()?.let { if (showErrors) toast(it.message ?: "Sync failed") }
        }
    }

    private fun open(c: DramaCard) = startActivity(SeriesActivity.intent(this, c))

    private fun cellWidth(): Int = (resources.displayMetrics.widthPixels - dp(16) * 2 - dp(10) * 2) / 3

    // ---- Discover ----

    private fun buildDiscover(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(24))
        }
        val w = dp(110)
        for (cat in Site.HOME_ROWS) {
            val head = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(16), dp(16), dp(6))
            }
            head.addView(text(cat.name, 17f, bold = true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            head.addView(text("See all", 14f, color = Pal.ACCENT).apply {
                setOnClickListener { startActivity(CategoryActivity.intent(this@MainActivity, cat.slug, cat.name)) }
            })
            col.addView(head)
            val strip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(12), 0, dp(12), 0)
            }
            val note = text("Loading…", 13f, color = Pal.MUTED).apply { setPadding(dp(16), 0, 0, 0) }
            col.addView(note)
            col.addView(HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                addView(strip)
            })
            TvLink.async({ Site.category(cat.slug) }) { r ->
                val cards = r.getOrNull()
                if (cards == null) {
                    note.text = "Couldn't load. Pull up the tab again later."
                    return@async
                }
                note.visibility = View.GONE
                for (c in cards.take(20)) {
                    strip.addView(Poster(this, w).apply {
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                            .apply { setMargins(dp(4), 0, dp(4), 0) }
                        bind(c)
                        setOnClickListener { open(c) }
                    })
                }
            }
        }
        return ScrollView(this).apply { addView(col) }
    }

    // ---- Search ----

    private fun buildSearch(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(4), dp(12), dp(8))
        }
        val field = EditText(this).apply {
            hint = "Search dramas"
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setTextColor(Pal.TEXT)
            setHintTextColor(Pal.MUTED)
            background = rounded(Pal.SURFACE_HI, 22)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setOnEditorActionListener { _, actionId, event ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH || event?.keyCode == KeyEvent.KEYCODE_ENTER) {
                    runSearch(text.toString()); true
                } else {
                    false
                }
            }
        }
        searchField = field
        row.addView(field, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(pill("Search", primary = true) { runSearch(field.text.toString()) })
        col.addView(row)
        val note = emptyNote(recentText())
        note.setOnClickListener(null)
        searchNote = note
        col.addView(note)
        val adapter = PosterAdapter(this, cellWidth())
        searchAdapter = adapter
        col.addView(grid(adapter), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        renderRecent()
        return col
    }

    private fun recentText() = if (Store.recentSearches.isEmpty()) "Search by title or a word like “CEO”, “revenge” or “billionaire”." else "Recent searches"

    /** Recent searches as tappable chips under the box. */
    private fun renderRecent() {
        val note = searchNote ?: return
        val parent = note.parent as? LinearLayout ?: return
        parent.findViewWithTag<View>("recent")?.let { parent.removeView(it) }
        if (Store.recentSearches.isEmpty() || searchAdapter?.items?.isNotEmpty() == true) return
        val chips = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            tag = "recent"
            setPadding(dp(12), 0, dp(12), 0)
        }
        for (q in Store.recentSearches) chips.addView(pill(q) { searchField?.setText(q); runSearch(q) })
        parent.addView(HorizontalScrollView(this).apply { tag = "recent"; addView(chips) }, parent.indexOfChild(note) + 1)
    }

    private fun runSearch(q: String) {
        val query = q.trim()
        if (query.isEmpty()) return
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(searchField?.windowToken, 0)
        Store.addRecentSearch(query)
        val note = searchNote ?: return
        (note.parent as? LinearLayout)?.let { p -> p.findViewWithTag<View>("recent")?.let { p.removeView(it) } }
        note.visibility = View.VISIBLE
        note.text = "Searching…"
        searchAdapter?.items = emptyList()
        TvLink.async({ Site.search(query) }) { r ->
            val res = r.getOrNull()
            when {
                res == null -> note.text = "Search failed. Check your connection."
                res.isEmpty() -> note.text = "No dramas found for “$query”."
                else -> {
                    note.visibility = View.GONE
                    searchAdapter?.items = res
                }
            }
        }
    }

    private fun grid(adapter: PosterAdapter): GridView = GridView(this).apply {
        numColumns = 3
        horizontalSpacing = dp(10)
        verticalSpacing = dp(14)
        setPadding(dp(16), dp(4), dp(16), dp(24))
        clipToPadding = false
        stretchMode = GridView.STRETCH_COLUMN_WIDTH
        this.adapter = adapter
        setOnItemClickListener { _, _, pos, _ -> open(adapter.items[pos]) }
    }

    // ---- My List ----

    private fun buildList(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val note = emptyNote("")
        listNote = note
        col.addView(note)
        val adapter = PosterAdapter(this, cellWidth())
        adapter.onImageFail = { c -> refreshCover(c.slug) }
        listAdapter = adapter
        col.addView(grid(adapter), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return col
    }

    private fun renderList() {
        val adapter = listAdapter ?: return
        val list = Store.myList()
        adapter.subtitle = { c ->
            Store.progress(c.slug)?.let { g -> "Episode ${g.episode}" + if (g.episodes > 0) " of ${g.episodes}" else "" }
        }
        adapter.items = list.map { it.card() }
        listNote?.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        listNote?.text = if (Store.pairing == null) {
            "Your saved dramas show up here.\n\nPair with DramaDeck on your Fire TV (TV tab) to share this list with it."
        } else {
            "Nothing saved yet. Find a drama in Discover or Search and tap “Save to My List”."
        }
    }

    private val refreshing = HashSet<String>()

    private fun refreshCover(slug: String) {
        if (!refreshing.add(slug)) return
        TvLink.async({
            Site.clearCache()
            Site.series(slug)
        }) { r ->
            r.getOrNull()?.let { s ->
                Store.refreshInfo(slug, s.title, s.cover, s.episodes)
                if (tab == TAB_LIST) renderList()
            }
        }
    }

    // ---- TV ----

    private fun buildTv(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(24))
        }
        val p = Store.pairing
        if (p != null) {
            col.addView(text(p.tvName, 22f, bold = true))
            col.addView(text("Saving to profile “${p.profileName}” · ${p.host}", 14f, color = Pal.MUTED).apply { setPadding(0, dp(2), 0, dp(12)) })
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            actions.addView(pill("Sync now", primary = true) { syncNow(showErrors = true) })
            actions.addView(pill("Change profile") { chooseProfile(p.host, p.port, p.key, p.tvName) })
            actions.addView(pill("Unpair") {
                AlertDialog.Builder(this).setMessage("Unpair from ${p.tvName}? Your list stays on this phone.")
                    .setPositiveButton("Unpair") { _, _ ->
                        Store.setPairing(null)
                        refreshStatus()
                        show(TAB_TV)
                    }.setNegativeButton("Cancel", null).show()
            })
            col.addView(HorizontalScrollView(this).apply { addView(actions) })

            val cont = Store.progress().filter { !it.finished }
            col.addView(text("Continue watching on the TV", 17f, bold = true).apply { setPadding(0, dp(24), 0, dp(8)) })
            if (cont.isEmpty()) {
                col.addView(text("Nothing in progress for ${p.profileName} yet.", 14f, color = Pal.MUTED))
            } else {
                val strip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                for (g in cont.take(20)) {
                    strip.addView(Poster(this, dp(110)).apply {
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                            .apply { setMargins(0, 0, dp(8), 0) }
                        bind(g.card(), "Episode ${g.episode}")
                        setOnClickListener { open(g.card()) }
                    })
                }
                col.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(strip) })
            }
        } else {
            col.addView(text("Connect to your Fire TV", 22f, bold = true))
            col.addView(text(
                "1. Open DramaDeck on the TV.\n2. On the TV, go to Settings → Phone app → Show code.\n3. Pick your TV below and type the code.\n\nThe phone and the TV need to be on the same Wi-Fi.",
                15f, color = Pal.MUTED,
            ).apply { setPadding(0, dp(8), 0, dp(12)); setLineSpacing(0f, 1.2f) })
            val found = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val searching = text("Looking for TVs…", 14f, color = Pal.MUTED).apply { setPadding(0, dp(8), 0, dp(8)) }
            col.addView(searching)
            col.addView(found)
            col.addView(pill("Type the TV's address instead") { askAddress() })
            col.addView(pill("Look again") { show(TAB_TV) })
            val seen = HashSet<String>()
            stopDiscovery = TvLink.discover(this, { tv ->
                if (!seen.add(tv.host)) return@discover
                found.addView(pill("📺  ${tv.name}  (${tv.host})", primary = true) { askCode(tv.host, tv.port, tv.name) })
                searching.text = "Found:"
            }) {
                if (seen.isEmpty()) searching.text = "No TV found. Is DramaDeck open on the TV? You can also type its address (shown on the TV)."
            }
        }

        col.addView(text("About", 17f, bold = true).apply { setPadding(0, dp(32), 0, dp(4)) })
        col.addView(text("DramaDeck Phone ${Updater.installedVersion(this)}", 14f, color = Pal.MUTED))
        col.addView(pill("Check for updates") { checkUpdate() })
        return ScrollView(this).apply { addView(col) }
    }

    private fun askAddress() {
        val field = EditText(this).apply {
            hint = "192.168.1.20:8642"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
        }
        AlertDialog.Builder(this).setTitle("TV address").setMessage("It's shown on the TV under Settings → Phone app → Show code.")
            .setView(wrap(field))
            .setPositiveButton("Connect") { _, _ ->
                val raw = field.text.toString().trim().removePrefix("http://").trimEnd('/')
                val host = raw.substringBefore(':')
                val port = raw.substringAfter(':', "").toIntOrNull() ?: app.dramadeck.core.Sync.PORT
                if (host.isEmpty()) return@setPositiveButton
                TvLink.async({ TvLink.hello(host, port) }) { r ->
                    r.onSuccess { name -> askCode(host, port, name) }
                        .onFailure { toast(it.message ?: "Couldn't reach the TV") }
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun askCode(host: String, port: Int, name: String) {
        val field = EditText(this).apply {
            hint = "6-digit code"
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine()
        }
        AlertDialog.Builder(this).setTitle("Pair with $name").setMessage("Enter the code shown on the TV.")
            .setView(wrap(field))
            .setPositiveButton("Pair") { _, _ ->
                TvLink.async({ TvLink.pair(host, port, field.text.toString()) }) { r ->
                    r.onSuccess { (key, tvName) -> chooseProfile(host, port, key, tvName) }
                        .onFailure { toast(it.message ?: "Pairing failed") }
                }
            }.setNegativeButton("Cancel", null).show()
        field.requestFocus()
    }

    private fun chooseProfile(host: String, port: Int, key: String, tvName: String) {
        TvLink.async({ TvLink.profiles(host, port, key) }) { r ->
            val profiles = r.getOrElse {
                toast(it.message ?: "Couldn't load profiles")
                return@async
            }
            if (profiles.isEmpty()) {
                toast("Make a profile on the TV first (it asks on first start).")
                return@async
            }
            AlertDialog.Builder(this).setTitle("Whose list is this?")
                .setItems(profiles.map { it.name }.toTypedArray()) { _, which ->
                    val pr = profiles[which]
                    Store.setPairing(TvPairing(host, port, key, tvName, pr.id, pr.name))
                    toast("Paired. Syncing My List…")
                    refreshStatus()
                    show(TAB_TV)
                    syncNow(showErrors = true)
                }.show()
        }
    }

    private fun wrap(v: View): View = FrameLayout(this).apply {
        setPadding(dp(20), dp(4), dp(20), 0)
        addView(v)
    }

    // ---- Updates ----

    private fun checkUpdate() {
        toast("Checking…")
        TvLink.async({ Updater.fetchLatest(ASSET) }) { r ->
            val rel = r.getOrNull()
            val installed = Updater.installedVersion(this)
            when {
                rel == null -> toast("Couldn't check for updates")
                rel.apkUrl.isEmpty() || !Updater.isNewer(rel.version, installed) -> toast("You have the newest version ($installed)")
                else -> AlertDialog.Builder(this).setTitle("DramaDeck ${rel.version}")
                    .setMessage(rel.notes.ifEmpty { "A new version is ready." })
                    .setPositiveButton("Update") { _, _ ->
                        toast("Downloading…")
                        TvLink.async({ Updater.download(this, rel) {} }) { d ->
                            d.onSuccess { f ->
                                if (!Updater.install(this, f)) toast("Allow DramaDeck to install updates, then try again.")
                            }.onFailure { toast("Download failed") }
                        }
                    }.setNegativeButton("Later", null).show()
            }
        }
    }

    companion object {
        private const val TAB_DISCOVER = "Discover"
        private const val TAB_SEARCH = "Search"
        private const val TAB_LIST = "My List"
        private const val TAB_TV = "TV"
        const val ASSET = "DramaDeck-Phone.apk"
    }
}

/** A genre's full list, with more pages as you scroll. */
class CategoryActivity : Activity() {
    private var page = 0
    private var loading = false
    private var done = false
    private lateinit var adapter: PosterAdapter
    private lateinit var slug: String

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PhoneApp.init(this)
        slug = intent.getStringExtra("slug").orEmpty()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(Pal.GROUND)
        }
        col.addView(text(intent.getStringExtra("name").orEmpty(), 20f, bold = true).apply { setPadding(dp(16), dp(14), dp(16), dp(8)) })
        val w = (resources.displayMetrics.widthPixels - dp(16) * 2 - dp(10) * 2) / 3
        adapter = PosterAdapter(this, w)
        val g = GridView(this).apply {
            numColumns = 3
            horizontalSpacing = dp(10)
            verticalSpacing = dp(14)
            setPadding(dp(16), dp(4), dp(16), dp(24))
            clipToPadding = false
            this.adapter = this@CategoryActivity.adapter
            setOnItemClickListener { _, _, pos, _ -> startActivity(SeriesActivity.intent(this@CategoryActivity, this@CategoryActivity.adapter.items[pos])) }
            setOnScrollListener(object : android.widget.AbsListView.OnScrollListener {
                override fun onScrollStateChanged(view: android.widget.AbsListView?, scrollState: Int) {}
                override fun onScroll(view: android.widget.AbsListView?, first: Int, visible: Int, total: Int) {
                    if (total > 0 && first + visible >= total - 6) loadMore()
                }
            })
        }
        col.addView(g, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(col)
        loadMore()
    }

    private fun loadMore() {
        if (loading || done) return
        loading = true
        val next = page + 1
        TvLink.async({ Site.category(slug, next) }) { r ->
            loading = false
            val res = r.getOrNull() ?: return@async
            page = next
            val seen = adapter.items.map { it.slug }.toSet()
            val fresh = res.filter { it.slug !in seen }
            if (fresh.isEmpty()) done = true else adapter.items = adapter.items + fresh
        }
    }

    companion object {
        fun intent(context: android.content.Context, slug: String, name: String): Intent =
            Intent(context, CategoryActivity::class.java).putExtra("slug", slug).putExtra("name", name)
    }
}
