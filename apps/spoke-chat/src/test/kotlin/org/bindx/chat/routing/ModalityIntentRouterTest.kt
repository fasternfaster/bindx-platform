package org.bindx.chat.routing

import org.junit.Assert.assertTrue
import org.junit.Test

class ModalityIntentRouterTest {
    @Test
    fun textFollowUpAfterImageIsDirectText() {
        val followUps =
            listOf(
                "what color is the cat?",
                "is that a picture of a cat?",
                "please use /image next time",
                "thanks",
            )
        for (prompt in followUps) {
            val decision = ModalityIntentRouter.analyze(prompt, hasImageAttachment = false, hubClient = null)
            assertTrue("$prompt should stay TEXT_LLM, was $decision", decision is RoutingDecision.DirectText)
        }
    }

    @Test
    fun slashThisTurnIsImageCapabilityCheck() {
        val decision = ModalityIntentRouter.analyze("/image a cat", hasImageAttachment = false, hubClient = null)
        assertTrue(decision is RoutingDecision.MissingCapability)
    }

    @Test
    fun cachedCapabilityFlagsBypassHubClientIpc() {
        val imageDecision = ModalityIntentRouter.analyze(
            prompt = "/image a cat",
            hasImageAttachment = false,
            hubClient = null,
            hasVisionCapability = false,
            hasImageGenCapability = true,
        )
        assertTrue(imageDecision is RoutingDecision.Delegate)

        val visionDecision = ModalityIntentRouter.analyze(
            prompt = "describe this",
            hasImageAttachment = true,
            hubClient = null,
            hasVisionCapability = true,
            hasImageGenCapability = false,
        )
        assertTrue(visionDecision is RoutingDecision.DirectText)
    }
}
