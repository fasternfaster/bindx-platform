package org.bindx.runtime.engine

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.bindx.core.Modality
import org.bindx.runtime.common.ui.statuschrome.ModelChromeStatus
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.service.BindXService
import org.bindx.runtime.telemetry.BatteryLifecycleTelemetryLogger
import org.bindx.runtime.ui.statuschrome.HubModelChromeBus
import org.bindx.runtime.ui.statuschrome.ParkingModality

/**
 * Resident-model governor (SPRINT_22 Task 14). Every resident model (text, image, STT, TTS)
 * stays loaded after a turn as long as the global [KeepWarm] setting says, and memory pressure
 * always wins:
 * - while warm and idle, [memorySample] is checked at once and then every
 *   [MemoryPressure.CHECK_INTERVAL_MS];
 * - [onMemoryPressure] (trim, low memory) unloads in [ResidencyEviction.ORDER] until the pressure
 *   is gone, so text goes last; during a turn it waits for the turn to end;
 * - lmkd may still kill the worker; the next turn reloads.
 * The wake lock is held only during turns: a warm model needs RAM, not CPU.
 * While anything is warm, [BindXService] stays a specialUse foreground service; unloading the
 * last resident drops it.
 */
class LifecycleManager(
    private val context: Context,
    /** Worker engines resident besides text: IMAGE, STT, TTS ([WorkerResidencyMirror.residentKinds]). */
    private val workerKinds: () -> Set<String>,
    /** Unloads one [ResidencyEviction] kind in the worker and clears its residency flag. */
    private val unloadKind: (String) -> Unit,
    private val keepWarm: () -> KeepWarm,
    private val memorySample: () -> MemorySample,
) {
    /** One ActivityManager.MemoryInfo reading. */
    data class MemorySample(val lowMemory: Boolean, val availBytes: Long, val thresholdBytes: Long)

    companion object {
        private const val TAG = "LifecycleManager"
    }

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var holdJob: Job? = null
    private var watchJob: Job? = null
    private var screenOffJob: Job? = null
    private val isScreenInteractive = AtomicBoolean(true)
    private val gate = KeepWarmGate()
    val isModelLoaded = AtomicBoolean(false)
    private val telemetryLogger: BatteryLifecycleTelemetryLogger by lazy {
        BatteryLifecycleTelemetryLogger.getInstance(context)
    }
    private var wakeLockAcquireTimeMs: Long = 0L

    private val wakeLock: PowerManager.WakeLock? by lazy {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bindx:inference_lifecycle")
    }

    var loadedModelId: String? = null

    /** Text model whose load has entered the worker and has not reached [setModelLoaded]. */
    @Volatile var inflightTextModelId: String? = null

    var loadedModelTier: String? = null
    var loadedModelModality: String? = null
    var loadedAccelerationPreference: AccelerationPreference? = null
    var loadedModelSizeBytes: Long = 0L

    /** Context window (`n_ctx`) currently resident in the worker for [loadedModelId] (ENG-16.3.5). */
    @Volatile var loadedNCtx: Int = 0

    // Master user kill-switches
    var isTextEnabled: Boolean = true
    var isAudioEnabled: Boolean = true
    var isVisionEnabled: Boolean = true

    fun checkModalityAllowed(modality: String): Boolean = when (modality) {
        Modality.TEXT_LLM -> isTextEnabled
        Modality.STT, Modality.TTS -> isAudioEnabled
        Modality.VISION, Modality.TEXT_TO_IMAGE, Modality.IMAGE_EDIT -> isVisionEnabled
        else -> true
    }

    /** Every resident kind, text included. */
    fun residentKinds(): Set<String> = if (isModelLoaded.get()) workerKinds() + ResidencyEviction.TEXT else workerKinds()

    fun anyResident(): Boolean = residentKinds().isNotEmpty()

    /** Staging evicts the text model for another load (ENG-07.5). */
    fun evictModel() = evictKind(ResidencyEviction.TEXT)

    /**
     * Staging evicts one resident for another load (ENG-07.5). A running turn keeps the
     * foreground; when idle, the foreground drops once nothing is resident.
     */
    fun evictKind(kind: String) {
        unload(kind)
        if (gate.activeTurns() > 0) return
        if (anyResident()) {
            residentsChanged()
        } else {
            cancelKeepWarm()
            dropForeground()
        }
    }

    fun activeTurns(): Int = gate.activeTurns()

    fun onInferenceStart() = onInferenceStarted()

    fun onInferenceStarted() {
        cancelKeepWarm()
        val n = gate.turnStarted()
        Log.d(TAG, "inference start active=$n (keep-warm timer and memory watch stopped)")
        ParkingModality.fromHubCode(loadedModelModality)?.let { parking ->
            HubModelChromeBus.emitStatus(
                modality = parking,
                status = ModelChromeStatus.GENERATING,
                progress = 0.5f,
                modelId = loadedModelId,
            )
        }
        // The CPU must run (and not be frozen) for the turn. Released when the turn ends.
        if (wakeLock?.isHeld != true) {
            wakeLockAcquireTimeMs = System.currentTimeMillis()
            wakeLock?.acquire()
            telemetryLogger.logWakeLockAcquire("bindx:inference_lifecycle", loadedModelId)
        }
        val intent = Intent(context, BindXService::class.java).apply {
            action = BindXService.ACTION_ELEVATE_FOREGROUND
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        } catch (e: Exception) {
            Log.e(TAG, "TEST_KEEP_WARM_FOREGROUND_REFUSED ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    fun onInferenceFinished() {
        val deferred = gate.turnFinished()
        if (gate.activeTurns() > 0) {
            Log.d(TAG, "inference finish active=${gate.activeTurns()} (keep-warm deferred)")
            return
        }
        ParkingModality.fromHubCode(loadedModelModality)?.let { parking ->
            HubModelChromeBus.emitStatus(
                modality = parking,
                status = ModelChromeStatus.IDLE,
                progress = 1f,
                modelId = loadedModelId,
            )
        }
        if (wakeLock?.isHeld == true) {
            val heldDuration = if (wakeLockAcquireTimeMs > 0) System.currentTimeMillis() - wakeLockAcquireTimeMs else 0L
            wakeLockAcquireTimeMs = 0L
            wakeLock?.release()
            telemetryLogger.logWakeLockRelease("bindx:inference_lifecycle", loadedModelId, heldDuration)
        }
        if (deferred != null) {
            Log.i(TAG, "TEST_KEEP_WARM_RELEASE deferred memory pressure ($deferred)")
            scope.launch { if (releaseForPressure(deferred)) startKeepWarm() }
            return
        }
        startKeepWarm()
    }

    /** Trim or low-memory signal. Never frees a model mid-turn. */
    fun onMemoryPressure(reason: String) {
        if (gate.pressure(reason)) {
            Log.i(TAG, "TEST_KEEP_WARM_RELEASE memory pressure ($reason)")
            if (releaseForPressure(reason)) {
                startWatch()
                residentsChanged()
            }
        } else {
            Log.i(TAG, "TEST_KEEP_WARM_PRESSURE_DEFERRED $reason: ${gate.activeTurns()} turn(s) active")
        }
    }

    /**
     * Application.onLowMemory. Android delivers it late: ActivityManager queues a low-memory report
     * when another app is killed and sends it at its next idle check, seconds later. On the
     * 2026-10-27 phone run it arrived 15 s after a cached app died and unloaded the warm model
     * with nothing short. A live [memorySample] decides; the numbers are logged either way.
     */
    fun onLowMemoryCallback() {
        val m = memorySample()
        val numbers = numbers(m)
        val willRelease = MemoryPressure.releases(m.lowMemory, m.availBytes, m.thresholdBytes)
        telemetryLogger.logLowMemory(
            availBytes = m.availBytes,
            thresholdBytes = m.thresholdBytes,
            lowMemory = m.lowMemory,
            ignored = !willRelease,
        )
        if (willRelease) {
            onMemoryPressure("onLowMemory $numbers")
        } else {
            Log.i(TAG, "TEST_KEEP_WARM_LOWMEM_IGNORED $numbers model=$loadedModelId")
        }
    }

    private fun startKeepWarm() {
        cancelKeepWarm()
        val policy = keepWarm()
        val hold = policy.holdMs
        if (hold == 0L) {
            Log.i(TAG, "TEST_KEEP_WARM_OFF unloading after the last turn")
            holdJob = scope.launch { unloadIdle("keep-warm off") }
            return
        }
        val residents = ResidencyEviction.ordered(residentKinds())
        if (residents.isEmpty()) {
            Log.d(TAG, "keep-warm: nothing resident")
            dropForeground()
            return
        }
        Log.i(TAG, "TEST_KEEP_WARM_HOLD ${policy.prefValue} model=$loadedModelId residents=${residents.joinToString(",")}")
        val m = memorySample()
        telemetryLogger.logKeepWarmEnter(
            policy = policy.prefValue,
            modelId = loadedModelId,
            residents = residents,
            availMemBytes = m.availBytes,
            thresholdBytes = m.thresholdBytes,
        )
        if (hold != null) {
            holdJob = scope.launch {
                delay(hold)
                if (gate.activeTurns() == 0) unloadIdle("keep-warm ${policy.label} elapsed")
            }
        }
        if (!isScreenInteractive.get()) {
            screenOffJob?.cancel()
            screenOffJob = scope.launch {
                Log.i(TAG, "Screen off during keep-warm enter: 1-minute idle grace timer started")
                delay(60_000L)
                if (gate.activeTurns() == 0 && !isScreenInteractive.get() && anyResident()) {
                    unloadIdle("screen off 1 min grace elapsed")
                }
            }
        } else {
            startWatch()
        }
    }

    /**
     * Idle memory watch. The first sample is taken at once, so a turn that ended under pressure
     * (an image turn beside a warm text model) releases the image right away, not 15 s later.
     */
    private fun startWatch() {
        watchJob?.cancel()
        if (!isScreenInteractive.get()) {
            Log.d(TAG, "Screen off: memory watch paused to save battery")
            return
        }
        watchJob = scope.launch {
            while (isActive && gate.activeTurns() == 0 && anyResident() && isScreenInteractive.get()) {
                val m = memorySample()
                if (MemoryPressure.releases(m.lowMemory, m.availBytes, m.thresholdBytes)) {
                    onMemoryPressure("low memory: ${numbers(m)}")
                    return@launch
                }
                delay(MemoryPressure.CHECK_INTERVAL_MS)
            }
        }
    }

    private fun numbers(m: MemorySample): String = "avail=${m.availBytes shr 20} MB threshold=${m.thresholdBytes shr 20} MB low=${m.lowMemory}"

    private fun cancelKeepWarm() {
        holdJob?.cancel()
        holdJob = null
        cancelScreenOffGrace()
        watchJob?.cancel()
        watchJob = null
    }

    /**
     * Unloads in [ResidencyEviction.ORDER] until a live sample shows no pressure: image first,
     * text only when the others were not enough. True when something is still resident (the
     * caller keeps holding it); false after the foreground was dropped.
     */
    private fun releaseForPressure(reason: String): Boolean {
        val unloaded = ResidencyEviction.releaseUntil(residentKinds(), ::unload) {
            val m = memorySample()
            !MemoryPressure.releases(m.lowMemory, m.availBytes, m.thresholdBytes)
        }
        val kept = ResidencyEviction.ordered(residentKinds())
        val sample = memorySample()
        telemetryLogger.logKeepWarmExit(
            reason = reason,
            unloadedKinds = unloaded,
            keptKinds = kept,
            availMemBytes = sample.availBytes,
            thresholdBytes = sample.thresholdBytes,
        )
        Log.i(
            TAG,
            "TEST_KEEP_WARM_EVICT order=${unloaded.joinToString(",")} kept=${kept.joinToString(",")} " +
                "reason=$reason after: ${numbers(sample)}",
        )
        if (kept.isNotEmpty()) return true
        cancelKeepWarm()
        dropForeground()
        return false
    }

    /** Keep-warm Off or timer elapsed: everything goes, text last. */
    private fun unloadIdle(reason: String) {
        if (gate.activeTurns() > 0) return
        Log.i(TAG, "TEST_KEEP_WARM_RELEASE $reason")
        cancelKeepWarm()
        unloadAll(reason)
        dropForeground()
    }

    private fun unloadAll(reason: String) {
        val order = ResidencyEviction.ordered(residentKinds())
        val sample = memorySample()
        telemetryLogger.logKeepWarmExit(
            reason = reason,
            unloadedKinds = order,
            keptKinds = emptyList(),
            availMemBytes = sample.availBytes,
            thresholdBytes = sample.thresholdBytes,
        )
        Log.i(TAG, "TEST_KEEP_WARM_EVICT order=${order.joinToString(",")} kept= reason=$reason ${numbers(sample)}")
        order.forEach(::unload)
    }

    private fun unload(kind: String) {
        unloadKind(kind)
        if (kind == ResidencyEviction.TEXT) forgetModel()
    }

    /** Residents changed while warm: [BindXService] re-posts the notification naming them. */
    private fun residentsChanged() {
        context.startService(
            Intent(context, BindXService::class.java).apply {
                action = BindXService.ACTION_RESIDENTS_CHANGED
            },
        )
    }

    private fun forgetModel() {
        val parking = ParkingModality.fromHubCode(loadedModelModality)
        if (parking != null) {
            HubModelChromeBus.emitStatus(
                modality = parking,
                status = ModelChromeStatus.UNLOADING,
                progress = 0.4f,
                modelId = loadedModelId,
            )
        }
        isModelLoaded.set(false)
        loadedModelId = null
        inflightTextModelId = null
        loadedModelTier = null
        loadedModelModality = null
        loadedAccelerationPreference = null
        loadedModelSizeBytes = 0L
        loadedNCtx = 0
        if (parking != null) {
            HubModelChromeBus.removeModality(parking)
        }
    }

    /**
     * The worker process died outside a planned recycle: its models went with it. Forget the resident text
     * model so routing (text priority, LFM3 speech-out) does not refuse requests for a model that is gone.
     * Nothing is unloaded: there is no worker to ask.
     */
    fun onWorkerGone(reason: String) {
        val was = loadedModelId
        if (!isModelLoaded.get() && was == null) return
        Log.w(TAG, "TEST_WORKER_GONE_FORGET model=$was reason=$reason")
        cancelKeepWarm()
        forgetModel()
        dropForeground()
    }

    /** Nothing is warm: release the wake lock and let [BindXService] leave the foreground. */
    private fun dropForeground() {
        if (wakeLock?.isHeld == true) {
            val heldDuration = if (wakeLockAcquireTimeMs > 0) System.currentTimeMillis() - wakeLockAcquireTimeMs else 0L
            wakeLockAcquireTimeMs = 0L
            wakeLock?.release()
            telemetryLogger.logWakeLockRelease("bindx:inference_lifecycle", loadedModelId, heldDuration)
        }
        try {
            context.startService(
                Intent(context, BindXService::class.java).apply {
                    action = BindXService.ACTION_DROP_FOREGROUND
                },
            )
        } catch (e: IllegalStateException) {
            Log.d(TAG, "dropForeground skipped (app in background): ${e.message}")
        }
    }

    fun setModelLoaded(
        modelId: String,
        modality: String,
        tier: String,
        accel: AccelerationPreference = AccelerationPreference.AUTO,
        sizeBytes: Long = 0L,
        nCtx: Int = 0,
    ) {
        val previousModality = loadedModelModality
        val previousId = loadedModelId
        isModelLoaded.set(true)
        loadedModelId = modelId
        loadedModelModality = modality
        loadedModelTier = tier
        loadedAccelerationPreference = accel
        loadedModelSizeBytes = sizeBytes
        loadedNCtx = nCtx
        holdJob?.cancel()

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

    fun onScreenOff() {
        isScreenInteractive.set(false)
        Log.i(TAG, "onScreenOff: pausing memory watch")
        watchJob?.cancel()
        watchJob = null
        if (gate.activeTurns() == 0 && anyResident()) {
            screenOffJob?.cancel()
            screenOffJob = scope.launch {
                Log.i(TAG, "Screen off: 1-minute idle grace timer started")
                delay(60_000L)
                if (gate.activeTurns() == 0 && !isScreenInteractive.get() && anyResident()) {
                    unloadIdle("screen off 1 min grace elapsed")
                }
            }
        }
    }

    fun onScreenOn() {
        isScreenInteractive.set(true)
        Log.i(TAG, "onScreenOn: canceling screen-off timer and resuming watch")
        cancelScreenOffGrace()
        if (gate.activeTurns() == 0 && anyResident()) {
            startWatch()
        }
    }

    private fun cancelScreenOffGrace() {
        screenOffJob?.cancel()
        screenOffJob = null
    }

    /** Unload immediately because all clients unbound/disconnected while idle. */
    fun onAllClientsDisconnected() {
        if (gate.activeTurns() == 0 && anyResident()) {
            Log.i(TAG, "All clients disconnected: unloading idle residents")
            unloadIdle("all clients disconnected")
        }
    }

    /** The notification's Unload action: every resident goes, text last. */
    fun unloadNow() {
        cancelKeepWarm()
        unloadAll("user Unload")
        if (gate.activeTurns() == 0) dropForeground()
    }
}
