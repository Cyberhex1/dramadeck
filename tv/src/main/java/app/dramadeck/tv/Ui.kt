package app.dramadeck.tv

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import app.dramadeck.core.DramaCard
import app.dramadeck.core.Images

/** Colors; mirrors res/values/colors.xml. */
object Pal {
    const val GROUND = 0xFF0B0B12.toInt()
    const val SURFACE = 0xFF171722.toInt()
    const val SURFACE_HI = 0xFF242433.toInt()
    const val LINE = 0xFF2A2A38.toInt()
    const val TEXT = 0xFFF5F5F7.toInt()
    const val MUTED = 0xFFA0A0B4.toInt()
    const val ACCENT = 0xFFFF4F8B.toInt()
}

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
fun Context.dpf(v: Float): Float = v * resources.displayMetrics.density

fun Context.toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

fun Context.text(s: CharSequence, size: Float = 18f, bold: Boolean = false, color: Int = Pal.TEXT): TextView =
    TextView(this).apply {
        text = s
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

/** A large remote-friendly button with a clear focus state. */
fun Context.tvButton(label: String, primary: Boolean = false, onClick: () -> Unit): Button = Button(this).apply {
    text = label
    isAllCaps = false
    textSize = 18f
    typeface = Typeface.DEFAULT_BOLD
    if (primary) setTextColor(Pal.TEXT) else setTextColor(getColorStateList(R.color.btn_text))
    background = getDrawable(if (primary) R.drawable.btn_primary else R.drawable.btn_bg)
    stateListAnimator = null
    minHeight = dp(52)
    minimumHeight = dp(52)
    minWidth = dp(64)
    minimumWidth = dp(64)
    setPadding(dp(24), dp(6), dp(24), dp(6))
    isFocusable = true
    setOnClickListener { onClick() }
    layoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
    ).apply { setMargins(dp(6), dp(6), dp(6), dp(6)) }
}

fun Context.rounded(color: Int, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dpf(radiusDp.toFloat())
}

/** Grows focused views a little, the usual TV cue. */
val focusZoom = View.OnFocusChangeListener { v, has ->
    val s = if (has) 1.08f else 1f
    v.animate().scaleX(s).scaleY(s).setDuration(120).start()
    v.translationZ = if (has) 8f else 0f
}

/** The drama's title, centered, for behind a cover image that may not load. */
fun coverPlaceholder(context: Context): TextView = context.text("", 17f, bold = true, color = Pal.MUTED).apply {
    gravity = Gravity.CENTER
    val p = context.dp(12)
    setPadding(p, p, p, p)
    maxLines = 6
    ellipsize = TextUtils.TruncateAt.END
}

/**
 * A focusable 2:3 poster with the title underneath and, for dramas in progress, a progress bar.
 */
class PosterView(context: Context, val widthPx: Int) : LinearLayout(context) {
    val image = ImageView(context)
    val title: TextView
    val sub: TextView
    private val frame = FrameLayout(context)
    private val placeholder = coverPlaceholder(context)
    private val bar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal)
    var card: DramaCard? = null
        private set

    init {
        orientation = VERTICAL
        isFocusable = true
        isClickable = true
        clipChildren = false
        clipToPadding = false
        val h = widthPx * 3 / 2
        frame.background = context.getDrawable(R.drawable.poster_bg)
        frame.foreground = context.getDrawable(R.drawable.poster_focus)
        frame.isDuplicateParentStateEnabled = true
        val pad = context.dp(3)
        frame.setPadding(pad, pad, pad, pad)
        image.scaleType = ImageView.ScaleType.CENTER_CROP
        image.clipToOutline = true
        image.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, context.dpf(6f))
            }
        }
        // The title sits behind the cover, so a cover that won't load still shows which drama it is.
        frame.addView(placeholder, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        frame.addView(image, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        bar.max = 1000
        bar.progressDrawable = context.getDrawable(R.drawable.progress_bar)
        bar.visibility = GONE
        frame.addView(
            bar,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(5), Gravity.BOTTOM).apply {
                setMargins(context.dp(8), 0, context.dp(8), context.dp(8))
            },
        )
        addView(frame, LayoutParams(widthPx, h))
        title = context.text("", 15f, bold = true).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(context.dp(4), context.dp(6), context.dp(4), 0)
        }
        addView(title, LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        sub = context.text("", 13f, color = Pal.MUTED).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(context.dp(4), 0, context.dp(4), 0)
            visibility = GONE
        }
        addView(sub, LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        onFocusChangeListener = focusZoom
    }

    private var url = ""
    private var onFail: (() -> Unit)? = null
    private var imageShown = false

    /**
     * The cover is loaded only while the poster is near the screen ([PosterWindow] decides),
     * so long pages fit in a TV stick's memory.
     */
    fun showImage() {
        if (imageShown) return
        imageShown = true
        Images.load(image, url, widthPx, onFail)
    }

    fun hideImage() {
        if (!imageShown) return
        imageShown = false
        Images.clear(image)
    }

    fun bind(c: DramaCard, subtitle: String? = null, progress: Float? = null, onImageFail: (() -> Unit)? = null) {
        card = c
        title.text = c.title
        placeholder.text = c.title
        sub.text = subtitle.orEmpty()
        sub.visibility = if (subtitle.isNullOrEmpty()) GONE else VISIBLE
        if (progress != null) {
            bar.visibility = VISIBLE
            bar.progress = (progress.coerceIn(0f, 1f) * 1000).toInt()
        } else {
            bar.visibility = GONE
        }
        onFail = onImageFail
        if (url != c.cover) {
            url = c.cover
            if (imageShown) Images.load(image, url, widthPx, onFail)
        }
    }
}

