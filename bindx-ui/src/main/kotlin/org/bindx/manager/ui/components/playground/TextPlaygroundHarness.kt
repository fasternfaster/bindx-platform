package org.bindx.manager.ui.components.playground

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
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

@Composable
fun TextPlaygroundHarness(
    selectedModel: PlaygroundModel,
    bindxClient: BindXClient?,
    onTelemetryUpdate: (PlaygroundTelemetry) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    val messages = remember { mutableStateListOf<PlaygroundChatMessage>() }
    var inputText by remember { mutableStateOf("") }
    var isGenerating by remember { mutableStateOf(false) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    fun scrollToBottom() {
        if (messages.isNotEmpty()) {
            coroutineScope.launch {
                listState.animateScrollToItem(messages.size - 1)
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
                                val liveRss = getProcessRssMb(context)

                                val liveTelemetry = PlaygroundTelemetry(
                                    ttftMs = liveTtft,
                                    tokPerSec = liveTps,
                                    totalTokens = tokenCount,
                                    durationMs = liveDuration,
                                    peakRssMb = liveRss,
                                    isRunning = true,
                                )
                                onTelemetryUpdate(liveTelemetry)

                                if (assistantIdx in messages.indices) {
                                    messages[assistantIdx] = messages[assistantIdx].copy(
                                        text = accumulated.toString(),
                                        isStreaming = true,
                                        telemetry = liveTelemetry,
                                    )
                                }
                                scrollToBottom()
                            }
                            is InferenceEvent.Complete -> {
                                val stats = event.stats
                                val finalTtft = if (stats != null && stats.ttftMs > 0L) stats.ttftMs else if (firstTokenTime > 0L) firstTokenTime - startTime else 0L
                                val finalDuration = if (stats != null && stats.durationMs > 0L) stats.durationMs else (System.currentTimeMillis() - startTime)
                                val finalTokens = if (stats != null && stats.completionTokens > 0) stats.completionTokens else tokenCount
                                val finalTps = if (finalTokens > 0 && finalDuration > 0) {
                                    (finalTokens * 1000.0) / finalDuration
                                } else 0.0
                                val finalRss = getProcessRssMb(context)

                                val finalTelemetry = PlaygroundTelemetry(
                                    ttftMs = finalTtft,
                                    tokPerSec = finalTps,
                                    totalTokens = finalTokens,
                                    durationMs = finalDuration,
                                    peakRssMb = finalRss,
                                    isRunning = false,
                                )
                                onTelemetryUpdate(finalTelemetry)

                                if (assistantIdx in messages.indices) {
                                    messages[assistantIdx] = messages[assistantIdx].copy(
                                        text = accumulated.toString(),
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
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF161616), RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        // Conversation History Header with Reset Action
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Isolated Multi-Turn Context (${messages.size / 2} turns)",
                color = Color(0xFFAAAAAA),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
            if (messages.isNotEmpty()) {
                IconButton(
                    onClick = {
                        stopGeneration()
                        messages.clear()
                        onTelemetryUpdate(PlaygroundTelemetry())
                    },
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteSweep,
                        contentDescription = "Clear History",
                        tint = Color(0xFFFF5252),
                        modifier = Modifier.size(18.dp),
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

        // Messages List
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(vertical = 8.dp),
        ) {
            if (messages.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "Ready to test ${selectedModel.displayName}",
                        color = Color(0xFF888888),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "Multi-turn context is preserved locally across questions without pipeline chaining.",
                        color = Color(0xFF555555),
                        fontSize = 11.sp,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp),
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(messages, key = { it.id }) { msg ->
                        ChatBubble(message = msg)
                    }
                }
            }
        }

        // Composer Input Dock
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = inputText,
                onValueChange = { inputText = it },
                placeholder = {
                    Text(
                        text = "Ask ${selectedModel.displayName}...",
                        color = Color(0xFF666666),
                        fontSize = 13.sp,
                    )
                },
                maxLines = 4,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = Color(0xFF00E676),
                    unfocusedBorderColor = Color(0xFF333333),
                    focusedContainerColor = Color(0xFF1F1F1F),
                    unfocusedContainerColor = Color(0xFF1F1F1F),
                ),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.weight(1f),
            )

            if (isGenerating) {
                IconButton(
                    onClick = { stopGeneration() },
                    modifier = Modifier
                        .size(44.dp)
                        .background(Color(0xFFFF5252), CircleShape),
                ) {
                    Icon(
                        imageVector = Icons.Default.Stop,
                        contentDescription = "Stop Generation",
                        tint = Color.White,
                    )
                }
            } else {
                IconButton(
                    onClick = { sendMessage() },
                    enabled = inputText.isNotBlank(),
                    modifier = Modifier
                        .size(44.dp)
                        .background(
                            if (inputText.isNotBlank()) Color(0xFF00E676) else Color(0xFF2A2A2A),
                            CircleShape,
                        ),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Send",
                        tint = if (inputText.isNotBlank()) Color.Black else Color(0xFF666666),
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatBubble(message: PlaygroundChatMessage) {
    val isUser = message.role == ChatRole.USER

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
    ) {
        Surface(
            shape = RoundedCornerShape(
                topStart = 14.dp,
                topEnd = 14.dp,
                bottomStart = if (isUser) 14.dp else 2.dp,
                bottomEnd = if (isUser) 2.dp else 14.dp,
            ),
            color = if (isUser) Color(0xFF1E3A2B) else Color(0xFF242424),
            border = BorderStroke(
                1.dp,
                if (isUser) Color(0xFF00E676).copy(alpha = 0.4f) else Color(0xFF333333),
            ),
            modifier = Modifier.widthIn(max = 300.dp),
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    text = if (message.isStreaming && message.text.isEmpty()) "Thinking..." else message.text,
                    color = if (message.isStreaming && message.text.isEmpty()) Color(0xFF888888) else Color.White,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )

                // Turn performance metrics badge (once generated or streaming)
                if (message.telemetry != null && (message.telemetry.tokPerSec > 0 || message.telemetry.ttftMs > 0)) {
                    val t = message.telemetry
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = buildString {
                            if (t.ttftMs > 0) append("${t.ttftMs}ms TTFT • ")
                            if (t.tokPerSec > 0) append(String.format("%.1f t/s • ", t.tokPerSec))
                            append("${t.totalTokens} tok • ")
                            append(String.format("%.1fs", t.durationMs / 1000.0))
                        },
                        fontSize = 10.sp,
                        color = Color(0xFF00E676),
                        fontWeight = FontWeight.Medium,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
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
        val memoryInfo = android.os.Debug.MemoryInfo()
        android.os.Debug.getMemoryInfo(memoryInfo)
        (memoryInfo.totalPss / 1024L).coerceAtLeast(1L)
    } catch (_: Exception) {
        ((Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1024L * 1024L)).coerceAtLeast(1L)
    }
}
