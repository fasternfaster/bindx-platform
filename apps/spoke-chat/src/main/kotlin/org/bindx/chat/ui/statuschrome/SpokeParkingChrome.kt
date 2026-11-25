package org.bindx.chat.ui.statuschrome

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.bindx.core.InferenceStatus
import org.bindx.runtime.common.ui.statuschrome.ModelChromeStatus

/**
 * Spoke parking strip (SPOKE-07.1, SPRINT_22). One icon per modality with an engine loaded in a
 * live Hub inference worker (IBindXService.getResidentModalities):
 * - idle icon: loaded and kept warm;
 * - no workers: no icons;
 * - a modality that leaves the resident set plays UNLOADING once, then is gone;
 * - an in-flight Hub status (IPC-01.2) drives its own modality's phase.
 * Nothing comes from the selected model, the mic, TTS playback or settings.
 */
const val SPOKE_SWAP_DURATION_MS: Int = 2500

/** Residency poll while Spoke is started. Keep-warm unloads happen between turns. */
const val SPOKE_RESIDENCY_POLL_MS: Long = 2_000L

/** Hub modality codes to parking icons. An unknown code fails: Hub and Spoke ship together. */
fun parkingResidents(codes: List<String>): Set<ParkingModality> = codes.filterNot { it.startsWith(COUPLED_PREFIX) }.mapTo(linkedSetOf()) { code ->
    ParkingModality.fromHubCode(code)
        ?: throw IllegalArgumentException("Unknown resident modality '$code'")
}

/** Hub prefix for the modalities the resident text model serves itself (WorkerResidencyMirror.coupledEntry). */
const val COUPLED_PREFIX = "COUPLED:"

/** Hub prefix for modalities provided via Web API (WorkerResidencyMirror.WEB_API_PREFIX). */
const val WEB_API_PREFIX = "WEB_API:"

/**
 * Modalities served via Web API (virtual residency, not on-device RAM).
 */
fun parkingWebApi(codes: List<String>): Set<ParkingModality> = codes.filter { it.startsWith(WEB_API_PREFIX, ignoreCase = true) }
    .mapNotNullTo(linkedSetOf()) { ParkingModality.fromHubCode(it) }

/**
 * Modalities the one resident multimodal model serves (LFM3-Omni: text, vision, speech in and out), drawn together
 * inside a white border. Tags with no parking icon (VIDEO) are skipped; fewer than two icons is no group.
 */
fun parkingCoupled(codes: List<String>): Set<ParkingModality> {
    val csv = codes.firstOrNull { it.startsWith(COUPLED_PREFIX) }?.removePrefix(COUPLED_PREFIX) ?: return emptySet()
    val icons = csv.split(',').mapNotNullTo(linkedSetOf()) { ParkingModality.fromHubCode(it) }
    return if (icons.size > 1) icons else emptySet()
}

/**
 * Parses a model's declared modalities (`modalitiesCsv`, falling back to `modality`) and filters
 * optional modalities (`VISION`, `STT`, `TTS`) by their linked toggles.
 */
fun modelModalities(
    modality: String,
    modalitiesCsv: String,
    visionLinked: Boolean,
    sttLinked: Boolean,
    ttsLinked: Boolean,
): Set<ParkingModality> {
    val raw = modalitiesCsv.split(',', ';', '|')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .ifEmpty { listOf(modality) }
    return raw.mapNotNull { ParkingModality.fromHubCode(it) }
        .filter { mod ->
            when (mod) {
                ParkingModality.VISION -> visionLinked
                ParkingModality.STT -> sttLinked
                ParkingModality.TTS -> ttsLinked
                ParkingModality.TEXT, ParkingModality.IMAGE -> true
            }
        }
        .toCollection(linkedSetOf())
}

/** Filters out any modality currently served by an on-device model rather than a Web API. */
fun filterWebApiModalities(
    webApi: Set<ParkingModality>,
    textIsCloud: Boolean,
    visionIsCloud: Boolean,
    sttIsCloud: Boolean,
    ttsIsCloud: Boolean,
    imageIsCloud: Boolean,
): Set<ParkingModality> = webApi.filterTo(linkedSetOf()) { mod ->
    when (mod) {
        ParkingModality.TEXT -> textIsCloud
        ParkingModality.VISION -> visionIsCloud
        ParkingModality.STT -> sttIsCloud
        ParkingModality.TTS -> ttsIsCloud
        ParkingModality.IMAGE -> imageIsCloud
    }
}

/**
 * Pure strip contents. [resident] modalities are IDLE; [unloading] (modality to progress 0-1)
 * plays UNLOADING for modalities no longer resident. Each Hub phase replaces only its own
 * modality, so text and speech can both be GENERATING.
 */
