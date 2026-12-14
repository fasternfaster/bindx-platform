package org.bindx.runtime.engine.worker

import android.util.Log
import org.bindx.core.InferenceRequest
import org.bindx.runtime.engine.AcceleratorTier
import org.bindx.runtime.engine.AudioClip
import org.bindx.runtime.engine.CompositeInferenceEngine
import org.bindx.runtime.engine.EnginePrompt
import org.bindx.runtime.engine.HardwareDelegateFault
import org.bindx.runtime.engine.InferenceException
import org.bindx.runtime.engine.LiteRtLlmEngine
import org.bindx.runtime.engine.LlamaEngine
import org.bindx.runtime.engine.SessionCache
import org.bindx.runtime.engine.SessionSlotMemory
import org.bindx.runtime.engine.SlotDecision
import org.bindx.runtime.engine.TensorFoldEngine
import org.bindx.runtime.engine.TokenListener
import org.bindx.runtime.engine.VisionImage

// Session-slot routing for one text, vision, speech-in or transcription turn (split from WorkerTextTurn, Sprint 26).

internal class MediaCacheMissException : Exception()

/**
 * Keep one text/vision slot warm. A warm hit sends only the new user suffix (and any newly attached images).
 * A silent turn restores the KV it evaluated against and is not committed.
 */
