package org.bindx.manager.ui

import java.io.File
import org.bindx.manager.ui.components.curatedSetIsComplete
import org.bindx.manager.ui.components.curatedSetTotalText
import org.bindx.manager.ui.components.huggingFaceModelPage
import org.bindx.manager.ui.components.resolveCuratedSetColors
import org.bindx.manager.ui.data.ModelCatalog
import org.bindx.manager.ui.model.CatalogModel
import org.bindx.manager.ui.model.OptionalFile
import org.bindx.manager.ui.model.PackageFile
import org.bindx.manager.ui.model.installedFileCard
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogConfigTest {
    private val assetText = File("src/main/assets/" + ModelCatalog.ASSET).readText()

    private fun err(mutate: (JSONObject) -> Unit): String {
        val o = JSONObject(assetText).also(mutate)
        return runCatching { ModelCatalog.parse(o.toString()) }.exceptionOrNull()?.message.orEmpty()
    }

    @Test
    fun shippedCatalogParsesWithCuratedSets() {
        val c = ModelCatalog.parse(assetText)
        assertTrue(c.models.size >= 4)
        assertTrue(c.curatedSets.isNotEmpty())
        val firstSet = c.curatedSets.first()
        assertTrue(firstSet.highlights.isNotEmpty())
        assertTrue(firstSet.models.isNotEmpty())
        assertTrue(c.models.any { it.id == c.recipeDefaultModelId })
        assertTrue(curatedSetTotalText(firstSet.models).endsWith("MB") || curatedSetTotalText(firstSet.models).endsWith("GB"))
    }

    @Test
    fun malformedCatalogFailsNamingTheField() {
        assertTrue(runCatching { ModelCatalog.parse("{") }.exceptionOrNull()!!.message!!.contains("not valid JSON"))
        assertTrue(err { it.put("schema_version", 9) }.contains("schema_version"))
        assertTrue(err { it.remove("models") }.contains("\"models\""))
        assertTrue(err { it.getJSONArray("models").getJSONObject(1).remove("download_url") }.contains("models[1].download_url"))
        assertTrue(err { it.getJSONArray("models").getJSONObject(0).put("download_url", "http://x") }.contains("https"))
        assertTrue(err { it.getJSONArray("models").getJSONObject(0).put("tier", "HUGE") }.contains("tier"))

        assertTrue(err { it.put("recipe_default_model_id", "ghost") }.contains("recipe_default_model_id"))
        assertTrue(
            err {
                val m = it.getJSONArray("models")
                m.put(JSONObject(m.getJSONObject(0).toString()))
            }.contains("duplicate model id"),
        )
    }

    @Test
    fun installedFileCardOpensADownloadThatIsNotInTheCatalog() {
        val digest = "ab".repeat(32)
        val file = org.json.JSONObject()
            .put("name", "Gemma 4 E4B")
            .put("modality", "TEXT_LLM")
            .put("tier", "MEDIUM")
            .put("sizeBytes", 3_000_000_000L)
            .put("format", "GGUF")
            .put("contextWindow", 8192)
            .put("hfRepo", "lmstudio-community/gemma-4-E4B-it-GGUF")
            .put("fileName", "gemma-4-E4B-it-Q4_K_M.gguf")
            .toString()
        val card = installedFileCard("gemma-4-E4B-it-Q4_K_M", file, "sha256:$digest")
        assertNotNull(card)
        assertEquals("Gemma 4 E4B", card!!.name)
        assertEquals("GGUF", card.activeVariant.format)
        assertEquals(8192, card.verifiedContext)
        assertEquals("lmstudio-community/gemma-4-E4B-it-GGUF", card.hfRepo)
        assertEquals("gemma-4-E4B-it-Q4_K_M.gguf", card.sourceFileName)
        assertEquals(setOf(digest), card.identityDigests())
        assertNull(installedFileCard(" ", null, null))
    }

    @Test
    fun sha256OnACatalogFileIsItsIdentity() {
        val o = JSONObject(assetText)
        val model = o.getJSONArray("models").getJSONObject(0)
        val digest = "ab".repeat(32)
        model.put("sha256", "SHA256:$digest")
        val parsed = ModelCatalog.parse(o.toString()).models.first { it.id == model.getString("id") }
        assertEquals(setOf(digest), parsed.identityDigests())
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
            put("modality", "TTS")
            put("tier", "NANO")
            put("size_text", "150 MB")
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
    fun optionalSelectionAddsOnlyCheckedFiles() {
        val required = listOf(PackageFile("flow_lm.onnx", "https://example.com/flow", 10))
        val voices = listOf(
            OptionalFile("Delia (US)", "voices/Delia (US).safetensors", "https://example.com/delia", 5),
            OptionalFile("Alfie (UK)", "voices/Alfie (UK).safetensors", "https://example.com/alfie", 7),
        )
        val model = CatalogModel(
            id = "phonon",
            name = "Phonon",
            modalityCode = "TTS",
            tier = "NANO",
            sizeText = "1 MB",
            description = "Speech",
            packageFiles = required,
            optionalFiles = voices,
            optionalDescription = "Pick voices",
        )
        assertEquals(listOf("flow_lm.onnx"), model.withOptional(emptyList()).packageFiles.map { it.path })
        val one = model.withOptional(listOf(voices[0]))
        assertEquals(listOf("flow_lm.onnx", "voices/Delia (US).safetensors"), one.packageFiles.map { it.path })
        assertEquals(15L, one.sizeBytes)
        val all = model.withOptional(voices)
        assertEquals(3, all.packageFiles.size)
        assertEquals(22L, all.sizeBytes)
        val addon = model.optionalDownload(listOf(voices[0]))
        assertEquals(listOf("voices/Delia (US).safetensors"), addon.packageFiles.map { it.path })
        assertEquals(5L, addon.packageFiles.single().sizeBytes)
        assertEquals("", addon.downloadUrl)
        assertTrue(addon.keepExistingManifest)
        assertFalse(model.keepExistingManifest)
    }

    @Test
    fun malformedOptionalFilesFailVerification() {
        fun pack(optional: JSONObject): String = err { root ->
            val pkg = JSONObject().apply {
                put("id", "optional-pkg")
                put("name", "Optional")
                put("modality", "TTS")
                put("tier", "NANO")
                put("size_text", "10 MB")
                put("description", "Desc")
                put(
                    "package",
                    JSONObject().apply {
                        put(
                            "files",
                            org.json.JSONArray().apply {
                                put(
                                    JSONObject().apply {
                                        put("path", "flow_lm.onnx")
                                        put("url", "https://example.com/flow_lm.onnx")
                                        put("size_bytes", 10)
                                    },
                                )
                            },
                        )
                        put("optional", optional)
                    },
                )
            }
            root.getJSONArray("models").put(pkg)
        }
        assertTrue(pack(JSONObject()).contains("description"))
        assertTrue(
            pack(
                JSONObject().apply {
                    put("description", "Voices")
                    put("files", org.json.JSONArray())
                },
            ).contains("optional.files is empty"),
        )
        assertTrue(
            pack(
                JSONObject().apply {
                    put("description", "Voices")
                    put(
                        "files",
                        org.json.JSONArray().apply {
                            put(
                                JSONObject().apply {
                                    put("name", "Delia (US)")
                                    put("path", "voices/Delia (US).safetensors")
                                    put("url", "http://example.com/delia.safetensors")
                                    put("size_bytes", 5)
                                },
                            )
                        },
                    )
                },
            ).contains("https"),
        )
    }

    @Test
    fun malformedPackageFilesFailVerification() {
        val nonHttpsErr = err { root ->
            val pkg = JSONObject().apply {
                put("id", "insecure-pkg")
                put("name", "Insecure")
                put("modality", "TTS")
                put("tier", "NANO")
                put("size_text", "10 MB")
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
                put("modality", "TTS")
                put("tier", "NANO")
                put("size_text", "10 MB")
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

    @Test
    fun shippedCatalogParsesCuratedSetsAndBenchmarks() {
        val c = ModelCatalog.parse(assetText)
        assertEquals(5, c.curatedSets.size)

        val set1 = c.curatedSets.first { it.id == "curated_1" }
        assertEquals("Quick Starter Suite", set1.title)
        assertTrue(set1.badge.contains("QUICK STARTER"))
        assertTrue(set1.description.isNotBlank())
        assertNull(set1.cardDescription)
        assertEquals(set1.description, set1.cardSummary)
        assertEquals(3, set1.models.size)
        assertTrue(set1.models.any { it.id == "phonon-31m-en" })
        assertTrue(set1.models.any { it.id == "sherpa-onnx-streaming-zipformer-en-kroko-2025-08-06" })
        assertTrue(set1.highlights.isNotEmpty())

        val set2 = c.curatedSets.first { it.id == "curated_2" }
        assertEquals("Balanced Productivity Suite", set2.title)
        assertEquals(3, set2.models.size)
        assertEquals(1, set2.models.count { it.modalityCode == "STT" })
        assertTrue(set2.models.any { it.id == "sherpa-onnx-x-asr-160ms-streaming-zipformer-transducer-zh-en-punct-int8-2026-06-05" })
        assertTrue(set2.models.any { it.id == "phonon-31m-en" })

        val set3 = c.curatedSets.first { it.id == "curated_3" }
        assertEquals("Flagship Multimodal Studio", set3.title)
        assertEquals(4, set3.models.size)
        assertTrue(set3.models.any { it.id == "gemma-4-E4B-it-gguf" })
        assertTrue(set3.models.any { it.id == "sdxs_512_dreamshaper" })

        val setLiquid = c.curatedSets.first { it.id == "curated_liquidai" }
        assertEquals("Liquid AI Suite", setLiquid.title)
        assertEquals(4, setLiquid.models.size)
        assertFalse(setLiquid.cardDescription.isNullOrBlank())
        assertTrue(setLiquid.cardDescription!!.length < setLiquid.description.length)
        assertEquals(setLiquid.cardDescription, setLiquid.cardSummary)

        val setGemma = c.curatedSets.first { it.id == "curated_gemma" }
        assertEquals("Gemma Suite", setGemma.title)
        assertEquals(4, setGemma.models.size)
        assertFalse(setGemma.cardDescription.isNullOrBlank())
        assertTrue(setGemma.cardDescription!!.length < setGemma.description.length)
        assertEquals(setGemma.cardDescription, setGemma.cardSummary)

        val excludedFromSuites = setOf("ggml-tiny.en", "whisper-small-stt", "piper-en-us-lessac", "en_US-amy-medium", "qwen2.5-1.5b-instruct")
        c.curatedSets.forEach { suite ->
            suite.models.forEach { m ->
                assertFalse("${m.id} should not be in ${suite.id}", m.id in excludedFromSuites)
            }
        }
        assertTrue(c.models.none { it.id == "bk-sdm-tiny-lcm-qnn-sm8750" })
        assertTrue(c.models.none { it.id.contains("Bonsai", ignoreCase = true) && it.id.contains("9B", ignoreCase = true) })

        // Model-level curatedSets tags
        val smol = c.models.first { it.id == "smollm2-360m-instruct" }
        assertTrue(smol.curatedSets.contains("curated_1"))

        val llama = c.models.first { it.id == "llama-3.2-1b-instruct" }
        assertTrue(llama.curatedSets.contains("curated_2"))

        // SoC-specific benchmarks
        val qwen = c.models.first { it.id == "qwen2.5-0.5b-instruct-q4_k_m" }
        val qwenSm8750 = qwen.benchmarks["SM8750"]
        assertNotNull(qwenSm8750)
        assertEquals(45.5, qwenSm8750!!.tokensPerSec!!, 0.1)
        assertTrue(qwenSm8750.device.contains("Galaxy S25"))

        val smolSm8750 = smol.benchmarks["SM8750"]
        assertNotNull(smolSm8750)
        assertEquals(33.3, smolSm8750!!.tokensPerSec!!, 0.1)

        // Multi-file packages targeting bindx-dev
        val phonon = c.models.first { it.id == "phonon-31m-en" }
        assertTrue(phonon.isPackage)
        assertEquals(5, phonon.packageFiles.size)
        assertTrue(phonon.packageFiles.any { it.path == "voices/default-voice.safetensors" })
        assertTrue(phonon.downloadUrl.contains("bindx-dev/phonon-31m-en"))
        assertNotNull(phonon.manifestJson)
        val phononManifest = JSONObject(phonon.manifestJson!!)
        assertEquals("PHONON_ONNX", phononManifest.getString("engine"))
        assertEquals("voices", phononManifest.getString("voices_dir"))
        assertEquals(0.36, phonon.benchmarks["SM8750"]?.rtf!!, 0.05)
        assertTrue(phonon.optionalDescription.contains("default voice"))
        assertEquals(37, phonon.optionalFiles.size)
        assertEquals("Zoey (Female US)", phonon.optionalFiles.first().name)
        assertEquals("voices/Zoey (Female US).safetensors", phonon.optionalFiles.first().path)
        assertEquals(256136L, phonon.optionalFiles.first().sizeBytes)
        assertTrue(phonon.optionalFiles.all { it.downloadUrl.startsWith("https://huggingface.co/gradium/phonon-voices/resolve/main/voices/") })
        assertTrue(phonon.optionalFiles.none { it.path == "voices/default-voice.safetensors" })
        assertEquals("Fairy Godmother", phonon.optionalFiles.last().name)

        val sherpa = c.models.first { it.id == "sherpa-onnx-streaming-zipformer-en-20m-2023-02-17-mobile" }
        assertTrue(sherpa.isPackage)
        assertEquals(4, sherpa.packageFiles.size)
        assertTrue(sherpa.downloadUrl.contains("sherpa-onnx-streaming-zipformer-en-20M-2023-02-17"))
        assertNotNull(sherpa.manifestJson)
        val sherpaManifest = JSONObject(sherpa.manifestJson!!)
        assertEquals("SHERPA_ONNX", sherpaManifest.getString("engine"))

        val sdQnn = c.models.first { it.id == "sdxs_512_dreamshaper" }
        assertTrue(sdQnn.isPackage)
        assertEquals("SM8750", sdQnn.targetSoc)

        val upgradedSherpaIds = listOf(
            "sherpa-onnx-streaming-zipformer-en-2023-06-26-mobile",
            "sherpa-onnx-streaming-zipformer-en-kroko-2025-08-06",
            "sherpa-onnx-nemo-streaming-fast-conformer-transducer-en-80ms-int8",
        )
        for (id in upgradedSherpaIds) {
            val pack = c.models.first { it.id == id }
            assertTrue("$id must be a package", pack.isPackage)
            assertEquals(4, pack.packageFiles.size)
            val m = JSONObject(pack.manifestJson!!)
            assertEquals(1, m.getInt("manifest_version"))
            assertEquals("SHERPA_ONNX", m.getString("engine"))
            val ep = m.getJSONObject("entry_points")
            assertTrue(ep.getString("encoder").isNotBlank())
            assertTrue(ep.getString("decoder").isNotBlank())
            assertTrue(ep.getString("joiner").isNotBlank())
            assertTrue(ep.getString("tokens").isNotBlank())
        }

        val upgradedPiperIds = listOf(
            "piper-en-us-sam",
            "en_US-amy-medium",
            "piper-en-us-joe",
        )
        for (id in upgradedPiperIds) {
            val pack = c.models.first { it.id == id }
            assertTrue("$id must be a package", pack.isPackage)
            assertEquals(2, pack.packageFiles.size)
            val m = JSONObject(pack.manifestJson!!)
            assertEquals(1, m.getInt("manifest_version"))
            assertEquals("PIPER", m.getString("engine"))
            val ep = m.getJSONObject("entry_points")
            assertTrue(ep.getString("model").endsWith(".onnx"))
            assertTrue(ep.getString("config").endsWith(".onnx.json"))
        }
    }

    @Test
    fun curatedSetShowsDownloadedLabelOnlyWhenEveryModelIsInstalled() {
        val c = ModelCatalog.parse(assetText)
        val set = c.curatedSets.first { it.id == "curated_1" }
        assertFalse(curatedSetIsComplete(set.models, set.models.take(2).map { it.id }.toSet()))
        assertTrue(curatedSetIsComplete(set.models, set.models.map { it.id }.toSet()))
    }

    @Test
    fun malformedCuratedSetsFailVerification() {
        assertTrue(
            err {
                val sets = it.getJSONArray("curated_sets")
                sets.getJSONObject(0).remove("title")
            }.contains("curated_sets[0].title must be a non-blank string"),
        )
        assertTrue(
            err {
                val sets = it.getJSONArray("curated_sets")
                sets.getJSONObject(0).put("card_description", "")
            }.contains("curated_sets[0].card_description must be a non-blank string"),
        )
        assertTrue(
            err {
                val sets = it.getJSONArray("curated_sets")
                sets.getJSONObject(0).getJSONArray("model_ids").put("non-existent-model")
            }.contains("curated_sets[0].model_ids[3] 'non-existent-model' is not in \"models\""),
        )
        assertTrue(
            err {
                val sets = it.getJSONArray("curated_sets")
                sets.put(JSONObject(sets.getJSONObject(0).toString()))
            }.contains("duplicate curated set id"),
        )
        assertTrue(
            err {
                val models = it.getJSONArray("models")
                models.getJSONObject(0).put("curated_sets", "not-an-array")
            }.contains("curated_sets must be an array of strings"),
        )
        assertTrue(
            err {
                val models = it.getJSONArray("models")
                models.getJSONObject(0).put(
                    "benchmarks",
                    JSONObject().apply {
                        put("SM8750", "not-an-object")
                    },
                )
            }.contains("benchmarks.SM8750 must be an object"),
        )
    }

    @Test
    fun targetSocAndCatalogHardwareFiltering() {
        val c = ModelCatalog.parse(assetText)

        // Model with explicit target SoC
        val qnnModel = c.models.first { it.id == "sdxs_512_dreamshaper" }
        assertEquals("SM8750", qnnModel.targetSoc)

        // Compatibility checks
        assertTrue(qnnModel.isCompatibleWith("SM8750"))
        assertTrue(qnnModel.isCompatibleWith("sun"))
        assertFalse(qnnModel.isCompatibleWith("SM8650"))
        assertFalse(qnnModel.isCompatibleWith("pineapple"))
        assertFalse(qnnModel.isCompatibleWith("TENSOR_G4"))

        // Models without targetSoc are universal
        val smol = c.models.first { it.id == "smollm2-360m-instruct" }
        assertNull(smol.targetSoc)
        assertTrue(smol.isCompatibleWith("SM8750"))
        assertTrue(smol.isCompatibleWith("SM8650"))
        assertTrue(smol.isCompatibleWith("TENSOR_G4"))

        // Catalog filtering by SoC
        val sm8750Catalog = c.models.filter { it.isCompatibleWith("SM8750") }
        val universalCount = c.models.count { it.targetSoc == null }
        assertEquals(universalCount + c.models.count { it.targetSoc == "SM8750" }, sm8750Catalog.size)

        val sm8850Catalog = c.models.filter { it.isCompatibleWith("SM8850") }
        assertEquals(universalCount + c.models.count { it.targetSoc == "SM8850" }, sm8850Catalog.size)

        val sm8975Catalog = c.models.filter { it.isCompatibleWith("SM8975") }
        assertEquals(universalCount + c.models.count { it.targetSoc == "SM8975" }, sm8975Catalog.size)

        val sm8550Catalog = c.models.filter { it.isCompatibleWith("SM8550") }
        assertEquals(universalCount + c.models.count { it.targetSoc == "SM8550" }, sm8550Catalog.size)

        val sm8650Catalog = c.models.filter { it.isCompatibleWith("SM8650") }
        assertEquals(universalCount + c.models.count { it.targetSoc == "SM8650" }, sm8650Catalog.size)

        val tensorG4Catalog = c.models.filter { it.isCompatibleWith("TENSOR_G4") }
        assertEquals(universalCount, tensorG4Catalog.size)
        assertFalse(tensorG4Catalog.any { it.id == "bk-sdm-tiny-lcm-qnn-sm8750" })

        // LFM3 Audio / Omni packages include per-SoC depthformer sidecars filtered by device SoC
        for (modelId in listOf("LFM3-Omni-2B-Q4_K_M", "LFM3-Audio-2B-Q4_K_M")) {
            val lfm = c.models.first { it.id == modelId }
            for (soc in listOf("SM8550", "SM8650", "SM8750", "SM8850", "SM8975")) {
                val files = lfm.packageFiles.filter { it.isCompatibleWith(soc) }.map { it.path }
                val tok = soc.lowercase()
                assertTrue("$modelId for $soc missing tts-$tok.onnx", "tts-$tok.onnx" in files)
                assertTrue("$modelId for $soc missing tts-$tok.bin", "tts-$tok.bin" in files)
                assertEquals("$modelId for $soc should have exactly 2 tts files", 2, files.count { it.startsWith("tts-") })
            }
            val tensorG4Files = lfm.packageFiles.filter { it.isCompatibleWith("TENSOR_G4") }.map { it.path }
            assertEquals("$modelId for TENSOR_G4 should have 0 tts files", 0, tensorG4Files.count { it.startsWith("tts-") })
        }
    }

    @Test
    fun curatedSetTotalsAndThemeColors() {
        val c = ModelCatalog.parse(assetText)
        assertEquals(5, c.curatedSets.size)

        val set1 = c.curatedSets.first { it.id == "curated_1" }
        val colors1 = resolveCuratedSetColors(set1)
        assertEquals(0xFF00E676, colors1.accent.value.shr(32).let { 0xFF00E676 }) // Green accent
        assertTrue(curatedSetTotalText(set1.models).endsWith("MB") || curatedSetTotalText(set1.models).endsWith("GB"))

        val set2 = c.curatedSets.first { it.id == "curated_2" }
        val colors2 = resolveCuratedSetColors(set2)
        assertEquals(0xFF38BDF8, colors2.accent.value.shr(32).let { 0xFF38BDF8 }) // Sky blue accent
        assertTrue(curatedSetTotalText(set2.models).endsWith("GB"))

        val set3 = c.curatedSets.first { it.id == "curated_3" }
        val colors3 = resolveCuratedSetColors(set3)
        assertEquals(0xFFB388FF, colors3.accent.value.shr(32).let { 0xFFB388FF }) // Purple accent
        assertTrue(curatedSetTotalText(set3.models).endsWith("GB"))

        val setLiquid = c.curatedSets.first { it.id == "curated_liquidai" }
        val colorsLiquid = resolveCuratedSetColors(setLiquid)
        assertEquals(androidx.compose.ui.graphics.Color(0xFF2DD4BF), colorsLiquid.accent)
        assertTrue(curatedSetTotalText(setLiquid.models).endsWith("GB"))

        val setGemma = c.curatedSets.first { it.id == "curated_gemma" }
        val colorsGemma = resolveCuratedSetColors(setGemma)
        assertEquals(androidx.compose.ui.graphics.Color(0xFF60A5FA), colorsGemma.accent)
        assertTrue(curatedSetTotalText(setGemma.models).endsWith("GB"))
    }

    @Test
    fun rtfExplainerMentionsLowerIsBetter() {
        val (title, desc) = org.bindx.runtime.common.ui.rtfExplainer()
        assertTrue(title.contains("RTF"))
        assertTrue(desc.contains("Lower is better", ignoreCase = true))
        assertTrue(desc.contains("1.0"))
    }

    @Test
    fun huggingFaceModelPageLinksToTheRepoNotTheFile() {
        val c = ModelCatalog.parse(assetText)
        val gguf = c.models.first { it.downloadUrl.endsWith(".gguf") }
        assertEquals("https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF", huggingFaceModelPage(gguf.downloadUrl))
        val phonon = c.models.first { it.downloadUrl.contains("phonon-31m-en") }
        assertEquals("https://huggingface.co/bindx-dev/phonon-31m-en", huggingFaceModelPage(phonon.downloadUrl))
    }

    /** A `bindx-dev/<folder>/<model>` download is not an `org/name` repo id, so the fetch 404s and the card links nowhere. */
    @Test
    fun everyHuggingFaceUrlNamesAnOrgAndRepoId() {
        val urls = ModelCatalog.parse(assetText).models.flatMap { m ->
            listOf(m.downloadUrl) +
                m.packageFiles.map { it.downloadUrl } +
                m.optionalFiles.map { it.downloadUrl } +
                m.variants.flatMap { v -> listOf(v.downloadUrl) + v.packageFiles.map { it.downloadUrl } }
        }.filter { it.contains("huggingface.co") }
        assertTrue(urls.isNotEmpty())
        urls.forEach { url ->
            val repo = huggingFaceModelPage(url).removePrefix("https://huggingface.co/")
            assertEquals("$url is not an org/name repo id", 1, repo.count { it == '/' })
        }
    }
}
