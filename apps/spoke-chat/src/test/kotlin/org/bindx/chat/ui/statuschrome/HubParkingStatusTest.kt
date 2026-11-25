package org.bindx.chat.ui.statuschrome

import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.core.Modality
import org.bindx.runtime.common.ui.statuschrome.ModelChromeStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class HubParkingStatusTest {
    private val client = listOf(
        ResidentModalitySlot(ParkingModality.TEXT, status = ModelChromeStatus.IDLE, modelName = "Qwen"),
    )

    @Test
    fun nullHub_leavesClientSlots() {
        assertSame(client, overlayHubParking(client, hub = null, swapProgress = 0f))
    }

    @Test
    fun swapPairInProgress_yieldsTwoSwappingSlots() {
        val hub = hub(InferenceStatus.LOADING_WEIGHTS, Modality.TEXT_TO_IMAGE, Modality.TEXT_LLM, Modality.TEXT_TO_IMAGE)
        val slots = overlayHubParking(client, hub, swapProgress = 0.25f)
        assertEquals(2, slots.size)
        assertEquals(ModelChromeStatus.SWAPPING, slots[0].status)
        assertEquals(ModelChromeStatus.SWAPPING, slots[1].status)
    }

    @Test
    fun swapPairFinished_holdsDestinationLoading() {
        val hub = hub(InferenceStatus.LOADING_WEIGHTS, Modality.TEXT_TO_IMAGE, Modality.TEXT_LLM, Modality.TEXT_TO_IMAGE)
        val slots = overlayHubParking(client, hub, swapProgress = 1f)
        assertEquals(1, slots.size)
        assertEquals(ParkingModality.IMAGE, slots[0].modality)
        assertEquals(ModelChromeStatus.LOADING_WEIGHTS, slots[0].status)
    }

    @Test
    fun generating_isOneSlot() {
        val hub = hub(InferenceStatus.GENERATING, Modality.TEXT_LLM, "", "")
        val slots = overlayHubParking(client, hub, swapProgress = 1f)
        assertEquals(1, slots.size)
        assertEquals(ModelChromeStatus.GENERATING, slots.single().status)
        assertEquals(ParkingModality.TEXT, slots.single().modality)
    }

    @Test
    fun sameModalityLoad_unloadsThenLoadsOneIcon() {
        val hub = hub(InferenceStatus.LOADING_WEIGHTS, Modality.TEXT_LLM, "", "")
        val unloading = overlayHubParking(client, hub, swapProgress = 0.25f).single()
        assertEquals(ParkingModality.TEXT, unloading.modality)
        assertEquals(ModelChromeStatus.UNLOADING, unloading.status)
        assertEquals(0.5f, unloading.progress, 0.001f)

        val loading = overlayHubParking(client, hub, swapProgress = 0.75f).single()
        assertEquals(ModelChromeStatus.LOADING_WEIGHTS, loading.status)
        assertEquals(0.5f, loading.progress, 0.001f)

        val held = overlayHubParking(client, hub, swapProgress = 1f).single()
        assertEquals(ModelChromeStatus.LOADING_WEIGHTS, held.status)
        assertEquals(1f, held.progress, 0.001f)
    }

    @Test
    fun coldLoad_playsOnlyLoadingWithoutUnloading() {
        val hub = hub(InferenceStatus.LOADING_WEIGHTS, Modality.TEXT_LLM, "", "")
        val slot = overlayHubParking(emptyList(), hub, swapProgress = 0.25f).single()
        assertEquals(ParkingModality.TEXT, slot.modality)
        assertEquals(ModelChromeStatus.LOADING_WEIGHTS, slot.status)
        assertEquals(0.25f, slot.progress, 0.001f)
    }

    @Test
    fun tokenThenLateWarmup_doesNotDowngrade() {
        val loading = reduceHubParkingStatus(
            null,
            InferenceStatus.WARMING_UP,
            InferenceStatusDetail(Modality.TEXT_LLM, "qwen", "", ""),
        )
        // Lane 2 first token may promote GENERATING before Lane 1 status code 4.
        val generating = reduceHubParkingOnToken(loading)
        assertEquals(InferenceStatus.GENERATING, generating.code)
        assertEquals("TEXT_LLM", generating.modality)
        assertEquals("qwen", generating.modelId)
        assertEquals("", generating.swapFrom)
        assertEquals("", generating.swapTo)
        assertSame(generating, reduceHubParkingOnToken(generating))

        val fromNull = reduceHubParkingOnToken(null)
        assertEquals(InferenceStatus.GENERATING, fromNull.code)
        assertEquals("", fromNull.modality)
        assertEquals("", fromNull.modelId)

        val late = reduceHubParkingStatus(
            generating,
            InferenceStatus.WARMING_UP,
            InferenceStatusDetail(Modality.TEXT_LLM, "qwen", "", ""),
        )
        val again = reduceHubParkingStatus(
            generating,
            InferenceStatus.GENERATING,
            InferenceStatusDetail(Modality.TEXT_LLM, "qwen", "", ""),
        )
        assertEquals(InferenceStatus.GENERATING, late?.code)
        assertSame(generating, again)
    }

    @Test
    fun workerAlive_doesNotChangePhaseOrDemoteGenerating() {
        val loading = hub(InferenceStatus.LOADING_WEIGHTS, Modality.TEXT_LLM, "", "")
        val detail = InferenceStatusDetail(Modality.TEXT_LLM, "qwen", "", "")
        assertSame(loading, reduceHubParkingStatus(loading, InferenceStatus.WORKER_ALIVE, detail))
        assertNull(reduceHubParkingStatus(null, InferenceStatus.WORKER_ALIVE, detail))

        val generating = hub(InferenceStatus.GENERATING, Modality.TEXT_LLM, "", "")
        assertSame(generating, reduceHubParkingStatus(generating, InferenceStatus.WORKER_ALIVE, detail))

        val afterBeat = reduceHubParkingStatus(
            loading,
            InferenceStatus.GENERATING,
            detail,
        )
        assertEquals(InferenceStatus.GENERATING, afterBeat?.code)
    }

    @Test
    fun idle_clearsOverride() {
        val current = hub(InferenceStatus.GENERATING, Modality.TEXT_LLM, "", "")
        assertNull(
            reduceHubParkingStatus(
                current,
                InferenceStatus.IDLE,
                InferenceStatusDetail(Modality.TEXT_LLM, "qwen", "", ""),
            ),
        )
    }

    @Test
    fun parallelGeneratingKeepsEachModality() {
        val text = reduceHubParkingPhases(
            emptyList(),
            InferenceStatus.GENERATING,
            InferenceStatusDetail(Modality.TEXT_LLM, "lfm", "", ""),
        )
        val both = reduceHubParkingPhases(
            text,
            InferenceStatus.GENERATING,
            InferenceStatusDetail(Modality.TTS, "lfm", "", ""),
        )
        assertEquals(setOf(Modality.TEXT_LLM, Modality.TTS), both.map { it.modality }.toSet())
        assertTrue(both.all { it.code == InferenceStatus.GENERATING })

        val afterTts = reduceHubParkingPhases(
            both,
            InferenceStatus.IDLE,
            InferenceStatusDetail(Modality.TTS, "lfm", "", ""),
        )
        assertEquals(Modality.TEXT_LLM, afterTts.single().modality)
        assertEquals(InferenceStatus.GENERATING, afterTts.single().code)
    }

    @Test
    fun voiceIdleWithoutDetailClearsSttOnly() {
        val phases = listOf(
            hub(InferenceStatus.GENERATING, Modality.TEXT_LLM, "", ""),
            hub(InferenceStatus.GENERATING, Modality.TTS, "", ""),
            hub(InferenceStatus.GENERATING, Modality.STT, "", ""),
        )
        val next = applyVoiceHubStatus(phases, InferenceStatus.IDLE, detailMessage = null)
        assertEquals(setOf(Modality.TEXT_LLM, Modality.TTS), next.map { it.modality }.toSet())
    }

    @Test
    fun pausedSpeechDropsALateTtsGenerating() {
        val text = listOf(hub(InferenceStatus.GENERATING, Modality.TEXT_LLM, "", ""))
        val next = applyVoiceHubStatus(
            text,
            InferenceStatus.GENERATING,
            InferenceStatusDetail.encode(Modality.TTS, "lfm"),
            ttsPaused = true,
        )
        assertEquals(Modality.TEXT_LLM, next.single().modality)
        val resumed = applyVoiceHubStatus(
            next,
            InferenceStatus.GENERATING,
            InferenceStatusDetail.encode(Modality.TTS, "lfm"),
            ttsPaused = false,
        )
        assertEquals(setOf(Modality.TEXT_LLM, Modality.TTS), resumed.map { it.modality }.toSet())
    }

    @Test
    fun streamEndClearsOnlyThatTurn() {
        val both = listOf(
            hub(InferenceStatus.GENERATING, Modality.TEXT_LLM, "", ""),
            hub(InferenceStatus.GENERATING, Modality.TTS, "", ""),
        )
        val (phases, modality) = applyStreamHubPhase(both, Modality.TEXT_LLM, null)
        assertNull(modality)
        assertEquals(Modality.TTS, phases.single().modality)
        assertEquals(InferenceStatus.GENERATING, phases.single().code)
    }

    @Test
    fun hubSttLoading_overlaysGeneratingHardcode() {
        val hub = hub(InferenceStatus.LOADING_WEIGHTS, Modality.STT, "", "")
        val slots = overlayHubParking(client, hub, swapProgress = 1f)
        assertEquals(ParkingModality.STT, slots.single().modality)
        assertEquals(ModelChromeStatus.LOADING_WEIGHTS, slots.single().status)

        val warming = hub(InferenceStatus.WARMING_UP, Modality.STT, "", "")
        assertEquals(
            ModelChromeStatus.WARMING_UP,
            overlayHubParking(client, warming, swapProgress = 1f).single().status,
        )
    }

    private fun hub(code: Int, modality: String, from: String, to: String) = HubParkingStatus(
        code = code,
        modality = modality,
        modelId = "m",
        swapFrom = from,
        swapTo = to,
    )
}
