package org.bindx.runtime.ui.models

import org.bindx.core.Modality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextPresetsTest {
    @Test
    fun `TEXT_LLM allows 32768 even when metadata is weak 2048`() {
        val (steps, recommended) =
            contextPresetsForModality(
                Modality.TEXT_LLM,
                metadataCtx = 2048,
                hasSidecar = true,
            )
        assertTrue(steps.contains(512))
        assertTrue(steps.contains(8192))
        assertTrue(steps.contains(16384))
        assertTrue(steps.contains(32768))
        assertEquals(2048, recommended)
    }

    @Test
    fun `TEXT_LLM without sidecar recommends 4096`() {
        val (steps, recommended) =
            contextPresetsForModality(
                Modality.TEXT_LLM,
                metadataCtx = 0,
                hasSidecar = false,
            )
        assertTrue(steps.contains(4096))
        assertTrue(steps.contains(16384))
        assertTrue(steps.contains(32768))
        assertEquals(4096, recommended)
    }

    @Test
    fun `STT uses small presets and recommends 512`() {
        val (steps, recommended) =
            contextPresetsForModality(
                Modality.STT,
                metadataCtx = 0,
                hasSidecar = true,
            )
        assertEquals(listOf(512, 1024, 2048), steps)
        assertEquals(512, recommended)
    }

    @Test
    fun `higher metadata extends TEXT_LLM ceiling`() {
        val (steps, _) =
            contextPresetsForModality(
                Modality.TEXT_LLM,
                metadataCtx = 65536,
                hasSidecar = true,
            )
        assertTrue(steps.contains(32768))
        assertTrue(steps.contains(65536))
    }

    @Test
    fun `VISION includes 32768 like TEXT_LLM`() {
        val (steps, recommended) =
            contextPresetsForModality(
                Modality.VISION,
                metadataCtx = 0,
                hasSidecar = false,
            )
        assertTrue(steps.contains(32768))
        assertEquals(4096, recommended)
    }
}
