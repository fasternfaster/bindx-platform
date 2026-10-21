package org.bindx.runtime.common.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream

/**
 * Shared gallery / clipboard actions for generated bitmaps (Spoke + Hub inspector).
 */
object BitmapGalleryActions {
    fun saveToGallery(
        context: Context,
        bitmap: Bitmap,
        namePrefix: String = "bindx_img",
    ): Boolean {
        return try {
            val filename = "${namePrefix}_${System.currentTimeMillis()}.png"
            val contentValues =
                ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, filename)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/BindX")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues) ?: return false
            resolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                contentValues.clear()
                contentValues.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, contentValues, null, null)
            }
            Toast.makeText(context, "Saved to Pictures/BindX", Toast.LENGTH_SHORT).show()
            true
        } catch (e: Exception) {
            Toast.makeText(context, "Failed to save: ${e.message}", Toast.LENGTH_SHORT).show()
            false
        }
    }

    fun copyToClipboard(
        context: Context,
        bitmap: Bitmap,
        clipLabel: String = "Generated Image",
    ): Boolean = try {
        val cachePath = File(context.cacheDir, "images").apply { mkdirs() }
        val file = File(cachePath, "clipboard_image.png")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        val uri =
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file,
            )
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        // PNG bytes. Name the clip image/png even if the provider type lookup is empty.
        // The clipboard service grants FLAG_GRANT_READ_URI_PERMISSION when another app reads it.
        val clip = ClipData(clipLabel, arrayOf("image/png"), ClipData.Item(uri))
        clipboard.setPrimaryClip(clip)
        Toast.makeText(context, "Image copied to clipboard", Toast.LENGTH_SHORT).show()
        true
    } catch (e: Exception) {
        Toast.makeText(context, "Failed to copy: ${e.message}", Toast.LENGTH_SHORT).show()
        false
    }
}
