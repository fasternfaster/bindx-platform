package org.bindx.manager.marketplace

import org.bindx.manager.ui.model.CatalogModel
import org.bindx.manager.ui.model.PackageFile
import org.junit.Assert.assertEquals
import org.junit.Test

class ExactDownloadBytesTest {
    @Test
    fun aSizeLabelIsNotAnExactLength() {
        val joe = CatalogModel(
            id = "piper-en-us-joe",
            name = "Piper Voice Joe (en_US)",
            modalityCode = "TTS",
            tier = "NANO",
            sizeText = "62 MB",
            description = "",
            downloadUrl = "https://huggingface.co/rhasspy/piper-voices/resolve/main/en/en_US/joe/medium/en_US-joe-medium.onnx",
        )
        assertEquals(0L, HubSearch.exactDownloadBytes(joe))
        assertEquals(62L * 1024L * 1024L, HubSearch.catalogBytes(joe))
    }

    @Test
    fun listedFileSizesStayExact() {
        val model = CatalogModel(
            id = "pack",
            name = "Pack",
            modalityCode = "TTS",
            tier = "NANO",
            sizeText = "1 MB",
            description = "",
            downloadUrl = "https://example.com/voice.onnx",
            packageFiles = listOf(
                PackageFile("voice.onnx", "https://example.com/voice.onnx", 63_221_984L),
                PackageFile("voice.onnx.json", "https://example.com/voice.onnx.json", 5465L),
            ),
        )
        assertEquals(63_221_984L + 5465L, HubSearch.exactDownloadBytes(model))
    }
}
