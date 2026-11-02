package org.bindx.runtime.ui.statuschrome

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.bindx.runtime.common.ui.statuschrome.ModelChromeStatus

/**
 * Best-effort Hub-side status chrome bus (SPOKE-07.1 / IPC-01.2 preview).
 *
 * In-process residency bus. Spoke's in-flight phases come from AIDL
 * [onStatusUpdate] (IPC-01.2). This bus does not cross Binder: idle unload
 * and a tuning reload with no request stay here. Hub Runtime UI does not show this chrome.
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
