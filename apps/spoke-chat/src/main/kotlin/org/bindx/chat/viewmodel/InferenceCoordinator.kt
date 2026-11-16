package org.bindx.chat.viewmodel

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import org.bindx.chat.data.ConversationTree
import org.bindx.chat.data.MessageNode
import org.bindx.chat.ui.components.ModelOption
import org.bindx.chat.ui.components.beginBubbleLoad
import org.bindx.chat.ui.statuschrome.HubParkingStatus
import org.bindx.chat.viewmodel.InferenceTurnText.buildFullContextPrompt
import org.bindx.client.BindXClient
import org.bindx.client.BindXException
import org.bindx.client.InferenceEvent
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality

open class InferenceCoordinator(internal val context: Context) {

    var activeJob: Job? = null
        private set

    fun cancelActiveJob() {
        activeJob?.cancel()
        activeJob = null
    }

    /** Open so a unit test can script the stream. Production calls [BindXClient.streamEvents]. */
    internal open fun openStream(client: BindXClient, request: InferenceRequest): Flow<InferenceEvent> = client.streamEvents(request)

    fun streamInference(
        scope: CoroutineScope,
        client: BindXClient,
        conversationTree: ConversationTree,
        aiNodeId: String,
        prompt: String,
        currentModelName: String,
        availableModels: List<ModelOption>,
        customSystemPrompt: String,
        onDisplayRefresh: () -> Unit,
        onVoiceTranscriptUpdated: (String) -> Unit,
        onVisibleTextDelta: ((delta: String, accumulated: String) -> Unit)? = null,
        onThinkingTextDelta: ((delta: String, accumulated: String) -> Unit)? = null,
        /** Fired when <think> opens/closes so voice UI can show working (not dump CoT). */
        onThinkingActiveChanged: ((active: Boolean) -> Unit)? = null,
        onInferenceCompleted: (aiNode: MessageNode, fullText: String) -> Unit,
        onInferenceFailed: ((code: Int, message: String) -> Unit)? = null,
        /** retryIndex is 1..3 with message like "Retrying 1/3...". */
        onInferenceRetrying: ((retryIndex: Int, maxRetries: Int, message: String) -> Unit)? = null,
        onGenerationStateChanged: (Boolean) -> Unit,
        selectedImageGenModelId: String? = null,
        /** When false, the vision slot describes pictures and the text engine answers from that text. */
        visionLinked: Boolean = true,
        selectedVisionModelId: String? = null,
        /** Optional pre-resolved Hub modality from Spoke routing (TEXT_LLM / TEXT_TO_IMAGE / VISION). */
        requestedModality: String? = null,
        /** Notifies UI which modality is actually running this turn (for parking chrome). */
        onActiveInferenceModality: ((String?) -> Unit)? = null,
        /** IPC-01.2 phase for the parking strip. Null falls back to the client derivation. */
        onHubParkingStatus: ((HubParkingStatus?) -> Unit)? = null,
        /** Runtime session occupancy. The gauge draws this number. */
        onContextTokens: ((Int) -> Unit)? = null,
        /** Live interleaved audio chunk from mixed audio inference (Option A). */
        onAudioChunk: ((ByteArray, Int) -> Unit)? = null,
    ) {
        val startTime = System.currentTimeMillis()
        val effectivePrompt = buildFullContextPrompt(conversationTree, aiNodeId, prompt, customSystemPrompt)
        // INSP-04.2: the in-bubble line starts counting as soon as the turn is waiting.
        conversationTree.nodes[aiNodeId]?.beginBubbleLoad(startTime)

        fun setGenerating(active: Boolean) {
            onGenerationStateChanged(active)
            if (!active) {
                onActiveInferenceModality?.invoke(null)
                onHubParkingStatus?.invoke(null)
            }
        }

        cancelActiveJob()
        setGenerating(true)
        onDisplayRefresh()

        activeJob = scope.launch {
            yield()
            val aiNode = conversationTree.nodes[aiNodeId] ?: return@launch
            val turn = routeInferenceTurn(
                aiNode = aiNode,
                conversationTree = conversationTree,
                aiNodeId = aiNodeId,
                client = client,
                prompt = prompt,
                effectivePrompt = effectivePrompt,
                currentModelName = currentModelName,
                availableModels = availableModels,
                customSystemPrompt = customSystemPrompt,
                selectedImageGenModelId = selectedImageGenModelId,
                visionLinked = visionLinked,
                selectedVisionModelId = selectedVisionModelId,
                requestedModality = requestedModality,
                onDisplayRefresh = onDisplayRefresh,
                onInferenceFailed = onInferenceFailed,
                onActiveInferenceModality = onActiveInferenceModality,
                onHubParkingStatus = onHubParkingStatus,
                setGenerating = ::setGenerating,
            ) ?: return@launch
            val stream = InferenceStream(
                turn = turn,
                conversationTree = conversationTree,
                prompt = prompt,
                startTime = startTime,
                context = context,
                setGenerating = ::setGenerating,
                onDisplayRefresh = onDisplayRefresh,
                onVoiceTranscriptUpdated = onVoiceTranscriptUpdated,
                onVisibleTextDelta = onVisibleTextDelta,
                onThinkingActiveChanged = onThinkingActiveChanged,
                onThinkingTextDelta = onThinkingTextDelta,
                onInferenceCompleted = onInferenceCompleted,
                onInferenceFailed = onInferenceFailed,
                onHubParkingStatus = onHubParkingStatus,
                onContextTokens = onContextTokens,
                onAudioChunk = onAudioChunk,
            )
            val maxAttempts = if (stream.effectiveModality == Modality.TEXT_TO_IMAGE) 1 else LlmRetryPolicy.MAX_ATTEMPTS
            try {
                for (attempt in 1..maxAttempts) {
                    if (attempt > 1) {
                        val retryIndex = attempt - 1
                        val msg = LlmRetryPolicy.retryMessage(retryIndex)
                        onInferenceRetrying?.invoke(retryIndex, LlmRetryPolicy.MAX_RETRIES, msg)
                        stream.aiNode.isError = false
                        stream.aiNode.isGenerating = true
                        stream.aiNode.text = msg
                        stream.aiNode.thinkingText = stream.descriptions
                        stream.aiNode.beginBubbleLoad(System.currentTimeMillis())
                        onVoiceTranscriptUpdated(msg)
                        onDisplayRefresh()
                        setGenerating(true)
                        delay(LlmRetryPolicy.delayMsBeforeRetry(retryIndex))
                    }
                    stream.prepareAttempt(conversationTree, aiNodeId)
                    stream.prepareRequest()
                    val idleTimeoutMs = SpokeTurnWatch.idleTimeoutMs(stream.effectiveModality)
                    try {
                        openStream(client, stream.request).timeoutAfterIdle(idleTimeoutMs).collect { event ->
                            if (stream.handle(event)) return@collect
                        }
                    } catch (_: TimeoutCancellationException) {
                        stream.onIdleTimeout(idleTimeoutMs)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: BindXException) {
                        stream.recordBindXException(e)
                    } catch (e: Exception) {
                        stream.recordStreamException(e)
                    }
                    if (stream.gotComplete) {
                        stream.succeeded = true
                        break
                    }
                    if (stream.gotError && LlmRetryPolicy.shouldRetry(attempt, stream.lastErrorCode, stream.effectiveModality)) {
                        continue
                    }
                    break
                }
                stream.applyUnsuccessfulTurn()
            } catch (_: CancellationException) {
                stream.applyCancellation()
            } finally {
                stream.finishTurn(scope)
            }
        }
    }
}
