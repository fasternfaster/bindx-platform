package org.bindx.runtime.storage

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceListRefreshTest {
    @Test
    fun aVoiceAddedAfterTheFirstReadIsListed() {
        val voices = File("build/tmp/voice-list/voices").apply {
            deleteRecursively()
            mkdirs()
        }
        val model = voices.parentFile!!
        File(voices, "default-voice.safetensors").writeBytes(ByteArray(2))
        ManifestPackGrouper.discoveredVoicesByModelId["phonon-31m-en"] = listOf("Default (US)")
        assertEquals(listOf("Default (US)"), ManifestPackGrouper.getOrResolveVoices("phonon-31m-en", model.absolutePath))

        File(voices, "Zoey (US).safetensors").writeBytes(ByteArray(2))
        val again = ManifestPackGrouper.getOrResolveVoices("phonon-31m-en", model.absolutePath)
        assertTrue(again.contains("Default (US)"))
        assertTrue(again.contains("Zoey (US)"))
        voices.deleteRecursively()
    }
}
