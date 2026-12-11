package org.bindx.runtime.service

import org.bindx.core.ExecutionMode
import org.bindx.core.Modality
import org.bindx.runtime.engine.WorkerConnectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalWorkerReleaseTest {
    @Test
    fun textPreloadOfADifferentModelReleasesTheWorker() {
        assertTrue(
            shouldReleaseLocalWorker(
                modality = Modality.TEXT_LLM,
                executionMode = ExecutionMode.PRELOAD,
                nextModelId = "web-lfm",
                nextIsWebApi = true,
                residentModelId = "gemma",
                inflightModelId = null,
                workerUp = true,
            ),
        )
    }

    @Test
    fun inflightLoadCountsWhenTheFinishedIdIsStillEmpty() {
        assertTrue(
            shouldReleaseLocalWorker(
                modality = Modality.TEXT_LLM,
                executionMode = ExecutionMode.PRELOAD,
                nextModelId = "web-lfm",
                nextIsWebApi = false,
                residentModelId = null,
                inflightModelId = "gemma",
                workerUp = true,
            ),
        )
    }

    @Test
    fun unknownMappingStillReleasesOnTextPreload() {
        assertTrue(
            shouldReleaseLocalWorker(
                modality = Modality.TEXT_LLM,
                executionMode = ExecutionMode.PRELOAD,
                nextModelId = "web-lfm",
                nextIsWebApi = false,
                residentModelId = null,
                inflightModelId = null,
                workerUp = true,
            ),
        )
    }

    @Test
    fun sameModelKeepsTheWorker() {
        assertFalse(
            shouldReleaseLocalWorker(
                modality = Modality.TEXT_LLM,
                executionMode = ExecutionMode.PRELOAD,
                nextModelId = "gemma",
                nextIsWebApi = false,
                residentModelId = "gemma",
                inflightModelId = null,
                workerUp = true,
            ),
        )
    }

    @Test
    fun webTextTurnReleasesADifferentLocalModel() {
        assertTrue(
            shouldReleaseLocalWorker(
                modality = Modality.TEXT_LLM,
                executionMode = ExecutionMode.INTERACTIVE,
                nextModelId = "web-lfm",
                nextIsWebApi = true,
                residentModelId = "gemma",
                inflightModelId = null,
                workerUp = true,
            ),
        )
    }

    @Test
    fun localChatTurnDoesNotUseThisEarlyRelease() {
        assertFalse(
            shouldReleaseLocalWorker(
                modality = Modality.TEXT_LLM,
                executionMode = ExecutionMode.INTERACTIVE,
                nextModelId = "qwen",
                nextIsWebApi = false,
                residentModelId = "gemma",
                inflightModelId = null,
                workerUp = true,
            ),
        )
    }

    @Test
    fun speechPreloadDoesNotReleaseTheTextWorker() {
        assertFalse(
            shouldReleaseLocalWorker(
                modality = Modality.STT,
                executionMode = ExecutionMode.PRELOAD,
                nextModelId = "gemma",
                nextIsWebApi = false,
                residentModelId = "gemma",
                inflightModelId = null,
                workerUp = true,
            ),
        )
        assertFalse(
            shouldReleaseLocalWorker(
                modality = Modality.TTS,
                executionMode = ExecutionMode.PRELOAD,
                nextModelId = "piper",
                nextIsWebApi = false,
                residentModelId = "gemma",
                inflightModelId = null,
                workerUp = true,
            ),
        )
    }

    @Test
    fun downWorkerIsNotReleased() {
        assertFalse(
            shouldReleaseLocalWorker(
                modality = Modality.TEXT_LLM,
                executionMode = ExecutionMode.PRELOAD,
                nextModelId = "web-lfm",
                nextIsWebApi = true,
                residentModelId = "gemma",
                inflightModelId = null,
                workerUp = false,
            ),
        )
        assertFalse(workerHoldsPages(WorkerConnectionState.DISCONNECTED))
        assertTrue(workerHoldsPages(WorkerConnectionState.READY))
        assertTrue(workerHoldsPages(WorkerConnectionState.CONNECTING))
        assertTrue(workerHoldsPages(WorkerConnectionState.RECYCLING))
    }

    @Test
    fun cancellingTheInFlightTextPreloadReleasesIt() {
        assertTrue(
            shouldReleaseOnPreloadCancel(
                modality = Modality.TEXT_LLM,
                executionMode = ExecutionMode.PRELOAD,
                cancelledModelId = "gemma",
                residentModelId = null,
                inflightModelId = "gemma",
                workerUp = true,
                otherTurnsActive = false,
            ),
        )
    }

    @Test
    fun cancellingAPreloadOfTheLoadedModelLeavesTheChatTurn() {
        assertFalse(
            shouldReleaseOnPreloadCancel(
                modality = Modality.TEXT_LLM,
                executionMode = ExecutionMode.PRELOAD,
                cancelledModelId = "lfm3",
                residentModelId = "lfm3",
                inflightModelId = "lfm3",
                workerUp = true,
                otherTurnsActive = true,
            ),
        )
        assertFalse(
            shouldReleaseOnPreloadCancel(
                modality = Modality.TEXT_LLM,
                executionMode = ExecutionMode.PRELOAD,
                cancelledModelId = "lfm3",
                residentModelId = "lfm3",
                inflightModelId = null,
                workerUp = true,
                otherTurnsActive = false,
            ),
        )
    }

    @Test
    fun cancellingAPreloadThatNeverTookTheWorkerLeavesTheResidentModel() {
        assertFalse(
            shouldReleaseOnPreloadCancel(
                modality = Modality.TEXT_LLM,
                executionMode = ExecutionMode.PRELOAD,
                cancelledModelId = "web-lfm",
                residentModelId = "gemma",
                inflightModelId = null,
                workerUp = true,
                otherTurnsActive = false,
            ),
        )
    }

    @Test
    fun cancellingSpeechDoesNotRelease() {
        assertFalse(
            shouldReleaseOnPreloadCancel(
                modality = Modality.STT,
                executionMode = ExecutionMode.PRELOAD,
                cancelledModelId = "gemma",
                residentModelId = "gemma",
                inflightModelId = null,
                workerUp = true,
                otherTurnsActive = false,
            ),
        )
    }

    @Test
    fun heldIdPrefersTheFinishedModel() {
        assertEquals("gemma", heldTextModelId("gemma", "other"))
        assertEquals("other", heldTextModelId(null, "other"))
        assertEquals(null, heldTextModelId("  ", ""))
    }

    @Test
    fun activeTurnProtectsWorkerFromRelease() {
        assertFalse(
            shouldReleaseLocalWorker(
                modality = Modality.TEXT_LLM,
                executionMode = ExecutionMode.PRELOAD,
                nextModelId = "web-lfm",
                nextIsWebApi = true,
                residentModelId = "gemma",
                inflightModelId = null,
                workerUp = true,
                otherTurnsActive = true,
            ),
        )
        assertFalse(
            shouldReleaseLocalWorker(
                modality = Modality.TEXT_LLM,
                executionMode = ExecutionMode.PRELOAD,
                nextModelId = "qwen",
                nextIsWebApi = false,
                residentModelId = "gemma",
                inflightModelId = null,
                workerUp = true,
                otherTurnsActive = true,
            ),
        )
    }

    @Test
    fun webApiCallDoesNotReleaseWorkerWhenNoTextModelIsMapped() {
        assertFalse(
            shouldReleaseLocalWorker(
                modality = Modality.TEXT_LLM,
                executionMode = ExecutionMode.PRELOAD,
                nextModelId = "web-lfm",
                nextIsWebApi = true,
                residentModelId = null,
                inflightModelId = null,
                workerUp = true,
            ),
        )
        assertFalse(
            shouldReleaseLocalWorker(
                modality = Modality.TEXT_LLM,
                executionMode = ExecutionMode.INTERACTIVE,
                nextModelId = "web-lfm",
                nextIsWebApi = true,
                residentModelId = null,
                inflightModelId = null,
                workerUp = true,
            ),
        )
    }
}
