package org.bindx.chat.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatBackdropTest {
    @Test
    fun idleAndTypingStayBlack() {
        assertEquals(
            ChatBackdrop.Black,
            chatBackdrop(isPreparing = false),
        )
    }

    @Test
    fun preparingShowsAuroraImmediately() {
        assertEquals(
            ChatBackdrop.Aurora,
            chatBackdrop(isPreparing = true),
        )
    }

    @Test
    fun disabledAnimationsStayBlack() {
        assertEquals(
            ChatBackdrop.Black,
            chatBackdrop(
                isPreparing = true,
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
