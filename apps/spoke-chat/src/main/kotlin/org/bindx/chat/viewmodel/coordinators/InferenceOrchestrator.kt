package org.bindx.chat.viewmodel.coordinators

import android.app.ActivityManager
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.snapshots.SnapshotStateList
import java.io.File
import kotlinx.coroutines.CoroutineScope
import org.bindx.chat.audio.StreamingSentenceBuffer
import org.bindx.chat.audio.StreamingTtsBudget
import org.bindx.chat.audio.StreamingTtsMode
import org.bindx.chat.audio.StreamingTtsSnapshot
import org.bindx.chat.audio.VoiceAnswerGate
import org.bindx.chat.data.AttachmentItem
import org.bindx.chat.data.ConversationTree
import org.bindx.chat.routing.ModalityIntentRouter
import org.bindx.chat.routing.RoutingDecision
import org.bindx.chat.ui.components.LiveVoiceState
import org.bindx.chat.ui.components.ModelOption
import org.bindx.chat.ui.statuschrome.HubParkingStatus
import org.bindx.chat.viewmodel.InferenceCoordinator
import org.bindx.chat.viewmodel.VoiceCoordinator
import org.bindx.client.BindXClient

class InferenceOrchestrator(
    private val context: Context,
    private val scope: CoroutineScope,
    private val inferenceCoordinator: InferenceCoordinator,
    private val voiceCoordinator: VoiceCoordinator,
    private val promptProvider: () -> String,
    private val currentModelNameProvider: () -> String,
    private val availableModelsProvider: () -> List<ModelOption>,
    private val hasLocalTtsProvider: () -> Boolean,
    private val ttsStreamOverrideReader: (SharedPreferences) -> String?,
    private val prefs: SharedPreferences,
    private val onDisplayRefresh: () -> Unit,
    private val onSessionSave: () -> Unit,
    private val onGenerationStateChanged: (Boolean) -> Unit,
    private val onActiveInferenceModality: ((String?) -> Unit)? = null,
    private val onHubParkingStatus: ((HubParkingStatus?) -> Unit)? = null,
    private val selectedImageGenModelIdProvider: () -> String? = { null },
    private val visionLinkedProvider: () -> Boolean = { true },
    private val selectedVisionModelIdProvider: () -> String? = { null },
) {
    private val streamingSentenceBuffer: StreamingSentenceBuffer = StreamingSentenceBuffer()
    private val voiceAnswerGate: VoiceAnswerGate = VoiceAnswerGate()
    private var activeStreamingMode: StreamingTtsMode = StreamingTtsMode.SERIAL

    fun currentTtsSnapshot(): StreamingTtsSnapshot {
        val am: ActivityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi: ActivityManager.MemoryInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val llm: ModelOption? =
            availableModelsProvider().find {
                it.name == currentModelNameProvider() ||
                    it.id == currentModelNameProvider()
            }
        return StreamingTtsSnapshot(
            availMemBytes = mi.availMem,
            totalMemBytes = mi.totalMem,
            lowMemory = mi.lowMemory,
            loadedLlmSizeBytes = llm?.sizeBytes ?: 0L,
            override = ttsStreamOverrideReader(prefs),
        )
    }

    fun sendMessage(
        rawPrompt: String,
        pendingAttachments: SnapshotStateList<AttachmentItem>,
        conversationTree: ConversationTree,
        hubClient: BindXClient?,
        isHubInstalled: Boolean,
        onMissingCapability: (String, String) -> Unit,
        onRequireHub: () -> Unit,
        onRequireModels: () -> Unit,
        onTtsPlayingNodeChanged: (String?) -> Unit,
    ) {
        voiceCoordinator.audioAssistant?.stopPlayback()
        onTtsPlayingNodeChanged(null)
        if (!isHubInstalled) {
            Toast.makeText(context, "BindX daemon is required. Please install BindX.", Toast.LENGTH_LONG).show()
            BindXClient.openInstallPage(context)
            return
        }
        if (hubClient == null) {
            Toast.makeText(context, "Connecting to BindX daemon...", Toast.LENGTH_SHORT).show()
            onRequireHub()
            return
        }
        if (availableModelsProvider().isEmpty()) {
            Toast.makeText(context, "No models installed in BindX. Opening BindX...", Toast.LENGTH_LONG).show()
            BindXClient.openBindX(context)
            return
        }

        val hasImageAttachment = pendingAttachments.any { it.mimeType.startsWith("image/") }
        val decision = ModalityIntentRouter.analyze(rawPrompt, hasImageAttachment, hubClient)
        if (decision is RoutingDecision.MissingCapability) {
            onMissingCapability(decision.requiredModality, decision.reason)
            return
        }
        val requestedModality: String? = when {
            hasImageAttachment -> org.bindx.core.Modality.VISION
            decision is RoutingDecision.Delegate -> decision.targetModality
            ModalityIntentRouter.isImageGenIntent(rawPrompt) -> org.bindx.core.Modality.TEXT_TO_IMAGE
            else -> org.bindx.core.Modality.TEXT_LLM
        }

        val promptBuilder: StringBuilder = StringBuilder()
        for (att in pendingAttachments) {
            if (!att.extractedText.isNullOrBlank()) {
                promptBuilder.append("[Attached Document: ${att.name}]\n").append(att.extractedText).append("\n\n")
            }
        }
        promptBuilder.append(rawPrompt)
        val finalPrompt: String = promptBuilder.toString()
        val attachmentsList: List<AttachmentItem> = pendingAttachments.toList()
        pendingAttachments.clear()

        Log.i("ChatViewModel", "TEST_CHAT_USER_MSG: session=${conversationTree.sessionId} text='${rawPrompt.take(80)}'")

        val lastNode = conversationTree.findLastNode()
        val userNode =
            if (lastNode == null) {
                conversationTree.addRootMessage("USER", rawPrompt, attachments = attachmentsList)
            } else {
                conversationTree.appendChild(lastNode.id, "USER", rawPrompt, attachmentsList)
            }

        if (conversationTree.title == "New Chat" && rawPrompt.isNotBlank()) {
            conversationTree.title = rawPrompt.take(28)
        }

        val aiNode = conversationTree.appendChild(userNode.id, "AI", "")
        aiNode.isGenerating = true

        onSessionSave()
        onDisplayRefresh()

        streamingSentenceBuffer.reset()
        voiceAnswerGate.reset()
        val voiceMode: Boolean = voiceCoordinator.showVoiceOverlay
        val ttsDecision = StreamingTtsBudget.decide(currentTtsSnapshot())
        activeStreamingMode = if (hasLocalTtsProvider()) ttsDecision.mode else StreamingTtsMode.SERIAL
        val voiceAnswerStream: Boolean = voiceMode

        Log.i(
            StreamingTtsBudget.TAG,
            "mode=$activeStreamingMode reason=${ttsDecision.reason} hasLocalTts=${hasLocalTtsProvider()} voiceAnswerStream=$voiceAnswerStream",
        )

        if (voiceMode && voiceCoordinator.voiceState != LiveVoiceState.THINKING) {
            voiceCoordinator.enterThinkingWithAck()
        }

        // Drive parking chrome immediately from routing (avoid TEXT flash on image turns).
        onActiveInferenceModality?.invoke(requestedModality)

        inferenceCoordinator.streamInference(
            scope = scope,
            client = hubClient,
            conversationTree = conversationTree,
            aiNodeId = aiNode.id,
            prompt = finalPrompt,
            currentModelName = currentModelNameProvider(),
            availableModels = availableModelsProvider(),
            customSystemPrompt = promptProvider(),
            onDisplayRefresh = onDisplayRefresh,
            onVoiceTranscriptUpdated = { text: String ->
                if (voiceCoordinator.showVoiceOverlay) voiceCoordinator.aiVoiceTranscript = text
            },
            onVisibleTextDelta = { delta: String, _: String ->
                val streamNow: Boolean =
                    voiceAnswerStream || (activeStreamingMode == StreamingTtsMode.OVERLAP && voiceCoordinator.showVoiceOverlay)
                if (!streamNow) return@streamInference
                val sentences: List<String> = streamingSentenceBuffer.append(delta)
                for (raw in sentences) {
                    val toSpeak: List<String> = if (voiceMode) voiceAnswerGate.accept(raw) else listOf(raw)
                    for (s in toSpeak) enqueueVoiceAnswerSentence(aiNode.id, s, onTtsPlayingNodeChanged)
                }
            },
            onThinkingActiveChanged = { active: Boolean ->
                if (!voiceCoordinator.showVoiceOverlay) return@streamInference
                if (active) {
                    voiceCoordinator.updateWorkingHint("Thinking… (answer next)")
                } else {
                    voiceCoordinator.updateWorkingHint("Almost ready…")
                }
            },
            onInferenceCompleted = { completedAiNode, fullText: String ->
                onSessionSave()
                if (voiceCoordinator.showVoiceOverlay && fullText.isNotBlank()) {
                    val tail: String = streamingSentenceBuffer.flush()
                    if (voiceCoordinator.isStreamingSpeak || tail.isNotBlank() || voiceAnswerGate.answerStarted) {
                        onTtsPlayingNodeChanged(completedAiNode.id)
                        if (!voiceCoordinator.isStreamingSpeak) {
                            voiceCoordinator.voiceState = LiveVoiceState.SPEAKING
                            voiceCoordinator.beginStreamingSpeak(null) {
                                onTtsPlayingNodeChanged(null)
                                voiceCoordinator.onAnswerSpeakFinished()
                            }
                        }
                        if (tail.isNotBlank()) voiceCoordinator.enqueueSpeak(tail)
                        voiceCoordinator.endStreamingSpeak()
                    } else {
                        voiceCoordinator.voiceState = LiveVoiceState.SPEAKING
                        onTtsPlayingNodeChanged(completedAiNode.id)
                        voiceCoordinator.speak(fullText, null) {
                            onTtsPlayingNodeChanged(null)
                            voiceCoordinator.onAnswerSpeakFinished()
                        }
                    }
                }
            },
            onInferenceRetrying = { _, _, message: String ->
                if (voiceCoordinator.showVoiceOverlay) {
                    voiceCoordinator.voiceState = LiveVoiceState.THINKING
                    voiceCoordinator.updateWorkingHint(message)
                    voiceCoordinator.aiVoiceTranscript = message
                }
            },
            onInferenceFailed = { code, message: String ->
                Log.i(
                    "SpokeChat",
                    "SPOKE_TURN_FAILED code=$code connection=${hubClient.connectionState} message='$message'",
                )
                onSessionSave()
                if (voiceCoordinator.showVoiceOverlay) voiceCoordinator.onBindXInferenceFailed(message)
            },
            onGenerationStateChanged = onGenerationStateChanged,
            selectedImageGenModelId = selectedImageGenModelIdProvider(),
            visionLinked = visionLinkedProvider(),
            selectedVisionModelId = selectedVisionModelIdProvider(),
            requestedModality = requestedModality,
            onActiveInferenceModality = onActiveInferenceModality,
            onHubParkingStatus = onHubParkingStatus,
        )
    }

    private fun enqueueVoiceAnswerSentence(
        aiNodeId: String,
        sentence: String,
        onTtsPlayingNodeChanged: (String?) -> Unit,
    ) {
        if (sentence.isBlank()) return
        if (!voiceCoordinator.isStreamingSpeak) {
            onTtsPlayingNodeChanged(aiNodeId)
            voiceCoordinator.voiceState = LiveVoiceState.SPEAKING
            voiceCoordinator.beginStreamingSpeak(null) {
                onTtsPlayingNodeChanged(null)
                voiceCoordinator.onAnswerSpeakFinished()
            }
        }
        voiceCoordinator.enqueueSpeak(sentence)
    }

    fun cancel() {
        inferenceCoordinator.cancelActiveJob()
    }

    companion object {
        fun readTtsStreamOverrideStatic(
            context: Context,
            prefs: SharedPreferences,
        ): String? {
            val pref: String? = prefs.getString("tts_stream_mode", null)?.trim()?.takeIf { it.isNotEmpty() && it != "auto" }
            if (pref != null) return pref
            return try {
                val f: File = File(context.getExternalFilesDir(null), "tts_stream_mode")
                if (f.exists()) f.readText().trim().takeIf { it.isNotEmpty() && it != "auto" } else null
            } catch (_: Exception) {
                null
            }
        }
    }
}
