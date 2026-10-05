package org.bindx.chat.ui.statuschrome

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.bindx.chat.audio.TtsPlaybackState
import org.bindx.chat.ui.components.ModelOption
import org.bindx.core.InferenceStatus

/**
 * Parking slots. An in-flight [HubParkingStatus] from IPC-01.2 wins for the turn.
 * With no Hub status, Spoke still derives the resident pill and the client-side
 * modality-flip morph (ENG-02.8).
 *
 * Only modalities that are resident / in-flight for this turn. Typically one icon
 * (selected chat model, or the modality of the active generate). Do not seed every
 * preferred sidecar modality just because it is selected in settings.
 *
 * When the active/requested modality changes and no in-flight Hub status is set
 * (e.g. TEXT_LLM → TEXT_TO_IMAGE), Spoke itself emits SWAPPING with both from+to
 * slots for [swapDurationMs], then settles to the single resident.
 * A same-modality Hub load unloads that one icon, then loads it, over two durations.
 */
const val SPOKE_SWAP_DURATION_MS: Int = 2500

/** Pure snapshot of what the strip would show without a client-side swap morph. */
data class SpokeParkingTarget(
    val modality: ParkingModality,
    val status: ModelChromeStatus,
    val modelId: String? = null,
    val modelName: String? = null,
)

fun resolveSpokeParkingTarget(
    hubConnected: Boolean,
    currentModelName: String,
    selectedTextModel: ModelOption?,
    isGenerating: Boolean,
    isLoadingModels: Boolean,
    isListening: Boolean,
    ttsPlaybackState: TtsPlaybackState,
    activeInferenceModality: String? = null,
): SpokeParkingTarget? {
    if (!hubConnected) return null

    val textName =
        selectedTextModel?.name
            ?: currentModelName.takeIf { it.isNotBlank() && it != "No AI Engine" }

    return when {
        isGenerating -> {
            val mod = ParkingModality.fromHubCode(activeInferenceModality) ?: ParkingModality.TEXT
            SpokeParkingTarget(
                modality = mod,
                status = ModelChromeStatus.GENERATING,
                modelId = selectedTextModel?.id.takeIf { mod == ParkingModality.TEXT },
                modelName = textName.takeIf { mod == ParkingModality.TEXT },
            )
        }
        isListening -> SpokeParkingTarget(ParkingModality.STT, ModelChromeStatus.GENERATING)
        ttsPlaybackState == TtsPlaybackState.LOADING ->
            SpokeParkingTarget(ParkingModality.TTS, ModelChromeStatus.LOADING_WEIGHTS)
        ttsPlaybackState == TtsPlaybackState.PLAYING ->
            SpokeParkingTarget(ParkingModality.TTS, ModelChromeStatus.GENERATING)
        ttsPlaybackState == TtsPlaybackState.PAUSED ->
            SpokeParkingTarget(ParkingModality.TTS, ModelChromeStatus.IDLE)
        isLoadingModels ->
            SpokeParkingTarget(
                ParkingModality.TEXT,
                ModelChromeStatus.LOADING_WEIGHTS,
                selectedTextModel?.id,
                textName,
            )
        else -> {
            if (textName != null || selectedTextModel != null) {
                SpokeParkingTarget(
                    ParkingModality.TEXT,
                    ModelChromeStatus.IDLE,
                    selectedTextModel?.id,
                    textName ?: selectedTextModel?.id,
                )
            } else {
                null
            }
        }
    }
}

/**
 * Stateless derivation (no swap morph). Prefer [rememberSpokeParkingSlots] in UI so
 * modality flips animate SWAPPING client-side.
 */
fun deriveSpokeParkingSlots(
    hubConnected: Boolean,
    currentModelName: String,
    selectedTextModel: ModelOption?,
    isGenerating: Boolean,
    isLoadingModels: Boolean,
    isListening: Boolean,
    ttsPlaybackState: TtsPlaybackState,
    activeInferenceModality: String? = null,
): List<ResidentModalitySlot> {
    val target =
        resolveSpokeParkingTarget(
            hubConnected = hubConnected,
            currentModelName = currentModelName,
            selectedTextModel = selectedTextModel,
            isGenerating = isGenerating,
            isLoadingModels = isLoadingModels,
            isListening = isListening,
            ttsPlaybackState = ttsPlaybackState,
            activeInferenceModality = activeInferenceModality,
        ) ?: return emptyList()
    return listOf(
        ResidentModalitySlot(
            modality = target.modality,
            modelId = target.modelId,
            modelName = target.modelName,
            status = target.status,
        ),
    )
}

/**
 * Parking slots with client-driven SWAPPING when the resolved resident modality changes.
 * Morph duration matches [VoxelMorphKnobs.cycleDurationSec] product default (2.5s).
 */
