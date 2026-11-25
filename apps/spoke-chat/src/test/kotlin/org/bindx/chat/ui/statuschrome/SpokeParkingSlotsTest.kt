package org.bindx.chat.ui.statuschrome

import org.bindx.core.InferenceStatus
import org.bindx.core.Modality
import org.bindx.runtime.common.ui.statuschrome.ModelChromeStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Parking strip from Hub worker residency only (SPRINT_22, Lev 2026-10-27). */
class SpokeParkingSlotsTest {
    @Test
    fun noWorkersNoIcons() {
        assertTrue(spokeParkingSlots(emptySet(), emptyMap(), hub = null, hubProgress = 1f).isEmpty())
    }

    @Test
    fun eachResidentModalityIsOneIdleIcon() {
        val slots = spokeParkingSlots(
            resident = setOf(ParkingModality.TTS, ParkingModality.TEXT),
            unloading = emptyMap(),
            hub = null,
            hubProgress = 1f,
        )
        assertEquals(listOf(ParkingModality.TEXT, ParkingModality.TTS), slots.map { it.modality })
        assertTrue(slots.all { it.status == ModelChromeStatus.IDLE })
    }

    @Test
    fun aDepartingModalityAnimatesUnloadingThenIsGone() {
        val mid = spokeParkingSlots(setOf(ParkingModality.STT), mapOf(ParkingModality.TEXT to 0.4f), null, 1f)
        val text = mid.single { it.modality == ParkingModality.TEXT }
        assertEquals(ModelChromeStatus.UNLOADING, text.status)
        assertEquals(0.4f, text.progress, 0f)
        val done = spokeParkingSlots(setOf(ParkingModality.STT), emptyMap(), null, 1f)
        assertEquals(listOf(ParkingModality.STT), done.map { it.modality })
    }

    @Test
    fun aReloadedModalityIsIdleNotUnloading() {
        val slots = spokeParkingSlots(setOf(ParkingModality.TEXT), mapOf(ParkingModality.TEXT to 0.5f), null, 1f)
        assertEquals(ModelChromeStatus.IDLE, slots.single().status)
    }

    @Test
    fun parallelPhasesAnimateBothModalities() {
        val hubs = listOf(
            HubParkingStatus(InferenceStatus.GENERATING, Modality.TEXT_LLM, "lfm", "", ""),
            HubParkingStatus(InferenceStatus.GENERATING, Modality.TTS, "lfm", "", ""),
        )
        val slots = spokeParkingSlots(
            resident = setOf(ParkingModality.TEXT, ParkingModality.TTS),
            unloading = emptyMap(),
            hub = null,
            hubProgress = 1f,
            hubs = hubs,
        )
        assertEquals(ModelChromeStatus.GENERATING, slots.single { it.modality == ParkingModality.TEXT }.status)
        assertEquals(ModelChromeStatus.GENERATING, slots.single { it.modality == ParkingModality.TTS }.status)
        assertEquals(2, slots.size)
    }

    @Test
    fun hubPhaseReplacesItsModalityAndOtherResidentsStayIdle() {
        val hub = HubParkingStatus(InferenceStatus.GENERATING, Modality.TTS, "phonon", "", "")
        val slots = spokeParkingSlots(setOf(ParkingModality.TEXT, ParkingModality.TTS), emptyMap(), hub, 1f)
        assertEquals(ModelChromeStatus.IDLE, slots.single { it.modality == ParkingModality.TEXT }.status)
        assertEquals(ModelChromeStatus.GENERATING, slots.single { it.modality == ParkingModality.TTS }.status)
        assertEquals(2, slots.size)
    }

    @Test
    fun coldLoadShowsBeforeTheWorkerReportsResidency() {
        val hub = HubParkingStatus(InferenceStatus.LOADING_WEIGHTS, Modality.TEXT_LLM, "gemma", "", "")
        val slots = spokeParkingSlots(emptySet(), emptyMap(), hub, 1f)
        assertEquals(ParkingModality.TEXT, slots.single().modality)
        assertEquals(ModelChromeStatus.LOADING_WEIGHTS, slots.single().status)
    }

    @Test
    fun hubCodesMapToIcons() {
        assertEquals(
            setOf(ParkingModality.TEXT, ParkingModality.STT, ParkingModality.TTS, ParkingModality.IMAGE),
            parkingResidents(listOf(Modality.TEXT_LLM, Modality.STT, Modality.TTS, Modality.TEXT_TO_IMAGE)),
        )
        assertTrue(parkingResidents(emptyList()).isEmpty())
    }

    @Test
    fun unknownResidentCodeFailsFast() {
        assertThrows(IllegalArgumentException::class.java) { parkingResidents(listOf("HOLOGRAM")) }
    }

