package org.bindx.chat.viewmodel

import org.bindx.chat.ui.components.ModelOption
import org.bindx.core.Modality
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RememberedPicturesRoutingTest {
    private val localVisionModel = ModelOption(
        id = "gemma-4-e2b",
        name = "Gemma 4 E2B",
        modality = Modality.TEXT_LLM,
        tier = "Edge",
        sizeText = "2.5 GB",
        isCloud = false,
    )

    private val cloudVisionModel = ModelOption(
        id = "gpt-4o",
        name = "GPT-4o",
        modality = Modality.TEXT_LLM,
        tier = "Cloud",
        sizeText = "Cloud",
        isCloud = true,
    )

    @Test
    fun matchesTextOnlyFollowUpAndIncrementalImageAppend() {
        val state = WarmVisionState(
            sessionId = "sess-1",
            modelId = "gemma-4-e2b",
            lastCompletedAiNodeId = "ai-1",
            rememberedImageUris = listOf("content://img/1"),
        )
        assertTrue(
            state.matchesFollowUp(
                sessionId = "sess-1",
                model = localVisionModel,
                userParentNodeId = "ai-1",
                branchImageUris = listOf("content://img/1"),
            ),
        )
        assertTrue(
            state.matchesFollowUp(
                sessionId = "sess-1",
                model = localVisionModel,
                userParentNodeId = "ai-1",
                branchImageUris = listOf("content://img/1", "content://img/2"),
            ),
        )
    }

    @Test
    fun rejectsMismatchedSessionModelBranchOrCloud() {
        val state = WarmVisionState(
            sessionId = "sess-1",
            modelId = "gemma-4-e2b",
            lastCompletedAiNodeId = "ai-1",
            rememberedImageUris = listOf("content://img/1"),
        )
        assertFalse(state.matchesFollowUp("sess-2", localVisionModel, "ai-1", listOf("content://img/1")))
        assertFalse(state.matchesFollowUp("sess-1", localVisionModel.copy(id = "other"), "ai-1", listOf("content://img/1")))
        assertFalse(state.matchesFollowUp("sess-1", cloudVisionModel, "ai-1", listOf("content://img/1")))
        assertFalse(state.matchesFollowUp("sess-1", localVisionModel, "ai-0", listOf("content://img/1")))
        assertFalse(state.matchesFollowUp("sess-1", localVisionModel, "ai-1", listOf("content://img/other")))
    }
}
