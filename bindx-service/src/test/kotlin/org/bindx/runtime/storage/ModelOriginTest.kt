package org.bindx.runtime.storage

import org.junit.Assert.assertEquals
import org.junit.Test

class ModelOriginTest {
    @Test
    fun aSidecarKeepsTheRepoAndTheWeightName() {
        val json = """
            {
              "id": "lmstudio-community-gemma-4-E4B-it-GGUF",
              "hf_repo": "lmstudio-community/gemma-4-E4B-it-GGUF",
              "download_url": "https://huggingface.co/lmstudio-community/gemma-4-E4B-it-GGUF/resolve/main/gemma-4-E4B-it-Q4_K_M.gguf",
              "entry_points": {"model": "gemma-4-E4B-it-Q4_K_M.gguf"}
            }
        """.trimIndent()
        val origin = ModelOrigin.parse(json)
        assertEquals("lmstudio-community/gemma-4-E4B-it-GGUF", origin.hfRepo)
        assertEquals("gemma-4-E4B-it-Q4_K_M.gguf", origin.fileName)
    }

    @Test
    fun aDownloadUrlAloneIsTheRepo() {
        val json = """{"download_url":"https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf"}"""
        assertEquals("Qwen/Qwen2.5-0.5B-Instruct-GGUF", ModelOrigin.parse(json).hfRepo)
    }

    @Test
    fun anOldSidecarHasNoRepo() {
        val origin = ModelOrigin.parse("""{"id":"gemma","display_name":"Gemma"}""")
        assertEquals("", origin.hfRepo)
        assertEquals("", origin.fileName)
    }
}
