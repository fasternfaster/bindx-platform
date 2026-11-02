package org.bindx.runtime.service

import java.nio.file.Files
import org.bindx.core.Modality
import org.bindx.runtime.data.db.LocalModelEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SttEngineResolverTest {
    private fun stt(id: String, uri: String) = LocalModelEntity(
        modelId = id, displayName = id, modality = Modality.STT, tier = "NANO",
        contextWindow = 0, fileUriString = uri, sizeBytes = 1L, isAvailable = true,
    )

    @Test
    fun modeComesFromTheModelFiles() {
        val pack = Files.createTempDirectory("pack").toFile()
        java.io.File(pack, "tokens.txt").writeText("a 0")
        assertEquals("streaming", SttEngineResolver.detect(stt("a", pack.absolutePath))?.sttMode)
        assertEquals("batch", SttEngineResolver.detect(stt("b", "file:///m/model.bin"))?.sttMode)
        pack.deleteRecursively()
    }

    @Test
    fun unknownFilesGiveNoModeEvenWithAStreamingSoundingName() {
        val empty = Files.createTempDirectory("empty").toFile()
        assertNull(SttEngineResolver.detect(stt("sherpa-zipformer-streaming", empty.absolutePath)))
        empty.deleteRecursively()
    }
}
