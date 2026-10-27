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
import org.bindx.runtime.common.ui.chat.AssistantMessageBubble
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
        if (prompt.isBlank() || isGenerating) return

        if (bindxClient == null) {
            errorMessage = "BindX runtime daemon not connected. Ensure BindX Service is running."
            return
        }

        errorMessage = null
        inputText = ""

        val userMessage = PlaygroundChatMessage(role = ChatRole.USER, text = prompt)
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

        val fullPrompt = buildMultiTurnPrompt(messages.dropLast(1), prompt)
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

            val request = InferenceRequest(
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
            )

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

                            is InferenceEvent.Prefill -> {
                                if (event.promptTokens > usedContextTokens) {
                                    usedContextTokens = event.promptTokens
                                }
                            }

                            is InferenceEvent.Token -> {
                                if (firstTokenTime == 0L) {
                                    firstTokenTime = System.currentTimeMillis()
                                }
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
                onClearHistory = {
                    stopGeneration()
                    messages.clear()
                    usedContextTokens = 0
                    onTelemetryUpdate(PlaygroundTelemetry())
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
                    for (msg in messages) {
                        key(msg.id) {
                            if (msg.role == ChatRole.USER) {
                                UserMessageBubble(text = msg.text)
                            } else {
                                AssistantMessageBubble(
                                    text = msg.text,
                                    modelName = selectedModel.displayName,
                                    thinkingText = msg.thinkingText,
                                    isGenerating = msg.isStreaming,
                                    isStillThinking = msg.isStillThinking,
                                    ttftMs = msg.telemetry?.ttftMs ?: 0L,
                                    tokensPerSec = msg.telemetry?.tokPerSec ?: 0.0,
                                    totalTokens = msg.telemetry?.totalTokens ?: 0,
                                    durationMs = msg.telemetry?.durationMs ?: 0L,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Footer Input Dock comfortably positioned above OSK
        PlaygroundComposerDock(
            inputText = inputText,
            onInputChange = { inputText = it },
            placeholderText = if (isGenerating) "Generating response..." else "Ask ${selectedModel.displayName}...",
            isGenerating = isGenerating,
            canSend = inputText.isNotBlank(),
            onSend = { sendMessage() },
            onStop = { stopGeneration() },
            sendButtonColor = Color(0xFF00E676),
            sendIconTint = Color.Black,
        )
    }
}

@Composable
fun PlaygroundSessionHeaderStrip(
    statusText: String,
    onClearHistory: () -> Unit,
    modifier: Modifier = Modifier,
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

@Composable
fun PlaygroundComposerDock(
    inputText: String,
    onInputChange: (String) -> Unit,
    placeholderText: String,
    isGenerating: Boolean,
    canSend: Boolean,
    onSend: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
    sendButtonColor: Color = Color(0xFF00E676),
    sendIconTint: Color = Color.Black,
    leadingSlot: (@Composable () -> Unit)? = null,
) {
    Surface(
        shape = RoundedCornerShape(26.dp),
        color = Color(0xFF1E1E1E),
        border = BorderStroke(1.dp, Color(0xFF333333)),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 2.dp),
    ) {
        Row(
            modifier = Modifier
                .padding(
                    start = if (leadingSlot != null) 6.dp else 12.dp,
                    end = 6.dp,
                    top = 4.dp,
                    bottom = 4.dp,
                )
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            leadingSlot?.invoke()

            TextField(
                value = inputText,
                onValueChange = onInputChange,
                placeholder = {
                    Text(
                        text = placeholderText,
                        fontSize = 14.sp,
                        color = Color(0xFF757575),
                    )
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
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                ),
                maxLines = 4,
                keyboardOptions = KeyboardOptions(
                    imeAction = ImeAction.Send,
                    keyboardType = KeyboardType.Text,
                ),
                keyboardActions = KeyboardActions(
                    onSend = { onSend() },
                ),
            )

            if (isGenerating) {
                IconButton(
                    onClick = onStop,
                    modifier = Modifier
                        .padding(end = 4.dp)
                        .size(38.dp)
                        .background(Color(0xFF422121), CircleShape),
                ) {
                    Icon(
                        imageVector = Icons.Default.Stop,
                        contentDescription = "Stop",
                        tint = Color(0xFFFF5252),
                        modifier = Modifier.size(20.dp),
                    )
                }
            } else {
                IconButton(
                    onClick = onSend,
                    enabled = canSend,
                    modifier = Modifier
                        .padding(end = 4.dp)
                        .size(38.dp)
                        .background(
                            if (canSend) sendButtonColor else Color(0xFF2A2A2A),
                            CircleShape,
                        ),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Send",
                        tint = if (canSend) sendIconTint else Color(0xFF616161),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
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
    val finalCtx = maxOf(contextTokens, stats?.contextTokens ?: 0)
    val finalTelemetry = PlaygroundTelemetry(
        ttftMs = finalTtft,
        tokPerSec = finalTps,
        totalTokens = finalTokens,
        durationMs = finalDuration,
        peakRssMb = peakRss,
        isRunning = false,
        contextTokens = finalCtx,
    )
    onTelemetryUpdate(finalTelemetry)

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
        )
    }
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
            ChatRole.USER -> sb.append("User: ").append(msg.text.trim()).append("\n")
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
