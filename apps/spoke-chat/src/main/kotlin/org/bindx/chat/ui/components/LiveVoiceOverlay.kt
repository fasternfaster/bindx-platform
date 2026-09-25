package org.bindx.chat.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.sin

enum class LiveVoiceState {
    LISTENING,
    THINKING,
    SPEAKING
}

@Composable
fun LiveVoiceOverlay(
    voiceState: LiveVoiceState,
    rmsLevel: Float, // 0.0 to 10.0 from mic
    userTranscript: String,
    aiTranscript: String,
    /** Compact working status; never full CoT paragraphs. */
    workingHint: String = "",
    onStopVoiceMode: () -> Unit,
    onInterruptPlayback: () -> Unit = {},
    // Model & context info (shown in voice mode)
    modelName: String = "",
    isConnected: Boolean = false,
    contextUsedTokens: Int = 0,
    contextMaxTokens: Int = 2048,
    // Attachment callbacks
    onAttachCamera: (() -> Unit)? = null,
    onAttachDocument: (() -> Unit)? = null,
    attachedNames: List<String> = emptyList(),
    onToggleMic: (() -> Unit)? = null,
    // Degradation & privacy indicators
    isCloudAudioDegraded: Boolean = false,
    hasLocalTts: Boolean = false,
    hasLocalStt: Boolean = false,
    onOpenSettings: (() -> Unit)? = null
) {
    // Stay in the activity window so system-bar insets are the same ones
    // ChatScreen already applies. A Dialog window on targetSdk 35 is drawn
    // edge-to-edge and reports zero nav-bar insets, which put the mic/stop
    // row under the 3-button Back/Home bar.
    BackHandler(onBack = onStopVoiceMode)

    val infiniteTransition = rememberInfiniteTransition(label = "waveAnimation")
        val wavePhase by infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = 2f * Math.PI.toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(2000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "phase"
        )

        val targetGlowColor = when (voiceState) {
            LiveVoiceState.LISTENING -> Color(0xFF00E676)
            LiveVoiceState.THINKING -> Color(0xFF448AFF)
            LiveVoiceState.SPEAKING -> Color(0xFF00E5FF)
        }
        val glowColor by animateColorAsState(targetGlowColor, animationSpec = tween(500), label = "glowColor")

        // Scrollable transcript state — auto-scroll to bottom on new content
        val transcriptScrollState = rememberScrollState()
        LaunchedEffect(userTranscript, aiTranscript) {
            transcriptScrollState.animateScrollTo(transcriptScrollState.maxValue)
        }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0E121A))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            )
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 24.dp)
            .padding(top = 24.dp, bottom = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
            // ── Top Bar: Model Pill + Context Gauge ──────────────────────
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Model pill (left side)
                if (modelName.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = Color(0xFF1A2332),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF2A3A4A))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(if (isConnected) Color(0xFF00E676) else Color(0xFF757575))
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = modelName,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            if (isCloudAudioDegraded) {
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = Color(0xFF3E2714),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFFF9800)),
                                    modifier = Modifier.clickable { onOpenSettings?.invoke() }
                                ) {
                                    Text(
                                        text = if (hasLocalTts && !hasLocalStt) "🎙️ Sys STT" else "☁️ Fallback",
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFFFFB74D),
                                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                    )
                                }
                            } else {
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = Color(0xFF1B3828)
                                ) {
                                    Text(
                                        text = "\uD83D\uDEE1\uFE0F",
                                        fontSize = 8.sp,
                                        modifier = Modifier.padding(horizontal = 3.dp, vertical = 1.dp)
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Spacer(modifier = Modifier.width(1.dp))
                }

                // Context gauge (right side)
                if (contextMaxTokens > 0) {
                    val contextRatio = (contextUsedTokens.toFloat() / contextMaxTokens).coerceIn(0f, 1f)
                    val gaugeColor = when {
                        contextRatio > 0.85f -> Color(0xFFFF5252)
                        contextRatio > 0.65f -> Color(0xFFFFB74D)
                        else -> Color(0xFF00E676)
                    }

                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = Color(0xFF1A2332),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF2A3A4A))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // Mini arc gauge
                            Canvas(modifier = Modifier.size(16.dp)) {
                                val stroke = Stroke(width = 2.dp.toPx())
                                drawArc(
                                    color = Color(0xFF333333),
                                    startAngle = 135f,
                                    sweepAngle = 270f,
                                    useCenter = false,
                                    style = stroke
                                )
                                drawArc(
                                    color = gaugeColor,
                                    startAngle = 135f,
                                    sweepAngle = 270f * contextRatio,
                                    useCenter = false,
                                    style = stroke
                                )
                            }
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "${(contextRatio * 100).toInt()}%",
                                fontSize = 10.sp,
                                color = gaugeColor,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            // ── Persistent Cloud Degradation Warning Banner ─────────────
            if (isCloudAudioDegraded) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xFF2E1C0C),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFFF9800).copy(alpha = 0.7f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenSettings?.invoke() }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("⚠️", fontSize = 14.sp)
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (hasLocalTts && !hasLocalStt) "System Dictation Active (STT)" else "Cloud Voice Fallback Active",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFFFB74D)
                            )
                            Text(
                                text = if (hasLocalTts && !hasLocalStt) "Voice synthesis is 100% on-device neural. Speech dictation uses Android system. Tap for Settings." else "Voice/TTS may route to Google/Samsung. Tap for Settings.",
                                fontSize = 10.sp,
                                color = Color(0xFFFFCC80)
                            )
                        }
                        Icon(
                            Icons.Default.Settings,
                            contentDescription = "Open Settings",
                            tint = Color(0xFFFFB74D),
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            // ── Status Pill ──────────────────────────────────────────────
            Spacer(modifier = Modifier.height(12.dp))
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = Color(0xFF1E2634),
                border = androidx.compose.foundation.BorderStroke(1.dp, glowColor.copy(alpha = 0.5f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(glowColor)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = when (voiceState) {
                            LiveVoiceState.LISTENING ->
                                if (userTranscript.isNotBlank()) "Live \u2022 Listening…"
                                else "Live \u2022 Listening…"
                            LiveVoiceState.THINKING ->
                                if (workingHint.isNotBlank()) workingHint else "Working on your answer…"
                            LiveVoiceState.SPEAKING -> "Speaking (Tap or speak to interrupt)"
                        },
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            // ── Scrollable Transcript Area (takes remaining space) ───────
            Spacer(modifier = Modifier.height(16.dp))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(transcriptScrollState)
                    .clickable(
                        enabled = voiceState == LiveVoiceState.SPEAKING,
                        interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                        indication = null
                    ) {
                        onInterruptPlayback()
                    },
                verticalArrangement = Arrangement.Bottom
            ) {
                if (userTranscript.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Color(0xFF1E2E44),
                        modifier = Modifier
                            .fillMaxWidth(0.9f)
                            .align(Alignment.CenterHorizontally)
                            .padding(bottom = 8.dp)
                    ) {
                        Text(
                            text = "\"$userTranscript\"",
                            color = Color(0xFFE3F2FD),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                if (aiTranscript.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Color(0xFF19222E),
                        modifier = Modifier
                            .fillMaxWidth(0.9f)
                            .align(Alignment.CenterHorizontally)
                    ) {
                        // Same Markdown renderer as ChatMessageItem (display ≠ TTS sanitize path)
                        MarkdownText(
                            markdown = aiTranscript,
                            modifier = Modifier.padding(12.dp),
                            baseTextColor = Color(0xFF80D8FF),
                            fontSize = 14.sp
                        )
                    }
                }

                // Status pill above already shows workingHint — do not duplicate here.

                // Empty state hint when no transcript
                if (userTranscript.isBlank() && aiTranscript.isBlank() && voiceState == LiveVoiceState.LISTENING) {
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = "Speak — a live caption appears as we transcribe",
                        color = Color(0xFF546E7A),
                        fontSize = 14.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 24.dp)
                    )
                }
            }

            // ── Compact Waveform (bottom, smaller) ───────────────────────
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(72.dp)
                    .clickable(
                        enabled = voiceState == LiveVoiceState.SPEAKING,
                        interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                        indication = null
                    ) {
                        onInterruptPlayback()
                    },
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val width = size.width
                    val height = size.height
                    val midY = height / 2f

                    val baseAmplitude = when (voiceState) {
                        LiveVoiceState.LISTENING -> 8.dp.toPx() + (rmsLevel * 3.dp.toPx())
                        LiveVoiceState.SPEAKING -> 14.dp.toPx()
                        LiveVoiceState.THINKING -> 5.dp.toPx()
                    }

                    // Layer 1 (Subtle background wave)
                    val path1 = Path()
                    path1.moveTo(0f, midY)
                    var x = 0f
                    while (x <= width) {
                        val y = midY + (baseAmplitude * 0.5f) * sin((x / width * 3f * Math.PI.toFloat()) + wavePhase)
                        path1.lineTo(x, y)
                        x += 4f
                    }
                    drawPath(path1, glowColor.copy(alpha = 0.3f), style = Stroke(width = 1.5.dp.toPx()))

                    // Layer 2 (Primary dynamic wave)
                    val path2 = Path()
                    path2.moveTo(0f, midY)
                    x = 0f
                    while (x <= width) {
                        val y = midY + baseAmplitude * sin((x / width * 4f * Math.PI.toFloat()) - wavePhase * 1.3f)
                        path2.lineTo(x, y)
                        x += 4f
                    }
                    drawPath(path2, glowColor, style = Stroke(width = 2.5.dp.toPx()))

                    // Layer 3 (High-frequency harmonic)
                    val path3 = Path()
                    path3.moveTo(0f, midY)
                    x = 0f
                    while (x <= width) {
                        val y = midY + (baseAmplitude * 0.75f) * sin((x / width * 6f * Math.PI.toFloat()) + wavePhase * 0.8f)
                        path3.lineTo(x, y)
                        x += 4f
                    }
                    drawPath(path3, glowColor.copy(alpha = 0.6f), style = Stroke(width = 1.5.dp.toPx()))
                }
            }

            // ── Action Buttons (no sample prompt chips in voice UI) ──────
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Speak naturally. Turns are automatic.",
                color = Color(0xFF78909C),
                fontSize = 12.sp,
                modifier = Modifier.padding(bottom = 12.dp)
            )

            if (attachedNames.isNotEmpty()) {
                Text(
                    text = "Attached: ${attachedNames.joinToString(", ")}",
                    color = Color(0xFF80D8FF),
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                )
            }

            // Action row (Mic + Camera + Stop + Document)
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(bottom = 8.dp)
            ) {
                if (onToggleMic != null) {
                    IconButton(
                        onClick = onToggleMic,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(if (voiceState == LiveVoiceState.LISTENING) Color(0xFF1B3828) else Color(0xFF1E2E44))
                    ) {
                        Icon(
                            if (voiceState == LiveVoiceState.LISTENING) Icons.Default.Mic else Icons.Default.MicOff,
                            contentDescription = "Toggle Mic",
                            tint = if (voiceState == LiveVoiceState.LISTENING) Color(0xFF00E676) else Color(0xFF80D8FF),
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
                if (onAttachCamera != null) {
                    IconButton(
                        onClick = onAttachCamera,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF1E2E44))
                    ) {
                        Icon(
                            Icons.Default.CameraAlt,
                            contentDescription = "Take Photo",
                            tint = Color(0xFF80D8FF),
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }

                // Stop button (center, larger)
                IconButton(
                    onClick = onStopVoiceMode,
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFD32F2F))
                ) {
                    Icon(
                        Icons.Default.Stop,
                        contentDescription = "Exit Voice Mode",
                        tint = Color.White,
                        modifier = Modifier.size(32.dp)
                    )
                }

                // Document/file attachment button
                if (onAttachDocument != null) {
                    IconButton(
                        onClick = onAttachDocument,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF1E2E44))
                    ) {
                        Icon(
                            Icons.Default.AttachFile,
                            contentDescription = "Attach Document",
                            tint = Color(0xFF80D8FF),
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
    }
}
