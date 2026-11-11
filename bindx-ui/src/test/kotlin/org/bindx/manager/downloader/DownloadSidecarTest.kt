package org.bindx.manager.downloader

import org.bindx.manager.ui.model.CatalogModel
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadSidecarTest {
    @Test
    fun aDownloadSidecarKeepsTheRepoFromTheUrl() {
        val model = CatalogModel(
            id = "qwen",
            name = "Qwen",
            modalityCode = "TEXT_LLM",
            tier = "NANO",
            sizeText = "1 MB",
            description = "",
            downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf",
        )
        val json = JSONObject(downloadSidecarJson(model))
        assertEquals("Qwen/Qwen2.5-0.5B-Instruct-GGUF", json.getString("hf_repo"))
        assertEquals(model.downloadUrl, json.getString("download_url"))
    }
}