internal fun WorkerTextTurn.generateSession(
    request: InferenceRequest,
    liteRt: LiteRtLlmEngine?,
    llama: LlamaEngine?,
    engine: CompositeInferenceEngine,
    prompt: String,
    system: String?,
    spec: WorkerLoadSpec,
    images: List<VisionImage>,
    mediaKey: String,
    listener: TokenListener,
    audio: List<AudioClip> = emptyList(),
    chatMessagesJson: String? = null,
    toolsJson: String? = null,
    loopGuard: org.bindx.runtime.common.LoopGuard? = null,
): Boolean {
    val sessionId = request.sessionId.orEmpty()
    val tensorFold = engine.activeEngine as? TensorFoldEngine
    if (tensorFold != null) {
        val messagesJson = buildTensorFoldMessagesJson(prompt, system, chatMessagesJson)
        val tfMaxTokens = (if (spec.maxTokens > 0) spec.maxTokens else 1024).coerceIn(64, 1024)
        val tuning = org.bindx.runtime.engine.TensorFoldTuning(
            maxTokens = tfMaxTokens,
            fastMode = spec.tfFastMode,
            expBits = spec.tfExpBits,
            cacheMib = spec.moeCacheMib,
            mtpEnabled = spec.tfMtpEnabled,
            prefillChunk = spec.tfPrefillChunk,
            ioThreads = spec.tfIoThreads,
            ioMode = spec.tfIoMode,
            ioChunks = spec.tfIoChunks,
            q2Pack = spec.tfQ2Pack,
            maxCtx = spec.nCtx.coerceIn(256, 4096),
        )
        try {
            val hasToolHistory = messagesJson.contains("\"tool\"") || messagesJson.contains("\"tool_calls\"")
            if (spec.maxThoughtTokens != 0 || !toolsJson.isNullOrBlank() || hasToolHistory) {
                val rawPrompt = buildTensorFoldThinkingPrompt(messagesJson, spec.maxThoughtTokens, toolsJson)
                if (spec.maxThoughtTokens != 0) {
                    var openedThink = false
                    val thinkingListener = TokenListener { token ->
                        if (!openedThink && token.isNotEmpty()) {
                            openedThink = true
                            if (!listener.onToken("<think>")) return@TokenListener false
                        }
                        listener.onToken(token)
                    }
                    tensorFold.generateRaw(rawPrompt, thinkingListener, tuning)
                    val hit = loopGuard?.detection
                    if (hit != null && hit.inThinking) {
                        loopGuard.recoveredFromThinking = true
                        val cleanThought = loopGuard.cleanThoughtPrefix()
                        val notice = "\n\n[Loop detected — stopping repetitive thought and answering now.]\n"
                        listener.onToken("$notice</think>\n")
                        val answerGuard = org.bindx.runtime.common.LoopGuard(loopGuard.mode)
                        val recoveryListener = TokenListener { token ->
                            val answerHit = answerGuard.onToken(token)
                            if (answerHit != null) {
                                Log.w(tag, "LOOP_GUARD_RECOVERY_STOP kind=${answerHit.kind} detail=${answerHit.detail}")
                                return@TokenListener false
                            }
                            listener.onToken(token)
                        }
                        val recoveryPrompt = "$rawPrompt$cleanThought$notice</think>\n"
                        tensorFold.generateRaw(
                            recoveryPrompt,
                            recoveryListener,
                            tuning.copy(maxTokens = minOf(tuning.maxTokens, 256)),
                            continuation = true,
                        )
                    }
                } else {
                    tensorFold.generateRaw(rawPrompt, listener, tuning)
                }
            } else {
                tensorFold.generateMessages(messagesJson, listener, tuning)
            }
            return true
        } catch (e: InferenceException) {
            if (e.message?.contains("rc=-2") == true) {
                throw HardwareDelegateFault(AcceleratorTier.GPU, e.message ?: "TensorFold Vulkan initialization failed", e)
            }
            Log.e(tag, "TensorFold generation failed: ${e.message}", e)
            return false
        }
    }
    val oneShot = SessionCache.isOneShot(sessionId)
    val permissible = permissibleBytes()
    val allowParkLite = SessionCache.keepParkedCopy(SessionCache.litertSlotBytes(spec.nCtx), permissible)
    if (SpeechInTurn.isTranscription(request.silent, audio.size)) {
        return generateTranscription(liteRt, llama, prompt, spec, audio, listener)
    }
    if (audio.isNotEmpty()) {
        return generateSpeechIn(sessionId, oneShot, liteRt, llama, prompt, system, spec, images, audio, listener, permissible)
    }
    val structured = !chatMessagesJson.isNullOrBlank()
    if (request.silent && llama != null) {
        return generateSilentLlama(llama, engine, sessionId, oneShot, prompt, system, spec, listener, permissible)
    }
    if (request.silent && liteRt != null) {
        return liteRt.streamText(prompt, system, listener, silent = true, maxTokens = spec.maxTokens)
    }
    if (oneShot) {
        parkLeaving(sessionId, llama, liteRt, permissible, allowParkLite)
        llama?.clearKv()
        slots.clearActiveTurns()
    } else if (llama != null || liteRt != null) {
        activateSlot(sessionId, llama, liteRt, permissible, allowParkLite)
    }
    if (request.expectWarmMedia) {
        if (oneShot || structured || slots.activeMediaKey().isEmpty()) {
            Log.i(tag, "TEST_VIS_04_MEDIA_CACHE_MISS reason=no_active_media")
            throw MediaCacheMissException()
        }
        if (liteRt != null && !liteRt.hasWarmConversation(sessionId)) {
            Log.i(tag, "TEST_VIS_04_MEDIA_CACHE_MISS reason=litert_cold")
            throw MediaCacheMissException()
        }
        val warmUser = warmUserText(
            prompt,
            llama,
            clearTurnsOnMiss = false,
            mediaKey = mediaKey,
            allowMediaReuse = true,
        )
        if (warmUser == null) {
            Log.i(tag, "TEST_VIS_04_MEDIA_CACHE_MISS reason=slot_miss")
            throw MediaCacheMissException()
        }
        return generateChecked(
            liteRt, llama, engine, prompt, system, spec, listener, warmUser,
            sessionKey = sessionId,
            allowPark = allowParkLite,
            keepTurns = false,
            images = images,
            appendWarmImages = images.isNotEmpty(),
            chatMessagesJson = null,
            toolsJson = null,
        )
    }
    // Tool turns re-prefill. The KV is a Jinja render, so it must not be committed as a warm suffix.
    if (structured) {
        llama?.clearKv()
        slots.clearActiveTurns()
    }
    val allowReuse = images.isEmpty() && slots.activeMediaKey().isNotEmpty()
    val warmUser = if (oneShot || structured) {
        null
    } else {
        warmUserText(prompt, llama, clearTurnsOnMiss = true, mediaKey = mediaKey, allowMediaReuse = allowReuse)
    }
    if (images.isNotEmpty() && warmUser == null) {
        llama?.clearKv()
        slots.clearActiveTurns()
    }
    return generateChecked(
        liteRt, llama, engine, prompt, system, spec, listener, warmUser,
        sessionKey = if (oneShot) null else sessionId,
        allowPark = allowParkLite && !structured,
        keepTurns = false,
        images = images,
        appendWarmImages = false,
        chatMessagesJson = if (structured) chatMessagesJson else null,
        toolsJson = if (structured) toolsJson else null,
    )
}

