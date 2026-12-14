package org.bindx.chat.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun gpuAcceleratedBackdropDetectedOnlyForLocalGpuAndTensorFold() {
        assertTrue(isGpuAcceleratedBackdrop(route = "Qwen4 (🟢 TensorFold Vulkan)", modelFormat = "TENSORFOLD", isCloud = false))
        assertTrue(isGpuAcceleratedBackdrop(route = null, modelFormat = "TENSORFOLD", isCloud = false))
        assertTrue(isGpuAcceleratedBackdrop(route = "Gemma 4 E2B (GPU)", modelFormat = "LITERT", isCloud = false))
        assertTrue(isGpuAcceleratedBackdrop(route = "Llama (OpenCL)", modelFormat = "GGUF", isCloud = false))

        assertFalse(isGpuAcceleratedBackdrop(route = "LFM3 (CPU)", modelFormat = "GGUF", isCloud = false))
        assertFalse(isGpuAcceleratedBackdrop(route = "Gemma 4 (NPU)", modelFormat = "LITERT", isCloud = false))
        assertFalse(isGpuAcceleratedBackdrop(route = "Gemini (GPU)", modelFormat = "TENSORFOLD", isCloud = true))
    }
}
