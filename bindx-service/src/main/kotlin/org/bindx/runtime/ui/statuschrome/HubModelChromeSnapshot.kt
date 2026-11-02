package org.bindx.runtime.ui.statuschrome

import org.bindx.runtime.BindXApplication
import org.bindx.runtime.common.ui.statuschrome.ModelChromeStatus

/**
 * Best-effort snapshot of currently resident modalities for the parking strip.
 * Text comes from [org.bindx.runtime.engine.LifecycleManager].
 * STT, TTS, and image come from the daemon residency mirror.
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

    val residency = app.workerResidency
    putResident(residency.stt.get(), ParkingModality.STT, live, slots)
    putResident(residency.tts.get(), ParkingModality.TTS, live, slots)
    putResident(residency.image.get(), ParkingModality.IMAGE, live, slots)

    val list = slots.values.sortedBy { it.modality.ordinal }.take(ParkingModality.MAX_RESIDENT)
    return list to primaryName
}

private fun putResident(
    resident: Boolean,
    modality: ParkingModality,
    live: Map<ParkingModality, ResidentModalitySlot>,
    slots: LinkedHashMap<ParkingModality, ResidentModalitySlot>,
) {
    if (!resident) return
    val existing = live[modality]
    slots.putIfAbsent(
        modality,
        existing ?: ResidentModalitySlot(modality = modality, status = ModelChromeStatus.IDLE),
    )
}
