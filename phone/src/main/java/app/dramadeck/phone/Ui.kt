package app.dramadeck.phone

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import app.dramadeck.core.DramaCard
import app.dramadeck.core.Images

object Pal {
    const val GROUND = 0xFF0B0B12.toInt()
    const val SURFACE = 0xFF171722.toInt()
    const val SURFACE_HI = 0xFF242433.toInt()
    const val TEXT = 0xFFF5F5F7.toInt()
    const val MUTED = 0xFFA0A0B4.toInt()
    const val ACCENT = 0xFFFF4F8B.toInt()
}

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
fun Context.toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

fun Context.text(s: CharSequence, size: Float = 16f, bold: Boolean = false, color: Int = Pal.TEXT): TextView =
    TextView(this).apply {
        text = s
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

fun Context.rounded(color: Int, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
    setColor(color)
    cornerRadius = radiusDp * resources.displayMetrics.density
}

fun Context.pill(label: String, primary: Boolean = false, onClick: () -> Unit): Button = Button(this).apply {
    text = label
    isAllCaps = false
    textSize = 15f
    typeface = Typeface.DEFAULT_BOLD
    setTextColor(Pal.TEXT)
    background = rounded(if (primary) Pal.ACCENT else Pal.SURFACE_HI, 22)
    stateListAnimator = null
    minHeight = dp(44)
    minimumHeight = dp(44)
    setPadding(dp(18), 0, dp(18), 0)
    setOnClickListener { onClick() }
    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        .apply { setMargins(dp(4), dp(4), dp(4), dp(4)) }
}

/** A 2:3 poster with its title underneath; [subtitle] for progress lines. */
class Poster(context: Context, private val widthPx: Int) : LinearLayout(context) {
    private val image = ImageView(context)
    private val title: TextView
    private val sub: TextView

    init {
        orientation = VERTICAL
        image.scaleType = ImageView.ScaleType.CENTER_CROP
        image.background = context.rounded(Pal.SURFACE, 8)
        image.clipToOutline = true
        addView(image, LayoutParams(widthPx, widthPx * 3 / 2))
        title = context.text("", 13f, bold = true).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, context.dp(4), 0, 0)
        }
        addView(title, LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        sub = context.text("", 12f, color = Pal.ACCENT).apply { visibility = GONE }
        addView(sub, LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    fun bind(c: DramaCard, subtitle: String? = null, onFail: (() -> Unit)? = null) {
        title.text = c.title
        sub.text = subtitle.orEmpty()
        sub.visibility = if (subtitle.isNullOrEmpty()) GONE else VISIBLE
        Images.load(image, c.cover, widthPx, onFail)
    }
}

/** Posters for a GridView. */
class PosterAdapter(private val context: Context, private val cellWidth: Int) : BaseAdapter() {
    var items: List<DramaCard> = emptyList()
        set(v) {
            field = v
            notifyDataSetChanged()
        }
    var subtitle: (DramaCard) -> String? = { null }
    var onImageFail: ((DramaCard) -> Unit)? = null

    override fun getCount() = items.size
    override fun getItem(position: Int) = items[position]
    override fun getItemId(position: Int) = position.toLong()
    override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
        val p = (convertView as? Poster) ?: Poster(context, cellWidth)
        val c = items[position]
        p.bind(c, subtitle(c)) { onImageFail?.invoke(c) }
        return p
    }
}

fun Context.emptyNote(msg: String): TextView = text(msg, 15f, color = Pal.MUTED).apply {
    gravity = Gravity.CENTER
    setPadding(dp(32), dp(48), dp(32), dp(48))
}
