package org.bindx.runtime.engine

import org.bindx.runtime.common.ContextBudget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResidentContextLedgerTest {
    private val mib = 1024L * 1024L
    private val gib = 1024L * mib

    @Test
    fun snapshotFromJsonHandlesEmptyMalformedAndPricesThreeContextsWithSharedDraft() {
        assertEquals(ResidentContextSnapshot.EMPTY, ResidentContextSnapshot.fromJson(null))
        assertEquals(ResidentContextSnapshot.EMPTY, ResidentContextSnapshot.fromJson(""))
        assertEquals(ResidentContextSnapshot.EMPTY, ResidentContextSnapshot.fromJson("{not-json"))

        val raw = """
            {
              "modelBytes": ${1200 * mib},
              "vmRssKb": 1800000,
              "vmHwmKb": 1950000,
              "contexts": [
                {"role": "chat", "nCtx": 8192, "nThreads": 4, "kvBytes": ${256 * mib}, "computeBytes": ${48 * mib}},
                {"role": "speech_out", "nCtx": 512, "nThreads": 4, "kvBytes": ${32 * mib}, "computeBytes": ${16 * mib}},
                {"role": "live_asr", "nCtx": 1024, "nThreads": 4, "kvBytes": ${64 * mib}, "computeBytes": ${24 * mib}},
                {"role": "draft", "nCtx": 8192, "nThreads": 4, "kvBytes": 0, "computeBytes": ${12 * mib}}
              ]
            }
        """.trimIndent()
        val snap = ResidentContextSnapshot.fromJson(raw)
        assertEquals(1200 * mib, snap.modelBytes)
        assertEquals(1800000L, snap.vmRssKb)
        assertEquals(1950000L, snap.vmHwmKb)
        assertEquals(4, snap.contexts.size)
        assertEquals((256 + 32 + 64) * mib, snap.totalKvBytes)
        assertEquals((48 + 16 + 24 + 12) * mib, snap.totalComputeBytes)
        assertEquals((256 + 32 + 64 + 48 + 16 + 24 + 12) * mib, snap.totalContextBytes)
        assertEquals((32 + 16 + 64 + 24) * mib, snap.auxiliaryContextBytes)
        assertEquals(listOf("speech_out", "live_asr"), snap.auxiliaryRoles)
        assertEquals(16, snap.totalThreads)
        assertTrue(snap.hasRole("chat"))
        assertTrue(snap.hasRole("live_asr"))
        assertFalse(snap.hasRole("unknown"))
    }

    @Test
    fun residentTextBytesPricesMeasuredContextsAndFallsBackToLoadedNCtx() {
        val snap = ResidentContextSnapshot(
            modelBytes = 1000 * mib,
            contexts = listOf(
                ResidentContextEntry("chat", 4096, 4, kvBytes = 200 * mib, computeBytes = 40 * mib),
                ResidentContextEntry("live_asr", 1024, 4, kvBytes = 64 * mib, computeBytes = 16 * mib),
            ),
        )
        assertEquals(1320 * mib, ContextAdmissionPlanner.residentTextBytes(1000 * mib, 4096, snap, 1500 * mib))

        val noCtxFallback = ContextAdmissionPlanner.residentTextBytes(
            weightBytes = 1000 * mib,
            loadedNCtx = 16384,
            snapshot = ResidentContextSnapshot.EMPTY,
            fallbackBytes = 1500 * mib,
        )
        assertTrue("Expected loadedNCtx fallback ($noCtxFallback) > 1000 MiB", noCtxFallback > 1000 * mib)

        val unknownWeight = ContextAdmissionPlanner.residentTextBytes(
            weightBytes = 0L,
            loadedNCtx = 0,
            snapshot = ResidentContextSnapshot.EMPTY,
            fallbackBytes = 1500 * mib,
        )
        assertEquals(1500 * mib, unknownWeight)
    }

    @Test
    fun auxiliaryAdmissionSkipsPreloadAndRefusesLiveTurnWhenHighContextIsTight() {
        val unmeasured = MemoryBudget(availMemBytes = 0L, totalMemBytes = 0L, lowMemory = false)
        assertTrue(
            ContextAdmissionPlanner.planAuxiliaryAdmission(
                modality = "STT",
                candidateBytes = 150 * mib,
                candidateThreads = 4,
                budget = unmeasured,
                committedResidents = emptyList(),
                isPreload = true,
            ) is StreamAdmission.Admit,
        )

        val tightBudget = MemoryBudget(availMemBytes = 512 * mib, totalMemBytes = 6 * gib, lowMemory = false)
        // 6 GB total -> 20% headroom = 1.2 GiB -> commit ceiling = 4.8 GiB = 4915.2 MiB.
        val highCtxCommitted = listOf(ResidentModel("TEXT", 4800 * mib))
        assertTrue(
            ContextAdmissionPlanner.planAuxiliaryAdmission(
                modality = "TTS",
                candidateBytes = 0L,
                candidateThreads = 1,
                budget = tightBudget,
                committedResidents = highCtxCommitted,
                isPreload = false,
            ) is StreamAdmission.Admit,
        )

        val skip = ContextAdmissionPlanner.planAuxiliaryAdmission(
            modality = "TTS",
            candidateBytes = 200 * mib,
            candidateThreads = 4,
            budget = tightBudget,
            committedResidents = highCtxCommitted,
            isPreload = true,
            residentTextNCtx = 32768,
        )
        assertTrue(skip is StreamAdmission.SkipPreload)
        assertTrue(skip.reason.contains("32768-token text context"))

        val refuse = ContextAdmissionPlanner.planAuxiliaryAdmission(
            modality = "STT",
            candidateBytes = 200 * mib,
            candidateThreads = 4,
            budget = tightBudget,
            committedResidents = highCtxCommitted,
            isPreload = false,
            residentTextNCtx = 32768,
        )
        assertTrue(refuse is StreamAdmission.Refuse)
        assertTrue(refuse.reason.contains("32768-token text context"))

        val roomyBudget = MemoryBudget(availMemBytes = 8 * gib, totalMemBytes = 12 * gib, lowMemory = false)
        assertTrue(
            ContextAdmissionPlanner.planAuxiliaryAdmission(
                modality = "STT",
                candidateBytes = 200 * mib,
                candidateThreads = 4,
                budget = roomyBudget,
                committedResidents = highCtxCommitted,
                isPreload = false,
                residentTextNCtx = 32768,
            ) is StreamAdmission.Admit,
        )
    }

    @Test
    fun contextBudgetAndFitPlannerFlagTightCoResidencyAndDroppedModalities() {
        val roomyBudget = MemoryBudget(availMemBytes = 10 * gib, totalMemBytes = 12 * gib, lowMemory = false)
        val roomy = ContextBudget.assess(4096, 1 * gib, LoadAccelerator.CPU, roomyBudget)
        assertFalse(roomy.overBudget)
        assertFalse(roomy.tightForCoResidency)
        assertNull(roomy.coResidencyNote)

        // 8 GiB total -> 1.6 GiB headroom -> 6.4 GiB ceiling = 6553.6 MiB.
        // At 4200 MiB weights on CPU, 7500 tokens gives ~6366 MiB peak: under 6553.6 MiB ceiling
        // (no over-budget warning) yet within the 300 MiB co-residency margin.
        val budget8g = MemoryBudget(availMemBytes = 5 * gib, totalMemBytes = 8 * gib, lowMemory = false)
        val tightUnderCeiling = ContextBudget.assess(7500, 4200 * mib, LoadAccelerator.CPU, budget8g)
        assertFalse(tightUnderCeiling.overBudget)
        assertNull(tightUnderCeiling.warning)
        assertTrue(tightUnderCeiling.tightForCoResidency)
        assertEquals(ContextBudget.CO_RESIDENCY_NOTE, tightUnderCeiling.coResidencyNote)

        val over = ContextBudget.assess(32768, 4200 * mib, LoadAccelerator.GPU, budget8g)
        assertTrue(over.overBudget)
        assertNotNull(over.warning)
        assertTrue(over.tightForCoResidency)
        assertEquals(ContextBudget.CO_RESIDENCY_NOTE, over.coResidencyNote)

        val residents = listOf(
            ResidentModel(ResidencyEviction.IMAGE, 1200 * mib),
            ResidentModel(ResidencyEviction.STT, 150 * mib),
            ResidentModel(ResidencyEviction.TTS, 80 * mib),
        )
        val staged = ContextFitPlanner.plan(
            PeakResourceInput(weightBytes = 4200 * mib, accelerator = LoadAccelerator.CPU, nCtx = 7500),
            budget8g,
            residents,
        )
        assertTrue(staged.plan is LoadPlan.Stage)
        assertEquals(listOf(ResidencyEviction.IMAGE, ResidencyEviction.STT), staged.droppedModalities)
        assertTrue(staged.tightForCoResidency)
    }
}
