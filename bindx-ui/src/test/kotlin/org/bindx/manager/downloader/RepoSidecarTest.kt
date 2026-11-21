package org.bindx.manager.downloader

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class RepoSidecarTest {
    @Test
    fun aMatchKeepsTheExistingSidecarFields() {
        val existing = """{"id":"gemma","display_name":"Gemma","modality":"TEXT_LLM"}"""
        val merged = JSONObject(
            RepoSidecar.merge(
                existing,
                "acme/gemma",
                "https://huggingface.co/acme/gemma/resolve/main/a.gguf",
                "gemma",
                "a.gguf",
            ),
        )
        assertEquals("gemma", merged.getString("id"))
        assertEquals("Gemma", merged.getString("display_name"))
        assertEquals("TEXT_LLM", merged.getString("modality"))
        assertEquals("acme/gemma", merged.getString("hf_repo"))
        assertEquals("https://huggingface.co/acme/gemma/resolve/main/a.gguf", merged.getString("download_url"))
        assertFalse(merged.has("entry_points"))
    }

    @Test
    fun aMissingSidecarRecordsTheWeightName() {
        val merged = JSONObject(
            RepoSidecar.merge(
                null,
                "acme/gemma",
                "https://huggingface.co/acme/gemma/resolve/main/a.gguf",
                "gemma",
                "a.gguf",
            ),
        )
        assertEquals(1, merged.getInt("manifest_version"))
        assertEquals("gemma", merged.getString("id"))
        assertEquals("a.gguf", merged.getJSONObject("entry_points").getString("model"))
        assertEquals("acme/gemma", merged.getString("hf_repo"))
    }
}
