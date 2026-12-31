package dev.m3.tracker

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.util.UUID

internal class ReceiptFiles(private val context: Context) {
    private val directory = File(context.filesDir, "receipts")
    private fun file(id: String) = File(directory, id)

    fun copy(uri: Uri): Receipt {
        val resolver = context.contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }?.take(120) ?: "Receipt"
        val receipt = Receipt(UUID.randomUUID().toString(), name)
        check(directory.isDirectory || directory.mkdirs())
        val destination = file(receipt.id)
        try {
            checkNotNull(resolver.openInputStream(uri)) { "Could not open the selected photo." }.use { input ->
                destination.outputStream().use { output ->
                    val buffer = ByteArray(16 * 1024)
                    var total = 0
                    var count = input.read(buffer)
                    while (count != -1) {
                        total += count
                        require(total <= 20 * 1024 * 1024) { "Choose a receipt photo under 20 MB." }
                        output.write(buffer, 0, count)
                        count = input.read(buffer)
                    }
                }
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(destination.path, bounds)
            require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Choose a supported receipt photo." }
            return receipt
        } catch (e: Exception) {
            destination.delete()
            throw e
        }
    }

    fun preview(id: String): Bitmap? {
        val path = file(id).path
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1600) sample *= 2
        return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    fun delete(id: String) {
        file(id).delete()
    }
}
