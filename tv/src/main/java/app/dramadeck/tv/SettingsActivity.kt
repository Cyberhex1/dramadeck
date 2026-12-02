package app.dramadeck.tv

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.dramadeck.core.Site
import app.dramadeck.core.Updater

/** Settings: profiles, phone pairing, ad blocking, the site's address, updates. */
class SettingsActivity : Activity() {

    private lateinit var list: LinearLayout
    private val handler = Handler(Looper.getMainLooper())
    private var pairDialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TvApp.init(this)
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(64), dp(32), dp(64), dp(48))
        }
        setContentView(ScrollView(this).apply { addView(list) })
        render()
        if (intent.getBooleanExtra(EXTRA_UPDATE, false)) checkForUpdate()
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        val focusedTag = currentFocus?.tag
        list.removeAllViews()
        list.addView(text("Settings", 30f, bold = true).apply { setPadding(0, 0, 0, dp(12)) })

        section("Profile")
        val p = Library.current()
        item("Watching as", p?.name ?: "No profile", "Switch or edit profiles") {
            startActivity(android.content.Intent(this, ProfilesActivity::class.java))
        }
        item("Watch history", "Clears Continue watching for ${p?.name ?: "this profile"}", "Clear") {
            val id = p?.id ?: return@item
            tvDialog(this).setMessage("Clear Continue watching for ${p.name}?")
                .setPositiveButton("Clear") { _, _ ->
                    Library.allProgress(id).forEach { Library.forgetProgress(id, it.slug) }
                    toast("Cleared")
                }
                .setNegativeButton("Cancel", null).show()
        }

        section("Phone app")
        val server = RemoteServer.get(this)
        val phones = Prefs.pairedPhones
        item(
            "Pair a phone",
            "Install DramaDeck Phone, open its TV tab and enter the code. Paired: " +
                (if (phones.isEmpty()) "none" else phones.joinToString()),
            "Show code",
        ) { showPairCode() }
        if (phones.isNotEmpty()) {
            item("Unpair phones", "Phones will need a new code to sync", "Unpair all") {
                server.newKey()
                toast("Phones unpaired")
                render()
            }
        }

        section("Ad blocking")
        item(
            "uBlock Origin",
            Gecko.adBlockStatus + (Gecko.adBlockVersion?.let { " · version $it" } ?: ""),
            if (Prefs.adBlock) "Turn off" else "Turn on",
        ) {
            Prefs.adBlock = !Prefs.adBlock
            Gecko.ensureAdBlock(this) { render() }
            render()
        }
        if (Prefs.adBlock) {
            item("Filter lists", "uBlock Origin updates itself; this checks now", "Update now") {
                toast("Checking…")
                Gecko.ensureAdBlock(this, force = true) {
                    toast("uBlock Origin is up to date")
                    render()
                }
            }
        }

        section("Website")
        item("Drama site address", Prefs.siteBase, "Change") {
            askText("Site address", Prefs.siteBase, "https://dramatip.net", "Save") { v ->
                if (v.isNotBlank()) {
                    Prefs.siteBase = v
                    render()
                }
            }
        }
        if (Prefs.siteBase != Site.DEFAULT_BASE) {
            item("Reset address", "Back to ${Site.DEFAULT_BASE}", "Reset") {
                Prefs.siteBase = Site.DEFAULT_BASE
                render()
            }
        }

        section("Updates")
        val pending = Prefs.availableUpdate?.takeIf { Updater.isNewer(it, Updater.installedVersion(this)) }
        item(
            "DramaDeck ${Updater.installedVersion(this)}",
            if (pending != null) "Version $pending is ready to install" else "Checks GitHub for new versions once a day",
            if (pending != null) "Install update" else "Check now",
        ) { checkForUpdate() }
        item("Daily update check", if (Prefs.autoUpdateCheck) "On" else "Off", if (Prefs.autoUpdateCheck) "Turn off" else "Turn on") {
            Prefs.autoUpdateCheck = !Prefs.autoUpdateCheck
            render()
        }

        section("Remote control")
        list.addView(text(
            "Home and lists: D-pad moves, Select opens, Menu on a poster opens the drama's page.\n" +
                "Playing: Select or Play/Pause pauses, Left/Right skip 10 s (hold to go faster), " +
                "Rewind/Fast-forward skip 30 s, Up shows the time, Down or Menu opens the episode menu, Back stops.",
            16f, color = Pal.MUTED,
        ).apply { setPadding(dp(8), dp(4), 0, dp(8)); setLineSpacing(0f, 1.2f) })

        val refocus = (0 until list.childCount).map { list.getChildAt(it) }
            .flatMap { v -> if (v is LinearLayout) (0 until v.childCount).map { v.getChildAt(it) } else listOf(v) }
            .firstOrNull { it.isFocusable && it.tag != null && it.tag == focusedTag }
        (refocus ?: firstButton())?.requestFocus()
    }

    private fun firstButton(): View? {
        for (i in 0 until list.childCount) {
            val row = list.getChildAt(i) as? LinearLayout ?: continue
            for (j in 0 until row.childCount) if (row.getChildAt(j).isFocusable) return row.getChildAt(j)
        }
        return null
    }

    private fun section(title: String) {
        list.addView(text(title.uppercase(), 15f, bold = true, color = Pal.ACCENT).apply {
            letterSpacing = 0.12f
            setPadding(dp(8), dp(24), 0, dp(4))
        })
    }

    private fun item(label: String, detail: String, button: String, onClick: () -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(4), 0, dp(4))
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(text(label, 19f, bold = true))
        texts.addView(text(detail, 15f, color = Pal.MUTED))
        row.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(tvButton(button) { onClick() }.apply { tag = label })
        list.addView(row)
    }

    private fun showPairCode() {
        val server = RemoteServer.get(this)
        val addr = server.address()
        val msg: TextView = text("", 20f).apply {
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(16), dp(24), dp(8))
        }
        fun fill() {
            val code = server.pairCode()
            msg.text = "On your phone, open DramaDeck → TV, pick this TV and enter:\n\n" +
                "${code.substring(0, 3)} ${code.substring(3)}\n\n" +
                (if (addr != null) "If the phone doesn't list this TV, type its address: $addr" else "This TV isn't on a network right now.")
        }
        fill()
        server.onPaired = { phone ->
            pairDialog?.dismiss()
            toast("$phone is paired")
            render()
        }
        pairDialog = tvDialog(this)
            .setTitle("Pair a phone")
            .setView(msg)
            .setPositiveButton("Done", null)
            .setOnDismissListener { server.onPaired = null }
            .show()
    }

    // ---- Updates ----

    private fun checkForUpdate() {
        val dialog = tvDialog(this).setTitle("Updates").setMessage("Checking for a new version…")
            .setNegativeButton("Close", null).show()
        Thread {
            val r = try { Updater.fetchLatest(TvApp.updateAssetName(this)) } catch (e: Exception) { null }
            handler.post {
                if (isFinishing) return@post
                dialog.dismiss()
                val installed = Updater.installedVersion(this)
                when {
                    r == null -> tvDialog(this).setTitle("Updates")
                        .setMessage("Couldn't reach the update server. Check the internet connection and try again later.")
                        .setPositiveButton("OK", null).show()
                    r.apkUrl.isEmpty() || !Updater.isNewer(r.version, installed) -> {
                        Prefs.availableUpdate = null
                        tvDialog(this).setTitle("Updates").setMessage("You have the newest version ($installed).")
                            .setPositiveButton("OK", null).show()
                        render()
                    }
                    else -> {
                        Prefs.availableUpdate = r.version
                        tvDialog(this).setTitle("DramaDeck ${r.version}")
                            .setMessage(r.notes.ifEmpty { "A new version is ready." } +
                                "\n\nDownload: ${r.sizeBytes / (1024 * 1024)} MB. Your profiles and lists stay.")
                            .setPositiveButton("Update now") { _, _ -> download(r) }
                            .setNegativeButton("Later", null).show()
                    }
                }
            }
        }.start()
    }

    private fun download(r: Updater.Release) {
        val msg = text("Downloading… 0%", 20f).apply { setPadding(dp(24), dp(16), dp(24), dp(16)) }
        val d = tvDialog(this).setTitle("Updating").setView(msg).setCancelable(false).show()
        Thread {
            try {
                val file = Updater.download(this, r) { pct -> handler.post { msg.text = "Downloading… $pct%" } }
                handler.post {
                    d.dismiss()
                    if (!Updater.install(this, file)) {
                        tvDialog(this).setTitle("One more step")
                            .setMessage("Allow DramaDeck to install updates on the screen that opened, then press Back and choose Install update again.")
                            .setPositiveButton("OK", null).show()
                    }
                }
            } catch (e: Exception) {
                handler.post {
                    d.dismiss()
                    tvDialog(this).setTitle("Update failed").setMessage("The download didn't finish. Try again later.")
                        .setPositiveButton("OK", null).show()
                }
            }
        }.start()
    }

    companion object {
        const val EXTRA_UPDATE = "update"
    }
}
