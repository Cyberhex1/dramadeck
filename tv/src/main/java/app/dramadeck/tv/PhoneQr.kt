package app.dramadeck.tv

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/** A QR code as a bitmap: black on white, with a quiet zone. */
fun qrBitmap(text: String, sizePx: Int): Bitmap {
    val m = QRCodeWriter().encode(
        text, BarcodeFormat.QR_CODE, sizePx, sizePx,
        mapOf(EncodeHintType.MARGIN to 2, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M),
    )
    val px = IntArray(m.width * m.height)
    for (y in 0 until m.height) for (x in 0 until m.width) px[y * m.width + x] = if (m[x, y]) Color.BLACK else Color.WHITE
    return Bitmap.createBitmap(px, m.width, m.height, Bitmap.Config.RGB_565)
}

/** The QR code that opens the phone web app (browse, search, save, play on this TV). */
fun showPhoneQr(activity: Activity) {
    val url = RemoteServer.get(activity).phoneUrl()
    val box = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(activity.dp(24), activity.dp(8), activity.dp(24), activity.dp(8))
    }
    if (url == null) {
        box.addView(activity.text("This TV isn't connected to a network right now.", 20f))
    } else {
        val size = activity.dp(260)
        box.addView(ImageView(activity).apply { setImageBitmap(qrBitmap(url, size)) }, LinearLayout.LayoutParams(size, size))
        box.addView(activity.text(
            "Point your phone's camera at the code and open the link.\nThe phone needs to be on the same Wi‑Fi as this TV.",
            18f,
        ).apply {
            gravity = Gravity.CENTER
            setPadding(0, activity.dp(16), 0, 0)
        })
    }
    tvDialog(activity).setTitle("Use your phone").setView(box).setPositiveButton("Done", null).show()
}
