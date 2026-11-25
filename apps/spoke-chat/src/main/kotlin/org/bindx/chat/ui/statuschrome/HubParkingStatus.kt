package org.bindx.chat.ui.statuschrome

import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.runtime.common.ui.statuschrome.ModelChromeStatus

/**
 * In-flight Hub phase for the Spoke parking strip (IPC-01.2).
 * Null means the strip uses the client-side SPOKE-07.1 derivation.
 */
data class HubParkingStatus(
    val code: Int,
    val modality: String,
    val modelId: String,
    val swapFrom: String,
    val swapTo: String,
) {
    val isCrossModalitySwap: Boolean
        get() = code == InferenceStatus.LOADING_WEIGHTS &&
            swapFrom.isNotBlank() &&
            swapTo.isNotBlank() &&
            !swapFrom.equals(swapTo, ignoreCase = true)
}

/**
 * True when the Hub phase code changed (start, each later phase, end). The Hub evicts residents
 * for a turn before its first status, so the read on code 1 already shows a swapped-out model
 * gone; later phases catch evictions during the load (ENG-07.3).
 */
fun residencyRefreshDue(old: HubParkingStatus?, new: HubParkingStatus?): Boolean = old?.code != new?.code

/**
 * Later phases replace earlier ones. Code 0 clears the override.
 * Once generating, a late warming/loading/shader event is ignored, and another
 * code 4 is a no-op. Code 5 ([InferenceStatus.WORKER_ALIVE]) does not change phase.
 * The first token uses [reduceHubParkingOnToken] for the same rank
 * when Lane 2 races ahead of Lane 1 status code 4.
 */
fun reduceHubParkingStatus(
    current: HubParkingStatus?,
    statusCode: Int,
    detail: InferenceStatusDetail?,
): HubParkingStatus? {
    // Code 5 is liveness only. It must not change phase or demote GENERATING.
    if (statusCode == InferenceStatus.WORKER_ALIVE) return current
    if (!InferenceStatus.isKnown(statusCode) || detail == null) return current
    if (statusCode == InferenceStatus.IDLE) return null
    val incoming = HubParkingStatus(
        code = statusCode,
        modality = detail.modality,
        modelId = detail.modelId,
        swapFrom = detail.swapFrom,
        swapTo = detail.swapTo,
    )
    if (current == null) return incoming
    if (current.code == InferenceStatus.GENERATING) return current
    if (statusCode <= current.code) return current
    return incoming
}

/**
 * Lane 2 can deliver the first token/partial before Lane 1 delivers status code 4.
 * Deduction from the live Hub inference stream — not invention from mic, local TTS, or client turn flags.
 */
fun reduceHubParkingOnToken(current: HubParkingStatus?): HubParkingStatus {
    if (current?.code == InferenceStatus.GENERATING) return current
    return HubParkingStatus(
        code = InferenceStatus.GENERATING,
        modality = current?.modality.orEmpty(),
        modelId = current?.modelId.orEmpty(),
        swapFrom = "",
        swapTo = "",
    )
}

private fun sameParkingModality(left: String, right: String): Boolean {
    val a = ParkingModality.fromHubCode(left)
    val b = ParkingModality.fromHubCode(right)
    return if (a != null && b != null) a == b else left.equals(right, ignoreCase = true)
}

/**
 * One phase per modality. Code 0 drops only [InferenceStatusDetail.modality].
 * A second modality's GENERATING is kept beside the first. Rank rules inside one
 * modality match [reduceHubParkingStatus].
 */
fun reduceHubParkingPhases(
    current: List<HubParkingStatus>,
    statusCode: Int,
    detail: InferenceStatusDetail?,
): List<HubParkingStatus> {
    if (statusCode == InferenceStatus.WORKER_ALIVE) return current
    if (!InferenceStatus.isKnown(statusCode) || detail == null) return current
    val rest = current.filterNot { sameParkingModality(it.modality, detail.modality) }
    if (statusCode == InferenceStatus.IDLE) return rest
    val existing = current.firstOrNull { sameParkingModality(it.modality, detail.modality) }
    val next = reduceHubParkingStatus(existing, statusCode, detail) ?: return rest
    return rest + next
}

/**
 * Voice and speech parking (TTS chunks, STT). A missing detail is STT, which is what the
 * speech-in paths send for code 0. TTS must name itself so it does not clear STT or text.
 * While speech is paused, a late TTS GENERATING does not put the spinner back.
 */
fun applyVoiceHubStatus(
    phases: List<HubParkingStatus>,
    statusCode: Int,
    detailMessage: String?,
    ttsPaused: Boolean = false,
): List<HubParkingStatus> {
    val detail = detailMessage?.let { InferenceStatusDetail.decode(it) }
        ?: InferenceStatusDetail(org.bindx.core.Modality.STT, "", "", "")
    val next = reduceHubParkingPhases(phases, statusCode, detail)
    if (!ttsPaused) return next
    return next.filterNot {
        it.code == InferenceStatus.GENERATING && ParkingModality.fromHubCode(it.modality) == ParkingModality.TTS
    }
}

