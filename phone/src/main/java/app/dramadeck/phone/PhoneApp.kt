package app.dramadeck.phone

import android.content.Context
import app.dramadeck.core.Images

object PhoneApp {
    private var ready = false

    fun init(context: Context) {
        if (ready) return
        ready = true
        val app = context.applicationContext
        Images.init(app)
        Store.init(app)
    }
}
