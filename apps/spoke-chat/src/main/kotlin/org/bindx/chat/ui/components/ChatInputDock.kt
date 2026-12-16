package org.bindx.chat.ui.components

import android.media.AudioAttributes
import android.media.MediaPlayer
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.data.AttachmentItem
import org.bindx.chat.data.ComposerQuote
import org.bindx.chat.data.InlineQuoteCodec
import org.bindx.chat.routing.SlashCommandCatalog
import org.bindx.chat.tools.SpokeSkill
import org.bindx.chat.ui.theme.LocalSpokeColors
import org.bindx.core.ImageGenerationParams
import org.bindx.runtime.common.ui.chat.ChatComposer
import org.bindx.runtime.common.ui.chat.ChatComposerDefaults
import org.bindx.runtime.common.ui.chat.ComposerMic
import org.bindx.runtime.common.ui.chat.ComposerState
import org.bindx.runtime.common.ui.chat.rememberAttachmentThumbnail

@Composable
private fun rememberDraftThumbnail(item: AttachmentItem): androidx.compose.ui.graphics.ImageBitmap? = rememberAttachmentThumbnail(
    id = item.id,
    mimeType = item.mimeType,
    uriString = item.uriString,
)

@Composable
fun ChatInputDock(
    /** TextFieldValue keeps the caret at the end after a dictation insert. */
    inputField: TextFieldValue,
    onInputFieldChange: (TextFieldValue) -> Unit,
    attachments: List<AttachmentItem>,
    onRemoveAttachment: (String) -> Unit,
    pendingQuotes: List<ComposerQuote> = emptyList(),
    onAttachImageClick: () -> Unit,
    onTakePhotoClick: () -> Unit,
    onAttachFileClick: () -> Unit,
    onAttachVideoClick: () -> Unit,
    hasVideoModel: Boolean,
    isListening: Boolean,
    onMicClick: () -> Unit,
    isGenerating: Boolean,
    /** Ask the user is waiting. The composer send answers that question. */
    replyInComposer: Boolean = false,
    onSendClick: () -> Unit,
    onStopClick: () -> Unit,
    hasLocalVision: Boolean = true,
    isDictating: Boolean = false,
    /** The lane is hearing nothing yet: show Initializing where the waveform would run. */
    sttInitializing: Boolean = false,
    isTranscribing: Boolean = false,
    /** Elapsed recording time in ms. */
    dictationElapsedMs: Long? = null,
    /** Batch capture cap in seconds (30); 0 for streaming dictation, which has none. */
    recordingCapSec: Int = 0,
    /** Live mic level 0..10 while recording (waveform). */
    rmsLevel: Float = 0f,
    availableSkills: List<SpokeSkill> = emptyList(),
    draftImageParams: ImageGenerationParams? = null,
    onOpenImageTuning: () -> Unit = {},
    onClearDraftImageParams: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val spoke = LocalSpokeColors.current
    var showAttachMenu by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        val slashSuggestions = remember(inputField.text, availableSkills) {
            SlashCommandCatalog.suggestionsFor(inputField.text, availableSkills)
        }
        AnimatedVisibility(visible = slashSuggestions.isNotEmpty() && !isGenerating) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = spoke.surfaceCardElevated,
                border = BorderStroke(1.dp, spoke.borderStrong),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp),
            ) {
                Column(modifier = Modifier.padding(vertical = 4.dp)) {
                    for (item in slashSuggestions.take(6)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onInputFieldChange(
                                        TextFieldValue(
                                            text = item.insertText,
                                            selection = androidx.compose.ui.text.TextRange(item.insertText.length),
                                        ),
                                    )
                                }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.title,
                                    color = if (item.isSkill) spoke.accentGreen else spoke.accentCyan,
                                    fontSize = 12.sp,
                                )
                                Text(
                                    text = item.subtitle,
                                    color = spoke.textMuted,
                                    fontSize = 10.sp,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }

        if (draftImageParams != null) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = spoke.surfaceCardElevated,
                border = BorderStroke(1.dp, spoke.accentAmber.copy(alpha = 0.5f)),
                modifier = Modifier
                    .padding(bottom = 6.dp)
                    .clickable { onOpenImageTuning() },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(Icons.Default.Tune, contentDescription = null, tint = spoke.accentAmber, modifier = Modifier.size(13.dp))
                    Text(
                        text = buildString {
                            append("Image params:")
                            if (draftImageParams.steps > 0) append(" ${draftImageParams.steps}st")
                            if (draftImageParams.cfgScale > 0f) append(" cfg ${draftImageParams.cfgScale}")
                            if (draftImageParams.seed > 0L) append(" seed ${draftImageParams.seed}")
                            if (!draftImageParams.negativePrompt.isNullOrBlank()) append(" +neg")
                        },
                        color = spoke.accentAmber,
                        fontSize = 11.sp,
                    )
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "Clear image params",
                        tint = spoke.iconMuted,
                        modifier = Modifier
                            .size(13.dp)
                            .clickable { onClearDraftImageParams() },
                    )
                }
            }
        }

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
                        color = spoke.surfaceCard,
                        border = BorderStroke(1.dp, spoke.borderSubtle),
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
                                        try {
                                            player?.release()
                                        } catch (_: Exception) {}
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
                                                try {
                                                    player?.stop()
                                                } catch (_: Exception) {}
                                                try {
                                                    player?.release()
                                                } catch (_: Exception) {}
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
                                                            try {
                                                                release()
                                                            } catch (_: Exception) {}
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
                                    tint = spoke.accentBlue,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            if (!item.mimeType.startsWith("image/")) {
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = item.name,
                                    fontSize = 12.sp,
                                    color = spoke.textPrimary,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 140.dp),
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "Remove",
                                tint = spoke.iconMuted,
                                modifier = Modifier
                                    .size(14.dp)
                                    .clickable { onRemoveAttachment(item.id) },
                            )
                        }
                    }
                }
            }
        }

        // Shared composer (Sprint 22 Task 15): mic in the pill, the STT Playground's graph above it while recording.
        val quoteVisualTransformation = remember(pendingQuotes) {
            InlineQuoteCodec.composerVisualTransformation(pendingQuotes)
        }
        ChatComposer(
            field = inputField,
            onFieldChange = onInputFieldChange,
            state = ComposerState(
                idlePlaceholder = if (replyInComposer) "Or type your own answer" else "Ask anything...",
                isGenerating = isGenerating,
                isRecording = isDictating || isListening,
                isTranscribing = isTranscribing,
                hasStagedInput = attachments.isNotEmpty() || pendingQuotes.isNotEmpty(),
                replyInComposer = replyInComposer,
            ),
            onSend = onSendClick,
            onStop = onStopClick,
            colors = if (spoke.isDark) ChatComposerDefaults.darkColors() else ChatComposerDefaults.lightColors(),
            visualTransformation = quoteVisualTransformation,
            mic = ComposerMic(
                onToggle = onMicClick,
                rmsLevel = if (sttInitializing) 0f else rmsLevel,
                elapsedMs = if (sttInitializing) 0L else dictationElapsedMs ?: 0L,
                capSec = recordingCapSec,
                capLabel = "Batch capture",
                initializing = sttInitializing,
            ),
            leading = {
                Box {
                    IconButton(
                        onClick = { showAttachMenu = true },
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = "Attach",
                            tint = spoke.iconSecondary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    SpokeAttachMenu(
                        expanded = showAttachMenu,
                        onDismiss = { showAttachMenu = false },
                        hasLocalVision = hasLocalVision,
                        onTakePhotoClick = onTakePhotoClick,
                        onAttachFileClick = onAttachFileClick,
                        hasVideoModel = hasVideoModel,
                        onAttachVideoClick = onAttachVideoClick,
                        onAttachImageClick = onAttachImageClick,
                        onOpenImageTuning = onOpenImageTuning,
                    )
                }
            },
        )
    }
}

