package app.dramadeck.tv

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout

/**
 * "Who's watching?": pick a profile, add one, or (Menu on a profile) rename or delete it.
 * The first launch asks for a name and makes the first profile.
 */
class ProfilesActivity : Activity() {

    private lateinit var strip: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TvApp.init(this)
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(48), dp(48), dp(48), dp(48))
        }
        page.addView(text("Who's watching?", 34f, bold = true).apply { gravity = Gravity.CENTER })
        page.addView(text("Each profile has its own My List and Continue watching. Press Menu on a profile to rename or delete it.", 17f, color = Pal.MUTED).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(32))
        })
        strip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            clipChildren = false
            clipToPadding = false
        }
        page.addView(strip)
        page.addView(tvButton(if (Prefs.askProfileOnStart) "Ask on start: On" else "Ask on start: Off") {}.also { b ->
            b.setOnClickListener {
                Prefs.askProfileOnStart = !Prefs.askProfileOnStart
                b.text = if (Prefs.askProfileOnStart) "Ask on start: On" else "Ask on start: Off"
            }
            (b.layoutParams as LinearLayout.LayoutParams).topMargin = dp(40)
        })
        setContentView(page)

        if (Library.profiles().isEmpty()) {
            askText("Welcome to DramaDeck", "", "Your name", "Start") { name ->
                Library.select(Library.create(name.ifBlank { "Me" }).id)
                render()
                finish()
            }
        }
        render()
    }

    private fun render() {
        strip.removeAllViews()
        val current = Library.current()?.id
        for (p in Library.profiles()) {
            val tile = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                isFocusable = true
                isClickable = true
                background = getDrawable(R.drawable.tile_bg)
                setPadding(dp(20), dp(20), dp(20), dp(16))
                onFocusChangeListener = focusZoom
                addView(avatar(p, 96))
                addView(text(p.name, 20f, bold = true).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp(10), 0, 0)
                })
                val n = Library.myList(p.id).size
                addView(text(if (p.id == current) "Watching now" else "$n in My List", 14f, color = if (p.id == current) Pal.ACCENT else Pal.MUTED).apply {
                    gravity = Gravity.CENTER
                })
                setOnClickListener {
                    Library.select(p.id)
                    finish()
                }
                setOnKeyListener { _, keyCode, event ->
                    if (keyCode == KeyEvent.KEYCODE_MENU && event.action == KeyEvent.ACTION_UP) {
                        manage(p)
                        true
                    } else {
                        false
                    }
                }
                setOnLongClickListener { manage(p); true }
            }
            tile.layoutParams = LinearLayout.LayoutParams(dp(180), ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(dp(14), 0, dp(14), 0) }
            strip.addView(tile)
            if (p.id == current) tile.post { tile.requestFocus() }
        }
        if (Library.profiles().size < 8) {
            strip.addView(tvButton("+ Add profile") {
                askText("New profile", "", "Name", "Add") { name ->
                    if (name.isNotBlank()) {
                        Library.create(name)
                        render()
                    }
                }
            }.apply {
                layoutParams = LinearLayout.LayoutParams(dp(180), dp(190)).apply { setMargins(dp(14), 0, dp(14), 0) }
                background = getDrawable(R.drawable.tile_bg)
                setTextColor(Pal.TEXT)
                onFocusChangeListener = focusZoom
            })
        }
    }

    private fun manage(p: Profile) {
        val options = if (Library.profiles().size > 1) arrayOf("Rename", "Delete") else arrayOf("Rename")
        tvDialog(this)
            .setTitle(p.name)
            .setItems(options) { _, which ->
                when (options[which]) {
                    "Rename" -> askText("Rename profile", p.name, "Name", "Save") { name ->
                        Library.rename(p.id, name)
                        render()
                    }
                    "Delete" -> tvDialog(this)
                        .setTitle("Delete ${p.name}?")
                        .setMessage("Their My List and watch progress will be removed from this TV. Phones synced with this profile keep their own copy.")
                        .setPositiveButton("Delete") { _, _ ->
                            Library.delete(p.id)
                            render()
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            }
            .show()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (Library.profiles().isEmpty()) finishAffinity() else super.onBackPressed()
    }
}