fun spokeParkingSlots(
    resident: Set<ParkingModality>,
    unloading: Map<ParkingModality, Float>,
    hub: HubParkingStatus?,
    hubProgress: Float,
    coupled: Set<ParkingModality> = emptySet(),
    hubs: List<HubParkingStatus> = emptyList(),
    webApi: Set<ParkingModality> = emptySet(),
    replacingModalities: Set<ParkingModality> = resident,
): List<ResidentModalitySlot> {
    val phases = buildList {
        if (hub != null) add(hub)
        for (extra in hubs) {
            if (hub == null || !extra.modality.equals(hub.modality, ignoreCase = true)) add(extra)
        }
    }
    val replacingSlots = replacingModalities.map { ResidentModalitySlot(it, status = ModelChromeStatus.IDLE) }
    val live = mutableListOf<ResidentModalitySlot>()
    for (phase in phases) {
        val progress = if (phase.code == InferenceStatus.LOADING_WEIGHTS) hubProgress else 1f
        val produced = overlayHubParking(clientSlots = replacingSlots, hub = phase, swapProgress = progress)
        val expanded = if (
            produced.size == 1 &&
            coupled.size > 1 &&
            produced[0].modality in coupled &&
            produced[0].status in setOf(
                ModelChromeStatus.LOADING_WEIGHTS,
                ModelChromeStatus.COMPILING_SHADERS,
                ModelChromeStatus.WARMING_UP,
                ModelChromeStatus.UNLOADING,
            )
        ) {
            val base = produced[0]
            coupled.map { mod -> base.copy(modality = mod, coupled = true) }
        } else {
            produced
        }
        val mods = expanded.map { it.modality }.toSet()
        live.removeAll { it.modality in mods }
        live.addAll(expanded)
    }
    val liveModalities = live.map { it.modality }.toSet()
    val shown = resident + coupled
    val parked = shown.map { ResidentModalitySlot(it, status = ModelChromeStatus.IDLE) } +
        unloading.filterKeys { it !in shown }.map { (modality, progress) ->
            ResidentModalitySlot(modality, status = ModelChromeStatus.UNLOADING, progress = progress.coerceIn(0f, 1f))
        }
    // The coupled group comes first, then decoupled modalities (other models) outside its border.
    return (live + parked.filter { it.modality !in liveModalities })
        .map { it.copy(coupled = it.modality in coupled, isWebApi = it.modality in webApi) }
        .sortedWith(compareBy({ !it.coupled }, { it.modality.ordinal }))
        .take(ParkingModality.MAX_RESIDENT)
}

@Composable
fun rememberSpokeParkingSlots(
    hubConnected: Boolean,
    resident: Set<ParkingModality>,
    hubPhases: List<HubParkingStatus> = emptyList(),
    swapDurationMs: Int = SPOKE_SWAP_DURATION_MS,
    coupled: Set<ParkingModality> = emptySet(),
    webApi: Set<ParkingModality> = emptySet(),
): List<ResidentModalitySlot> {
    val shown = if (hubConnected) resident else emptySet()
    var previous by remember { mutableStateOf(emptySet<ParkingModality>()) }
    val unloading = remember { mutableStateMapOf<ParkingModality, Float>() }
    val hubProgress = remember { Animatable(1f) }

    LaunchedEffect(shown) {
        (previous - shown).forEach { if (it !in unloading) unloading[it] = 0f }
        shown.forEach { unloading.remove(it) }
        previous = shown
    }
    // One unload animation per departing modality; a reload removes the entry and cancels it.
    unloading.keys.toList().forEach { modality ->
        key(modality) {
            LaunchedEffect(modality) {
                val anim = Animatable(unloading[modality] ?: return@LaunchedEffect)
                anim.animateTo(1f, tween(durationMillis = swapDurationMs, easing = LinearEasing)) {
                    if (modality in unloading) unloading[modality] = value
                }
                unloading.remove(modality)
            }
        }
    }

    val loadPhase = if (hubConnected) hubPhases.firstOrNull { it.code == InferenceStatus.LOADING_WEIGHTS } else null
    var residentAtLoadStart by remember { mutableStateOf<Set<ParkingModality>?>(null) }
    LaunchedEffect(loadPhase) {
        val hub = loadPhase
        when {
            hub == null -> {
                residentAtLoadStart = null
                hubProgress.snapTo(1f)
            }

            else -> {
                val snapshot = shown
                residentAtLoadStart = snapshot
                val own = ParkingModality.fromHubCode(hub.modality)
                val loadWasResident = hub.swapFrom.equals(hub.modality, ignoreCase = true) ||
                    (own != null && own in snapshot)
                // Cross-modality or cold load: one duration. Replacing same-modality resident: unload then load, two.
                val duration = if (!hub.isCrossModalitySwap && loadWasResident) swapDurationMs * 2 else swapDurationMs
                hubProgress.snapTo(0f)
                hubProgress.animateTo(1f, tween(durationMillis = duration, easing = LinearEasing))
            }
        }
    }

    return spokeParkingSlots(
        resident = shown,
        unloading = unloading.toMap(),
        hub = null,
        hubProgress = hubProgress.value,
        coupled = if (hubConnected) coupled else emptySet(),
        hubs = if (hubConnected) hubPhases else emptyList(),
        webApi = if (hubConnected) webApi else emptySet(),
        replacingModalities = residentAtLoadStart ?: shown,
    )
}