@Composable
private fun SpokeAttachMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    hasLocalVision: Boolean,
    onTakePhotoClick: () -> Unit,
    onAttachFileClick: () -> Unit,
    onAttachImageClick: () -> Unit,
    hasVideoModel: Boolean,
    onAttachVideoClick: () -> Unit,
    onOpenImageTuning: () -> Unit,
) {
    val spoke = LocalSpokeColors.current
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = spoke.surfaceOverlay,
    ) {
        DropdownMenuItem(
            text = {
                Column {
                    Text("Take Photo", color = if (hasLocalVision) spoke.textPrimary else spoke.textMuted)
                    if (!hasLocalVision) {
                        Text("No Vision Model installed", fontSize = 10.sp, color = spoke.accentAmber)
                    }
                }
            },
            onClick = {
                onDismiss()
                onTakePhotoClick()
            },
            leadingIcon = {
                Icon(Icons.Default.CameraAlt, contentDescription = null, tint = if (hasLocalVision) spoke.accentCyan else spoke.iconMuted)
            },
        )
        DropdownMenuItem(
            text = { Text("Attach Document (.txt, .md, code)", color = spoke.textPrimary) },
            onClick = {
                onDismiss()
                onAttachFileClick()
            },
            leadingIcon = {
                Icon(Icons.Default.UploadFile, contentDescription = null, tint = spoke.accentGreen)
            },
        )
        DropdownMenuItem(
            text = {
                Column {
                    Text("Upload Photo / Image", color = if (hasLocalVision) spoke.textPrimary else spoke.textMuted)
                    if (!hasLocalVision) {
                        Text("No Vision Model installed", fontSize = 10.sp, color = spoke.accentAmber)
                    }
                }
            },
            onClick = {
                onDismiss()
                onAttachImageClick()
            },
            leadingIcon = {
                Icon(Icons.Default.Image, contentDescription = null, tint = if (hasLocalVision) spoke.accentBlue else spoke.iconMuted)
            },
        )
        if (hasVideoModel) {
            DropdownMenuItem(
                text = { Text("Attach Video", color = spoke.textPrimary) },
                onClick = {
                    onDismiss()
                    onAttachVideoClick()
                },
                leadingIcon = {
                    Icon(Icons.Default.Videocam, contentDescription = null, tint = Color(0xFFF97316))
                },
            )
        }
        DropdownMenuItem(
            text = { Text("Image Generation Settings", color = spoke.textPrimary) },
            onClick = {
                onDismiss()
                onOpenImageTuning()
            },
            leadingIcon = {
                Icon(Icons.Default.Tune, contentDescription = null, tint = spoke.accentAmber)
            },
        )
    }
}
