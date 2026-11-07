package org.bindx.manager.ui

import org.bindx.manager.ui.components.RecipeSetup
import org.bindx.manager.ui.data.ModelCatalog
import org.bindx.manager.ui.model.CatalogModel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadModelIntentTest {

    @Test
    fun parsePackagePayloadSingleFile() {
        val json = JSONObject().apply {
            put("id", "custom-model-1")
            put("name", "Custom Model 1")
            put("modality", "TEXT_LLM")
            put("tier", "STANDARD")
            put("download_url", "https://huggingface.co/custom/model.gguf")
            put("size_text", "500 MB")
        }.toString()

        val parsed = ModelCatalog.parsePackagePayload(json)
        assertNotNull(parsed)
        assertEquals("custom-model-1", parsed!!.id)
        assertEquals("Custom Model 1", parsed.name)
        assertEquals("TEXT_LLM", parsed.modalityCode)
        assertEquals("STANDARD", parsed.tier)
        assertEquals("https://huggingface.co/custom/model.gguf", parsed.downloadUrl)
        assertTrue(parsed.packageFiles.isEmpty())
        assertNull(parsed.manifestJson)
    }

    @Test
    fun parsePackagePayloadMultiFilePackage() {
        val files = JSONArray().apply {
            put(
                JSONObject().apply {
                    put("path", "model.onnx")
                    put("url", "https://huggingface.co/custom/model.onnx")
                    put("size_bytes", 1024L)
                },
            )
            put(
                JSONObject().apply {
                    put("path", "tokens.txt")
                    put("url", "https://huggingface.co/custom/tokens.txt")
                    put("size_bytes", 256L)
                },
            )
        }
        val manifest = JSONObject().apply {
            put("schema_version", 1)
            put("type", "phonon-tts")
        }
        val packageObj = JSONObject().apply {
            put("files", files)
            put("manifest", manifest)
        }
        val json = JSONObject().apply {
            put("id", "phonon-custom")
            put("name", "Phonon Custom TTS")
            put("modality", "TTS")
            put("package", packageObj)
        }.toString()

        val parsed = ModelCatalog.parsePackagePayload(json)
        assertNotNull(parsed)
        assertEquals("phonon-custom", parsed!!.id)
        assertEquals("TTS", parsed.modalityCode)
        assertEquals(2, parsed.packageFiles.size)
        assertEquals("model.onnx", parsed.packageFiles[0].path)
        assertEquals("tokens.txt", parsed.packageFiles[1].path)
        assertTrue(parsed.isPackage)
        assertNotNull(parsed.manifestJson)
        assertTrue(parsed.manifestJson!!.contains("phonon-tts"))
    }

    @Test
    fun parsePackagePayloadInvalidJsonReturnsNull() {
        assertNull(ModelCatalog.parsePackagePayload("not json"))
        assertNull(ModelCatalog.parsePackagePayload(""))
        assertNull(ModelCatalog.parsePackagePayload("{}"))
    }

    @Test
    fun recipeSetupMatchesDynamicPayloadModel() {
        val payloadJson = JSONObject().apply {
            put("id", "dynamic-model")
            put("name", "Dynamic Model")
            put("download_url", "https://example.com/model.gguf")
        }.toString()
        val payloadModel = ModelCatalog.parsePackagePayload(payloadJson)
        assertNotNull(payloadModel)

        val catalog = listOf<CatalogModel>(payloadModel!!)
        val matched = RecipeSetup.match(catalog, "dynamic-model")
        assertNotNull(matched)
        assertEquals("dynamic-model", matched!!.id)
        assertEquals("Dynamic Model", matched.name)
    }
}
