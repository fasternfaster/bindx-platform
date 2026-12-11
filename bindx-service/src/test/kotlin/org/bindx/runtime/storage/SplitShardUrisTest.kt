package org.bindx.runtime.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SplitShardUrisTest {
    @Test
    fun fileUriKeepsTheFolderAndAdvancesTheShard() {
        val primary =
            "file:///sdcard/Documents/LLM%20Models/Qwen4-35B-A3B-UD-IQ2_XS/Qwen4-35B-A3B-UD-IQ2_XS-00001-of-00002.gguf"
        val siblings = SplitShardUris.siblingUris(primary)
        assertEquals(
            listOf(
                "file:///sdcard/Documents/LLM%20Models/Qwen4-35B-A3B-UD-IQ2_XS/Qwen4-35B-A3B-UD-IQ2_XS-00002-of-00002.gguf",
            ),
            siblings,
        )
    }

    @Test
    fun contentUriReplacesOnlyTheShardFileName() {
        val primary =
            "content://com.android.externalstorage.documents/tree/primary%3ADocuments/document/" +
                "primary%3ADocuments%2FLLM%20Models%2FQwen4-35B-A3B-UD-IQ2_XS%2FQwen4-35B-A3B-UD-IQ2_XS-00001-of-00002.gguf"
        val siblings = SplitShardUris.siblingUris(primary)
        assertEquals(1, siblings.size)
        assertTrue(siblings[0].contains("%20"))
        assertTrue(siblings[0].endsWith("Qwen4-35B-A3B-UD-IQ2_XS-00002-of-00002.gguf"))
        assertTrue(siblings[0].contains("%2FLLM%20Models%2FQwen4-35B-A3B-UD-IQ2_XS%2F"))
    }

    @Test
    fun threePartsStayInOrder() {
        val primary = "file:///models/pack/model-00001-of-00003.gguf"
        assertEquals(
            listOf(
                "file:///models/pack/model-00002-of-00003.gguf",
                "file:///models/pack/model-00003-of-00003.gguf",
            ),
            SplitShardUris.siblingUris(primary),
        )
    }

    @Test
    fun aSingleGgufHasNoSiblings() {
        assertTrue(SplitShardUris.siblingUris("file:///models/qwen.gguf").isEmpty())
    }

    @Test
    fun aLaterShardIsNotThePrimary() {
        val error = runCatching {
            SplitShardUris.siblingUris("file:///models/model-00002-of-00002.gguf")
        }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
    }
}
