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
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.service.BindXService
import org.bindx.runtime.ui.statuschrome.HubModelChromeBus
import org.bindx.runtime.ui.statuschrome.ModelChromeStatus
import org.bindx.runtime.ui.statuschrome.ParkingModality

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
    private val unloadNative: () -> Unit,
    idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS,
) {
    companion object {
        private const val TAG = "LifecycleManager"
        const val DEFAULT_IDLE_TIMEOUT_MS = 60_000L
        const val MIN_IDLE_TIMEOUT_MS = 30_000L
        const val MAX_IDLE_TIMEOUT_MS = 120_000L

        fun clampIdleTimeoutMs(raw: Long): Long = raw.coerceIn(MIN_IDLE_TIMEOUT_MS, MAX_IDLE_TIMEOUT_MS)

        /**
         * Pre-flight footprint query (ENG-07.2):
         * CandidateFootprint = ModelWeightBytes + KVBytes
         */
        fun preflightFootprint(model: LocalModelEntity?, nCtx: Int = 0): Long {
            if (model == null) return 0L
            val weightBytes = model.sizeBytes.takeIf { it > 0 } ?: when (model.modality) {
                Modality.TEXT_TO_IMAGE -> ModalityResidencyPolicy.DIFFUSION_FOOTPRINT_BYTES
                Modality.TTS -> 80L * 1024 * 1024
                else -> 1200L * 1024 * 1024
            }
            val ctx = if (nCtx > 0) nCtx else model.contextWindow.coerceAtLeast(0)
            val kvBytes = if (model.modality == Modality.TEXT_LLM || model.modality == Modality.VISION) {
                (ctx.toLong() * 200L * 1024L).coerceIn(0L, 500L * 1024 * 1024)
            } else {
                0L
            }
            return weightBytes + kvBytes
        }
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
    var loadedModelSizeBytes: Long = 0L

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
        ParkingModality.fromHubCode(loadedModelModality)?.let { parking ->
            HubModelChromeBus.emitStatus(
                modality = parking,
                status = ModelChromeStatus.GENERATING,
                progress = 0.5f,
                modelId = loadedModelId,
            )
        }

        // 1. Acquire PARTIAL_WAKE_LOCK to prevent CPU throttling & cgroup freezing (do_freezer_trap)
        try {
            if (wakeLock?.isHeld != true) {
                // Held until idle release. A live turn may run longer than 3 minutes.
                wakeLock?.acquire()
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
            ParkingModality.fromHubCode(loadedModelModality)?.let { parking ->
                HubModelChromeBus.emitStatus(
                    modality = parking,
                    status = ModelChromeStatus.IDLE,
                    progress = 1f,
                    modelId = loadedModelId,
                )
            }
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
                    val parking = ParkingModality.fromHubCode(loadedModelModality)
                    if (parking != null) {
                        HubModelChromeBus.emitStatus(
                            modality = parking,
                            status = ModelChromeStatus.UNLOADING,
                            progress = 0.4f,
                            modelId = loadedModelId,
                        )
                    }
                    unloadNative()
                    isModelLoaded.set(false)
                    loadedModelId = null
                    loadedModelTier = null
                    loadedModelModality = null
                    loadedAccelerationPreference = null
                    loadedModelSizeBytes = 0L
                    if (parking != null) {
                        HubModelChromeBus.removeModality(parking)
                    }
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
        sizeBytes: Long = 0L,
    ) {
        val previousModality = loadedModelModality
        val previousId = loadedModelId
        isModelLoaded.set(true)
        loadedModelId = modelId
        loadedModelModality = modality
        loadedModelTier = tier
        loadedAccelerationPreference = accel
        loadedModelSizeBytes = sizeBytes
        idleJob?.cancel()

        // In-process chrome only. The request path emits AIDL onStatusUpdate (IPC-01.2).
        val parking = ParkingModality.fromHubCode(modality) ?: ParkingModality.TEXT
        val prevParking = ParkingModality.fromHubCode(previousModality)
        if (prevParking != null && previousId != null && previousId != modelId && prevParking != parking) {
            HubModelChromeBus.emitStatus(
                modality = prevParking,
                status = ModelChromeStatus.SWAPPING,
                progress = 0.5f,
                modelId = previousId,
                swapPartner = parking,
            )
            HubModelChromeBus.emitStatus(
                modality = parking,
                status = ModelChromeStatus.SWAPPING,
                progress = 0.5f,
                modelId = modelId,
                swapPartner = prevParking,
            )
        } else {
            HubModelChromeBus.emitStatus(
                modality = parking,
                status = ModelChromeStatus.IDLE,
                progress = 1f,
                modelId = modelId,
                modelName = modelId,
            )
        }
        HubModelChromeBus.setPrimaryModelName(modelId)
    }

    fun unloadNow() {
        idleJob?.cancel()
        idleJob = null
        val parking = ParkingModality.fromHubCode(loadedModelModality)
        if (parking != null) {
            HubModelChromeBus.emitStatus(
                modality = parking,
                status = ModelChromeStatus.UNLOADING,
                progress = 0.2f,
                modelId = loadedModelId,
            )
        }
        unloadNative()
        isModelLoaded.set(false)
        loadedModelId = null
        loadedModelTier = null
        loadedModelModality = null
        loadedAccelerationPreference = null
        loadedModelSizeBytes = 0L
        if (parking != null) {
            HubModelChromeBus.removeModality(parking)
        }
        // An eviction for the next turn's memory is not idle: keep the wake lock and foreground.
        if (activeInferences.get() == 0) onIdleTimeout()
    }
}