@Composable
fun rememberSpokeParkingSlots(
    hubConnected: Boolean,
    currentModelName: String,
    selectedTextModel: ModelOption?,
    isGenerating: Boolean,
    isLoadingModels: Boolean,
    isListening: Boolean,
    ttsPlaybackState: TtsPlaybackState,
    activeInferenceModality: String? = null,
    hubStatus: HubParkingStatus? = null,
    swapDurationMs: Int = SPOKE_SWAP_DURATION_MS,
): List<ResidentModalitySlot> {
    val target =
        resolveSpokeParkingTarget(
            hubConnected = hubConnected,
            currentModelName = currentModelName,
            selectedTextModel = selectedTextModel,
            isGenerating = isGenerating,
            isLoadingModels = isLoadingModels,
            isListening = isListening,
            ttsPlaybackState = ttsPlaybackState,
            activeInferenceModality = activeInferenceModality,
        )

    var settledModality by remember { mutableStateOf<ParkingModality?>(null) }
    var swapFrom by remember { mutableStateOf<ParkingModality?>(null) }
    var swapTo by remember { mutableStateOf<ParkingModality?>(null) }
    val swapProgress = remember { Animatable(1f) }
    val hubSwapProgress = remember { Animatable(1f) }

    LaunchedEffect(hubConnected) {
        if (!hubConnected) {
            settledModality = null
            swapFrom = null
            swapTo = null
            swapProgress.snapTo(1f)
        }
    }

    LaunchedEffect(target?.modality, hubConnected, hubStatus) {
        if (hubStatus != null) return@LaunchedEffect
        if (!hubConnected || target == null) return@LaunchedEffect
        val desired = target.modality
        val current = settledModality
        when {
            current == null -> {
                // First paint: no morph, just land the resident.
                settledModality = desired
                swapFrom = null
                swapTo = null
                swapProgress.snapTo(1f)
            }
            current != desired -> {
                swapFrom = current
                swapTo = desired
                swapProgress.snapTo(0f)
                swapProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = swapDurationMs, easing = LinearEasing),
                )
                settledModality = desired
                swapFrom = null
                swapTo = null
            }
            else -> {
                // Desired matches settled (incl. cancelled mid-swap back to resident).
                swapFrom = null
                swapTo = null
                swapProgress.snapTo(1f)
            }
        }
    }

    LaunchedEffect(hubStatus) {
        val hub = hubStatus
        if (hub == null) {
            hubSwapProgress.snapTo(1f)
            return@LaunchedEffect
        }
        val destCode = if (hub.isCrossModalitySwap) hub.swapTo else hub.modality
        val dest = ParkingModality.fromHubCode(destCode) ?: target?.modality
        if (dest != null) settledModality = dest
        if (hub.code == InferenceStatus.LOADING_WEIGHTS && hub.isCrossModalitySwap) {
            hubSwapProgress.snapTo(0f)
            hubSwapProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = swapDurationMs, easing = LinearEasing),
            )
        } else if (hub.code == InferenceStatus.LOADING_WEIGHTS) {
            // Same icon: unload for one duration, then load for another, then hold.
            hubSwapProgress.snapTo(0f)
            hubSwapProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = swapDurationMs * 2, easing = LinearEasing),
            )
        } else {
            hubSwapProgress.snapTo(1f)
        }
    }

    if (hubStatus != null) {
        return overlayHubParking(
            clientSlots = emptyList(),
            hub = hubStatus,
            swapProgress = hubSwapProgress.value,
            fallbackModality = target?.modality,
        )
    }

    // If target status/model metadata changes while settled on same modality, refresh settled.
    // (No-op for modality identity; used when composing the settled slot below.)

    val from = swapFrom
    val to = swapTo
    if (from != null && to != null && from != to) {
        val progress = swapProgress.value
        return listOf(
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
    }

    if (target == null) return emptyList()
    val resident = settledModality ?: target.modality
    // While animating toward a new modality we already returned above; here we are settled.
    val slotTarget =
        if (resident == target.modality) {
            target
        } else {
            // Brief frame before LaunchedEffect starts swap: keep prior resident idle.
            SpokeParkingTarget(resident, ModelChromeStatus.IDLE)
        }
    return listOf(
        ResidentModalitySlot(
            modality = slotTarget.modality,
            modelId = slotTarget.modelId.takeIf { slotTarget.modality == target.modality },
            modelName = slotTarget.modelName.takeIf { slotTarget.modality == target.modality },
            status = if (slotTarget.modality == target.modality) target.status else ModelChromeStatus.IDLE,
        ),
    )
}

