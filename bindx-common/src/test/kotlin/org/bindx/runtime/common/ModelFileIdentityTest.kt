package org.bindx.runtime.common

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelFileIdentityTest {
    private val gemma = "a".repeat(64)
    private val other = "b".repeat(64)

    @Test
    fun normalizeAcceptsTheLfsOidForm() {
        assertEquals(gemma, ModelFileIdentity.normalizeSha256("sha256:$gemma"))
        assertEquals(gemma, ModelFileIdentity.normalizeSha256("\"${gemma.uppercase()}\""))
        assertNull(ModelFileIdentity.normalizeSha256("gemma-4-E4B-it-gguf"))
        assertNull(ModelFileIdentity.normalizeSha256(""))
    }

    @Test
    fun sha256OfBytesIsStable() {
        val hex = ModelFileIdentity.sha256Hex(ByteArrayInputStream("bindx".toByteArray()))
        assertEquals("057fbdd35378b26b1af609863b837652730479d187bf516d3638bfec010b72ca", hex)
        assertEquals(hex, ModelFileIdentity.normalizeSha256("sha256:$hex"))
    }

    @Test
    fun catalogMatchIgnoresTheName() {
        val catalog = listOf(
            "gemma-4-E4B-it-gguf" to setOf("sha256:$gemma"),
            "other" to setOf(other),
        )
        assertEquals(
            setOf("gemma-4-E4B-it-gguf"),
            ModelFileIdentity.matchingCatalogIds(listOf(gemma), catalog),
        )
        assertTrue(ModelFileIdentity.matchingCatalogIds(listOf("gemma-4-E4B-it-Q4_K_M"), catalog).isEmpty())
    }

    @Test
    fun repoFromAResolveUrlKeepsTheAuthorAndName() {
        val url = "https://huggingface.co/lmstudio-community/gemma-4-E4B-it-GGUF/resolve/main/gemma-4-E4B-it-Q4_K_M.gguf"
        assertEquals("lmstudio-community/gemma-4-E4B-it-GGUF", ModelFileIdentity.repoFromDownloadUrl(url))
        assertEquals("", ModelFileIdentity.repoFromDownloadUrl("https://example.com/file.gguf"))
    }

    @Test
    fun weightNamesAreTheFilesHuggingFacePublishes() {
        assertTrue(ModelFileIdentity.isWeightName("gemma-4-E4B-it-Q4_K_M.gguf"))
        assertTrue(ModelFileIdentity.isWeightName("encoder.int8.onnx"))
        assertTrue(!ModelFileIdentity.isWeightName("tokenizer.json"))
    }
}