    @Test
    fun omniModalitiesAreCoupledAndDecoupledOnesSitOutside() {
        val codes = listOf(Modality.TEXT_LLM, Modality.TEXT_TO_IMAGE, "COUPLED:TEXT_LLM,VISION,VIDEO,STT,TTS")
        val coupled = parkingCoupled(codes)
        assertEquals(setOf(ParkingModality.TEXT, ParkingModality.VISION, ParkingModality.STT, ParkingModality.TTS), coupled)
        val slots = spokeParkingSlots(parkingResidents(codes), emptyMap(), null, 1f, coupled)
        assertEquals(
            listOf(ParkingModality.TEXT, ParkingModality.STT, ParkingModality.TTS, ParkingModality.VISION, ParkingModality.IMAGE),
            slots.map { it.modality },
        )
        assertEquals(listOf(true, true, true, true, false), slots.map { it.coupled })
    }

    @Test
    fun noCoupledEntryMeansNoGroup() {
        assertEquals(emptySet<ParkingModality>(), parkingCoupled(listOf(Modality.TEXT_LLM)))
        assertEquals(emptySet<ParkingModality>(), parkingCoupled(listOf("COUPLED:TEXT_LLM,VIDEO")))
    }

    @Test
    fun webApiVirtualResidentSetsIsWebApiFlagOnSlots() {
        val codes = listOf("WEB_API:TEXT_LLM", Modality.TTS)
        val residents = parkingResidents(codes)
        val webApi = parkingWebApi(codes)
        assertEquals(setOf(ParkingModality.TEXT, ParkingModality.TTS), residents)
        assertEquals(setOf(ParkingModality.TEXT), webApi)

        val slots = spokeParkingSlots(resident = residents, unloading = emptyMap(), hub = null, hubProgress = 1f, webApi = webApi)
        val textSlot = slots.first { it.modality == ParkingModality.TEXT }
        val ttsSlot = slots.first { it.modality == ParkingModality.TTS }
        assertTrue(textSlot.isWebApi)
        assertFalse(ttsSlot.isWebApi)
    }

    @Test
    fun coupledModelAnimatesAllCoupledModalitiesTogetherDuringLoad() {
        val coupled = setOf(ParkingModality.TEXT, ParkingModality.VISION, ParkingModality.STT)
        val hub = HubParkingStatus(InferenceStatus.LOADING_WEIGHTS, Modality.TEXT_LLM, "lfm3-omni", "", "")
        val slots = spokeParkingSlots(
            resident = emptySet(),
            unloading = emptyMap(),
            hub = hub,
            hubProgress = 0.75f,
            coupled = coupled,
        )
        assertEquals(3, slots.size)
        assertTrue(slots.all { it.coupled })
        assertTrue(slots.all { it.status == ModelChromeStatus.LOADING_WEIGHTS })
        assertTrue(slots.all { it.progress == 0.75f })
    }

    @Test
    fun multimodalWebApiShowsAllReadyModalitiesWithWebApiFlag() {
        val mods = modelModalities(
            modality = Modality.TEXT_LLM,
            modalitiesCsv = "TEXT_LLM,VISION,STT,TTS",
            visionLinked = true,
            sttLinked = true,
            ttsLinked = false,
        )
        assertEquals(setOf(ParkingModality.TEXT, ParkingModality.VISION, ParkingModality.STT), mods)
        val slots = spokeParkingSlots(
            resident = mods,
            unloading = emptyMap(),
            hub = null,
            hubProgress = 1f,
            coupled = mods,
            webApi = mods,
        )
        assertEquals(3, slots.size)
        assertTrue(slots.all { it.isWebApi && it.coupled && it.status == ModelChromeStatus.IDLE })
    }

    @Test
    fun decoupledLocalSttIsNeverMarkedAsWebApi() {
        val filtered = filterWebApiModalities(
            webApi = setOf(ParkingModality.TEXT, ParkingModality.VISION, ParkingModality.STT),
            textIsCloud = true,
            visionIsCloud = true,
            sttIsCloud = false,
            ttsIsCloud = false,
            imageIsCloud = false,
        )
        assertEquals(setOf(ParkingModality.TEXT, ParkingModality.VISION), filtered)

        val slots = spokeParkingSlots(
            resident = setOf(ParkingModality.TEXT, ParkingModality.VISION, ParkingModality.STT),
            unloading = emptyMap(),
            hub = null,
            hubProgress = 1f,
            coupled = setOf(ParkingModality.TEXT, ParkingModality.VISION),
            webApi = filtered,
        )
        assertTrue(slots.first { it.modality == ParkingModality.TEXT }.isWebApi)
        assertTrue(slots.first { it.modality == ParkingModality.VISION }.isWebApi)
        assertFalse(slots.first { it.modality == ParkingModality.STT }.isWebApi)
    }
}
