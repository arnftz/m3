package dev.m3.tracker

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.core.content.FileProvider
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.io.File

/**
 * Hands a scanned code to Google Pay as a picture, so it is read like a code scanned there. UPI apps are stricter
 * with links from other apps, and can refuse one for a code that works when they scan it themselves.
 */
internal object ScannedCode {
    private const val SIZE = 900

    /** The same text drawn as a new QR code. Nothing in it is changed, because shops can sign it. */
    fun draw(text: String): Bitmap {
        val hints = buildMap<EncodeHintType, Any> {
            put(EncodeHintType.MARGIN, 4)
            if (text.any { it.code > 0x7E }) put(EncodeHintType.CHARACTER_SET, "UTF-8")
        }
        val code = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, SIZE, SIZE, hints)
        val pixels = IntArray(code.width * code.height) { if (code[it % code.width, it / code.width]) Color.BLACK else Color.WHITE }
        return Bitmap.createBitmap(pixels, code.width, code.height, Bitmap.Config.ARGB_8888)
    }

    /** Only the newest code is kept, and [forget] removes it when the payment screen closes. */
    fun share(context: Context, text: String, appPackage: String): Intent {
        val file = file(context).apply { parentFile?.mkdirs() }
        file.outputStream().use { draw(text).compress(Bitmap.CompressFormat.PNG, 100, it) }
        val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.codes", file)
        return Intent(Intent.ACTION_SEND).setType("image/png").setPackage(appPackage).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri("", uri) }
    }

    fun forget(context: Context) {
        file(context).delete()
    }

    private fun file(context: Context) = File(context.cacheDir, "codes/code.png")
}