/**
 * The text, vision, or image stream publishes one phase. Null drops that turn's modality
 * and leaves speech phases alone. [turnModality] is the modality this stream last published.
 */
fun applyStreamHubPhase(
    phases: List<HubParkingStatus>,
    turnModality: String?,
    status: HubParkingStatus?,
): Pair<List<HubParkingStatus>, String?> {
    if (status == null) {
        val key = turnModality ?: return phases to null
        return phases.filterNot { sameParkingModality(it.modality, key) } to null
    }
    val modality = status.modality.ifBlank { turnModality?.takeIf { it.isNotBlank() } ?: org.bindx.core.Modality.TEXT_LLM }
    val stored = if (status.modality.isBlank()) status.copy(modality = modality) else status
    var next = phases.filterNot { sameParkingModality(it.modality, modality) }
    if (turnModality != null && !sameParkingModality(turnModality, modality)) {
        next = next.filterNot { sameParkingModality(it.modality, turnModality) }
    }
    return next + stored to modality
}

/**
 * Hub phase wins while [hub] is set. A cross-modality code 1 plays the corridor
 * until [swapProgress] reaches 1, then holds the destination in LOADING_WEIGHTS
 * until a later phase replaces it. A same-modality code 1 keeps one icon:
 * [swapProgress] 0–0.5 unloads it, 0.5–1 loads it, then holds the assembled icon.
 * Null [hub] returns [clientSlots] unchanged.
 */
fun overlayHubParking(
    clientSlots: List<ResidentModalitySlot>,
    hub: HubParkingStatus?,
    swapProgress: Float,
    fallbackModality: ParkingModality? = clientSlots.firstOrNull()?.modality,
): List<ResidentModalitySlot> {
    if (hub == null) return clientSlots
    val progress = swapProgress.coerceIn(0f, 1f)
    val own = ParkingModality.fromHubCode(hub.modality) ?: fallbackModality ?: ParkingModality.TEXT
    val modelId = hub.modelId.ifBlank { null }
    return when (hub.code) {
        InferenceStatus.GENERATING ->
            listOf(ResidentModalitySlot(own, modelId = modelId, status = ModelChromeStatus.GENERATING))

        InferenceStatus.WARMING_UP ->
            listOf(ResidentModalitySlot(own, modelId = modelId, status = ModelChromeStatus.WARMING_UP))

        InferenceStatus.COMPILING_SHADERS ->
            listOf(
                ResidentModalitySlot(
                    modality = ParkingModality.fromHubCode(hub.swapTo) ?: own,
                    modelId = modelId,
                    status = ModelChromeStatus.COMPILING_SHADERS,
                ),
            )

        InferenceStatus.LOADING_WEIGHTS -> {
            if (!hub.isCrossModalitySwap) {
                val replacingResident = hub.swapFrom.equals(hub.modality, ignoreCase = true) ||
                    clientSlots.any { it.modality == own }
                if (!replacingResident) {
                    listOf(
                        ResidentModalitySlot(
                            own,
                            modelId = modelId,
                            status = ModelChromeStatus.LOADING_WEIGHTS,
                            progress = progress,
                        ),
                    )
                } else {
                    val phase = progress
                    if (phase < 0.5f) {
                        listOf(
                            ResidentModalitySlot(
                                own,
                                modelId = modelId,
                                status = ModelChromeStatus.UNLOADING,
                                progress = phase / 0.5f,
                            ),
                        )
                    } else {
                        listOf(
                            ResidentModalitySlot(
                                own,
                                modelId = modelId,
                                status = ModelChromeStatus.LOADING_WEIGHTS,
                                progress = ((phase - 0.5f) / 0.5f).coerceAtMost(1f),
                            ),
                        )
                    }
                }
            } else {
                val from = ParkingModality.fromHubCode(hub.swapFrom) ?: own
                val to = ParkingModality.fromHubCode(hub.swapTo) ?: own
                if (progress < 1f) {
                    listOf(
                        ResidentModalitySlot(
                            modality = from,
                            status = ModelChromeStatus.SWAPPING,
                            swapPartner = to,
                            progress = progress,
                            isSwapSource = true,
                        ),
                        ResidentModalitySlot(
                            modality = to,
                            status = ModelChromeStatus.SWAPPING,
                            swapPartner = from,
                            progress = progress,
                            isSwapSource = false,
                        ),
                    ).sortedBy { it.modality.ordinal }
                } else {
                    listOf(
                        ResidentModalitySlot(
                            modality = to,
                            modelId = modelId,
                            status = ModelChromeStatus.LOADING_WEIGHTS,
                            progress = 1f,
                        ),
                    )
                }
            }
        }

        else -> clientSlots
    }
}
