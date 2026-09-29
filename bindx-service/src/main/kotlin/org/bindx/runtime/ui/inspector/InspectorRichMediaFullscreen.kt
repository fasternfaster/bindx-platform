package org.bindx.runtime.ui.inspector

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import org.bindx.runtime.common.ui.BitmapGalleryActions
import org.bindx.runtime.common.ui.FullscreenImageViewer as SharedFullscreenImageViewer

data class InspectorFullscreenImageRequest(
    val bitmap: Bitmap,
    val alt: String,
    val specs: String,
)

class InspectorFullscreenImageHostState {
    var request by mutableStateOf<InspectorFullscreenImageRequest?>(null)
        private set

    fun show(bitmap: Bitmap, alt: String, specs: String) {
        request = InspectorFullscreenImageRequest(bitmap = bitmap, alt = alt, specs = specs)
    }

    fun dismiss() {
        request = null
    }
}

val LocalInspectorFullscreenImageHost =
    staticCompositionLocalOf<InspectorFullscreenImageHostState?> { null }

@Composable
fun InspectorFullscreenImageViewer(
    bitmap: Bitmap,
    alt: String,
    specs: String,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
    onCopy: () -> Unit,
) {
    SharedFullscreenImageViewer(
        bitmap = bitmap,
        alt = alt,
        specs = specs,
        onDismiss = onDismiss,
        onSave = onSave,
        onCopy = onCopy,
        titleFallback = "Generated Diffusion Image",
        contentDescriptionFallback = "Inspector Image",
    )
}

fun saveInspectorBitmapToGallery(context: Context, bitmap: Bitmap, namePrefix: String = "bindx_inspector"): Boolean = BitmapGalleryActions.saveToGallery(context, bitmap, namePrefix)

fun copyInspectorBitmapToClipboard(context: Context, bitmap: Bitmap): Boolean = BitmapGalleryActions.copyToClipboard(context, bitmap)