/**
 * Keeps covers loaded only for posters on or near the screen, and none while the activity is
 * hidden (e.g. behind the player). Call [start] in onStart and [stop] in onStop.
 */
class PosterWindow(private val activity: Activity) {
    private val root: View get() = activity.window.decorView
    private var active = false
    private var queued = false
    private val loc = IntArray(2)
    private val onScroll = ViewTreeObserver.OnScrollChangedListener { schedule() }
    private val onLayout = ViewTreeObserver.OnGlobalLayoutListener { schedule() }

    fun start() {
        if (active) return
        active = true
        root.viewTreeObserver.addOnScrollChangedListener(onScroll)
        root.viewTreeObserver.addOnGlobalLayoutListener(onLayout)
        schedule()
    }

    fun stop() {
        if (!active) return
        active = false
        root.viewTreeObserver.removeOnScrollChangedListener(onScroll)
        root.viewTreeObserver.removeOnGlobalLayoutListener(onLayout)
        each(root) { it.hideImage() }
    }

    fun schedule() {
        if (queued || !active) return
        queued = true
        root.postDelayed({
            queued = false
            if (active) update()
        }, 60)
    }

    private fun update() {
        val dm = activity.resources.displayMetrics
        val w = dm.widthPixels
        val h = dm.heightPixels
        each(root) { p ->
            if (p.width == 0) return@each // not laid out yet; the next layout pass comes back here
            if (!p.isShown) {
                p.hideImage()
                return@each
            }
            p.getLocationOnScreen(loc)
            val near = loc[0] + p.width > -w / 2 && loc[0] < w + w / 2 &&
                loc[1] + p.height > -h / 2 && loc[1] < h + h / 2
            if (near) p.showImage() else p.hideImage()
        }
    }

    private fun each(v: View, f: (PosterView) -> Unit) {
        if (v is PosterView) f(v)
        else if (v is ViewGroup) for (i in 0 until v.childCount) each(v.getChildAt(i), f)
    }
}

fun tvDialog(context: Context): AlertDialog.Builder = AlertDialog.Builder(context, R.style.TvDialog)

/** A one-line text prompt with the Fire TV keyboard. */
fun Activity.askText(title: String, initial: String, hint: String, ok: String, done: (String) -> Unit) {
    val field = EditText(this).apply {
        setText(initial)
        setSelection(initial.length)
        this.hint = hint
        setSingleLine()
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        imeOptions = EditorInfo.IME_ACTION_DONE
        setTextColor(Pal.TEXT)
        setHintTextColor(Pal.MUTED)
        textSize = 20f
    }
    val wrap = FrameLayout(this).apply {
        setPadding(dp(24), dp(8), dp(24), 0)
        addView(field)
    }
    val dialog = tvDialog(this)
        .setTitle(title)
        .setView(wrap)
        .setPositiveButton(ok) { _, _ -> done(field.text.toString()) }
        .setNegativeButton("Cancel", null)
        .create()
    field.setOnEditorActionListener { _, actionId, event ->
        if (actionId == EditorInfo.IME_ACTION_DONE || event?.keyCode == KeyEvent.KEYCODE_ENTER) {
            dialog.dismiss()
            done(field.text.toString())
            true
        } else {
            false
        }
    }
    dialog.show()
    field.requestFocus()
}

/** Round avatar with the profile's first letter. */
fun Context.avatar(p: Profile, sizeDp: Int): TextView = text(p.name.take(1).uppercase(), sizeDp * 0.45f, bold = true).apply {
    gravity = Gravity.CENTER
    background = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(p.color)
    }
    setTextColor(Color.WHITE)
    layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
}