/**
 * A speech-in turn reads the whole prompt, then every image, then every clip. It reuses no warm KV and
 * is not committed, so the session's next turn reads its full history again.
 */
internal fun WorkerTextTurn.generateSpeechIn(
    sessionId: String,
    oneShot: Boolean,
    liteRt: LiteRtLlmEngine?,
    llama: LlamaEngine?,
    prompt: String,
    system: String?,
    spec: WorkerLoadSpec,
    images: List<VisionImage>,
    audio: List<AudioClip>,
    listener: TokenListener,
    permissible: Long,
): Boolean {
    lastTurnWarm = false
    if (llama == null) {
        val lite = liteRt ?: throw IllegalStateException("No engine can hear the ${SpeechInTurn.clipNoun(audio.size)}.")
        slots.dropActive()
        return lite.streamWithMedia(prompt, images, audio, listener, system, maxTokens = spec.maxTokens)
    }
    if (oneShot) {
        parkLeaving(sessionId, llama, null, permissible, false)
    } else {
        activateSlot(sessionId, llama, null, permissible, false)
    }
    llama.clearKv()
    slots.clearActiveTurns()
    return llama.generate(
        prompt = EnginePrompt.join(prompt, system),
        maxTokens = spec.maxTokens,
        temperature = spec.temperature,
        topK = spec.topK,
        topP = spec.topP,
        images = images,
        applyChatTemplate = spec.applyChatTemplate,
        maxThoughtTokens = spec.maxThoughtTokens,
        warmSuffix = false,
        listener = listener,
        audio = audio,
    )
}

/**
 * STT transcription (Sprint 22 Task 15) on the loaded weights, with thinking off, in a throwaway session.
 * The chat's slot id, turns, media key and parked copies are not touched and nothing is committed, so the
 * chat's next turn is still a warm hit.
 * llama: the context has one sequence (n_seq_max=1), so this is the Sprint 18 in-RAM save/restore: save the
 * whole context state (llama_state_get_data) in RAM, clear the KV, read the clips, transcribe, put the saved
 * state back. Nothing is written to flash. A failed save fails the call before the chat KV is touched; a
 * failed restore clears the KV and the slot's turns, so the next chat turn reads its whole history.
 * LiteRT: a second conversation next to the chat's, closed after the call.
 */
