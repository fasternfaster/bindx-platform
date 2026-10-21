package org.bindx.chat.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatBackdropTest {
    @Test
    fun emptyComposerIsBlack() {
        assertEquals(
            ChatBackdrop.Black,
            chatBackdrop(isGenerating = false, voiceOverlay = false, composerText = "  "),
        )
    }

    @Test
    fun typingShowsPrism() {
        assertEquals(
            ChatBackdrop.Prism,
            chatBackdrop(isGenerating = false, voiceOverlay = false, composerText = "Hello"),
        )
        assertEquals(
            ChatBackdrop.Prism,
            chatBackdrop(isGenerating = false, voiceOverlay = false, composerText = "/image a cat"),
        )
    }

    @Test
    fun generationShowsAuroraImmediately() {
        assertEquals(
            ChatBackdrop.Aurora,
            chatBackdrop(isGenerating = true, voiceOverlay = false, composerText = ""),
        )
        assertEquals(
            ChatBackdrop.Aurora,
            chatBackdrop(isGenerating = true, voiceOverlay = false, composerText = "next"),
        )
    }

    @Test
    fun liveVoiceUsesAurora() {
        assertEquals(
            ChatBackdrop.Aurora,
            chatBackdrop(isGenerating = false, voiceOverlay = true, composerText = ""),
        )
        assertEquals(
            ChatBackdrop.Aurora,
            chatBackdrop(isGenerating = false, voiceOverlay = true, composerText = "hello"),
        )
    }

    @Test
    fun disabledAnimationsStayBlack() {
        assertEquals(
            ChatBackdrop.Black,
            chatBackdrop(
                isGenerating = true,
                voiceOverlay = true,
                composerText = "Hello",
                animationsEnabled = false,
            ),
        )
    }

    @Test
    fun prismShaderSourceIsComplete() {
        assertTrue(PRISM_SHADER_SRC.contains("float sdPrismOctahedron(vec3 p)"))
        assertTrue(PRISM_SHADER_SRC.contains("for (int i = 0; i < 48; i++)"))
        assertTrue(PRISM_SHADER_SRC.contains("half4 main(float2 fragCoord)"))
        assertTrue(PRISM_SHADER_SRC.contains("uniform float3 uRotRow2;"))
    }
}
