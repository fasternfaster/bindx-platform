package org.bindx.runtime.ui.statuschrome

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Best-effort Hub-side status chrome bus (ENG-02.8 / IPC-01.2 preview).
 *
 * Full AIDL [onStatusUpdate] (IPC-01.2 / ENG-02.5) is still Future — this bus
 * emits from engine residency + inference lifecycle hooks as a precursor for
 * Spoke AIDL onStatusUpdate (IPC-01.2). Hub Runtime UI no longer shows this chrome. Gaps (shader/warm sub-phases,
 * precise swap pairs across processes) are tracked in TODO.
 */
object HubModelChromeBus {
    private val _slots = MutableStateFlow<List<ResidentModalitySlot>>(emptyList())
    val slots: StateFlow<List<ResidentModalitySlot>> = _slots.asStateFlow()

    private val _primaryModelName = MutableStateFlow<String?>(null)
    val primaryModelName: StateFlow<String?> = _primaryModelName.asStateFlow()

    /** Snapshot replace (engine residency poll / future Spoke AIDL bridge). */
    fun publishResidents(
        residents: List<ResidentModalitySlot>,
        primaryName: String? = null,
    ) {
        val capped =
            residents
                .distinctBy { it.modality }
                .sortedBy { it.modality.ordinal }
                .take(ParkingModality.MAX_RESIDENT)
        _slots.value = capped
        if (primaryName != null) {
            _primaryModelName.value = primaryName
        } else if (capped.isEmpty()) {
            _primaryModelName.value = null
        } else if (_primaryModelName.value == null) {
            _primaryModelName.value = capped.first().modelName
        }
    }

    fun setPrimaryModelName(name: String?) {
        _primaryModelName.value = name
    }

    fun emitStatus(
        modality: ParkingModality,
        status: ModelChromeStatus,
        progress: Float = 0f,
        modelId: String? = null,
        modelName: String? = null,
        swapPartner: ParkingModality? = null,
    ) {
        _slots.update { current ->
            val others = current.filterNot { it.modality == modality }
            val prev = current.firstOrNull { it.modality == modality }
            val next =
                ResidentModalitySlot(
                    modality = modality,
                    modelId = modelId ?: prev?.modelId,
                    modelName = modelName ?: prev?.modelName,
                    status = status,
                    swapPartner = swapPartner,
                    progress = progress.coerceIn(0f, 1f),
                )
            (others + next)
                .sortedBy { it.modality.ordinal }
                .take(ParkingModality.MAX_RESIDENT)
        }
        if (!modelName.isNullOrBlank()) {
            _primaryModelName.value = modelName
        }
    }

    fun removeModality(modality: ParkingModality) {
        _slots.update { current -> current.filterNot { it.modality == modality } }
    }

    fun clear() {
        _slots.value = emptyList()
        _primaryModelName.value = null
    }
}