internal fun WorkerTextTurn.generateTranscription(
    liteRt: LiteRtLlmEngine?,
    llama: LlamaEngine?,
    prompt: String,
    spec: WorkerLoadSpec,
    audio: List<AudioClip>,
    listener: TokenListener,
): Boolean {
    lastTurnWarm = false
    Log.i(
        tag,
        "TEST_STT_THROWAWAY_WORKER engine=${if (llama != null) "llama" else "litert"} clips=${audio.size} " +
            "ms=${audio.sumOf { it.durationMs }} thinking=off chatSlot=${slots.activeId != null} " +
            "chatTurns=${slots.activeTurns.size}",
    )
    if (llama == null) {
        val lite = liteRt ?: throw IllegalStateException("No engine can hear the ${SpeechInTurn.clipNoun(audio.size)}.")
        return lite.transcribe(prompt, audio, listener, system = SpeechInTurn.VERBATIM_SYSTEM_PROMPT)
    }
    val kv = object : SpeechInTurn.ThrowawayKv {
        override fun save(): ByteArray? = llama.captureState()?.also {
            Log.i(tag, "TEST_STT_THROWAWAY_LLAMA savedStateBytes=${it.size}")
        }

        override fun clear() = llama.clearKv()

        override fun restore(saved: ByteArray): Boolean = restoreSilent(llama, saved)
    }
    return SpeechInTurn.throwaway(
        kv,
        slots,
        onRestoreFailed = {
            Log.e(tag, "TEST_STT_THROWAWAY_RESTORE_FAILED: chat KV cleared; the next chat turn reads its whole history")
        },
    ) {
        val asrPrompt = SpeechInTurn.transcriptionPrompt(prompt, llama.asrPreset(SpeechInTurn.ASR_LANGUAGE))
        Log.i(tag, "TEST_STT_PROMPT preset=${asrPrompt != prompt} prompt='${asrPrompt.replace("\n", "\\n")}'")
        llama.generate(
            prompt = asrPrompt,
            maxTokens = spec.maxTokens,
            temperature = spec.temperature,
            topK = spec.topK,
            topP = spec.topP,
            applyChatTemplate = spec.applyChatTemplate,
            maxThoughtTokens = 0,
            warmSuffix = false,
            listener = listener,
            audio = audio,
        )
    }
}

internal fun WorkerTextTurn.generateSilentLlama(
    llama: LlamaEngine,
    engine: CompositeInferenceEngine,
    sessionId: String,
    oneShot: Boolean,
    prompt: String,
    system: String?,
    spec: WorkerLoadSpec,
    listener: TokenListener,
    permissible: Long,
): Boolean {
    if (oneShot) {
        val snap = llama.captureState()
        if (snap == null) {
            Log.w(tag, "TEST_RT_04_6_SILENT_UNSNAPSHOTED")
            return false
        }
        return try {
            generate(null, llama, engine, prompt, system, spec, emptyList(), listener, null, null, false, false)
        } finally {
            restoreSilent(llama, snap)
        }
    }
    val savedId = slots.activeId
    val savedTurns = slots.activeTurns.toList()
    val leaving = savedId != null && savedId != sessionId
    val resident = if (leaving) llama.captureState() else null
    if (leaving && resident == null) {
        Log.w(tag, "TEST_RT_04_6_SILENT_UNSNAPSHOTED")
        return false
    }
    val park = resident?.takeIf { SessionCache.keepParkedCopy(it.size.toLong(), permissible) }
    val switched = slots.switchTo(sessionId, park, permissible)
    if (switched is SessionSlotMemory.Switch.Restore &&
        switched.state.isNotEmpty() &&
        !llama.restoreState(switched.state)
    ) {
        if (resident != null) llama.restoreState(resident)
        slots.adopt(savedId, savedTurns)
        Log.w(tag, "TEST_RT_04_6_MISS")
        return false
    }
    if (switched is SessionSlotMemory.Switch.Fresh) llama.clearKv()
    val warmUser = warmUserText(prompt, llama, clearTurnsOnMiss = false)
    val snap = llama.captureState()
    if (snap == null) {
        Log.w(tag, "TEST_RT_04_6_SILENT_UNSNAPSHOTED")
        if (resident != null) llama.restoreState(resident)
        slots.adopt(savedId, savedTurns)
        return false
    }
    return try {
        generateChecked(null, llama, engine, prompt, system, spec, listener, warmUser, sessionId, false, keepTurns = true)
    } finally {
        val restored = restoreSilent(llama, snap)
        if (leaving) {
            if (restored) slots.reparkActive(snap, permissible) else slots.dropActive()
            if (resident != null) llama.restoreState(resident)
            slots.adopt(savedId, savedTurns)
        } else if (!restored) {
            slots.clearActiveTurns()
        }
    }
}

internal fun WorkerTextTurn.restoreSilent(llama: LlamaEngine, snap: ByteArray): Boolean {
    if (llama.restoreState(snap)) return true
    Log.w(tag, "TEST_RT_04_6_SILENT_UNSNAPSHOTED")
    llama.clearKv()
    return false
}

