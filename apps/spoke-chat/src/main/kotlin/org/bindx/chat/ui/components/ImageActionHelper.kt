package org.bindx.chat.ui.components

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import org.bindx.runtime.common.ui.BitmapGalleryActions
import org.bindx.runtime.common.ui.FullscreenImageViewer as SharedFullscreenImageViewer

object ImageActionHelper {

    fun saveBitmapToGallery(context: Context, bitmap: Bitmap, namePrefix: String = "bindx_img"): Boolean = BitmapGalleryActions.saveToGallery(context, bitmap, namePrefix)

    fun copyBitmapToClipboard(context: Context, bitmap: Bitmap): Boolean = BitmapGalleryActions.copyToClipboard(context, bitmap)
}

/**
 * Request payload for the Activity-hosted fullscreen image overlay.
 *
 * SPOKE-07.8: Compose Dialog creates a floating WindowManager dialog that
 * (on targetSdk 35 / edge-to-edge) never receives real navigationBars
 * WindowInsets. Host the viewer in the Activity content tree instead
 * (same approach as LiveVoiceOverlay).
 */
data class FullscreenImageRequest(
    val bitmap: Bitmap,
    val alt: String,
    val specs: String,
)

class FullscreenImageHostState {
    var request by mutableStateOf<FullscreenImageRequest?>(null)
        private set

    fun show(bitmap: Bitmap, alt: String, specs: String) {
        request = FullscreenImageRequest(bitmap = bitmap, alt = alt, specs = specs)
    }

    fun dismiss() {
        request = null
    }
}

val LocalFullscreenImageHost = staticCompositionLocalOf<FullscreenImageHostState?> { null }

/**
 * Fullscreen image viewer hosted in Activity content (NOT a Dialog).
 * Delegates chrome to shared FullscreenImageViewer in bindx-common.
 */
@Composable
fun FullscreenImageViewer(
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
        titleFallback = "Generated Image",
        contentDescriptionFallback = alt,
    )
}
