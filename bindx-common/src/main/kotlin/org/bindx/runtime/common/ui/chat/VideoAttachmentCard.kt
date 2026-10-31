package org.bindx.runtime.common.ui.chat

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bindx.runtime.common.attachment.ImageAttachmentHelper
import org.bindx.runtime.common.attachment.VideoClipFrames

/** A video the user attached: a poster frame with a play badge. Tapping opens the clip in an external player. */
@Composable
fun VideoAttachmentCard(uriString: String, name: String) {
    val context = LocalContext.current
    val uri = Uri.parse(uriString)
    val poster by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, uriString) {
        value = withContext(Dispatchers.IO) { VideoClipFrames.thumbnail(context, uri, 480)?.asImageBitmap() }
    }
    val label = ImageAttachmentHelper.cleanDisplayName(name).takeUnless { ImageAttachmentHelper.isGuidName(name) } ?: "Video"
    Column(
        modifier = Modifier
            .widthIn(max = 240.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF122238))
            .clickable {
                try {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/*")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                } catch (_: Exception) {
                    android.widget.Toast.makeText(context, "No app can play this video.", android.widget.Toast.LENGTH_SHORT).show()
                }
            },
    ) {
        Box(contentAlignment = Alignment.Center) {
            poster?.let { Image(it, contentDescription = label, contentScale = ContentScale.Fit, modifier = Modifier.widthIn(max = 240.dp)) }
                ?: Box(modifier = Modifier.size(width = 240.dp, height = 135.dp).background(Color(0xFF0B1A2B)))
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(40.dp).clip(RoundedCornerShape(20.dp)).background(Color(0x99000000)),
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = "Play", tint = Color.White, modifier = Modifier.size(28.dp))
            }
        }
        Text(label, color = Color.White, fontSize = 11.sp, maxLines = 1, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
    }
}