internal fun WorkerTextTurn.parkLeaving(
    sessionId: String,
    llama: LlamaEngine?,
    liteRt: LiteRtLlmEngine?,
    permissible: Long,
    allowParkLite: Boolean,
) {
    val leaving = slots.activeId != null && slots.activeId != sessionId
    if (!leaving) {
        if (slots.activeId == null && sessionId.isNotEmpty()) slots.switchTo(sessionId, null, permissible)
        return
    }
    if (llama != null) {
        val size = llama.stateSizeBytes()
        val capture = if (SessionCache.keepParkedCopy(size, permissible)) llama.captureState() else null
        slots.switchTo(sessionId, capture, permissible)
    } else if (liteRt != null) {
        slots.switchTo(sessionId, null, permissible, retainPrevious = allowParkLite)
    }
}

internal fun WorkerTextTurn.activateSlot(
    sessionId: String,
    llama: LlamaEngine?,
    liteRt: LiteRtLlmEngine?,
    permissible: Long,
    allowParkLite: Boolean,
) {
    val leaving = slots.activeId != null && slots.activeId != sessionId
    val stateBytes = if (leaving && llama != null) llama.stateSizeBytes() else 0L
    val capture = if (SessionCache.keepParkedCopy(stateBytes, permissible)) llama?.captureState() else null
    val switched = slots.switchTo(
        sessionId,
        capture,
        permissible,
        retainPrevious = llama == null && liteRt != null && allowParkLite,
    )
    val slotKind = when (switched) {
        is SessionSlotMemory.Switch.Restore -> "restore"
        SessionSlotMemory.Switch.Fresh -> "fresh"
        SessionSlotMemory.Switch.Stay -> "stay"
    }
    Log.i(
        tag,
        "TEST_RT_04_6_SLOT $slotKind stateBytes=$stateBytes captured=${capture?.size ?: 0} permissible=$permissible",
    )
    when (switched) {
        is SessionSlotMemory.Switch.Restore -> {
            if (llama != null && switched.state.isNotEmpty() && !llama.restoreState(switched.state)) {
                Log.w(tag, "TEST_RT_04_6_MISS")
                llama.clearKv()
                slots.clearActiveTurns()
            }
        }

        SessionSlotMemory.Switch.Fresh -> llama?.clearKv()

        SessionSlotMemory.Switch.Stay -> Unit
    }
}

internal fun WorkerTextTurn.warmUserText(
    prompt: String,
    llama: LlamaEngine?,
    clearTurnsOnMiss: Boolean,
    mediaKey: String = "",
    allowMediaReuse: Boolean = false,
): String? {
    val decision = slots.decide(prompt, mediaKey, allowMediaReuse)
    val user = (decision as? SlotDecision.WarmSuffix)?.userText ?: return null
    if (llama != null && !llama.thoughtSpanKnown()) {
        Log.i(tag, "TEST_RT_04_6_MISS")
        if (clearTurnsOnMiss) {
            llama.clearKv()
            slots.clearActiveTurns()
        }
        return null
    }
    return user
}

internal fun WorkerTextTurn.generateChecked(
    liteRt: LiteRtLlmEngine?,
    llama: LlamaEngine?,
    engine: CompositeInferenceEngine,
    prompt: String,
    system: String?,
    spec: WorkerLoadSpec,
    listener: TokenListener,
    warmUser: String?,
    sessionKey: String?,
    allowPark: Boolean,
    keepTurns: Boolean,
    images: List<VisionImage> = emptyList(),
    appendWarmImages: Boolean = false,
    chatMessagesJson: String? = null,
    toolsJson: String? = null,
): Boolean {
    var emitted = 0
    val counting = TokenListener { token ->
        emitted++
        listener.onToken(token)
    }
    // A warm suffix reads only text unless appendWarmImages appends newly attached frames.
    val firstImages = if (warmUser != null && !appendWarmImages) emptyList() else images
    val firstWarm = if (warmUser != null && (firstImages.isEmpty() || appendWarmImages)) warmUser else null
    val ok = generate(
        liteRt, llama, engine, prompt, system, spec, firstImages, counting, firstWarm, sessionKey, false, allowPark,
        chatMessagesJson, toolsJson,
    )
    if (ok || warmUser == null || llama == null || emitted > 0) return ok
    Log.i(tag, "TEST_RT_04_6_MISS")
    llama.clearKv()
    if (!keepTurns) slots.clearActiveTurns()
    return generate(
        liteRt, llama, engine, prompt, system, spec, images, listener, null, sessionKey, false, allowPark,
        chatMessagesJson, toolsJson,
    )
}

