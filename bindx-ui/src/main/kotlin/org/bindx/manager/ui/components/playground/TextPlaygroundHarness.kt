package org.bindx.manager.ui.components.playground

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import org.bindx.client.BindXClient
import org.bindx.client.InferenceEvent
import org.bindx.core.ExecutionMode
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.core.TextGenerationParams
import org.bindx.manager.ModelManagerApp
import org.bindx.manager.ui.components.PlaygroundTelemetry
import org.bindx.manager.ui.model.PlaygroundModel
import org.bindx.runtime.common.stats.TurnMetrics
import org.bindx.runtime.common.stats.TurnPhase
import org.bindx.runtime.common.stats.TurnPhaseMarks
import org.bindx.runtime.common.ui.chat.AssistantMessageBubble
import org.bindx.runtime.common.ui.chat.ChatComposer
import org.bindx.runtime.common.ui.chat.ComposerState
import org.bindx.runtime.common.ui.chat.UserMessageBubble
import org.bindx.runtime.common.ui.chat.pinFollowGrowth
import org.bindx.runtime.common.ui.chat.rememberFollowStreamConnection

@Composable
fun TextPlaygroundHarness(
    selectedModel: PlaygroundModel,
    bindxClient: BindXClient?,
    onTelemetryUpdate: (PlaygroundTelemetry) -> Unit,
    modifier: Modifier = Modifier,
    app: ModelManagerApp = LocalContext.current.applicationContext as ModelManagerApp,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val scrollState = rememberScrollState()
    val followingBottom = remember { mutableStateOf(true) }
    val followMaxPx = remember { intArrayOf(-1) }

    val messages = app.playgroundChatMessages
    var sessionPeakRss by remember { mutableLongStateOf(0L) }
    var usedContextTokens by remember { mutableIntStateOf(estimatePlaygroundContextTokens(messages)) }
    var inputText by remember { mutableStateOf("") }
    var isGenerating by remember { mutableStateOf(false) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val hears = PlaygroundAudio.hears(selectedModel)
    val mic = rememberPlaygroundMic(onError = { errorMessage = it })
    LaunchedEffect(selectedModel.id, hears) {
        if (!hears) mic.discardAll()
    }

    val streamFollow = rememberFollowStreamConnection(
        scrollState = scrollState,
        followingBottom = followingBottom,
        messageCount = messages.size,
    )

    LaunchedEffect(messages.size) {
        if (messages.isEmpty()) {
            usedContextTokens = 0
        } else if (!isGenerating) {
            val estimated = estimatePlaygroundContextTokens(messages)
            if (estimated > usedContextTokens) {
                usedContextTokens = estimated
            }
        }
    }

    fun stopGeneration() {
        activeJob?.cancel()
        activeJob = null
        isGenerating = false
        val lastIdx = messages.indexOfLast { it.role == ChatRole.ASSISTANT && it.isStreaming }
        if (lastIdx >= 0) {
            val curr = messages[lastIdx]
            messages[lastIdx] = curr.copy(
                text = curr.text + " [Generation Stopped]",
                isStreaming = false,
                isStillThinking = false,
            )
        }
    }

    fun sendMessage() {
        val prompt = inputText.trim()
        if (!PlaygroundAudio.canSend(prompt, 0, mic.clips.size) || isGenerating || mic.isRecording) return

        if (bindxClient == null) {
            errorMessage = "BindX runtime daemon not connected. Ensure BindX Service is running."
            return
        }

        errorMessage = null
        inputText = ""
        val clips = mic.takeAll()
        val clipsMs = PlaygroundAudio.totalMs(clips)

        val userMessage = PlaygroundChatMessage(role = ChatRole.USER, text = prompt, audioClips = clips.size, audioMs = clipsMs)
        messages.add(userMessage)

        val assistantMessage = PlaygroundChatMessage(
            role = ChatRole.ASSISTANT,
            text = "",
            isStreaming = true,
        )
        messages.add(assistantMessage)
        val assistantIdx = messages.size - 1
        followingBottom.value = true
        coroutineScope.launch {
            scrollState.animateScrollTo(scrollState.maxValue)
        }

        // History is every turn before this one: the new user row and the reply placeholder are not part of it.
        val fullPrompt = buildMultiTurnPrompt(messages.dropLast(2), prompt)
        val promptEstimate = estimateTextTokens(fullPrompt)
        if (promptEstimate > usedContextTokens) {
            usedContextTokens = promptEstimate
        }

        isGenerating = true
        activeJob = coroutineScope.launch {
            val startTime = System.currentTimeMillis()
            var firstTokenTime = 0L
            var tokenCount = 0
            val accumulated = StringBuilder()
            val tracker = PlaygroundTurnTracker(startTime)
            messages.applyTurnClock(assistantIdx, tracker)
            onTelemetryUpdate(
                PlaygroundTelemetry(peakRssMb = sessionPeakRss, isRunning = true, contextTokens = usedContextTokens, phase = tracker.phase),
            )

            val request = try {
                PlaygroundAudio.withAudio(
                    InferenceRequest(
                        requestId = UUID.randomUUID().toString(),
                        prompt = fullPrompt,
                        modality = Modality.TEXT_LLM,
                        preferredModelId = selectedModel.id,
                        textParams = TextGenerationParams(
                            maxTokens = 2048,
                            temperature = 0.7f,
                            applyChatTemplate = true,
                        ),
                        executionMode = ExecutionMode.INTERACTIVE,
                    ),
                    clips,
                )
            } catch (e: IllegalArgumentException) {
                errorMessage = "Audio not sent: ${e.message}"
                if (assistantIdx in messages.indices) {
                    messages[assistantIdx] = messages[assistantIdx].copy(text = "[Error: audio not sent: ${e.message}]", isStreaming = false)
                }
                isGenerating = false
                return@launch
            }
            if (clips.isNotEmpty()) {
                android.util.Log.i(
                    "PlaygroundMic",
                    "TEST_PLAYGROUND_AUDIO_SEND harness=text model=${selectedModel.id} clips=${clips.size} ms=$clipsMs promptChars=${prompt.length}",
                )
            }

            try {
                bindxClient.streamEvents(request)
                    .catch { e ->
                        isGenerating = false
                        if (assistantIdx in messages.indices) {
                            messages[assistantIdx] = messages[assistantIdx].copy(
                                text = accumulated.toString() + "\n[Error: ${e.message}]",
                                isStreaming = false,
                            )
                        }
                    }
                    .collect { event ->
                        when (event) {
                            is InferenceEvent.ContextTokens -> {
                                if (event.contextTokens > 0) {
                                    usedContextTokens = event.contextTokens
                                }
                            }

                            is InferenceEvent.Routing -> {
                                if (tracker.onRouted(System.currentTimeMillis())) messages.applyTurnClock(assistantIdx, tracker)
                            }

                            is InferenceEvent.StatusUpdate -> {
                                if (tracker.onStatus(event.statusCode, System.currentTimeMillis())) {
                                    messages.applyTurnClock(assistantIdx, tracker)
                                    onTelemetryUpdate(
                                        PlaygroundTelemetry(
                                            peakRssMb = sessionPeakRss,
                                            isRunning = true,
                                            contextTokens = usedContextTokens,
                                            phase = tracker.phase,
                                        ),
                                    )
                                }
                            }

                            is InferenceEvent.Prefill -> {
                                if (event.promptTokens > usedContextTokens) {
                                    usedContextTokens = event.promptTokens
                                }
                                tracker.onPrefill(event.promptTokens, System.currentTimeMillis())
                                messages.applyTurnClock(assistantIdx, tracker)
                            }

                            is InferenceEvent.Token -> {
                                if (firstTokenTime == 0L) {
                                    firstTokenTime = System.currentTimeMillis()
                                }
                                if (tracker.onFirstToken(firstTokenTime)) messages.applyTurnClock(assistantIdx, tracker)
                                tokenCount++
                                accumulated.append(event.text)
                                val now = System.currentTimeMillis()
                                val liveTtft = if (firstTokenTime > 0L) firstTokenTime - startTime else 0L
                                val liveDuration = now - startTime
                                val liveTps = if (tokenCount > 0 && now > firstTokenTime) {
                                    (tokenCount * 1000.0) / (now - firstTokenTime).coerceAtLeast(1L)
                                } else {
                                    0.0
                                }
                                val currentRss = getProcessRssMb(context)
                                if (currentRss > sessionPeakRss) {
                                    sessionPeakRss = currentRss
                                }
                                val liveCtx = maxOf(usedContextTokens, promptEstimate + tokenCount)
                                usedContextTokens = liveCtx

                                val liveTelemetry = PlaygroundTelemetry(
                                    ttftMs = liveTtft,
                                    tokPerSec = liveTps,
                                    totalTokens = tokenCount,
                                    durationMs = liveDuration,
                                    peakRssMb = sessionPeakRss,
                                    isRunning = true,
                                    contextTokens = liveCtx,
                                    phase = TurnPhase.GENERATE,
                                )
                                onTelemetryUpdate(liveTelemetry)

                                applyStreamingTokenUpdate(
                                    messages = messages,
                                    assistantIdx = assistantIdx,
                                    rawAccumulated = accumulated.toString(),
                                    telemetry = liveTelemetry,
                                )
                            }

                            is InferenceEvent.Complete -> {
                                val resolvedCtx = maxOf(
                                    usedContextTokens,
                                    event.stats?.contextTokens ?: 0,
                                    estimatePlaygroundContextTokens(messages) + estimateTextTokens(accumulated.toString()),
                                )
                                usedContextTokens = resolvedCtx
                                sessionPeakRss = finalizeStreamedAssistantTurn(
                                    context = context,
                                    messages = messages,
                                    assistantIdx = assistantIdx,
                                    rawAccumulated = accumulated.toString(),
                                    startTime = startTime,
                                    firstTokenTime = firstTokenTime,
                                    tokenCount = tokenCount,
                                    stats = event.stats,
                                    previousPeakRss = sessionPeakRss,
                                    onTelemetryUpdate = onTelemetryUpdate,
                                    contextTokens = resolvedCtx,
                                    contextCapacity = selectedModel.contextWindow,
                                    audioSent = clips.size,
                                    audioMsSent = clipsMs,
                                )
                                isGenerating = false
                            }

                            is InferenceEvent.Error -> {
                                if (assistantIdx in messages.indices) {
                                    messages[assistantIdx] = messages[assistantIdx].copy(
                                        text = accumulated.toString() + "\n[Inference Error: ${event.message}]",
                                        isStreaming = false,
                                    )
                                }
                                isGenerating = false
                            }

                            else -> Unit
                        }
                    }
            } finally {
                isGenerating = false
            }
        }
    }

    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        if (messages.isNotEmpty()) {
            PlaygroundSessionHeaderStrip(
                statusText = "${messages.size / 2} turns in session",
                onCopyMetrics = { copyPlaygroundMetrics(context, messages) },
                onClearHistory = {
                    stopGeneration()
                    messages.clear()
                    usedContextTokens = 0
                    onTelemetryUpdate(PlaygroundTelemetry(sessionTurns = emptyList()))
                },
            )
        }

        PlaygroundErrorBanner(errorMessage = errorMessage)

        // Messages List (reusing exact common bubble components from bindx-common)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(vertical = 4.dp),
        ) {
            if (messages.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Chat,
                        contentDescription = null,
                        tint = Color(0xFF444444),
                        modifier = Modifier.size(40.dp),
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Ready to test ${selectedModel.displayName}",
                        color = Color(0xFF888888),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "Type a prompt below to evaluate real-time on-device generation.",
                        color = Color(0xFF555555),
                        fontSize = 11.sp,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .nestedScroll(streamFollow)
                        .pinFollowGrowth(scrollState, followingBottom, followMaxPx)
                        .verticalScroll(scrollState),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for ((index, msg) in messages.withIndex()) {
                        key(msg.id) {
                            if (msg.role == ChatRole.USER) {
                                val reply = messages.getOrNull(index + 1)?.takeIf { it.role == ChatRole.ASSISTANT }
                                UserMessageBubble(
                                    text = PlaygroundAudio.bubbleText(msg.text, msg.audioClips, msg.audioMs),
                                    captionSlot = { PlaygroundReadCaption(reply) },
                                )
                            } else {
                                AssistantMessageBubble(
                                    text = msg.text,
                                    modelName = selectedModel.displayName,
                                    thinkingText = msg.thinkingText,
                                    isGenerating = msg.isStreaming,
                                    isStillThinking = msg.isStillThinking,
                                    ttftMs = msg.telemetry?.ttftMs?.takeIf { msg.showsBubbleFooter() } ?: 0L,
                                    tokensPerSec = msg.telemetry?.tokPerSec?.takeIf { msg.showsBubbleFooter() } ?: 0.0,
                                    totalTokens = msg.telemetry?.totalTokens?.takeIf { msg.showsBubbleFooter() } ?: 0,
                                    durationMs = msg.telemetry?.durationMs?.takeIf { msg.showsBubbleFooter() } ?: 0L,
                                    captionSlot = { PlaygroundTurnCaption(msg) },
                                )
                            }
                        }
                    }
                }
            }
        }

        if (hears) PlaygroundAudioChips(mic)

        // The shared composer (bindx-common), the same pill as Spoke's.
        ChatComposer(
            text = inputText,
            onTextChange = { inputText = it },
            state = ComposerState(
                idlePlaceholder = when {
                    isGenerating -> "Generating response..."
                    mic.clips.isNotEmpty() -> "Ask about the audio, or send it alone..."
                    else -> "Ask ${selectedModel.displayName}..."
                },
                isGenerating = isGenerating,
                isRecording = mic.isRecording,
                hasStagedInput = mic.clips.isNotEmpty(),
            ),
            onSend = { sendMessage() },
            onStop = { stopGeneration() },
            mic = if (hears) mic.composerMic(enabled = !isGenerating) else null,
            accent = Color(0xFF00E676),
            accentContent = Color.Black,
            maxLines = 4,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
        )
    }
}

