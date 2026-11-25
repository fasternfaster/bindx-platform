package org.bindx.chat.viewmodel

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.bindx.client.BindXClient
import org.bindx.client.InferenceEvent
import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.core.Modality

/**
 * Runs [ModelPreload.plan] once the Hub is up. A later plan replaces one that is still running.
 * A chat turn does not cancel a text load already in flight (that load is the reply's load).
 * It does cancel a speech-in or speech-out preload so the reply is not stuck behind it.
 */
internal class ModelPreloadRunner(
    private val scope: () -> CoroutineScope,
    private val client: () -> BindXClient?,
    private val busy: () -> Boolean,
    private val onStatus: (Int, String) -> Unit,
) {
    private var job: Job? = null
    private var completedKey: String? = null
    private var activeKey: String? = null
    private var currentModality: String? = null

    fun start(steps: List<PreloadStep>, voicePrompt: String?, autoSpeak: String, force: Boolean) {
        val key = ModelPreload.key(steps, autoSpeak)
        if (steps.isEmpty()) return
        // A chat turn is using the worker. Starting another text preload cancels
        // the previous one, and that cancel used to kill the worker mid-reply.
        if (busy()) return
        if (key == activeKey && job?.isActive == true) return
        if (!force && key == completedKey) return
        job?.cancel()
        activeKey = key
        currentModality = null
        job = scope().launch {
            var allOk = true
            try {
                val hub = client() ?: return@launch
                for (step in steps) {
                    ensureActive()
                    if (busy() && step.modality != Modality.TEXT_LLM) return@launch
                    currentModality = step.modality
                    Log.i(TAG, "TEST_SPOKE_PRELOAD start modality=${step.modality} model=${step.modelId}")
                    val ok = runStep(hub, step, voicePrompt)
                    currentModality = null
                    if (!ok) {
                        allOk = false
                        Log.w(TAG, "TEST_SPOKE_PRELOAD failed modality=${step.modality} model=${step.modelId}")
                        clearPhase(step.modality, step.modelId)
                    }
                }
                if (allOk && activeKey == key) completedKey = key
                if (activeKey == key) activeKey = null
                Log.i(TAG, "TEST_SPOKE_PRELOAD done ok=$allOk")
            } finally {
                val modality = currentModality
                if (modality != null && !isActive) {
                    clearPhase(modality, "")
                    currentModality = null
                    if (activeKey == key) activeKey = null
                }
            }
        }
    }

    /** True when this plan is already loaded, or is the load that is running now. */
    fun covers(key: String): Boolean = key == completedKey || (key == activeKey && job?.isActive == true)

    /**
     * Stop the running plan and do not start another. Closing the client call cancels that
     * one Hub request. It does not by itself unload a worker the request already started.
     */
    fun cancel() {
        if (job?.isActive == true) {
            Log.i(TAG, "TEST_SPOKE_PRELOAD cancel")
            job?.cancel()
        }
        activeKey = null
        currentModality = null
    }

    /** Drop a speech preload so a chat turn can use the worker. A text load is left running. */
    fun yieldToChat() {
        val modality = currentModality
        if (modality != null && modality != Modality.TEXT_LLM) {
            Log.i(TAG, "TEST_SPOKE_PRELOAD yield modality=$modality")
            job?.cancel()
            clearPhase(modality, "")
            currentModality = null
            activeKey = null
        }
    }

    private fun clearPhase(modality: String, modelId: String) {
        onStatus(InferenceStatus.IDLE, InferenceStatusDetail.encode(modality, modelId, "", ""))
    }

    private suspend fun runStep(hub: BindXClient, step: PreloadStep, voicePrompt: String?): Boolean {
        val voice = if (step.modality == Modality.TTS) voicePrompt else null
        return try {
            hub.load(step.modelId, step.modality, voice).collect { event ->
                when (event) {
                    is InferenceEvent.StatusUpdate -> onStatus(event.statusCode, event.detailMessage)
                    is InferenceEvent.Error -> Log.w(TAG, "TEST_SPOKE_PRELOAD error ${event.code} ${event.message}")
                    else -> Unit
                }
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "TEST_SPOKE_PRELOAD error ${e.message}")
            false
        }
    }

    private companion object {
        const val TAG = "SpokePreload"
    }
}