internal fun WorkerTextTurn.generate(
    liteRt: LiteRtLlmEngine?,
    llama: LlamaEngine?,
    engine: CompositeInferenceEngine,
    prompt: String,
    system: String?,
    spec: WorkerLoadSpec,
    images: List<VisionImage>,
    listener: TokenListener,
    warmUser: String?,
    sessionKey: String?,
    silent: Boolean,
    allowPark: Boolean,
    chatMessagesJson: String? = null,
    toolsJson: String? = null,
): Boolean = if (liteRt != null && !chatMessagesJson.isNullOrBlank()) {
    liteRt.streamStructured(chatMessagesJson, toolsJson, system, listener, maxTokens = spec.maxTokens, images = images)
} else if (liteRt != null && images.isNotEmpty()) {
    liteRt.streamWithImages(
        prompt,
        images,
        listener,
        system,
        sessionKey = sessionKey,
        warmUserText = warmUser,
        allowPark = allowPark,
        maxTokens = spec.maxTokens,
    )
} else if (liteRt != null) {
    liteRt.streamText(
        prompt,
        system,
        listener,
        sessionKey = sessionKey,
        warmUserText = warmUser,
        silent = silent,
        allowPark = allowPark,
        maxTokens = spec.maxTokens,
    )
} else if (llama != null) {
    val warm = warmUser != null
    lastTurnWarm = warm
    llama.generate(
        prompt = if (warm) warmUser!! else EnginePrompt.join(prompt, system),
        maxTokens = spec.maxTokens,
        temperature = spec.temperature,
        topK = spec.topK,
        topP = spec.topP,
        images = images,
        applyChatTemplate = if (warm) false else spec.applyChatTemplate,
        maxThoughtTokens = spec.maxThoughtTokens,
        thoughtContextReserve = spec.thoughtContextReserve,
        warmSuffix = warm,
        listener = listener,
        mixedAudio = spec.mixedAudio,
        mixedVoice = spec.mixedVoice,
        chatMessagesJson = chatMessagesJson,
        toolsJson = toolsJson,
    )
} else {
    val joined = EnginePrompt.join(prompt, system)
    var any = false
    engine.streamInference(joined) { token ->
        any = true
        listener.onToken(token)
    }
    any
}

/**
 * OpenAI messages for one turn.
 * [unsupported] is a messages body that rode in the prompt pipe for a model that cannot call tools:
 * there is no flattened prompt to fall back to. A LiteRT turn keeps the messages and runs them
 * through the conversation tool API.
 */
internal data class StructuredTurn(
    val messagesJson: String?,
    val toolsJson: String?,
    val unsupported: Boolean,
)

internal fun structuredTurn(
    request: InferenceRequest,
    prompt: String,
    llama: LlamaEngine?,
    liteRt: Boolean = false,
    tensorFold: Boolean = false,
): StructuredTurn {
    val sentinel = request.chatMessagesJson == InferenceRequest.CHAT_MESSAGES_IN_PROMPT
    val messages = when {
        sentinel -> prompt.takeIf { it.isNotBlank() }
        else -> request.chatMessagesJson?.takeIf { it.isNotBlank() }
    }
    val tools = request.toolsJson?.takeIf { it.isNotBlank() }
    if (messages == null) return StructuredTurn(null, null, false)
    if (liteRt || tensorFold) return StructuredTurn(messages, tools, false)
    val caps = llama?.templateSupportsTools() ?: -1
    if (llama == null || caps == 0) {
        return StructuredTurn(null, null, unsupported = sentinel)
    }
    return StructuredTurn(messages, tools, false)
}
