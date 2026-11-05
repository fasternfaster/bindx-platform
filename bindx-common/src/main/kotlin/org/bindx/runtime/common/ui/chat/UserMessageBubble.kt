package org.bindx.runtime.common.ui.chat

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bindx.runtime.common.attachment.ImageAttachmentMeta

/**
 * Common User Message Bubble shared across Spoke Chat, BindX Inspector,
 * and Model Manager Playground. Supports optional attached images with
 * tap-to-fullscreen preview (`ENG-13.2`).
 */
@Composable
fun UserMessageBubble(
    text: String,
    modifier: Modifier = Modifier,
    attachments: List<ImageAttachmentMeta> = emptyList(),
    /** A video the turn carried (URI string, file name): shown as a tappable poster frame that opens a player. */
    video: Pair<String, String>? = null,
    /** Progress (extractedCount, totalFrames) if video frames are currently decoding. */
    videoProgress: Pair<Int, Int>? = null,
    onImageClick: ((Bitmap, String, String) -> Unit)? = null,
    /** Small line under the bubble, such as the prompt-read timer. Runs in its own scope so a ticking clock redraws only itself. */
    captionSlot: (@Composable () -> Unit)? = null,
) {
    val context = LocalContext.current

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
    ) {
        Column(horizontalAlignment = Alignment.End) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1E3A2F)),
                shape = RoundedCornerShape(16.dp, 16.dp, 2.dp, 16.dp),
                modifier = Modifier.widthIn(max = 320.dp),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (video != null) VideoAttachmentCard(video.first, video.second, videoProgress)
                    if (attachments.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (att in attachments) {
                                var loadedBitmap by remember(att.id, att.uriString) { mutableStateOf<Bitmap?>(null) }
                                var sizeKb by remember(att.id, att.uriString) { mutableIntStateOf(0) }

                                LaunchedEffect(att.id, att.uriString) {
                                    val decoded = withContext(Dispatchers.IO) {
                                        decodeBitmapFromUriString(context, att.uriString, targetEdge = 512)
                                    }
                                    if (decoded != null) {
                                        loadedBitmap = decoded.first
                                        sizeKb = decoded.second
                                    }
                                }

                                val bmp = loadedBitmap
                                if (bmp != null) {
                                    val specs = remember(bmp, sizeKb) {
                                        String.format(Locale.US, "%d×%d • %d KB", bmp.width, bmp.height, sizeKb)
                                    }
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(Color(0xFF152921))
                                            .clickable(enabled = onImageClick != null) {
                                                onImageClick?.invoke(bmp, att.name, specs)
                                            }
                                            .padding(6.dp),
                                    ) {
                                        Image(
                                            bitmap = bmp.asImageBitmap(),
                                            contentDescription = att.name,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(140.dp)
                                                .clip(RoundedCornerShape(8.dp)),
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.End,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = specs,
                                                color = Color(0xFF80CBC4),
                                                fontSize = 10.sp,
                                            )
                                        }
                                    }
                                } else {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(56.dp)
                                            .background(Color(0xFF152921), RoundedCornerShape(8.dp)),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Image,
                                            contentDescription = null,
                                            tint = Color(0xFF80CBC4),
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (text.isNotBlank()) {
                        Text(
                            text = text,
                            color = Color.White,
                            fontSize = 14.sp,
                        )
                    }
                }
            }
            captionSlot?.invoke()
        }
    }
}
