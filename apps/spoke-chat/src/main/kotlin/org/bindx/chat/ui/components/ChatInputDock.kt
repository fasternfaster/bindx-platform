package org.bindx.chat.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import android.media.AudioAttributes
import android.media.MediaPlayer
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.data.AttachmentItem

@Composable
private fun rememberDraftThumbnail(item: AttachmentItem): androidx.compose.ui.graphics.ImageBitmap? {
    val uriString = item.uriString
    var thumb by remember(item.id) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    if (item.mimeType.startsWith("image/") && !uriString.isNullOrBlank()) {
        LaunchedEffect(item.id) {
            thumb = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                try {
                    val path = uriString.removePrefix("file://")
                    val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeFile(path, opts)
                    var sample = 1
                    while (opts.outWidth / (sample * 2) >= 128 && opts.outHeight / (sample * 2) >= 128) sample *= 2
                    android.graphics.BitmapFactory.decodeFile(
                        path,
                        android.graphics.BitmapFactory.Options().apply { inSampleSize = sample },
                    )?.asImageBitmap()
                } catch (_: Exception) {
                    null
                }
            }
        }
    }
    return thumb
}

@Composable
fun ChatInputDock(
    inputText: String,
    onInputChange: (String) -> Unit,
    attachments: List<AttachmentItem>,
    onRemoveAttachment: (String) -> Unit,
    onAttachImageClick: () -> Unit,
    onTakePhotoClick: () -> Unit,
    onAttachFileClick: () -> Unit,
    isListening: Boolean,
    onMicClick: () -> Unit,
    isGenerating: Boolean,
    onSendClick: () -> Unit,
    onStopClick: () -> Unit,
    hasLocalVision: Boolean = true,
    isDictating: Boolean = false,
    isTranscribing: Boolean = false,
    /** Batch dictation scrubber: elapsed ms; max 30_000. Null hides scrubber. */
    dictationElapsedMs: Long? = null,
    showBatchScrubber: Boolean = false,
    /** Live mic level 0..10 while recording (waveform). */
    rmsLevel: Float = 0f,
    /** Optional TextFieldValue for caret control (dictation places cursor at end). */
    inputField: TextFieldValue? = null,
    onInputFieldChange: ((TextFieldValue) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    var showAttachMenu by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        // Attachment preview chips
        AnimatedVisibility(visible = attachments.isNotEmpty()) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(attachments, key = { it.id }) { item ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Color(0xFF262626),
                        border = BorderStroke(1.dp, Color(0xFF383838)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val thumb = rememberDraftThumbnail(item)
                            if (thumb != null) {
                                androidx.compose.foundation.Image(
                                    bitmap = thumb,
                                    contentDescription = item.name,
                                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                    modifier = Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)),
                                )
                            } else if (item.mimeType.startsWith("audio/")) {
                                var playing by remember(item.id) { mutableStateOf(false) }
                                var player by remember(item.id) { mutableStateOf<MediaPlayer?>(null) }
                                DisposableEffect(item.id) {
                                    onDispose {
                                        try { player?.release() } catch (_: Exception) {}
                                        player = null
                                    }
                                }
                                Icon(
                                    if (playing) Icons.Default.Stop else Icons.Default.PlayArrow,
                                    contentDescription = if (playing) "Stop clip" else "Play clip",
                                    tint = Color(0xFF81C784),
                                    modifier = Modifier
                                        .size(18.dp)
                                        .clickable {
                                            if (playing) {
                                                try { player?.stop() } catch (_: Exception) {}
                                                try { player?.release() } catch (_: Exception) {}
                                                player = null
                                                playing = false
                                            } else {
                                                val path = item.uriString?.removePrefix("file://") ?: return@clickable
                                                try {
                                                    val mp = MediaPlayer().apply {
                                                        setAudioAttributes(
                                                            AudioAttributes.Builder()
                                                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                                                .build(),
                                                        )
                                                        setDataSource(path)
                                                        setOnCompletionListener {
                                                            playing = false
                                                            try { release() } catch (_: Exception) {}
                                                            player = null
                                                        }
                                                        prepare()
                                                        start()
                                                    }
                                                    player = mp
                                                    playing = true
                                                } catch (_: Exception) {
                                                    playing = false
                                                }
                                            }
                                        },
                                )
                            } else {
                                Icon(
                                    if (item.mimeType.startsWith("image/")) Icons.Default.Image else Icons.Default.Description,
                                    contentDescription = null,
                                    tint = Color(0xFF64B5F6),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = item.name,
                                fontSize = 12.sp,
                                color = Color.White,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 140.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "Remove",
                                tint = Color(0xFF9E9E9E),
                                modifier = Modifier
                                    .size(14.dp)
                                    .clickable { onRemoveAttachment(item.id) },
                            )
                        }
                    }
                }
            }
        }


        if (showBatchScrubber && (isDictating || isListening) && dictationElapsedMs != null) {
            val elapsed = dictationElapsedMs.coerceIn(0L, 30_000L)
            val remainingSec = ((30_000L - elapsed) / 1000L).toInt().coerceAtLeast(0)
            val progress = (elapsed / 30_000f).coerceIn(0f, 1f)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Batch capture", fontSize = 11.sp, color = Color(0xFF90A4AE))
                    Text("${remainingSec}s left", fontSize = 11.sp, color = Color(0xFFFFB74D))
                }
                Spacer(modifier = Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                    color = Color(0xFF64B5F6),
                    trackColor = Color(0xFF333333),
                )
            }
        }

        // Immediate mic level / waveform while recording (Streaming + Batch).
        if ((isDictating || isListening) && !isTranscribing) {
            val level = rmsLevel.coerceIn(0f, 10f) / 10f
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(28.dp)
                    .padding(bottom = 6.dp),
            ) {
                val bars = 28
                val gap = 3.dp.toPx()
                val barW = ((size.width - gap * (bars - 1)) / bars).coerceAtLeast(2f)
                for (i in 0 until bars) {
                    val wave = ((i * 0.37f).let { kotlin.math.sin(it.toDouble() + level * 6.0) } + 1.0) / 2.0
                    val h = (size.height * (0.15f + level * 0.85f * wave.toFloat())).coerceIn(2f, size.height)
                    val x = i * (barW + gap)
                    drawRect(
                        color = Color(0xFF66BB6A),
                        topLeft = Offset(x, (size.height - h) / 2f),
                        size = Size(barW, h),
                    )
                }
            }
        }

        // Floating pill dock container
        Surface(
            shape = RoundedCornerShape(26.dp),
            color = Color(0xFF1E1E1E),
            border = BorderStroke(1.dp, Color(0xFF333333)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .padding(start = 6.dp, end = 10.dp, top = 5.dp, bottom = 5.dp)
                    .fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Plus / Attachment Button
                Box {
                    IconButton(
                        onClick = { showAttachMenu = true },
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = "Attach",
                            tint = Color(0xFFB0BEC5),
                            modifier = Modifier.size(22.dp),
                        )
                    }

                    DropdownMenu(
                        expanded = showAttachMenu,
                        onDismissRequest = { showAttachMenu = false },
                    ) {
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text("Take Photo", color = if (hasLocalVision) Color.White else Color(0xFF9E9E9E))
                                    if (!hasLocalVision) {
                                        Text("No Vision Model installed", fontSize = 10.sp, color = Color(0xFFFFB74D))
                                    }
                                }
                            },
                            onClick = {
                                showAttachMenu = false
                                onTakePhotoClick()
                            },
                            leadingIcon = {
                                Icon(Icons.Default.CameraAlt, contentDescription = null, tint = if (hasLocalVision) Color(0xFF80D8FF) else Color.Gray)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Attach Document (.txt, .md, code)") },
                            onClick = {
                                showAttachMenu = false
                                onAttachFileClick()
                            },
                            leadingIcon = {
                                Icon(Icons.Default.UploadFile, contentDescription = null, tint = Color(0xFF81C784))
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Text("Upload Photo / Image", color = if (hasLocalVision) Color.White else Color(0xFF9E9E9E))
                                    if (!hasLocalVision) {
                                        Text("No Vision Model installed", fontSize = 10.sp, color = Color(0xFFFFB74D))
                                    }
                                }
                            },
                            onClick = {
                                showAttachMenu = false
                                onAttachImageClick()
                            },
                            leadingIcon = {
                                Icon(Icons.Default.Image, contentDescription = null, tint = if (hasLocalVision) Color(0xFF64B5F6) else Color.Gray)
                            },
                        )
                    }
                }

                // Text Input — TextFieldValue keeps caret at end after dictation insert.
                if (inputField != null && onInputFieldChange != null) {
                    TextField(
                        value = inputField,
                        onValueChange = onInputFieldChange,
                    placeholder = {
                        val hint = when {
                            isTranscribing -> "Transcribing..."
                            isDictating || isListening -> "Recording..."
                            else -> "Ask anything..."
                        }
                        val tint = when {
                            isTranscribing -> Color(0xFF64B5F6)
                            isDictating || isListening -> Color(0xFF81C784)
                            else -> Color(0xFF757575)
                        }
                        Text(hint, fontSize = 14.sp, color = tint)
                    },
                    modifier = Modifier
                        .weight(1f)
                        .widthIn(min = 0.dp)
                        .padding(horizontal = 4.dp),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        disabledContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                    ),
                    maxLines = 5,
                    keyboardOptions = KeyboardOptions(
                        imeAction = ImeAction.Send,
                        keyboardType = KeyboardType.Text,
                    ),
                    keyboardActions = KeyboardActions(
                        onSend = { onSendClick() },
                    ),
                )
                } else {
                TextField(
                    value = inputText,
                    onValueChange = onInputChange,
                    placeholder = {
                        val hint = when {
                            isTranscribing -> "Transcribing..."
                            isDictating || isListening -> "Recording..."
                            else -> "Ask anything..."
                        }
                        val tint = when {
                            isTranscribing -> Color(0xFF64B5F6)
                            isDictating || isListening -> Color(0xFF81C784)
                            else -> Color(0xFF757575)
                        }
                        Text(hint, fontSize = 14.sp, color = tint)
                    },
                    modifier = Modifier
                        .weight(1f)
                        .widthIn(min = 0.dp)
                        .padding(horizontal = 4.dp),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        disabledContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                    ),
                    maxLines = 5,
                    keyboardOptions = KeyboardOptions(
                        imeAction = ImeAction.Send,
                        keyboardType = KeyboardType.Text,
                    ),
                    keyboardActions = KeyboardActions(
                        onSend = { onSendClick() },
                    ),
                )
                }

                // Trailing actions: fixed-size slots so mic / recording / transcribing never overlap send.
                // Material3 IconButton enforces a 48dp min touch target that can collide in a tight pill.
                CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(start = 4.dp),
                    ) {
                        IconButton(
                            onClick = onMicClick,
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        isTranscribing -> Color(0xFF1565C0)
                                        isDictating || isListening -> Color(0xFF2E7D32)
                                        else -> Color.Transparent
                                    },
                                ),
                        ) {
                            Icon(
                                when {
                                    isTranscribing -> Icons.Default.GraphicEq
                                    isDictating || isListening -> Icons.Default.Mic
                                    else -> Icons.Default.MicNone
                                },
                                contentDescription = when {
                                    isTranscribing -> "Transcribing"
                                    isDictating || isListening -> "Stop dictation"
                                    else -> "Dictate"
                                },
                                tint = if (isDictating || isListening || isTranscribing) Color.White else Color(0xFFB0BEC5),
                                modifier = Modifier.size(20.dp),
                            )
                        }

                        if (isGenerating) {
                            IconButton(
                                onClick = onStopClick,
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF422121)),
                            ) {
                                Icon(
                                    Icons.Default.Stop,
                                    contentDescription = "Stop",
                                    tint = Color(0xFFFF5252),
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        } else {
                            IconButton(
                                onClick = onSendClick,
                                enabled = inputText.isNotBlank() || attachments.isNotEmpty(),
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (inputText.isNotBlank() || attachments.isNotEmpty()) {
                                            Color(0xFF1E88E5)
                                        } else {
                                            Color(0xFF2A2A2A)
                                        },
                                    ),
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.Send,
                                    contentDescription = "Send",
                                    tint = if (inputText.isNotBlank() || attachments.isNotEmpty()) Color.White else Color(0xFF616161),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
