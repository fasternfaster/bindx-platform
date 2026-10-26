package org.bindx.manager.ui.components.playground

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import org.bindx.runtime.common.ui.chat.FollowStream
import org.bindx.runtime.common.ui.chat.isTranscriptGesture
import org.bindx.runtime.common.ui.chat.pinFollowGrowth
import org.bindx.manager.ModelManagerApp
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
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
import org.bindx.manager.ui.components.PlaygroundTelemetry
import org.bindx.manager.ui.model.PlaygroundModel
import org.bindx.runtime.common.ui.chat.AssistantMessageBubble
import org.bindx.runtime.common.ui.chat.UserMessageBubble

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
    var inputText by remember { mutableStateOf("") }
    var isGenerating by remember { mutableStateOf(false) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val messageCount = messages.size
    var seenMessageCount by remember { mutableIntStateOf(-1) }

    LaunchedEffect(messageCount) {
        followingBottom.value = FollowStream.onMessageCount(
            followingBottom.value,
            seenMessageCount,
            messageCount,
        )
        seenMessageCount = messageCount
    }

    val streamFollow = remember(scrollState, followingBottom) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                // Dragging toward older turns releases follow before pin runs
                if (isTranscriptGesture(source) &&
                    FollowStream.gestureLeavesBottom(
                        scrollState.value,
                        scrollState.maxValue,
                        available.y,
                    )
                ) {
                    followingBottom.value = false
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (isTranscriptGesture(source)) {
                    followingBottom.value = FollowStream.afterGesture(
                        following = followingBottom.value,
                        deltaY = consumed.y,
                        offsetPx = scrollState.value,
                        maxOffsetPx = scrollState.maxValue,
                    )
                }
                return Offset.Zero
            }
        }
    }

    LaunchedEffect(followingBottom.value, messageCount) {
        if (!followingBottom.value || messageCount == 0) return@LaunchedEffect
        snapshotFlow { scrollState.maxValue }.collect { max ->
            if (!FollowStream.shouldPin(followingBottom.value, grew = true)) return@collect
            if (scrollState.value != max) {
                scrollState.scrollTo(max)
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
                                } else 0.0
                                val currentRss = getProcessRssMb(context)
                                if (currentRss > sessionPeakRss) {
                                    sessionPeakRss = currentRss
                                }

                                val liveTelemetry = PlaygroundTelemetry(
                                    ttftMs = liveTtft,
                                    tokPerSec = liveTps,
                                    totalTokens = tokenCount,
                                    durationMs = liveDuration,
                                    peakRssMb = sessionPeakRss,
                                    isRunning = true,
                                )
                                onTelemetryUpdate(liveTelemetry)

                                val parsed = parseThoughtTags(accumulated.toString(), isStreaming = true)
                                if (assistantIdx in messages.indices) {
                                    messages[assistantIdx] = messages[assistantIdx].copy(
                                        text = parsed.answer,
                                        thinkingText = parsed.thinking,
                                        isStillThinking = parsed.isStillThinking,
                                        isStreaming = true,
                                        telemetry = liveTelemetry,
                                    )
                                }
                            }
                            is InferenceEvent.Complete -> {
                                val stats = event.stats
                                val finalTtft = if (stats != null && stats.ttftMs > 0L) stats.ttftMs else if (firstTokenTime > 0L) firstTokenTime - startTime else 0L
                                val finalDuration = if (stats != null && stats.durationMs > 0L) stats.durationMs else (System.currentTimeMillis() - startTime)
                                val finalTokens = if (stats != null && stats.completionTokens > 0) stats.completionTokens else tokenCount
                                val finalTps = if (finalTokens > 0 && finalDuration > 0) {
                                    (finalTokens * 1000.0) / finalDuration
                                } else 0.0
                                val currentRss = getProcessRssMb(context)
                                if (currentRss > sessionPeakRss) {
                                    sessionPeakRss = currentRss
                                }

                                val finalTelemetry = PlaygroundTelemetry(
                                    ttftMs = finalTtft,
                                    tokPerSec = finalTps,
                                    totalTokens = finalTokens,
                                    durationMs = finalDuration,
                                    peakRssMb = sessionPeakRss,
                                    isRunning = false,
                                )
                                onTelemetryUpdate(finalTelemetry)

                                val parsed = parseThoughtTags(accumulated.toString(), isStreaming = false)
                                if (assistantIdx in messages.indices) {
                                    messages[assistantIdx] = messages[assistantIdx].copy(
                                        text = parsed.answer,
                                        thinkingText = parsed.thinking,
                                        isStillThinking = false,
                                        isStreaming = false,
                                        telemetry = finalTelemetry,
                                    )
                                }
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
        // Clear history header strip
        if (messages.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${messages.size / 2} turns in session",
                    color = Color(0xFF78909C),
                    fontSize = 11.sp,
                )
                IconButton(
                    onClick = {
                        stopGeneration()
                        messages.clear()
                        onTelemetryUpdate(PlaygroundTelemetry())
                    },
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

        if (errorMessage != null) {
            Surface(
                color = Color(0xFF3E1F1F),
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, Color(0xFFFF5252)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
            ) {
                Text(
                    text = errorMessage!!,
                    color = Color(0xFFFF8A80),
                    fontSize = 11.sp,
                    modifier = Modifier.padding(8.dp),
                )
            }
        }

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
        Surface(
            shape = RoundedCornerShape(26.dp),
            color = Color(0xFF1E1E1E),
            border = BorderStroke(1.dp, Color(0xFF333333)),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 2.dp),
        ) {
            Row(
                modifier = Modifier
                    .padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp)
                    .fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    placeholder = {
                        Text(
                            text = if (isGenerating) "Generating response..." else "Ask ${selectedModel.displayName}...",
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
                        onSend = { sendMessage() },
                    ),
                )

                if (isGenerating) {
                    IconButton(
                        onClick = { stopGeneration() },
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
                    val canSend = inputText.isNotBlank()
                    IconButton(
                        onClick = { sendMessage() },
                        enabled = canSend,
                        modifier = Modifier
                            .padding(end = 4.dp)
                            .size(38.dp)
                            .background(
                                if (canSend) Color(0xFF00E676) else Color(0xFF2A2A2A),
                                CircleShape,
                            ),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = "Send",
                            tint = if (canSend) Color.Black else Color(0xFF616161),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}


data class ParsedThought(
    val thinking: String?,
    val answer: String,
    val isStillThinking: Boolean,
)

fun parseThoughtTags(raw: String, isStreaming: Boolean): ParsedThought {
    val openTag = "<think>"
    val closeTag = "</think>"
    val openIdx = raw.indexOf(openTag, ignoreCase = true)
    if (openIdx < 0) {
        return ParsedThought(thinking = null, answer = raw, isStillThinking = false)
    }
    val afterOpen = openIdx + openTag.length
    val closeIdx = raw.indexOf(closeTag, afterOpen, ignoreCase = true)
    if (closeIdx < 0) {
        val thought = raw.substring(afterOpen).trim()
        val pre = raw.substring(0, openIdx).trim()
        return ParsedThought(
            thinking = thought,
            answer = pre,
            isStillThinking = isStreaming,
        )
    } else {
        val thought = raw.substring(afterOpen, closeIdx).trim()
        val pre = raw.substring(0, openIdx).trim()
        val post = raw.substring(closeIdx + closeTag.length).trim()
        val answer = if (pre.isBlank()) post else "$pre\n\n$post"
        return ParsedThought(
            thinking = thought,
            answer = answer,
            isStillThinking = false,
        )
    }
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
