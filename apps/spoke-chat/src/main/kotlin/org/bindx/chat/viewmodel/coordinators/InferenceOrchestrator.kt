package org.bindx.chat.viewmodel.coordinators

import android.app.ActivityManager
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.snapshots.SnapshotStateList
import java.io.File
import kotlinx.coroutines.CoroutineScope
import org.bindx.chat.audio.GemmaAudioChunker
import org.bindx.chat.audio.LiveReplySpeak
import org.bindx.chat.audio.StreamingSentenceBuffer
import org.bindx.chat.audio.StreamingTtsBudget
import org.bindx.chat.audio.StreamingTtsMode
import org.bindx.chat.audio.StreamingTtsSnapshot
import org.bindx.chat.audio.VoiceAnswerGate
import org.bindx.chat.data.AttachmentItem
import org.bindx.chat.data.ConversationTree
import org.bindx.chat.data.InlineQuote
import org.bindx.chat.data.InlineQuoteCodec
import org.bindx.chat.engine.ConversationEngine
import org.bindx.chat.engine.TextModelPick
import org.bindx.chat.routing.ModalityIntentRouter
import org.bindx.chat.routing.RoutingDecision
import org.bindx.chat.ui.components.LiveVoiceState
import org.bindx.chat.ui.components.ModelOption
import org.bindx.chat.ui.components.hideRepeatedDisclosureHeading
import org.bindx.chat.ui.statuschrome.HubParkingStatus
import org.bindx.chat.viewmodel.InferenceCoordinator
import org.bindx.chat.viewmodel.VoiceCoordinator
import org.bindx.client.BindXClient
import org.bindx.runtime.common.ui.TtsOptionsPrefs
import org.bindx.runtime.common.ui.TtsRuleOptions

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
    private val onContextTokens: ((Int) -> Unit)? = null,
    private val selectedImageGenModelIdProvider: () -> String? = { null },
    private val visionLinkedProvider: () -> Boolean = { true },
    private val selectedVisionModelIdProvider: () -> String? = { null },
    private val onModelsRefresh: (() -> Unit)? = null,
    private val onCompleteStats: ((org.bindx.core.InferenceStats) -> Unit)? = null,
) {
    private val streamingSentenceBuffer: StreamingSentenceBuffer = StreamingSentenceBuffer()
    private val voiceAnswerGate: VoiceAnswerGate = VoiceAnswerGate()
    private val liveReplySpeak: LiveReplySpeak = LiveReplySpeak()
    private val autoSpeakThinkingBuffer: StreamingSentenceBuffer = StreamingSentenceBuffer()
    private var activeStreamingMode: StreamingTtsMode = StreamingTtsMode.SERIAL

    init {
        voiceCoordinator.bindSentenceHoldChars {
            streamingSentenceBuffer.pendingCharCount() +
                autoSpeakThinkingBuffer.pendingCharCount() +
                liveReplySpeak.pendingCharCount()
        }
    }

    /**
     * Speaker tapped on a reply that is still generating. Speak the text so far,
     * then each new sentence, and the unfinished tail when the turn ends.
     * [restart] plays the current text from the beginning and still follows.
     */
    fun armLiveReplySpeak(
        nodeId: String,
        textSoFar: String,
        restart: Boolean,
        onTtsPlayingNodeChanged: (String?) -> Unit,
    ) {
        val sentences = liveReplySpeak.arm(nodeId, textSoFar)
        if (restart || !voiceCoordinator.isStreamingSpeak) {
            onTtsPlayingNodeChanged(nodeId)
            voiceCoordinator.voiceState = LiveVoiceState.SPEAKING
            voiceCoordinator.beginStreamingSpeak(null) {
                onTtsPlayingNodeChanged(null)
                voiceCoordinator.onAnswerSpeakFinished()
            }
        }
        for (sentence in sentences) {
            voiceCoordinator.enqueueSpeak(sentence)
        }
    }

    private fun closeLiveReplySpeak(nodeId: String) {
        val closed = liveReplySpeak.finish(nodeId) ?: return
        if (closed.tail.isNotBlank()) voiceCoordinator.enqueueSpeak(closed.tail)
        if (voiceCoordinator.isStreamingSpeak) voiceCoordinator.endStreamingSpeak()
    }

    fun currentTtsSnapshot(): StreamingTtsSnapshot {
        val am: ActivityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi: ActivityManager.MemoryInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val allModels = availableModelsProvider()
        val llm: ModelOption? = TextModelPick.resolve(allModels, currentModelNameProvider())
        val ttsVoiceId = voiceCoordinator.currentSelectedTtsVoice()
        val tts: ModelOption? = if (ttsVoiceId != null) {
            allModels.find { it.id == ttsVoiceId || it.name == ttsVoiceId }
        } else {
            null
        }
        val textIsCloud = llm?.isCloud == true
        val ttsIsHeavy = if (tts != null && llm != null && !textIsCloud && !tts.id.equals(llm.id, ignoreCase = true)) {
            org.bindx.chat.audio.PipelineConcurrencyGovernor.isHeavyLlm(llm) &&
                org.bindx.chat.audio.PipelineConcurrencyGovernor.isHeavyLlm(tts)
        } else {
            false
        }
        return StreamingTtsSnapshot(
            availMemBytes = mi.availMem,
            totalMemBytes = mi.totalMem,
            lowMemory = mi.lowMemory,
            loadedLlmSizeBytes = if (textIsCloud) 0L else (llm?.sizeBytes ?: 0L),
            ttsFootprintBytes = tts?.sizeBytes ?: org.bindx.chat.audio.StreamingTtsBudget.PIPER_FOOTPRINT_BYTES,
            ttsIsHeavyLlm = ttsIsHeavy,
            textIsCloud = textIsCloud,
            override = ttsStreamOverrideReader(prefs),
        )
    }

    fun sendMessage(
        rawPrompt: String,
        pendingAttachments: SnapshotStateList<AttachmentItem>,
        conversationTree: ConversationTree,
        hubClient: BindXClient?,
        isHubInstalled: Boolean,
        branchFromNodeId: String? = null,
        quotes: List<InlineQuote> = emptyList(),
        onMissingCapability: (String, String) -> Unit,
        onRequireHub: () -> Unit,
        onRequireModels: () -> Unit,
        onTtsPlayingNodeChanged: (String?) -> Unit,
    ): Boolean {
        voiceCoordinator.audioAssistant?.stopPlayback()
        liveReplySpeak.nodeId?.let { liveReplySpeak.finish(it) }
        onTtsPlayingNodeChanged(null)
        if (!isHubInstalled) {
            Toast.makeText(context, "BindX daemon is required. Please install BindX.", Toast.LENGTH_LONG).show()
            BindXClient.openInstallPage(context)
            return false
        }
        if (hubClient == null) {
            Toast.makeText(context, "Connecting to BindX daemon...", Toast.LENGTH_SHORT).show()
            onRequireHub()
            return false
        }
        val models = availableModelsProvider()
        if (models.isEmpty()) {
            Toast.makeText(context, "No models installed in BindX. Opening BindX...", Toast.LENGTH_LONG).show()
            BindXClient.openBindX(context)
            return false
        }

        val hasImageAttachment = pendingAttachments.any { it.mimeType.startsWith("image/") }
        val hasVision = models.any { ConversationEngine.isVisionCapable(it) }
        val hasImageGen = models.any {
            it.modality == org.bindx.core.Modality.TEXT_TO_IMAGE ||
                it.modalitiesCsv.split(',', ';', '|').any { tag ->
                    tag.trim().equals(org.bindx.core.Modality.TEXT_TO_IMAGE, ignoreCase = true)
                }
        }
        val decision = ModalityIntentRouter.analyze(
            prompt = rawPrompt,
            hasImageAttachment = hasImageAttachment,
            hubClient = hubClient,
            hasVisionCapability = hasVision,
            hasImageGenCapability = hasImageGen,
        )
        if (decision is RoutingDecision.MissingCapability) {
            onMissingCapability(decision.requiredModality, decision.reason)
            return false
        }
        val requestedModality: String? = when {
            hasImageAttachment -> org.bindx.core.Modality.VISION
            decision is RoutingDecision.Delegate -> decision.targetModality
            ModalityIntentRouter.isImageGenIntent(rawPrompt) -> org.bindx.core.Modality.TEXT_TO_IMAGE
            else -> org.bindx.core.Modality.TEXT_LLM
        }

        val center = TextModelPick.resolve(availableModelsProvider(), currentModelNameProvider())
        val gemmaAudio = center != null && ConversationEngine.canLinkSpeechIn(center)
        val expandedAttachments = expandDictationClips(pendingAttachments.toList(), gemmaAudio)

        val promptBuilder: StringBuilder = StringBuilder()
        if (expandedAttachments.count { it.sourceKind == "dictation-clip" } > 1) {
            promptBuilder.append(GemmaAudioChunker.KEEP_LISTENING_PROMPT).append("\n\n")
            promptBuilder.append(
                "You will receive ${expandedAttachments.count { it.sourceKind == "dictation-clip" }} sequential audio clips " +
                    "(max ${GemmaAudioChunker.MAX_SECONDS}s / ${GemmaAudioChunker.TOKENS_PER_CLIP} tokens each). " +
                    "Only answer after the final clip.\n\n",
            )
        }
        for (att in expandedAttachments) {
            if (!att.extractedText.isNullOrBlank()) {
                promptBuilder.append("[Attached Document: ${att.name}]\n").append(att.extractedText).append("\n\n")
            }
        }
        promptBuilder.append(rawPrompt)
        val finalPrompt: String = promptBuilder.toString()
        val attachmentsList: List<AttachmentItem> = expandedAttachments
        pendingAttachments.clear()

        Log.i("ChatViewModel", "TEST_CHAT_USER_MSG: session=${conversationTree.sessionId} text='${rawPrompt.take(80)}'")

        val userNode =
            if (branchFromNodeId != null && conversationTree.nodes.containsKey(branchFromNodeId)) {
                conversationTree.branchMessage(
                    nodeId = branchFromNodeId,
                    newText = rawPrompt,
                    attachments = attachmentsList,
                    quotes = quotes,
                ).also { branched ->
                    conversationTree.recordBranch(branched.id)
                }
            } else {
                val lastNode = conversationTree.findLastNode()
                if (lastNode == null) {
                    conversationTree.addRootMessage("USER", rawPrompt, attachments = attachmentsList, quotes = quotes)
                } else {
                    conversationTree.appendChild(lastNode.id, "USER", rawPrompt, attachmentsList, quotes = quotes)
                }
            }

        val isNewChat = conversationTree.title == "New Chat"
        if (isNewChat && rawPrompt.isNotBlank()) {
            val titleSource = if (quotes.isNotEmpty()) {
                InlineQuoteCodec.expandForModel(rawPrompt, quotes).replace("> ", "").trim()
            } else {
                rawPrompt
            }
            conversationTree.title = titleSource.take(28)
        }
        val autoNameProvisionalTitle = if (isNewChat) conversationTree.title else null

        val aiNode = conversationTree.appendChild(userNode.id, "AI", "")
        aiNode.isGenerating = true

        // The Speech-in heading is set by InferenceCoordinator once the clips are on the request.

        onSessionSave()
        onDisplayRefresh()

        streamingSentenceBuffer.reset()
        voiceAnswerGate.reset()
        autoSpeakThinkingBuffer.reset()
        val voiceMode: Boolean = voiceCoordinator.showVoiceOverlay
        val ttsDecision = StreamingTtsBudget.decide(currentTtsSnapshot())
        activeStreamingMode = if (hasLocalTtsProvider()) ttsDecision.mode else StreamingTtsMode.SERIAL
        val voiceAnswerStream: Boolean = voiceMode
        val ttsVoice = voiceCoordinator.currentSelectedTtsVoice()
        val ttsOptions = ttsVoice?.let { TtsOptionsPrefs.load(context, it) }
        val autoSpeakMode = ttsOptions?.autoSpeak ?: TtsRuleOptions.AUTO_SPEAK_OFF
        val mixedAudioEnabled = ttsOptions?.isMixedAudio == true
        val autoSpeakAnswer = (autoSpeakMode == TtsRuleOptions.AUTO_SPEAK_ANSWER_ONLY || autoSpeakMode == TtsRuleOptions.AUTO_SPEAK_THINKING_ANSWER) && !mixedAudioEnabled
        val autoSpeakThinking = autoSpeakMode == TtsRuleOptions.AUTO_SPEAK_THINKING_ANSWER && !mixedAudioEnabled

        Log.i(
            StreamingTtsBudget.TAG,
            "mode=$activeStreamingMode reason=${ttsDecision.reason} hasLocalTts=${hasLocalTtsProvider()} voiceAnswerStream=$voiceAnswerStream",
        )

        if (voiceMode && voiceCoordinator.voiceState != LiveVoiceState.THINKING) {
            voiceCoordinator.enterThinkingWithAck()
        }

        // Drive parking chrome immediately from routing (avoid TEXT flash on image turns).
        onActiveInferenceModality?.invoke(requestedModality)

        streamNodeReply(
            hubClient = hubClient,
            conversationTree = conversationTree,
            aiNodeId = aiNode.id,
            prompt = finalPrompt,
            requestedModality = requestedModality,
            onTtsPlayingNodeChanged = onTtsPlayingNodeChanged,
            voiceMode = voiceMode,
            voiceAnswerStream = voiceAnswerStream,
            autoSpeakAnswer = autoSpeakAnswer,
            autoSpeakThinking = autoSpeakThinking,
            autoNameProvisionalTitle = autoNameProvisionalTitle,
        )
        return true
    }

    /** Streams a reply into [aiNodeId] (used by sendMessage, edit-and-branch, and retryResponse). */
    fun streamReply(
        hubClient: BindXClient,
        conversationTree: ConversationTree,
        aiNodeId: String,
        prompt: String,
        onTtsPlayingNodeChanged: (String?) -> Unit,
    ) {
        liveReplySpeak.nodeId?.let { liveReplySpeak.finish(it) }
        streamingSentenceBuffer.reset()
        voiceAnswerGate.reset()
        autoSpeakThinkingBuffer.reset()
        val voiceMode: Boolean = voiceCoordinator.showVoiceOverlay
        val ttsDecision = StreamingTtsBudget.decide(currentTtsSnapshot())
        activeStreamingMode = if (hasLocalTtsProvider()) ttsDecision.mode else StreamingTtsMode.SERIAL
        val voiceAnswerStream: Boolean = voiceMode
        val ttsVoice = voiceCoordinator.currentSelectedTtsVoice()
        val ttsOptions = ttsVoice?.let { TtsOptionsPrefs.load(context, it) }
        val autoSpeakMode = ttsOptions?.autoSpeak ?: TtsRuleOptions.AUTO_SPEAK_OFF
        val mixedAudioEnabled = ttsOptions?.isMixedAudio == true
        val autoSpeakAnswer = (autoSpeakMode == TtsRuleOptions.AUTO_SPEAK_ANSWER_ONLY || autoSpeakMode == TtsRuleOptions.AUTO_SPEAK_THINKING_ANSWER) && !mixedAudioEnabled
        val autoSpeakThinking = autoSpeakMode == TtsRuleOptions.AUTO_SPEAK_THINKING_ANSWER && !mixedAudioEnabled

        streamNodeReply(
            hubClient = hubClient,
            conversationTree = conversationTree,
            aiNodeId = aiNodeId,
            prompt = prompt,
            requestedModality = null,
            onTtsPlayingNodeChanged = onTtsPlayingNodeChanged,
            voiceMode = voiceMode,
            voiceAnswerStream = voiceAnswerStream,
            autoSpeakAnswer = autoSpeakAnswer,
            autoSpeakThinking = autoSpeakThinking,
        )
    }

    private fun streamNodeReply(
        hubClient: BindXClient,
        conversationTree: ConversationTree,
        aiNodeId: String,
        prompt: String,
        requestedModality: String?,
        onTtsPlayingNodeChanged: (String?) -> Unit,
        voiceMode: Boolean,
        voiceAnswerStream: Boolean,
        autoSpeakAnswer: Boolean,
        autoSpeakThinking: Boolean,
        autoNameProvisionalTitle: String? = null,
    ) {
        val effectiveSystemPrompt = promptProvider()
        fun replyNodeId(): String = inferenceCoordinator.replyNodeId ?: aiNodeId

        inferenceCoordinator.streamInference(
            scope = scope,
            client = hubClient,
            conversationTree = conversationTree,
            aiNodeId = aiNodeId,
            prompt = prompt,
            currentModelName = currentModelNameProvider(),
            availableModels = availableModelsProvider(),
            customSystemPrompt = effectiveSystemPrompt,
            onDisplayRefresh = onDisplayRefresh,
            onVoiceTranscriptUpdated = { text: String ->
                if (voiceCoordinator.showVoiceOverlay) voiceCoordinator.aiVoiceTranscript = text
            },
            onThinkingTextDelta = { delta: String, _: String ->
                if (autoSpeakThinking && !voiceMode) {
                    val sentences = autoSpeakThinkingBuffer.append(delta)
                    for (s in sentences) {
                        enqueueVoiceAnswerSentence(replyNodeId(), s, onTtsPlayingNodeChanged)
                    }
                }
            },
            onVisibleTextDelta = { delta: String, _: String ->
                if (autoSpeakThinking && !voiceMode) {
                    val thinkTail = autoSpeakThinkingBuffer.flush()
                    if (thinkTail.isNotBlank()) {
                        enqueueVoiceAnswerSentence(replyNodeId(), thinkTail, onTtsPlayingNodeChanged)
                    }
                }
                val followedSentences = liveReplySpeak.onDelta(replyNodeId(), delta)
                if (followedSentences != null) {
                    for (s in followedSentences) enqueueVoiceAnswerSentence(replyNodeId(), s, onTtsPlayingNodeChanged)
                    return@streamInference
                }
                val streamNow: Boolean =
                    voiceAnswerStream || (activeStreamingMode == StreamingTtsMode.OVERLAP && voiceCoordinator.showVoiceOverlay) || (autoSpeakAnswer && !voiceMode)
                if (!streamNow) return@streamInference
                val sentences: List<String> = streamingSentenceBuffer.append(delta)
                for (raw in sentences) {
                    val toSpeak: List<String> = if (voiceMode) voiceAnswerGate.accept(raw) else listOf(raw)
                    for (s in toSpeak) enqueueVoiceAnswerSentence(replyNodeId(), s, onTtsPlayingNodeChanged)
                }
            },
            onThinkingActiveChanged = { active: Boolean ->
                if (!active && autoSpeakThinking && !voiceMode) {
                    val thinkTail = autoSpeakThinkingBuffer.flush()
                    if (thinkTail.isNotBlank()) {
                        enqueueVoiceAnswerSentence(replyNodeId(), thinkTail, onTtsPlayingNodeChanged)
                    }
                }
                if (!voiceCoordinator.showVoiceOverlay) return@streamInference
                if (active) {
                    voiceCoordinator.updateWorkingHint("Thinking… (answer next)")
                } else {
                    voiceCoordinator.updateWorkingHint("Almost ready…")
                }
            },
            onInferenceCompleted = { completedAiNode, fullText: String ->
                onSessionSave()
                val collapsedAnswer = if (completedAiNode.thinkingText.isNullOrBlank()) {
                    fullText
                } else {
                    hideRepeatedDisclosureHeading(fullText, "Thinking Process")
                }
                val followed = liveReplySpeak.isArmed(completedAiNode.id)
                if (followed) closeLiveReplySpeak(completedAiNode.id)
                var enqueuedThinkTail = false
                if (!followed && autoSpeakThinking && !voiceMode) {
                    val thinkTail = autoSpeakThinkingBuffer.flush()
                    if (thinkTail.isNotBlank()) {
                        enqueueVoiceAnswerSentence(completedAiNode.id, thinkTail, onTtsPlayingNodeChanged)
                        enqueuedThinkTail = true
                    }
                }
                if (!followed && (voiceCoordinator.showVoiceOverlay || autoSpeakAnswer) && fullText.isNotBlank()) {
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
                        voiceCoordinator.endStreamingSpeak(collapsedAnswer)
                    } else {
                        voiceCoordinator.voiceState = LiveVoiceState.SPEAKING
                        onTtsPlayingNodeChanged(completedAiNode.id)
                        voiceCoordinator.speak(fullText, null) {
                            onTtsPlayingNodeChanged(null)
                            voiceCoordinator.onAnswerSpeakFinished()
                        }
                    }
                } else if (enqueuedThinkTail && voiceCoordinator.isStreamingSpeak) {
                    voiceCoordinator.endStreamingSpeak(collapsedAnswer)
                } else if (voiceCoordinator.isStreamingSpeak) {
                    voiceCoordinator.endStreamingSpeak(collapsedAnswer)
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
                closeLiveReplySpeak(replyNodeId())
                autoSpeakThinkingBuffer.reset()
                streamingSentenceBuffer.reset()
                if (voiceCoordinator.showVoiceOverlay) voiceCoordinator.onBindXInferenceFailed(message)
                onModelsRefresh?.invoke()
            },
            onGenerationStateChanged = onGenerationStateChanged,
            selectedImageGenModelId = selectedImageGenModelIdProvider(),
            visionLinked = visionLinkedProvider(),
            selectedVisionModelId = selectedVisionModelIdProvider(),
            requestedModality = requestedModality,
            onActiveInferenceModality = onActiveInferenceModality,
            onHubParkingStatus = onHubParkingStatus,
            onContextTokens = onContextTokens,
            onAudioChunk = { pcm, sampleRate ->
                onTtsPlayingNodeChanged(replyNodeId())
                voiceCoordinator.pushLivePcm(sampleRate, pcm)
            },
            onCompleteStats = onCompleteStats,
            autoNameProvisionalTitle = autoNameProvisionalTitle,
            onSessionTitleUpdated = {
                onSessionSave()
                onDisplayRefresh()
            },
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

    /**
     * STT-03.14.1: long Gemma dictation WAV (>30s) becomes sequential mono 16 kHz clips.
     * Float32 PCM is written beside each clip for tensor ingestion; same session keeps KV.
     */
    private fun expandDictationClips(
        attachments: List<AttachmentItem>,
        gemmaAudioCapable: Boolean,
    ): List<AttachmentItem> {
        if (!gemmaAudioCapable) return attachments
        val out = mutableListOf<AttachmentItem>()
        for (att in attachments) {
            val isDictationAudio =
                att.mimeType.startsWith("audio/") &&
                    (att.sourceKind == "dictation" || att.name.contains("dictation", ignoreCase = true))
            if (!isDictationAudio) {
                out.add(att)
                continue
            }
            val pathStr = att.uriString?.removePrefix("file://")
            if (pathStr.isNullOrBlank()) {
                out.add(att)
                continue
            }
            val file = File(pathStr)
            if (!file.exists()) {
                out.add(att)
                continue
            }
            val bytes = try {
                file.readBytes()
            } catch (_: Exception) {
                out.add(att)
                continue
            }
            if (!GemmaAudioChunker.needsChunking(bytes)) {
                out.add(att)
                continue
            }
            val clips = GemmaAudioChunker.splitWavToClips(bytes)
            Log.i(
                "ChatViewModel",
                "TEST_GEMMA_AUDIO_CHUNKS: count=${clips.size} tokensPerClip=${GemmaAudioChunker.TOKENS_PER_CLIP}",
            )
            val dir = File(context.filesDir, "dictation/clips").apply { mkdirs() }
            for (clip in clips) {
                val base = "clip_${clip.index + 1}_of_${clip.total}"
                val f32 = File(dir, "$base.f32")
                val bb = java.nio.ByteBuffer.allocate(clip.float32Pcm.size * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                for (sample in clip.float32Pcm) {
                    bb.putFloat(sample)
                }
                f32.writeBytes(bb.array())
                val wav = File(dir, "$base.wav")
                writePcm16Wav(wav, clip.float32Pcm)
                out.add(
                    AttachmentItem(
                        name = "$base.wav",
                        mimeType = "audio/wav",
                        uriString = wav.toURI().toString(),
                        sizeBytes = wav.length(),
                        sourceKind = "dictation-clip",
                        sourceLabel = "Dictation clip ${clip.index + 1}/${clip.total}" +
                            if (clip.isLast) " (final)" else " (keep listening)",
                    ),
                )
            }
        }
        return out
    }

    private fun writePcm16Wav(file: File, floats: FloatArray) {
        val dataSize = floats.size * 2
        val buf = java.nio.ByteBuffer.allocate(44 + dataSize).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray())
        buf.putInt(36 + dataSize)
        buf.put("WAVE".toByteArray())
        buf.put("fmt ".toByteArray())
        buf.putInt(16)
        buf.putShort(1)
        buf.putShort(1)
        buf.putInt(GemmaAudioChunker.SAMPLE_RATE)
        buf.putInt(GemmaAudioChunker.SAMPLE_RATE * 2)
        buf.putShort(2)
        buf.putShort(16)
        buf.put("data".toByteArray())
        buf.putInt(dataSize)
        for (f in floats) {
            val s = (f.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
            buf.putShort(s)
        }
        file.writeBytes(buf.array())
    }

    fun cancel() {
        liveReplySpeak.nodeId?.let { closeLiveReplySpeak(it) }
        autoSpeakThinkingBuffer.reset()
        streamingSentenceBuffer.reset()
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
