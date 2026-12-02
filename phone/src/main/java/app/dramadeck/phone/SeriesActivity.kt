package app.dramadeck.phone

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.dramadeck.core.DramaCard
import app.dramadeck.core.Images
import app.dramadeck.core.Series
import app.dramadeck.core.Site

/** A drama on the phone: save it to My List, or start it on the TV. */
class SeriesActivity : Activity() {

    private lateinit var slug: String
    private var title = ""
    private var cover = ""
    private var series: Series? = null

    private lateinit var poster: ImageView
    private lateinit var titleView: TextView
    private lateinit var meta: TextView
    private lateinit var desc: TextView
    private lateinit var actions: LinearLayout
    private lateinit var episodes: GridLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PhoneApp.init(this)
        slug = intent.getStringExtra("slug").orEmpty()
        title = intent.getStringExtra("title").orEmpty()
        cover = intent.getStringExtra("cover").orEmpty()

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(32))
        }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val pw = dp(130)
        poster = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(Pal.SURFACE, 10)
            clipToOutline = true
        }
        top.addView(poster, LinearLayout.LayoutParams(pw, pw * 3 / 2))
        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, 0, 0)
        }
        titleView = text(title, 21f, bold = true)
        meta = text("Loading…", 14f, color = Pal.ACCENT).apply { setPadding(0, dp(6), 0, 0) }
        info.addView(titleView)
        info.addView(meta)
        top.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(top)

        actions = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(14), 0, 0)
        }
        col.addView(actions)
        desc = text("", 15f, color = Pal.MUTED).apply {
            setPadding(0, dp(12), 0, 0)
            setLineSpacing(0f, 1.2f)
        }
        col.addView(desc)
        col.addView(text("Episodes", 17f, bold = true).apply { setPadding(0, dp(20), 0, dp(4)) })
        col.addView(text("Tap an episode to play it on the TV.", 13f, color = Pal.MUTED))
        episodes = GridLayout(this).apply {
            columnCount = 6
            setPadding(0, dp(8), 0, 0)
        }
        col.addView(episodes)

        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            setBackgroundColor(Pal.GROUND)
            addView(col)
        })
        Images.load(poster, cover, pw)
        render()
        TvLink.async({ Site.series(slug) }) { r ->
            val s = r.getOrNull()
            if (s == null) {
                meta.text = "Couldn't load details"
                return@async
            }
            series = s
            title = s.title
            if (s.cover.isNotEmpty() && s.cover != cover) {
                cover = s.cover
                Images.load(poster, cover, pw)
            }
            Store.refreshInfo(slug, s.title, s.cover, s.episodes)
            render()
        }
    }

    private fun render() {
        val s = series
        val total = s?.episodes ?: 0
        titleView.text = title
        if (s != null) {
            meta.text = if (total > 0) "$total episodes" else ""
            desc.text = s.description
        }
        val g = Store.progress(slug)?.takeIf { !it.finished }
        if (g != null) meta.text = "${meta.text}\nOn the TV: episode ${g.episode}"

        actions.removeAllViews()
        val saved = Store.isSaved(slug)
        actions.addView(pill(if (saved) "✓  In My List" else "♥  Save to My List", primary = !saved) {
            Store.setSaved(slug, title, cover, total, !saved)
            toast(if (saved) "Removed from My List" else "Saved to My List")
            render()
            if (Store.pairing != null) TvLink.async({ TvLink.sync() }) { }
        }.apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply { setMargins(0, dp(4), 0, dp(4)) } })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(pill(if (g != null) "▶  Resume on TV" else "▶  Play on TV") { playOnTv(0) }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { setMargins(0, dp(4), dp(4), dp(4)) }
        })
        row.addView(pill("Open website") {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Site.seriesUrl(slug))))
        }.apply { layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { setMargins(dp(4), dp(4), 0, dp(4)) } })
        actions.addView(row)

        episodes.removeAllViews()
        val cell = (resources.displayMetrics.widthPixels - dp(32)) / 6
        for (n in 1..total) {
            episodes.addView(text(n.toString(), 15f, bold = true, color = if (g?.episode == n) Pal.TEXT else Pal.MUTED).apply {
                gravity = Gravity.CENTER
                background = rounded(if (g?.episode == n) Pal.ACCENT else Pal.SURFACE_HI, 8)
                layoutParams = GridLayout.LayoutParams().apply {
                    width = cell - dp(6)
                    height = dp(40)
                    setMargins(dp(3), dp(3), dp(3), dp(3))
                }
                setOnClickListener { playOnTv(n) }
            })
        }
    }

    private fun playOnTv(episode: Int) {
        if (Store.pairing == null) {
            AlertDialog.Builder(this).setMessage("Pair with DramaDeck on your Fire TV first: open the TV tab.")
                .setPositiveButton("OK", null).show()
            return
        }
        toast(if (episode > 0) "Starting episode $episode on the TV…" else "Starting on the TV…")
        TvLink.async({ TvLink.play(slug, title, cover, series?.episodes ?: 0, episode) }) { r ->
            r.onSuccess { toast("Playing on ${Store.pairing?.tvName ?: "the TV"}") }
                .onFailure { toast(it.message ?: "Couldn't reach the TV") }
        }
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    companion object {
        fun intent(context: Context, c: DramaCard): Intent =
            Intent(context, SeriesActivity::class.java)
                .putExtra("slug", c.slug).putExtra("title", c.title).putExtra("cover", c.cover)
    }
}
