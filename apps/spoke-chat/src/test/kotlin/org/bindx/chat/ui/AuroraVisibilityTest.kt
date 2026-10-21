package org.bindx.chat.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuroraVisibilityTest {
    @Test
    fun idleIsBlack() {
        assertFalse(AuroraVisibility.show(isGenerating = false, voiceOverlay = false))
    }

    @Test
    fun sendAndLiveVoiceShowAurora() {
        assertTrue(AuroraVisibility.show(isGenerating = true, voiceOverlay = false))
        assertTrue(AuroraVisibility.show(isGenerating = false, voiceOverlay = true))
    }

    @Test
    fun shaderSourceIsComplete() {
        assertTrue(AURORA_SHADER_SRC.contains("float snoise(vec2 v)"))
        assertTrue(AURORA_SHADER_SRC.contains("return 130.0 * dot(m, g);"))
        assertTrue(AURORA_SHADER_SRC.contains("half4 main(float2 fragCoord)"))
        assertTrue(AURORA_SHADER_SRC.contains("uniform float3 uColor3;"))
    }
}
