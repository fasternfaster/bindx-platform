package org.bindx.manager.ui

import java.io.File
import org.bindx.manager.ui.components.suiteTotalText
import org.bindx.manager.ui.data.ModelCatalog
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogConfigTest {
    private val assetText = File("src/main/assets/" + ModelCatalog.ASSET).readText()

    private fun err(mutate: (JSONObject) -> Unit): String {
        val o = JSONObject(assetText).also(mutate)
        return runCatching { ModelCatalog.parse(o.toString()) }.exceptionOrNull()?.message.orEmpty()
    }

    @Test
    fun shippedCatalogParsesWithStarterAndSuite() {
        val c = ModelCatalog.parse(assetText)
        assertTrue(c.models.size >= 4)
        val starter = assertNotNull(c.quickStarter).let { c.quickStarter!! }
        assertTrue(starter.highlights.isNotEmpty())
        assertTrue(c.models.contains(starter.model))
        assertEquals(4, c.suite!!.models.size)
        assertTrue(c.models.any { it.id == c.recipeDefaultModelId })
        assertTrue(suiteTotalText(c.suite!!.models).endsWith("GB"))
    }

    @Test
    fun malformedCatalogFailsNamingTheField() {
        assertTrue(runCatching { ModelCatalog.parse("{") }.exceptionOrNull()!!.message!!.contains("not valid JSON"))
        assertTrue(err { it.put("schema_version", 9) }.contains("schema_version"))
        assertTrue(err { it.remove("models") }.contains("\"models\""))
        assertTrue(err { it.getJSONArray("models").getJSONObject(1).remove("download_url") }.contains("models[1].download_url"))
        assertTrue(err { it.getJSONArray("models").getJSONObject(0).put("download_url", "http://x") }.contains("https"))
        assertTrue(err { it.getJSONArray("models").getJSONObject(0).put("task_color", "orange") }.contains("#RRGGBB"))
        assertTrue(err { it.getJSONArray("models").getJSONObject(0).put("tier", "HUGE") }.contains("tier"))
        assertTrue(err { it.getJSONArray("models").getJSONObject(2).put("featured", "yes") }.contains("featured"))
        assertTrue(err { it.getJSONObject("quick_starter").put("model_id", "nope") }.contains("quick_starter.model_id 'nope'"))
        assertTrue(err { it.getJSONObject("suite").getJSONArray("model_ids").put("ghost") }.contains("suite.model_ids[4] 'ghost'"))
        assertTrue(err { it.put("recipe_default_model_id", "ghost") }.contains("recipe_default_model_id"))
        assertTrue(
            err {
                val m = it.getJSONArray("models")
                m.put(JSONObject(m.getJSONObject(0).toString()))
            }.contains("duplicate model id"),
        )
    }

    @Test
    fun catalogModelNamesAndIdsAreNotHardCodedInManagerKotlin() {
        val c = ModelCatalog.parse(assetText)
        val needles = c.models.flatMap { listOf(it.id, it.name) } + c.models.map { it.downloadUrl }
        val src = File("src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue(src.size > 50)
        src.forEach { f ->
            val text = f.readText()
            needles.forEach { n -> assertFalse("'$n' hard-coded in ${f.name}", text.contains("\"$n\"")) }
        }
    }

    @Test
    fun packageModelParsesFilesAndManifest() {
        val json = JSONObject(assetText)
        val models = json.getJSONArray("models")
        val pkgModel = JSONObject().apply {
            put("id", "phonon-31m-pkg")
            put("name", "Phonon 31M Package")
            put("task_tag", "TTS")
            put("task_color", "#10B981")
            put("modality", "TTS")
            put("tier", "NANO")
            put("size_text", "150 MB")
            put("compatibility_badge", "Fast TTS")
            put("featured", true)
            put("description", "Flow-matching TTS package")
            put(
                "package",
                JSONObject().apply {
                    put(
                        "files",
                        org.json.JSONArray().apply {
                            put(
                                JSONObject().apply {
                                    put("path", "flow_lm.onnx")
                                    put("url", "https://huggingface.co/bindx-dev/flow_lm.onnx")
                                    put("size_bytes", 1000L)
                                },
                            )
                            put(
                                JSONObject().apply {
                                    put("path", "voices/voice1.safetensors")
                                    put("url", "https://huggingface.co/bindx-dev/voice1.safetensors")
                                    put("size_bytes", 2000L)
                                },
                            )
                        },
                    )
                    put(
                        "manifest",
                        JSONObject().apply {
                            put("manifest_version", 1)
                            put("id", "phonon-31m-pkg")
                            put("display_name", "Phonon 31M Package")
                            put("modality", "TTS")
                            put("engine", "PHONON_ONNX")
                        },
                    )
                },
            )
        }
        models.put(pkgModel)

        val config = ModelCatalog.parse(json.toString())
        val parsed = config.models.first { it.id == "phonon-31m-pkg" }
        assertTrue(parsed.isPackage)
        assertEquals(2, parsed.packageFiles.size)
        assertEquals("flow_lm.onnx", parsed.packageFiles[0].path)
        assertEquals("voices/voice1.safetensors", parsed.packageFiles[1].path)
        assertEquals(2000L, parsed.packageFiles[1].sizeBytes)
        assertEquals("https://huggingface.co/bindx-dev/flow_lm.onnx", parsed.downloadUrl)
        assertNotNull(parsed.manifestJson)
        val manifest = JSONObject(parsed.manifestJson!!)
        assertEquals("PHONON_ONNX", manifest.getString("engine"))
    }

    @Test
    fun malformedPackageFilesFailVerification() {
        val nonHttpsErr = err { root ->
            val pkg = JSONObject().apply {
                put("id", "insecure-pkg")
                put("name", "Insecure")
                put("task_tag", "TTS")
                put("task_color", "#10B981")
                put("modality", "TTS")
                put("tier", "NANO")
                put("size_text", "10 MB")
                put("compatibility_badge", "Badge")
                put("featured", false)
                put("description", "Desc")
                put(
                    "package",
                    JSONObject().apply {
                        put(
                            "files",
                            org.json.JSONArray().apply {
                                put(
                                    JSONObject().apply {
                                        put("path", "file.bin")
                                        put("url", "http://insecure.com/file.bin")
                                    },
                                )
                            },
                        )
                    },
                )
            }
            root.getJSONArray("models").put(pkg)
        }
        assertTrue(nonHttpsErr.contains("https"))

        val emptyPathErr = err { root ->
            val pkg = JSONObject().apply {
                put("id", "empty-path-pkg")
                put("name", "Empty")
                put("task_tag", "TTS")
                put("task_color", "#10B981")
                put("modality", "TTS")
                put("tier", "NANO")
                put("size_text", "10 MB")
                put("compatibility_badge", "Badge")
                put("featured", false)
                put("description", "Desc")
                put(
                    "package",
                    JSONObject().apply {
                        put(
                            "files",
                            org.json.JSONArray().apply {
                                put(
                                    JSONObject().apply {
                                        put("path", "   ")
                                        put("url", "https://example.com/file.bin")
                                    },
                                )
                            },
                        )
                    },
                )
            }
            root.getJSONArray("models").put(pkg)
        }
        assertTrue(emptyPathErr.contains("path must be a non-blank string"))
    }
}
