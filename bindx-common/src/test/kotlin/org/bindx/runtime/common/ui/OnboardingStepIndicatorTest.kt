package org.bindx.runtime.common.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class OnboardingStepIndicatorTest {
    @Test
    fun `onboarding steps are ordered 1 through 4`() {
        val steps = OnboardingStep.entries
        assertEquals(4, steps.size)
        assertEquals(listOf(1, 2, 3, 4), steps.map { it.stepNumber })
        assertEquals(
            listOf(
                OnboardingStep.INSTALL_BINDX,
                OnboardingStep.SELECT_FOLDER,
                OnboardingStep.APPROVE_APP,
                OnboardingStep.GET_MODELS,
            ),
            steps,
        )
    }

    @Test
    fun `learn more url points to bindx dev`() {
        assertEquals("https://www.bindx.dev", BINDX_LEARN_MORE_URL)
    }
}
