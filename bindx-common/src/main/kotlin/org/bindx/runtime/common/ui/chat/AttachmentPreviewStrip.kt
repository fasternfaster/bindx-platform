package org.bindx.runtime.common.ui.chat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bindx.runtime.common.attachment.ImageAttachmentMeta

/**
 * Decodes a downsampled thumbnail [ImageBitmap] off the main thread for attachment chips.
 * Shared between Spoke Chat (`ChatInputDock`) and Model Manager Vision Playground (`ENG-13.2`).
 */
@Composable
fun rememberAttachmentThumbnail(
    id: String,
    mimeType: String,
    uriString: String?,
    targetEdge: Int = 128,
): ImageBitmap? {
    val context = LocalContext.current
    var thumb by remember(id, uriString) { mutableStateOf<ImageBitmap?>(null) }
    if (mimeType.startsWith("image/") && !uriString.isNullOrBlank()) {
        LaunchedEffect(id, uriString) {
            thumb = withContext(Dispatchers.IO) {
                decodeBitmapFromUriString(context, uriString, targetEdge)?.first?.asImageBitmap()
            }
        }
    }
    return thumb
}

/**
 * Decodes a full or bounded [Bitmap] and its approximate size in KB from a `file://` or `content://` URI string.
 */
fun decodeBitmapFromUriString(
    context: Context,
    uriString: String,
    targetEdge: Int = 0,
): Pair<Bitmap, Int>? {
    return try {
        val uri = Uri.parse(uriString)
        if (uri.scheme == "content") {
            val bytes = context.contentResolver?.openInputStream(uri)?.use { it.readBytes() } ?: return null
            val kb = (bytes.size / 1024).coerceAtLeast(1)
            if (targetEdge > 0) {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                var sample = 1
                while (opts.outWidth / (sample * 2) >= targetEdge && opts.outHeight / (sample * 2) >= targetEdge) {
                    sample *= 2
                }
                BitmapFactory.decodeByteArray(
                    bytes,
                    0,
                    bytes.size,
                    BitmapFactory.Options().apply { inSampleSize = sample },
                )?.let { it to kb }
            } else {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { it to kb }
            }
        } else {
            val path = uri.path ?: uriString.removePrefix("file://")
            val file = File(path)
            if (!file.exists() || !file.canRead()) return null
            val kb = (file.length() / 1024L).toInt().coerceAtLeast(1)
            if (targetEdge > 0) {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, opts)
                var sample = 1
                while (opts.outWidth / (sample * 2) >= targetEdge && opts.outHeight / (sample * 2) >= targetEdge) {
                    sample *= 2
                }
                BitmapFactory.decodeFile(
                    file.absolutePath,
                    BitmapFactory.Options().apply { inSampleSize = sample },
                )?.let { it to kb }
            } else {
                BitmapFactory.decodeFile(file.absolutePath)?.let { it to kb }
            }
        }
    } catch (_: Exception) {
        null
    }
}

/**
 * Horizontal draft attachment chip strip for staged images before sending.
 */
@Composable
fun DraftImageAttachmentStrip(
    attachments: List<ImageAttachmentMeta>,
    onRemoveAttachment: (String) -> Unit,
    modifier: Modifier = Modifier,
    onPreviewAttachment: ((Bitmap, String, String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    AnimatedVisibility(visible = attachments.isNotEmpty(), modifier = modifier) {
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(attachments, key = { it.id }) { item ->
                val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (isLight) Color.White else Color(0xFF262626),
                    border = BorderStroke(1.dp, if (isLight) Color(0xFFD0D7DE) else Color(0xFF383838)),
                ) {
                    Row(
                        modifier = Modifier
                            .clickable(enabled = onPreviewAttachment != null) {
                                if (onPreviewAttachment != null) {
                                    scope.launch {
                                        val loaded = withContext(Dispatchers.IO) {
                                            decodeBitmapFromUriString(context, item.uriString)
                                        }
                                        if (loaded != null) {
                                            val bmp = loaded.first
                                            val specs = String.format(
                                                Locale.US,
                                                "%d×%d • %d KB",
                                                bmp.width,
                                                bmp.height,
                                                loaded.second,
                                            )
                                            onPreviewAttachment(bmp, item.name, specs)
                                        }
                                    }
                                }
                            }
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val thumb = rememberAttachmentThumbnail(item.id, item.mimeType, item.uriString)
                        if (thumb != null) {
                            Image(
                                bitmap = thumb,
                                contentDescription = item.name,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(8.dp)),
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (isLight) Color(0xFFEFF2F6) else Color(0xFF1E1E24)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Image,
                                    contentDescription = null,
                                    tint = Color(0xFF8B5CF6),
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Remove ${item.name}",
                            tint = if (isLight) Color(0xFF5A6675) else Color(0xFF9E9E9E),
                            modifier = Modifier
                                .size(16.dp)
                                .clickable { onRemoveAttachment(item.id) },
                        )
                    }
                }
            }
        }
    }
}
