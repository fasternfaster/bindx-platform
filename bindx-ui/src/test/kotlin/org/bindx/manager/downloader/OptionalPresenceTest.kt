package org.bindx.manager.downloader

import org.bindx.manager.ui.model.OptionalFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OptionalPresenceTest {

    private val zoey = "voices/Zoey (US).safetensors"

    @Test
    fun exactFileAtCatalogSizeIsPresent() {
        val stored = mapOf(zoey to 256136L)
        assertTrue(optionalFilePresent(zoey, 256136L) { stored[it] ?: -1L })
    }

    @Test
    fun shortExactFileIsMissing() {
        val stored = mapOf(zoey to 100L)
        assertFalse(optionalFilePresent(zoey, 256136L) { stored[it] ?: -1L })
    }

    @Test
    fun binSiblingCountsAsTheSafetensorsVoice() {
        val stored = mapOf("voices/Zoey (US).bin" to 256000L)
        assertTrue(optionalFilePresent(zoey, 256136L) { stored[it] ?: -1L })
        assertEquals("voices/Zoey (US).bin", alternatePackagePath(zoey))
    }

    @Test
    fun emptyBinDoesNotCount() {
        val stored = mapOf("voices/Zoey (US).bin" to 0L)
        assertFalse(optionalFilePresent(zoey, 256136L) { stored[it] ?: -1L })
    }

    @Test
    fun safetensorsSiblingCountsAsTheBinVoice() {
        val bin = "voices/Alfie (UK).bin"
        val stored = mapOf("voices/Alfie (UK).safetensors" to 256136L)
        assertTrue(optionalFilePresent(bin, 256000L) { stored[it] ?: -1L })
    }

    @Test
    fun voiceFolderUsesAddVoices() {
        assertEquals("Add voices", optionalAddLabel(listOf(zoey, "voices/Alfie (UK).safetensors")))
        assertEquals("Add files", optionalAddLabel(listOf("tokenizer.json")))
    }

    @Test
    fun presentPathsSkipAbsentVoices() {
        val files = listOf(
            OptionalFile("Zoey (US)", zoey, "https://example.com/zoey", 256136L),
            OptionalFile("Alfie (UK)", "voices/Alfie (UK).safetensors", "https://example.com/alfie", 256136L),
        )
        val stored = mapOf("voices/Zoey (US).bin" to 10L)
        assertEquals(setOf(zoey), presentOptionalPaths(files) { stored[it] ?: -1L })
    }
}
