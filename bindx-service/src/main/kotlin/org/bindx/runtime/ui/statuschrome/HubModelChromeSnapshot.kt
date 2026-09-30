package org.bindx.runtime.ui.statuschrome

import org.bindx.runtime.BindXApplication
import org.bindx.runtime.engine.CompositeInferenceEngine

/**
 * Best-effort snapshot of currently resident modalities for the parking strip.
 * Engine-side residency snapshot for HubModelChromeBus (Spoke consumes client-side signals until IPC-01.2).
 *
 * Gap (TODO IPC-01.2.x): TTS warm OrtSession is owned by InferencePipeline TtsWarmState
 * and is not yet exposed on BindXApplication — STT / LLM / diffusion covered here.
 */
fun snapshotResidentSlots(app: BindXApplication): Pair<List<ResidentModalitySlot>, String?> {
    val slots = linkedMapOf<ParkingModality, ResidentModalitySlot>()
    val live = HubModelChromeBus.slots.value.associateBy { it.modality }
    var primaryName: String? = HubModelChromeBus.primaryModelName.value

    val lm = app.lifecycleManager
    if (lm.isModelLoaded.get() && lm.loadedModelId != null) {
        val mod = ParkingModality.fromHubCode(lm.loadedModelModality) ?: ParkingModality.TEXT
        val existing = live[mod]
        primaryName = existing?.modelName ?: primaryName ?: lm.loadedModelId
        slots[mod] =
            ResidentModalitySlot(
                modality = mod,
                modelId = lm.loadedModelId,
                modelName = existing?.modelName ?: lm.loadedModelId,
                status = existing?.status ?: ModelChromeStatus.IDLE,
                swapPartner = existing?.swapPartner,
                progress = existing?.progress ?: 0f,
            )
    }

    // Keep non-idle transitions from the bus even if engine poll lags.
    live.forEach { (mod, slot) ->
        if (slot.status != ModelChromeStatus.IDLE) {
            slots[mod] = slot
        } else {
            slots.putIfAbsent(mod, slot)
        }
    }

    try {
        if (app.sherpaSttEngine.isResident()) {
            val existing = live[ParkingModality.STT]
            slots.putIfAbsent(
                ParkingModality.STT,
                existing ?: ResidentModalitySlot(modality = ParkingModality.STT, status = ModelChromeStatus.IDLE),
            )
        }
    } catch (_: Exception) {
    }

    try {
        if (app.sdEngine.isResident()) {
            val existing = live[ParkingModality.IMAGE]
            slots.putIfAbsent(
                ParkingModality.IMAGE,
                existing ?: ResidentModalitySlot(modality = ParkingModality.IMAGE, status = ModelChromeStatus.IDLE),
            )
        }
    } catch (_: Exception) {
    }

    try {
        val qnn = (app.nativeEngine as? CompositeInferenceEngine)?.qnnEngine ?: app.qnnEngine
        if (qnn.isReady() && lm.loadedModelModality?.contains("IMAGE", ignoreCase = true) == true) {
            val existing = live[ParkingModality.IMAGE]
            slots.putIfAbsent(
                ParkingModality.IMAGE,
                existing ?: ResidentModalitySlot(modality = ParkingModality.IMAGE, status = ModelChromeStatus.IDLE),
            )
        }
    } catch (_: Exception) {
    }

    val list = slots.values.sortedBy { it.modality.ordinal }.take(ParkingModality.MAX_RESIDENT)
    return list to primaryName
}