@Composable
fun PlaygroundSessionHeaderStrip(
    statusText: String,
    onClearHistory: () -> Unit,
    modifier: Modifier = Modifier,
    /** Copies every turn's metrics as JSON. Null hides the button. */
    onCopyMetrics: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = statusText,
            color = Color(0xFF90A4AE),
            fontSize = 11.sp,
            maxLines = 1,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (onCopyMetrics != null) {
                IconButton(
                    onClick = onCopyMetrics,
                    modifier = Modifier.size(26.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = "Copy metrics as JSON",
                        tint = Color(0xFF90A4AE),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            IconButton(
                onClick = onClearHistory,
                modifier = Modifier.size(26.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.DeleteSweep,
                    contentDescription = "Clear History",
                    tint = Color(0xFFFF5252),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
fun PlaygroundErrorBanner(
    errorMessage: String?,
    modifier: Modifier = Modifier,
) {
    if (errorMessage != null) {
        Surface(
            color = Color(0xFF3E1F1F),
            shape = RoundedCornerShape(8.dp),
            border = BorderStroke(1.dp, Color(0xFFFF5252)),
            modifier = modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
        ) {
            Text(
                text = errorMessage,
                color = Color(0xFFFF8A80),
                fontSize = 11.sp,
                modifier = Modifier.padding(8.dp),
            )
        }
    }
}

fun applyStreamingTokenUpdate(
    messages: MutableList<PlaygroundChatMessage>,
    assistantIdx: Int,
    rawAccumulated: String,
    telemetry: PlaygroundTelemetry,
    overrideThinking: String? = null,
) {
    val parsed = parseThoughtTags(rawAccumulated, isStreaming = true)
    val mergedThinking = mergeThinkingBlocks(overrideThinking, parsed.thinking)
    if (assistantIdx in messages.indices) {
        messages[assistantIdx] = messages[assistantIdx].copy(
            text = parsed.answer,
            thinkingText = mergedThinking,
            isStillThinking = if (overrideThinking != null) false else parsed.isStillThinking,
            isStreaming = true,
            telemetry = telemetry,
        )
    }
}

fun finalizeStreamedAssistantTurn(
    context: Context,
    messages: MutableList<PlaygroundChatMessage>,
    assistantIdx: Int,
    rawAccumulated: String,
    startTime: Long,
    firstTokenTime: Long,
    tokenCount: Int,
    stats: org.bindx.core.InferenceStats?,
    previousPeakRss: Long,
    onTelemetryUpdate: (PlaygroundTelemetry) -> Unit,
    overrideThinking: String? = null,
    fallbackAnswer: String = "",
    contextTokens: Int = 0,
    /** Context window the model ran with, 0 when not known. */
    contextCapacity: Int = 0,
    /** Images the request carried, for an engine that does not count them itself. */
    imagesSent: Int = 0,
    /** Mic clips the request carried and their length, for a runtime that does not report them. */
    audioSent: Int = 0,
    audioMsSent: Long = 0L,
): Long {
    val finalTtft = if (stats != null && stats.ttftMs > 0L) {
        stats.ttftMs
    } else if (firstTokenTime > 0L) {
        (firstTokenTime - startTime).coerceAtLeast(1L)
    } else {
        0L
    }
    val finalDuration = if (stats != null && stats.durationMs > 0L) {
        stats.durationMs
    } else {
        (System.currentTimeMillis() - startTime).coerceAtLeast(1L)
    }
    val finalTokens = if (stats != null && stats.completionTokens > 0) stats.completionTokens else tokenCount
    val finalTps = if (finalTokens > 0 && finalDuration > 0L) {
        (finalTokens * 1000.0) / finalDuration
    } else {
        0.0
    }
    val currentRss = getProcessRssMb(context)
    val peakRss = maxOf(previousPeakRss, currentRss)
    // The engine's own count wins; the caller's value (an estimate before any engine value) is the fallback.
    val finalCtx = stats?.contextTokens?.takeIf { it > 0 } ?: contextTokens
    val finalMetrics = stats?.let {
        TurnMetrics.from(
            it,
            imagesSent = imagesSent,
            contextCapacity = contextCapacity,
            peakRssMb = peakRss,
            audioSent = audioSent,
            audioMsSent = audioMsSent,
        )
            .withMeasuredPhases(messages.getOrNull(assistantIdx)?.phaseMarks ?: TurnPhaseMarks())
            .copy(contextTokens = finalCtx)
    }
    val finalTelemetry = PlaygroundTelemetry(
        ttftMs = finalTtft,
        tokPerSec = finalTps,
        totalTokens = finalTokens,
        durationMs = finalDuration,
        peakRssMb = peakRss,
        isRunning = false,
        contextTokens = finalCtx,
        metrics = finalMetrics,
    )

    val parsed = parseThoughtTags(rawAccumulated, isStreaming = false)
    val resolvedAnswer = parsed.answer.ifBlank { fallbackAnswer }
    val mergedThinking = mergeThinkingBlocks(overrideThinking, parsed.thinking)
    if (assistantIdx in messages.indices) {
        messages[assistantIdx] = messages[assistantIdx].copy(
            text = resolvedAnswer,
            thinkingText = mergedThinking,
            isStillThinking = false,
            isStreaming = false,
            telemetry = finalTelemetry,
            metrics = finalMetrics ?: messages[assistantIdx].metrics,
        )
    }
    onTelemetryUpdate(finalTelemetry.copy(sessionTurns = finishedTurnMetrics(messages)))
    return peakRss
}

fun mergeThinkingBlocks(primary: String?, secondary: String?): String? {
    val p = primary?.trim().orEmpty()
    val s = secondary?.trim().orEmpty()
    return when {
        p.isNotEmpty() && s.isNotEmpty() -> "$p\n\n$s"
        p.isNotEmpty() -> p
        s.isNotEmpty() -> s
        else -> null
    }
}

data class ParsedThought(
    val thinking: String?,
    val answer: String,
    val isStillThinking: Boolean,
)

private val THINK_OPEN_REGEX = Regex("""<\s*(?:think(?:ing)?|redacted_reasoning)\b[^>]*>""", RegexOption.IGNORE_CASE)
private val THINK_CLOSE_REGEX = Regex("""<\s*/\s*(?:think(?:ing)?|redacted_reasoning)\b[^>]*>""", RegexOption.IGNORE_CASE)
private val THINK_ANY_TAG_REGEX = Regex("""<\s*/?\s*(?:think(?:ing)?|redacted_reasoning)\b[^>]*>""", RegexOption.IGNORE_CASE)
private val SALVAGE_MARKER_REGEX = Regex("""(?i)(?:^|\n)\s*(?:answer|final(?:\s+answer)?|response)\s*[:\-–—]\s*""")

/**
 * Strips all `<think>...</think>` blocks and any stray `<think>`/`</think>` tags so
 * per-image transcriptions are clean plain descriptions without nested XML tags.
 */
fun stripThoughtTagsFromDescription(raw: String, isStreaming: Boolean = false): String {
    val parsed = parseThoughtTags(raw, isStreaming = isStreaming)
    val candidate = parsed.answer.ifBlank { parsed.thinking.orEmpty() }
    return THINK_ANY_TAG_REGEX.replace(candidate, " ")
        .replace(Regex("[ \\t]{2,}"), " ")
        .trim()
}

fun parseThoughtTags(raw: String, isStreaming: Boolean): ParsedThought {
    val firstOpen = THINK_OPEN_REGEX.find(raw)
        ?: return ParsedThought(
            thinking = null,
            answer = THINK_CLOSE_REGEX.replace(raw, "").trim(),
            isStillThinking = false,
        )

    val thoughts = mutableListOf<String>()
    val answerBuilder = StringBuilder()
    var cursor = 0
    var openMatch: MatchResult? = firstOpen
    var unclosedThought: String? = null

    while (openMatch != null) {
        if (openMatch.range.first > cursor) {
            val before = raw.substring(cursor, openMatch.range.first)
            if (before.isNotBlank()) {
                if (answerBuilder.isNotEmpty()) answerBuilder.append("\n\n")
                answerBuilder.append(before.trim())
            }
        }
        val afterOpenIdx = openMatch.range.last + 1
        val closeMatch = THINK_CLOSE_REGEX.find(raw, afterOpenIdx)
        if (closeMatch == null) {
            unclosedThought = raw.substring(afterOpenIdx).trim()
            cursor = raw.length
            break
        } else {
            val block = raw.substring(afterOpenIdx, closeMatch.range.first).trim()
            if (block.isNotEmpty()) {
                thoughts.add(block)
            }
            cursor = closeMatch.range.last + 1
            openMatch = THINK_OPEN_REGEX.find(raw, cursor)
        }
    }

    if (cursor < raw.length) {
        val tail = raw.substring(cursor)
        if (tail.isNotBlank()) {
            if (answerBuilder.isNotEmpty()) answerBuilder.append("\n\n")
            answerBuilder.append(tail.trim())
        }
    }

    var answer = THINK_ANY_TAG_REGEX.replace(answerBuilder.toString(), "").trim()

    if (unclosedThought != null) {
        val cleanUnclosed = THINK_ANY_TAG_REGEX.replace(unclosedThought, "").trim()
        if (isStreaming) {
            val earlySalvage = tryEarlySalvageFromThought(cleanUnclosed)
            if (earlySalvage != null) {
                if (earlySalvage.first.isNotBlank()) thoughts.add(earlySalvage.first)
                answer = if (answer.isBlank()) earlySalvage.second else "$answer\n\n${earlySalvage.second}"
                return ParsedThought(
                    thinking = thoughts.joinToString("\n\n").ifBlank { null },
                    answer = answer,
                    isStillThinking = false,
                )
            }
            if (cleanUnclosed.isNotBlank()) thoughts.add(cleanUnclosed)
            return ParsedThought(
                thinking = thoughts.joinToString("\n\n").ifBlank { null },
                answer = answer,
                isStillThinking = true,
            )
        } else {
            if (answer.isBlank() && cleanUnclosed.isNotBlank()) {
                val (salvagedThought, salvagedAnswer) = salvageAnswerFromUnclosedThought(cleanUnclosed)
                if (salvagedThought.isNotBlank()) thoughts.add(salvagedThought)
                answer = salvagedAnswer
            } else if (cleanUnclosed.isNotBlank()) {
                thoughts.add(cleanUnclosed)
            }
        }
    }

    val combinedThinking = thoughts.joinToString("\n\n").trim().ifBlank { null }
    if (!isStreaming && answer.isBlank() && combinedThinking != null) {
        val (salvagedThought, salvagedAnswer) = salvageAnswerFromUnclosedThought(combinedThinking)
        return ParsedThought(
            thinking = salvagedThought.ifBlank { null },
            answer = salvagedAnswer,
            isStillThinking = false,
        )
    }

    return ParsedThought(
        thinking = combinedThinking,
        answer = answer,
        isStillThinking = false,
    )
}

private fun tryEarlySalvageFromThought(thinking: String): Pair<String, String>? {
    if (thinking.length < 32) return null
    val marker = SALVAGE_MARKER_REGEX.findAll(thinking).lastOrNull() ?: return null
    val after = thinking.substring(marker.range.last + 1).trim()
    if (after.length >= 8) {
        return thinking.substring(0, marker.range.first).trim() to after
    }
    return null
}

private fun salvageAnswerFromUnclosedThought(thinking: String): Pair<String, String> {
    val trimmed = thinking.trim()
    if (trimmed.isEmpty()) return "" to ""
    tryEarlySalvageFromThought(trimmed)?.let { return it }
    val paragraphs = trimmed.split(Regex("\n\\s*\n")).map { it.trim() }.filter { it.isNotEmpty() }
    if (paragraphs.size >= 2 && paragraphs.last().length >= 24) {
        return paragraphs.dropLast(1).joinToString("\n\n") to paragraphs.last()
    }
    return "" to trimmed
}

fun estimateTextTokens(text: String): Int {
    if (text.isBlank()) return 0
    return (text.length + 3) / 4
}

fun estimatePlaygroundContextTokens(messages: List<PlaygroundChatMessage>): Int {
    if (messages.isEmpty()) return 0
    var total = 0
    for (msg in messages) {
        total += estimateTextTokens(msg.text)
        total += msg.attachments.size * 256
        total += PlaygroundAudio.estimateTokens(msg.audioMs)
    }
    return total
}

fun buildMultiTurnPrompt(messages: List<PlaygroundChatMessage>, currentPrompt: String): String {
    if (messages.isEmpty()) {
        return currentPrompt
    }
    val sb = StringBuilder()
    for (msg in messages) {
        when (msg.role) {
            ChatRole.USER -> sb.append("User: ").append(PlaygroundAudio.historyNote(msg.audioClips)).append(msg.text.trim()).append("\n")
            ChatRole.ASSISTANT -> sb.append("Assistant: ").append(msg.text.trim()).append("\n")
            ChatRole.SYSTEM -> sb.append("System: ").append(msg.text.trim()).append("\n\n")
        }
    }
    sb.append("User: ").append(currentPrompt.trim())
    return sb.toString()
}

fun getProcessRssMb(context: Context): Long {
    return try {
        val statusFile = java.io.File("/proc/self/status")
        if (statusFile.exists()) {
            val status = statusFile.readText()
            val hwmLine = status.lines().firstOrNull { it.startsWith("VmHWM:") }
            if (hwmLine != null) {
                val kb = hwmLine.substringAfter(":").trim().substringBefore(" ").toLongOrNull() ?: 0L
                if (kb > 0L) return (kb / 1024L).coerceAtLeast(1L)
            }
        }
        val memoryInfo = android.os.Debug.MemoryInfo()
        android.os.Debug.getMemoryInfo(memoryInfo)
        (memoryInfo.totalPss / 1024L).coerceAtLeast(1L)
    } catch (_: Exception) {
        ((Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1024L * 1024L)).coerceAtLeast(1L)
    }
}

/** Puts every finished turn's metrics on the clipboard as a JSON array, oldest first. */
/** The metrics of every finished reply, oldest first: what the panel averages and the copy button exports. */
fun finishedTurnMetrics(messages: List<PlaygroundChatMessage>): List<TurnMetrics> =
    messages.filter { it.role == ChatRole.ASSISTANT && !it.isStreaming }.mapNotNull { it.metrics }

fun copyPlaygroundMetrics(context: Context, messages: List<PlaygroundChatMessage>) {
    val turns = finishedTurnMetrics(messages)
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Playground metrics", TurnMetrics.listToJson(turns)))
    android.widget.Toast.makeText(
        context,
        if (turns.isEmpty()) "No finished turns to copy yet" else "Copied metrics for ${turns.size} turn(s)",
        android.widget.Toast.LENGTH_SHORT,
    ).show()
}