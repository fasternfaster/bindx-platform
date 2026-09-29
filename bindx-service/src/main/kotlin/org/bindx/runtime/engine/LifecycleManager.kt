package org.bindx.runtime.engine

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.bindx.core.Modality
import org.bindx.runtime.service.BindXService

/**
 * Resident-model governor: keep last-used LLM + ONNX warm while jobs are active
 * or until [idleTimeoutMs] after the last job finishes. Refcounts overlapping
 * TEXT_LLM + TTS so a finishing TTS chunk cannot idle-unload a live generate.
 *
 * Hardened against Samsung Chimera (CEM) and cgroup freezer kills:
 * - Acquires PARTIAL_WAKE_LOCK immediately on inference start.
 * - Elevates BindXService to ForegroundService with ongoing notification.
 * - On idle timeout, releases wake lock and drops foreground so Android reclaims
 *   the process cleanly only when truly idle.
 *
 * @param idleTimeoutMs default 60s (clamp 30–120s). Pref `model_idle_timeout_ms`.
 */
class LifecycleManager(
    private val context: Context,
    private val nativeEngine: InferenceEngine,
    private val onnxEngine: OnnxEngine? = null,
    private val whisperEngine: WhisperEngine? = null,
    private val sdEngine: StableDiffusionEngine? = null,
    idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS,
) {
    companion object {
        private const val TAG = "LifecycleManager"
        const val DEFAULT_IDLE_TIMEOUT_MS = 60_000L
        const val MIN_IDLE_TIMEOUT_MS = 30_000L
        const val MAX_IDLE_TIMEOUT_MS = 120_000L

        fun clampIdleTimeoutMs(raw: Long): Long = raw.coerceIn(MIN_IDLE_TIMEOUT_MS, MAX_IDLE_TIMEOUT_MS)
    }

    private val idleTimeoutMs = clampIdleTimeoutMs(idleTimeoutMs)
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var idleJob: Job? = null
    private val activeInferences = AtomicInteger(0)
    val isModelLoaded = AtomicBoolean(false)

    private val wakeLock: PowerManager.WakeLock? by lazy {
        try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bindx:inference_lifecycle")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to create WakeLock: ${e.message}")
            null
        }
    }

    var loadedModelId: String? = null
    var loadedModelTier: String? = null
    var loadedModelModality: String? = null
    var loadedAccelerationPreference: AccelerationPreference? = null

    // Master user kill-switches
    var isTextEnabled: Boolean = true
    var isAudioEnabled: Boolean = true
    var isVisionEnabled: Boolean = true

    fun checkModalityAllowed(modality: String): Boolean = when (modality) {
        Modality.TEXT_LLM -> isTextEnabled
        Modality.STT, Modality.TTS -> isAudioEnabled
        Modality.VISION, Modality.TEXT_TO_IMAGE -> isVisionEnabled
        else -> true
    }

    fun evictModel() {
        unloadNow()
    }

    fun onInferenceStart() = onInferenceStarted()

    fun onInferenceStarted() {
        idleJob?.cancel()
        idleJob = null
        val n = activeInferences.incrementAndGet()
        Log.d(TAG, "inference start active=$n (idle cancelled)")

        // 1. Acquire PARTIAL_WAKE_LOCK to prevent CPU throttling & cgroup freezing (do_freezer_trap)
        try {
            if (wakeLock?.isHeld != true) {
                wakeLock?.acquire(180_000L) // 3 minute safety timeout
                Log.d(TAG, "Acquired PARTIAL_WAKE_LOCK for inference lifecycle")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to acquire PARTIAL_WAKE_LOCK: ${e.message}")
        }

        // 2. Explicitly call context.startForegroundService() with ongoing notification
        try {
            val intent =
                Intent(context, BindXService::class.java).apply {
                    action = BindXService.ACTION_ELEVATE_FOREGROUND
                }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try {
                    context.startForegroundService(intent)
                } catch (e: Exception) {
                    Log.w(TAG, "startForegroundService restricted, falling back to startService: ${e.message}")
                    context.startService(intent)
                }
            } else {
                context.startService(intent)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to startService: ${e.message}")
        }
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
        idleJob =
            scope.launch {
                Log.i(TAG, "Idle timer ${idleTimeoutMs}ms — keep LLM+ONNX warm until then")
                delay(idleTimeoutMs)
                if (activeInferences.get() == 0) {
                    Log.i(TAG, "Idle timeout reached — unloading resident LLM+ONNX")
                    nativeEngine.unload()
                    onnxEngine?.unloadAll()
                    whisperEngine?.unload()
                    sdEngine?.unload()
                    isModelLoaded.set(false)
                    loadedModelId = null
                    loadedModelTier = null
                    loadedModelModality = null
                    loadedAccelerationPreference = null

                    onIdleTimeout()
                }
            }
    }

    fun onIdleTimeout() {
        // Release wake lock
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
                Log.d(TAG, "Released PARTIAL_WAKE_LOCK on idle timeout")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to release PARTIAL_WAKE_LOCK: ${e.message}")
        }

        // Drop foreground so Android can reclaim process cleanly when truly idle
        try {
            val intent =
                Intent(context, BindXService::class.java).apply {
                    action = BindXService.ACTION_DROP_FOREGROUND
                }
            context.startService(intent)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to dispatch ACTION_DROP_FOREGROUND: ${e.message}")
        }
    }

    fun setModelLoaded(
        modelId: String,
        modality: String,
        tier: String,
        accel: AccelerationPreference = AccelerationPreference.AUTO,
    ) {
        isModelLoaded.set(true)
        loadedModelId = modelId
        loadedModelModality = modality
        loadedModelTier = tier
        loadedAccelerationPreference = accel
        idleJob?.cancel()
    }

    fun unloadNow() {
        idleJob?.cancel()
        idleJob = null
        nativeEngine.unload()
        onnxEngine?.unloadAll()
        whisperEngine?.unload()
        sdEngine?.unload()
        isModelLoaded.set(false)
        loadedModelId = null
        loadedModelTier = null
        loadedModelModality = null
        loadedAccelerationPreference = null
        onIdleTimeout()
    }
}
