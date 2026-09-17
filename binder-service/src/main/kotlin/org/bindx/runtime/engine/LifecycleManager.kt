package org.bindx.runtime.engine

import android.util.Log
import org.bindx.core.Modality
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Resident-model governor: keep last-used LLM + ONNX warm while jobs are active
 * or until [idleTimeoutMs] after the last job finishes. Refcounts overlapping
 * TEXT_LLM + TTS so a finishing TTS chunk cannot idle-unload a live generate.
 *
 * @param idleTimeoutMs default 60s (clamp 30Ã¢â‚¬â€œ120s). Pref `model_idle_timeout_ms`.
 */
class LifecycleManager(
    private val nativeEngine: NativeLlamaEngine,
    private val onnxEngine: OnnxEngine? = null,
    private val whisperEngine: WhisperEngine? = null,
    idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS
) {
    companion object {
        private const val TAG = "LifecycleManager"
        const val DEFAULT_IDLE_TIMEOUT_MS = 60_000L
        const val MIN_IDLE_TIMEOUT_MS = 30_000L
        const val MAX_IDLE_TIMEOUT_MS = 120_000L

        fun clampIdleTimeoutMs(raw: Long): Long =
            raw.coerceIn(MIN_IDLE_TIMEOUT_MS, MAX_IDLE_TIMEOUT_MS)
    }

    private val idleTimeoutMs = clampIdleTimeoutMs(idleTimeoutMs)
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var idleJob: Job? = null
    private val activeInferences = AtomicInteger(0)
    val isModelLoaded = AtomicBoolean(false)

    var loadedModelId: String? = null
    var loadedModelTier: String? = null
    var loadedModelModality: String? = null

    // Master user kill-switches
    var isTextEnabled: Boolean = true
    var isAudioEnabled: Boolean = true
    var isVisionEnabled: Boolean = true

    fun checkModalityAllowed(modality: String): Boolean {
        return when (modality) {
            Modality.TEXT_LLM -> isTextEnabled
            Modality.STT, Modality.TTS -> isAudioEnabled
            Modality.VISION, Modality.TEXT_TO_IMAGE -> isVisionEnabled
            else -> true
        }
    }

    fun evictModel() {
        unloadNow()
    }

    fun onInferenceStarted() {
        idleJob?.cancel()
        idleJob = null
        val n = activeInferences.incrementAndGet()
        Log.d(TAG, "inference start active=$n (idle cancelled)")
    }

    fun onInferenceFinished() {
        val left = activeInferences.updateAndGet { cur -> maxOf(0, cur - 1) }
        if (left == 0) {
            scheduleIdleUnload()
        } else {
            Log.d(TAG, "inference finish active=$left (idle deferred)")
        }
    }

    private fun scheduleIdleUnload() {
        idleJob?.cancel()
        idleJob = scope.launch {
            Log.i(TAG, "Idle timer ${idleTimeoutMs}ms Ã¢â‚¬â€ keep LLM+ONNX warm until then")
            delay(idleTimeoutMs)
            if (activeInferences.get() == 0) {
                Log.i(TAG, "Idle timeout reached Ã¢â‚¬â€ unloading resident LLM+ONNX")
                nativeEngine.unload()
                onnxEngine?.unloadAll()
                whisperEngine?.unload()
                isModelLoaded.set(false)
                loadedModelId = null
                loadedModelTier = null
                loadedModelModality = null
            }
        }
    }

    fun setModelLoaded(modelId: String, modality: String, tier: String) {
        isModelLoaded.set(true)
        loadedModelId = modelId
        loadedModelModality = modality
        loadedModelTier = tier
        idleJob?.cancel()
    }

    fun unloadNow() {
        idleJob?.cancel()
        idleJob = null
        nativeEngine.unload()
        onnxEngine?.unloadAll()
        whisperEngine?.unload()
        isModelLoaded.set(false)
        loadedModelId = null
        loadedModelTier = null
        loadedModelModality = null
    }
}
