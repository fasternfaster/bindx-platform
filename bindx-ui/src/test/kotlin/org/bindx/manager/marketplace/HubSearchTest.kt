package org.bindx.manager.marketplace

import kotlinx.coroutines.runBlocking
import org.bindx.manager.ui.model.CatalogModel
import org.bindx.manager.ui.model.ModelVariant
import org.bindx.manager.ui.model.PackageFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HubSearchTest {
    private val soc = "SM8750"
    private val twelveGig = 12L * 1024 * 1024 * 1024

    @Test
    fun oneQueryUsesTheSelectedModalityAndFormat() {
        val textBrowse = HubSearch.pageUrl(LiveQuery(search = ""))
        assertTrue(textBrowse.contains("pipeline_tag=text-generation"))
        assertTrue(textBrowse.contains("filter=gguf"))
        assertTrue(textBrowse.contains("sort=downloads"))
        assertTrue(textBrowse.contains("direction=-1"))
        assertTrue(textBrowse.contains("limit=25"))
        assertTrue(textBrowse.contains("full=true"))
        assertTrue(LiveQuery().compatibleOnly)
        assertFalse(textBrowse.contains("whisper.cpp"))
        assertFalse(textBrowse.contains("image-text-to-text"))

        val textSearch = HubSearch.pageUrl(LiveQuery(search = "qwen"))
        assertFalse(textSearch.contains("pipeline_tag="))
        assertTrue(textSearch.contains("filter=gguf"))
        assertTrue(textSearch.contains("search=qwen"))

        val litert = HubSearch.pageUrl(LiveQuery(format = LiveFormat.LITERT))
        assertTrue(litert.contains("pipeline_tag=text-generation"))
        assertTrue(litert.contains("filter=litertlm"))

        val lfm3 = HubSearch.pageUrl(
            LiveQuery(modality = LiveModality.TTS, format = LiveFormat.LFM3, search = "omni"),
        )
        assertTrue(lfm3.contains("pipeline_tag=text-to-speech"))
        assertTrue(lfm3.contains("filter=gguf"))
        assertTrue(lfm3.contains("search=LFM3+omni"))

        val all = HubSearch.pageUrl(LiveQuery(modality = LiveModality.VISION, format = LiveFormat.ALL))
        assertTrue(all.contains("pipeline_tag=image-text-to-text"))
        assertFalse(all.contains("filter="))

        val multiLfm3 = HubSearch.pageUrl(LiveQuery(modality = LiveModality.VISION, format = LiveFormat.LFM3))
        assertTrue(multiLfm3.contains("pipeline_tag=any-to-any"))
        assertTrue(multiLfm3.contains("filter=gguf"))
        assertTrue(multiLfm3.contains("search=LFM3"))
        assertFalse(multiLfm3.contains("image-text-to-text"))
    }

    @Test
    fun authorSlashRepoQueryEmitsAuthorAndRepoSearchParams() {
        val url = HubSearch.pageUrl(LiveQuery(search = "LiquidAI/LFM3-1.7B-GGUF"))
        assertTrue(url.contains("author=LiquidAI"))
        assertTrue(url.contains("search=LFM3-1.7B-GGUF"))
        assertFalse(url.contains("search=LiquidAI"))
        assertFalse(url.contains("pipeline_tag="))
        assertFalse(url.contains("filter="))

        val urls = HubSearch.pageUrls(LiveQuery(search = "litert-community/gemma-4-E2B-it-litert-lm"))
        assertEquals(2, urls.size)
        assertEquals("https://huggingface.co/api/models/litert-community/gemma-4-E2B-it-litert-lm", urls[0])
    }

    @Test
    fun litertFormatFansOutAcrossHyphenatedAndLegacyTags() {
        val urls = HubSearch.pageUrls(LiveQuery(format = LiveFormat.LITERT, search = "gemma"))
        assertEquals(2, urls.size)
        assertTrue(urls[0].contains("filter=litert-lm"))
        assertTrue(urls[1].contains("filter=litertlm"))
        assertFalse(urls[0].contains("pipeline_tag="))
        assertFalse(urls[1].contains("pipeline_tag="))
    }

    @Test
    fun parseListAcceptsSingleRepoJsonWithNullPipelineTag() {
        val json = """
            {
              "id": "litert-community/gemma-4-E2B-it-litert-lm",
              "downloads": 1234,
              "likes": 56,
              "pipeline_tag": null,
              "tags": ["litert-lm"],
              "siblings": [{"rfilename": "gemma-4-E2B-it.litertlm"}]
            }
        """.trimIndent()
        val parsed = HubSearch.parseList(json)
        assertEquals(1, parsed.size)
        assertEquals("litert-community/gemma-4-E2B-it-litert-lm", parsed[0].id)
        assertEquals("", parsed[0].pipelineTag)
        assertEquals(listOf("gemma-4-E2B-it.litertlm"), parsed[0].files)
    }

    @Test
    fun mmprojSidecarIsNeverShownAsStandaloneQuantWhenWeightExceedsRam() {
        val repo = "unsloth/gemma-4-26B-A4B-it-GGUF"
        val sizes = mapOf(
            "mmproj-F16.gguf" to 440L * 1024 * 1024,
            "gemma-4-26B-A4B-it-Q4_K_M.gguf" to 16L * 1024 * 1024 * 1024,
        )
        val model = CatalogModel(
            id = "unsloth-gemma-4-26B",
            name = "gemma-4-26B",
            modalityCode = "TEXT_LLM",
            tier = "",
            sizeText = "",
            description = "",
            hfRepo = repo,
        )
        val kept = HubSearch.retainClassified(
            model = model,
            sizes = sizes,
            deviceSoc = soc,
            ramBytes = twelveGig,
            includeExcluded = true,
        ) { path ->
            if (path.contains("mmproj")) WeightClass(WeightKind.UNKNOWN) else WeightClass(WeightKind.TEXT_MODEL)
        }
        assertNotNull(kept)
        assertTrue(kept!!.variants.none { it.downloadUrl.contains("mmproj", ignoreCase = true) })
        assertTrue(kept.variants.any { it.downloadUrl.contains("gemma-4-26B", ignoreCase = true) })
    }

    @Test
    fun phononTtsRepoBuildsDownloadableOnnxPackage() {
        val item = HubListItem(
            id = "bindx-dev/phonon-31m-en",
            downloads = 100,
            likes = 10,
            pipelineTag = "text-to-speech",
            files = listOf(
                "flow_lm.onnx",
                "mimi_decoder.onnx",
                "tokenizer.json",
                "config.json",
                "voices/default-voice.safetensors",
            ),
        )
        val model = HubSearch.toCatalog(item, soc, verified = false)
        assertEquals("https://huggingface.co/bindx-dev/phonon-31m-en/resolve/main/flow_lm.onnx", model.downloadUrl)
        assertEquals(1, model.variants.size)
        val variant = model.variants.single()
        assertEquals("Phonon", variant.quant)
        assertEquals("ONNX", variant.format)
        assertEquals(5, variant.packageFiles.size)
        assertTrue(variant.packageFiles.any { it.path == "voices/default-voice.safetensors" })
    }

    @Test
    fun nextLinkIsTheFollowingPage() {
        val header = "<https://huggingface.co/api/models?cursor=abc>; rel=\"next\""
        assertEquals("https://huggingface.co/api/models?cursor=abc", HubSearch.nextUrl(header))
        assertEquals(null, HubSearch.nextUrl(null))
    }

    @Test
    fun aPackageLargerThanRamWarnsWithoutBlockingAnEqualSize() {
        val twelve = 12L * 1024 * 1024 * 1024
        assertTrue(HubSearch.overDeviceRam(twelve + 1, twelve))
        assertFalse(HubSearch.overDeviceRam(twelve, twelve))
        assertFalse(HubSearch.overDeviceRam(0L, twelve))
        assertFalse(HubSearch.overDeviceRam(twelve, 0L))
    }

    @Test
    fun quantChoicesMarkMemoryAndUnknownNames() {
        val record = HubModelRecord(
            repoId = "Qwen/Qwen2.5-0.5B-Instruct-GGUF",
            architecture = "qwen2",
            files = listOf(
                "qwen2.5-0.5b-instruct-q4_k_m.gguf",
                "qwen2.5-0.5b-instruct-q8_0.gguf",
                "model-4bit.gguf",
                "README.md",
            ),
            fileSizes = mapOf("qwen2.5-0.5b-instruct-q8_0.gguf" to 20L * 1024 * 1024 * 1024),
        )
        val choices = ModalityCompatibility.downloadChoices(record, soc, twelveGig)
        assertTrue(choices.first { it.label.contains("q4_k_m") }.loads)
        val q8 = choices.first { it.label.contains("q8_0") }
        assertFalse(q8.loads)
        assertEquals("larger than this phone's memory", q8.note)
        val odd = choices.first { it.label == "model-4bit.gguf" }
        assertFalse(odd.loads)
        assertEquals("quant name is not one this runtime opens", odd.note)
        val marks = ModalityCompatibility.fileMarks(record, soc, twelveGig)
        assertEquals("not a file this runtime opens", marks.first { it.path == "README.md" }.note)
    }

    @Test
    fun visionChoiceDownloadsTheProjectorWithTheQuant() {
        val record = HubModelRecord(
            repoId = "acme/qwen2-vl",
            pipelineTag = "image-text-to-text",
            architecture = "qwen2vl",
            files = listOf("qwen2vl-q4_k_m.gguf", "mmproj-qwen2vl-f16.gguf"),
        )
        val choice = ModalityCompatibility.downloadChoices(record, soc).single { it.loads }
        assertEquals(ModalityCompatibility.VISION, choice.modality)
        assertEquals(listOf("qwen2vl-q4_k_m.gguf", "mmproj-qwen2vl-f16.gguf"), choice.paths)
    }

    @Test
    fun pageUsesFilenamesOnTheListAndMarksCatalogRepos() = runBlocking {
        val qwenId = "Qwen/Qwen2.5-0.5B-Instruct-GGUF"
        val body = """
            [{
              "id":"$qwenId",
              "downloads":10,
              "likes":2,
              "pipeline_tag":"text-generation",
              "siblings":[
                {"rfilename":"qwen2.5-0.5b-instruct-q4_k_m.gguf"},
                {"rfilename":"qwen2.5-0.5b-instruct-q8_0.gguf"},
                {"rfilename":"mmproj-qwen.gguf"},
                {"rfilename":"README.md"}
              ]
            }]
        """.trimIndent()
        val requested = mutableListOf<String>()
        val page = HuggingFaceMarketplace.fetchLivePage(
            url = HubSearch.pageUrl(LiveQuery()),
            deviceSoc = soc,
            verifiedRepos = setOf(qwenId),
            fetchPage = { url ->
                requested += url
                body to "<https://huggingface.co/api/models?cursor=next>; rel=\"next\""
            },
        )
        assertEquals(listOf(HubSearch.pageUrl(LiveQuery())), requested)
        val model = page.models.single()
        assertTrue(model.verified)
        assertEquals(qwenId, model.hfRepo)
        assertEquals("Q4_K_M", model.variants.first { it.isDefault }.quant)
        assertEquals(listOf("Q4_K_M", "Q8_0"), model.variants.map { it.quant })
        assertTrue(model.variants.first().packageFiles.single().path.endsWith("mmproj-qwen.gguf"))
        assertFalse(model.confirmDownload)
        assertEquals("https://huggingface.co/api/models?cursor=next", page.nextUrl)
    }

    @Test
    fun aLiveModelOutsideTheCatalogConfirmsTheManifest() = runBlocking {
        val body = """
            [{
              "id":"someone/new-model-gguf",
              "pipeline_tag":"text-generation",
              "siblings":[{"rfilename":"model-q4_k_m.gguf"}]
            }]
        """.trimIndent()
        val page = HuggingFaceMarketplace.fetchLivePage(
            url = HubSearch.pageUrl(LiveQuery()),
            deviceSoc = soc,
            fetchPage = { _ -> body to null },
        )
        assertTrue(page.models.single().confirmDownload)
    }

    @Test
    fun splitQuantSizeSumsShardsAndSkipsTheProjector() {
        val filled = HubSearch.applyFileSizes(
            listOf(
                ModelVariant(
                    quant = "Q4_K_M",
                    format = "GGUF",
                    sizeText = "",
                    downloadUrl = "https://huggingface.co/acme/m/resolve/main/model-Q4_K_M-00001-of-00002.gguf",
                    packageFiles = listOf(
                        PackageFile("model-Q4_K_M-00002-of-00002.gguf", "https://huggingface.co/acme/m/resolve/main/model-Q4_K_M-00002-of-00002.gguf"),
                        PackageFile("mmproj.gguf", "https://huggingface.co/acme/m/resolve/main/mmproj.gguf"),
                    ),
                ),
            ),
            mapOf(
                "model-Q4_K_M-00001-of-00002.gguf" to 1000L,
                "model-Q4_K_M-00002-of-00002.gguf" to 3000L,
                "mmproj.gguf" to 9000L,
            ),
        )
        assertEquals(4000L, filled.single().sizeBytes)
    }

    @Test
    fun manifestDraftChecksTheQuantAndLeavesTheReadmeOff() {
        val variant = ModelVariant(
            quant = "Q4_K_M",
            format = "GGUF",
            sizeText = "",
            downloadUrl = "https://huggingface.co/acme/m/resolve/main/model-Q4_K_M-00001-of-00002.gguf",
            packageFiles = listOf(
                PackageFile(
                    "model-Q4_K_M-00002-of-00002.gguf",
                    "https://huggingface.co/acme/m/resolve/main/model-Q4_K_M-00002-of-00002.gguf",
                ),
            ),
        )
        val files = listOf(
            RepoFile("model-Q4_K_M-00001-of-00002.gguf", 1000L),
            RepoFile("model-Q4_K_M-00002-of-00002.gguf", 3000L),
            RepoFile("README.md", 20L),
        )
        val (rows, confident) = HubSearch.manifestDraft(variant, files)
        assertTrue(confident)
        assertEquals(setOf("model-Q4_K_M-00001-of-00002.gguf", "model-Q4_K_M-00002-of-00002.gguf"), rows.filter { it.checked }.map { it.path }.toSet())
        assertFalse(rows.first { it.path == "README.md" }.checked)
        val edited = rows.map { if (it.path.endsWith("00002-of-00002.gguf")) it.copy(checked = false) else it }
        val applied = HubSearch.applyManifest(variant, "acme/m", edited)
        assertTrue(applied.downloadUrl.endsWith("00001-of-00002.gguf"))
        assertEquals(listOf("model-Q4_K_M-00001-of-00002.gguf"), applied.packageFiles.map { it.path })
        assertEquals(1000L, applied.sizeBytes)
    }

    @Test
    fun treeSizesFillEachQuantAndSumAPack() {
        val json = """
            [
              {"type":"file","path":"model-q4_k_m.gguf","size":5780090816},
              {"type":"file","path":"model-q8_0.gguf","size":1048576},
              {"type":"file","path":"en.onnx","size":2000000},
              {"type":"file","path":"en.onnx.json","size":800},
              {"type":"directory","path":"assets","size":0}
            ]
        """.trimIndent()
        val sizes = HubSearch.parseTreeSizes(json)
        assertEquals(4, sizes.size)
        val filled = HubSearch.applyFileSizes(
            listOf(
                ModelVariant(
                    quant = "Q4_K_M",
                    format = "GGUF",
                    sizeText = "",
                    downloadUrl = "https://huggingface.co/acme/m/resolve/main/model-q4_k_m.gguf",
                    packageFiles = listOf(PackageFile("mmproj.gguf", "https://huggingface.co/acme/m/resolve/main/mmproj.gguf")),
                ),
                ModelVariant(
                    quant = "Q8_0",
                    format = "GGUF",
                    sizeText = "",
                    downloadUrl = "https://huggingface.co/acme/m/resolve/main/model-q8_0.gguf",
                ),
                ModelVariant(
                    quant = "Piper",
                    format = "ONNX",
                    sizeText = "",
                    downloadUrl = "https://huggingface.co/acme/m/resolve/main/en.onnx",
                    packageFiles = listOf(
                        PackageFile("en.onnx", "https://huggingface.co/acme/m/resolve/main/en.onnx"),
                        PackageFile("en.onnx.json", "https://huggingface.co/acme/m/resolve/main/en.onnx.json"),
                    ),
                ),
            ),
            sizes,
        )
        assertEquals(5780090816L, filled[0].sizeBytes)
        assertEquals("5.4 GB", filled[0].sizeText)
        assertEquals("1 MB", filled[1].sizeText)
        assertEquals(2000800L, filled[2].sizeBytes)
        assertEquals("1 MB – 5.4 GB", HubSearch.sizeRangeLabel(filled))
        assertEquals(1048576L, HubSearch.cardWeightBytes(filled, filled[0], userPicked = false))
        assertEquals(5780090816L, HubSearch.cardWeightBytes(filled, filled[0], userPicked = true))
    }

    @Test
    fun recommendationSkipsAQuantLargerThanRam() {
        val twelve = 12L * 1024 * 1024 * 1024
        val marked = HubSearch.markRecommended(
            listOf(
                sizedVariant("Q4_K_M", "model-q4_k_m.gguf", 20L * 1024 * 1024 * 1024),
                sizedVariant("Q5_K_M", "model-q5_k_m.gguf", 4L * 1024 * 1024 * 1024),
            ),
            soc,
            twelve,
        )
        assertEquals("Q5_K_M", marked.first { it.isDefault }.quant)
    }

    @Test
    fun whenEveryFileExceedsRamTheBestQuantRemains() {
        val twelve = 12L * 1024 * 1024 * 1024
        val marked = HubSearch.markRecommended(
            listOf(
                sizedVariant("Q8_0", "model-q8_0.gguf", 30L * 1024 * 1024 * 1024),
                sizedVariant("Q4_K_M", "model-q4_k_m.gguf", 20L * 1024 * 1024 * 1024),
            ),
            soc,
            twelve,
        )
        assertEquals("Q4_K_M", marked.first { it.isDefault }.quant)
    }

    @Test
    fun litertRecommendationPrefersTheFileNamedForThisSoc() {
        val marked = HubSearch.markRecommended(
            listOf(
                sizedVariant("Q4_K_M", "gemma-4-E4B-it-q4_k_m.litertlm", 2L * 1024 * 1024 * 1024, "LiteRT"),
                sizedVariant("gemma-4-E4B-it.litertlm", "sm8750/gemma-4-E4B-it.litertlm", 3L * 1024 * 1024 * 1024, "LiteRT"),
                sizedVariant("gemma-4-E4B-it.litertlm 2", "sm8650/gemma-4-E4B-it.litertlm", 3L * 1024 * 1024 * 1024, "other chip"),
            ),
            soc,
            twelveGig,
        )
        assertTrue(marked.first { it.isDefault }.downloadUrl.contains("sm8750"))
    }

    @Test
    fun binaryRecommendationPrefersTheFileNamedForThisSoc() {
        val marked = HubSearch.markRecommended(
            listOf(
                sizedVariant("model-q4_k_m.bin", "model-q4_k_m.bin", 1_000_000_000L, "BIN"),
                sizedVariant("model.serialized.bin", "sm8750/model.serialized.bin", 2_000_000_000L, "QNN"),
                sizedVariant("model.serialized.bin 2", "sm8650/model.serialized.bin", 2_000_000_000L, "QNN"),
            ),
            soc,
            twelveGig,
        )
        assertTrue(marked.first { it.isDefault }.downloadUrl.contains("/sm8750/"))
    }

    @Test
    fun socFileLargerThanRamLosesToOneThatFits() {
        val marked = HubSearch.markRecommended(
            listOf(
                sizedVariant("gemma.litertlm", "sm8750/gemma.litertlm", 20L * 1024 * 1024 * 1024, "LiteRT"),
                sizedVariant("Q4_K_M", "gemma-q4_k_m.litertlm", 2L * 1024 * 1024 * 1024, "LiteRT"),
            ),
            soc,
            twelveGig,
        )
        assertEquals("Q4_K_M", marked.first { it.isDefault }.quant)
    }

    @Test
    fun aFittingGgufStaysAheadOfALitertFile() {
        val marked = HubSearch.markRecommended(
            listOf(
                sizedVariant("gemma.litertlm", "sm8750/gemma.litertlm", 2L * 1024 * 1024 * 1024, "LiteRT"),
                sizedVariant("Q4_K_M", "model-q4_k_m.gguf", 3L * 1024 * 1024 * 1024, "GGUF"),
            ),
            soc,
            twelveGig,
        )
        assertEquals("Q4_K_M", marked.first { it.isDefault }.quant)
    }

    @Test
    fun nestedManifestPathShowsTheFolderApartFromTheName() {
        assertEquals("model.gguf" to null, HubSearch.fileNameAndFolder("model.gguf"))
        assertEquals("model.gguf" to "sm8750/weights", HubSearch.fileNameAndFolder("sm8750/weights/model.gguf"))
        assertEquals(
            "model.gguf" to "sm8750",
            HubSearch.fileNameAndFolder("https://huggingface.co/acme/m/resolve/main/sm8750/model.gguf"),
        )
    }

    @Test
    fun litertWithoutAQuantUsesTheFilename() = runBlocking {
        val body = """
            [{
              "id":"litert-community/gemma",
              "pipeline_tag":"text-generation",
              "siblings":[
                {"rfilename":"gemma-4-E2B-it.litertlm"},
                {"rfilename":"gemma-4-E4B-it-q4_k_m.litertlm"}
              ]
            }]
        """.trimIndent()
        val page = HuggingFaceMarketplace.fetchLivePage(
            url = HubSearch.pageUrl(LiveQuery(format = LiveFormat.LITERT)),
            deviceSoc = soc,
            fetchPage = { _ -> body to null },
        )
        assertEquals(listOf("gemma-4-E2B-it.litertlm", "Q4_K_M"), page.models.single().variants.map { it.quant })
    }

    @Test
    fun detailsReusesTheListModalityResult() = runBlocking {
        val variant = ModelVariant(
            quant = "Q4_K_M",
            format = "GGUF",
            sizeText = "",
            sizeBytes = 10L,
            downloadUrl = "https://huggingface.co/acme/gemma/resolve/main/model-Q4_K_M.gguf",
            packageFiles = listOf(
                PackageFile("mmproj-F16.gguf", "https://huggingface.co/acme/gemma/resolve/main/mmproj-F16.gguf", 4L),
            ),
        )
        val tags = listOf("TEXT_LLM", "VISION", "STT")
        HuggingFaceMarketplace.cacheModalities("acme/gemma", variant, tags)
        val sized = variant.copy(
            sizeBytes = 99L,
            packageFiles = listOf(variant.packageFiles.single().copy(sizeBytes = 80L)),
        )
        assertEquals(tags, HuggingFaceMarketplace.cachedModalities("acme/gemma", sized))
        assertEquals(tags, HuggingFaceMarketplace.modalitiesFor("acme/gemma", sized, listOf("VISION")))
        val otherQuant = variant.copy(
            downloadUrl = "https://huggingface.co/acme/gemma/resolve/main/model-Q8_0.gguf",
        )
        assertEquals(null, HuggingFaceMarketplace.cachedModalities("acme/gemma", otherQuant))
    }

    @Test
    fun imageTextToTextIncludesText() = runBlocking {
        val body = """
            [{
              "id":"litert-community/Qwen2-VL-2B",
              "pipeline_tag":"image-text-to-text",
              "siblings":[{"rfilename":"Qwen2-VL-2B.litertlm"}]
            }]
        """.trimIndent()
        val page = HuggingFaceMarketplace.fetchLivePage(
            url = HubSearch.pageUrl(LiveQuery(modality = LiveModality.VISION, format = LiveFormat.LITERT)),
            deviceSoc = soc,
            fetchPage = { _ -> body to null },
        )
        assertEquals(listOf("TEXT_LLM", "VISION"), page.models.single().displayTags)
    }

    @Test
    fun aGemmaQuantPairsTheSharedF16Projector() {
        val variant = ModelVariant(
            quant = "Q4_K_M",
            format = "GGUF",
            sizeText = "",
            downloadUrl = "https://huggingface.co/unsloth/gemma-4-12b-it-GGUF/resolve/main/gemma-4-12b-it-Q4_K_M.gguf",
            packageFiles = listOf(
                PackageFile("mmproj-BF16.gguf", "https://huggingface.co/unsloth/gemma-4-12b-it-GGUF/resolve/main/mmproj-BF16.gguf"),
                PackageFile("mmproj-F16.gguf", "https://huggingface.co/unsloth/gemma-4-12b-it-GGUF/resolve/main/mmproj-F16.gguf"),
                PackageFile("mmproj-F32.gguf", "https://huggingface.co/unsloth/gemma-4-12b-it-GGUF/resolve/main/mmproj-F32.gguf"),
            ),
        )
        assertEquals("mmproj-F16.gguf", HubSearch.projectorCompanion(variant)?.path)
    }

    @Test
    fun otherChipLitertKeepsItsOwnFileSize() {
        val repo = "https://huggingface.co/litert-community/Qwen3-0.6B/resolve/main/"
        val filled = HubSearch.applyFileSizes(
            listOf(
                ModelVariant(
                    quant = "Qwen3-0.6B.litertlm",
                    format = "LiteRT",
                    sizeText = "",
                    downloadUrl = repo + "Qwen3-0.6B.litertlm",
                ),
                ModelVariant(
                    quant = "Qwen3-0.6B.mediatek.mt6993.litertlm",
                    format = "other chip",
                    sizeText = "",
                    downloadUrl = repo + "Qwen3-0.6B.mediatek.mt6993.litertlm",
                ),
                ModelVariant(
                    quant = "Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm",
                    format = "LiteRT",
                    sizeText = "",
                    downloadUrl = repo + "Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm",
                ),
            ),
            mapOf(
                "Qwen3-0.6B.litertlm" to 613_722_264L,
                "Qwen3-0.6B.mediatek.mt6993.litertlm" to 1_202_913_280L,
                "Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm" to 343_490_560L,
            ),
        )
        assertEquals("585 MB", filled[0].sizeText)
        assertEquals("1.1 GB", filled[1].sizeText)
        assertEquals("328 MB", filled[2].sizeText)
    }

    @Test
    fun otherChipGgufStillSumsShards() {
        val filled = HubSearch.applyFileSizes(
            listOf(
                ModelVariant(
                    quant = "Q4_K_M",
                    format = "other chip",
                    sizeText = "",
                    downloadUrl = "https://huggingface.co/acme/m/resolve/main/sm8650/model-Q4_K_M-00001-of-00002.gguf",
                    packageFiles = listOf(
                        PackageFile(
                            "sm8650/model-Q4_K_M-00002-of-00002.gguf",
                            "https://huggingface.co/acme/m/resolve/main/sm8650/model-Q4_K_M-00002-of-00002.gguf",
                        ),
                    ),
                ),
            ),
            mapOf(
                "sm8650/model-Q4_K_M-00001-of-00002.gguf" to 1000L,
                "sm8650/model-Q4_K_M-00002-of-00002.gguf" to 3000L,
            ),
        )
        assertEquals(4000L, filled.single().sizeBytes)
        assertEquals(3000L, filled.single().packageFiles.single().sizeBytes)
    }

    @Test
    fun detailsListsASingleWeightWithItsSize() {
        val variant = ModelVariant(
            quant = "Qwen3-0.6B.litertlm",
            format = "LiteRT",
            sizeText = "585 MB",
            sizeBytes = 613_722_264L,
            downloadUrl = "https://huggingface.co/litert-community/Qwen3-0.6B/resolve/main/Qwen3-0.6B.litertlm",
        )
        val files = HubSearch.detailPackageFiles(variant)
        assertEquals(listOf("Qwen3-0.6B.litertlm"), files.map { it.path })
        assertEquals(613_722_264L, files.single().sizeBytes)
        val overlaid = HubSearch.withFileSizes(
            listOf(files.single().copy(sizeBytes = 0L)),
            mapOf("Qwen3-0.6B.litertlm" to 613_722_264L),
        )
        assertEquals(613_722_264L, overlaid.single().sizeBytes)
    }

    @Test
    fun detailsListsTheWeightThenTheMatchingProjector() {
        val variant = ModelVariant(
            quant = "Q4_K_M",
            format = "GGUF",
            sizeText = "",
            downloadUrl = "https://huggingface.co/LiquidAI/LFM3-Omni-2B-GGUF/resolve/main/LFM3-Omni-2B-Q4_K_M.gguf",
            packageFiles = listOf(
                PackageFile(
                    "mmproj-LFM3-Omni-2B-F16.gguf",
                    "https://huggingface.co/LiquidAI/LFM3-Omni-2B-GGUF/resolve/main/mmproj-LFM3-Omni-2B-F16.gguf",
                ),
                PackageFile(
                    "mmproj-LFM3-Omni-2B-Q4_K_M.gguf",
                    "https://huggingface.co/LiquidAI/LFM3-Omni-2B-GGUF/resolve/main/mmproj-LFM3-Omni-2B-Q4_K_M.gguf",
                ),
            ),
        )
        assertEquals(
            "mmproj-LFM3-Omni-2B-Q4_K_M.gguf",
            HubSearch.projectorCompanion(variant)?.path,
        )
        assertEquals(
            listOf(
                "LFM3-Omni-2B-Q4_K_M.gguf",
                "mmproj-LFM3-Omni-2B-F16.gguf",
                "mmproj-LFM3-Omni-2B-Q4_K_M.gguf",
            ),
            HubSearch.detailPackageFiles(variant).map { it.path },
        )
    }

    @Test
    fun sidecarFilesDoNotSetTheSmallestQuant() {
        assertTrue(HubSearch.isSidecarGguf("vision/GLM-5.3-Flash-vocab.gguf"))
        assertTrue(HubSearch.isSidecarGguf("vision/mmproj-GLM-5.3-Flash-F16.gguf"))
        assertTrue(HubSearch.isSidecarGguf("vision/GLM-5.3-Flash-Vision-Encoder.gguf"))
        assertTrue(HubSearch.isSidecarGguf("mtp/model-q4_k_m.gguf"))
        assertTrue(HubSearch.isSidecarGguf("model-mtp-q4_k_m.gguf"))
        assertTrue(HubSearch.isSidecarGguf("model.imatrix.gguf"))
        assertTrue(HubSearch.isSidecarGguf("dspark-DeepSeek-V4.1-Flash-1017-Q8_0.gguf"))
        assertTrue(HubSearch.isSidecarGguf("dspark/dspark-DeepSeek-V4.1-Flash-1017-BF16.gguf"))
        assertTrue(HubSearch.isSidecarGguf("engram/DeepSeek-V4.1-Flash-1017-engram-Q6_K.gguf"))
        assertTrue(HubSearch.isSidecarGguf("DeepSeek-V4-Flash-Vision-Encoder.gguf"))
        assertTrue(HubSearch.isSidecarGguf("DeepSeek-V4.1-Flash-Vision.gguf"))
        assertTrue(HubSearch.isSidecarGguf("DeepSeek-V4.1-Flash-1017.vision.gguf"))
        assertTrue(HubSearch.isSidecarGguf("DeepSeek-V4.1-Flash-1017-vision-BF16.gguf"))
        assertFalse(
            HubSearch.isSidecarGguf(
                "UD-IQ1_S/DeepSeek-V4-Flash-Vision-Exp-UD-IQ1_S-00001-of-00003.gguf",
            ),
        )
        assertFalse(HubSearch.isSidecarGguf("Maya-XS/model-iq1_s.gguf"))
        assertFalse(HubSearch.isSidecarGguf("model-q4_k_m.gguf"))
        assertFalse(HubSearch.isSidecarGguf("vocabulary-model-q4_k_m.gguf"))
        assertFalse(HubSearch.isSidecarGguf("model.litertlm"))
    }

    @Test
    fun aModelStaysWhenItsSmallestRealQuantFits() {
        val variants = listOf(
            sizedVariant("Q8_0", "model-q8_0.gguf", 20L * 1024 * 1024 * 1024),
            sizedVariant("Q4_K_M", "model-q4_k_m.gguf", 4L * 1024 * 1024 * 1024),
        )
        assertTrue(HubSearch.fitsOnDevice(variants, twelveGig))
        assertEquals(4L * 1024 * 1024 * 1024, HubSearch.smallestModelBytes(variants))
        assertTrue(HubSearch.fitsOnDevice(listOf(sizedVariant("Q4_K_M", "model-q4_k_m.gguf", twelveGig)), twelveGig))
        assertEquals(
            RamFit.FITS,
            HubSearch.ramFit(listOf(4L * 1024 * 1024 * 1024 to WeightKind.TEXT_MODEL), twelveGig),
        )
        assertEquals(
            RamFit.FITS,
            HubSearch.ramFit(listOf(twelveGig to WeightKind.TEXT_MODEL), twelveGig),
        )
        assertEquals(
            RamFit.UNKNOWN,
            HubSearch.ramFit(listOf(9_426_880L to WeightKind.UNKNOWN, twelveGig to WeightKind.TEXT_MODEL), twelveGig),
        )
        assertEquals(RamFit.OVER, HubSearch.ramFit(listOf(932_857_760L to WeightKind.OTHER), twelveGig))
        assertEquals(RamFit.UNKNOWN, HubSearch.ramFit(emptyList(), twelveGig))
    }

    @Test
    fun anExcludedModelNamesTheArchitectureOrTheMemoryLimit() {
        val raon = WeightClass(WeightKind.OTHER, architecture = "raon1nano", unsupportedArchitecture = true)
        val mtp = WeightClass(WeightKind.OTHER, architecture = "raon1nano", unsupportedArchitecture = true)
        assertEquals(
            Exclusion(HubSearch.ARCHITECTURE_LABEL, "This runtime does not open architecture raon1nano."),
            HubSearch.exclusionReason(listOf(2_080_000_000L to raon, 2_150_000_000L to mtp), twelveGig),
        )
        val two = listOf(
            100L to WeightClass(WeightKind.OTHER, "raon1nano", unsupportedArchitecture = true),
            200L to WeightClass(WeightKind.OTHER, "deepseek4-vision", unsupportedArchitecture = true),
        )
        assertEquals(
            Exclusion(HubSearch.ARCHITECTURE_LABEL, "This runtime does not open architectures raon1nano, deepseek4-vision."),
            HubSearch.exclusionReason(two, twelveGig),
        )
        assertEquals(
            Exclusion(HubSearch.FILES_LABEL, HubSearch.NO_MODEL_EXCLUSION),
            HubSearch.exclusionReason(listOf(100L to WeightClass(WeightKind.OTHER)), twelveGig),
        )
        assertEquals(
            Exclusion(HubSearch.SIZE_LABEL, HubSearch.RAM_EXCLUSION),
            HubSearch.exclusionReason(
                listOf(40L * 1024 * 1024 * 1024 to WeightClass(WeightKind.TEXT_MODEL, "llama")),
                twelveGig,
            ),
        )
        assertNull(
            HubSearch.exclusionReason(
                listOf(4L * 1024 * 1024 * 1024 to WeightClass(WeightKind.TEXT_MODEL, "qwen2")),
                twelveGig,
            ),
        )
        assertNull(
            HubSearch.exclusionReason(
                listOf(
                    100L to WeightClass(WeightKind.UNKNOWN),
                    40L * 1024 * 1024 * 1024 to WeightClass(WeightKind.TEXT_MODEL, "llama"),
                ),
                twelveGig,
            ),
        )

        val model = catalogModel(listOf(sizedVariant("Q4_K_M", "raon-1-nano-Q4_K_M.gguf", 0L)))
        val sizes = mapOf("raon-1-nano-Q4_K_M.gguf" to 2_080_000_000L)
        assertNull(HubSearch.retainFitting(model, sizes, soc, twelveGig) { WeightKind.OTHER })
        val shown = HubSearch.retainClassified(model, sizes, soc, twelveGig, includeExcluded = true) {
            WeightClass(WeightKind.OTHER, architecture = "raon1nano", unsupportedArchitecture = true)
        }
        assertEquals(HubSearch.ARCHITECTURE_LABEL, shown?.incompatibleLabel)
        assertEquals("This runtime does not open architecture raon1nano.", shown?.incompatibleReason)
        assertEquals("Q4_K_M", shown?.variants?.single()?.quant)
    }

    @Test
    fun retainFittingDropsARepoWhoseModelExceedsRam() {
        val huge = 73L * 1024 * 1024 * 1024
        val model = catalogModel(
            listOf(
                sizedVariant("vocab", "vision/GLM-5.3-Flash-vocab.gguf", 0L),
            ),
        )
        val sizes = mapOf(
            "vision/GLM-5.3-Flash-vocab.gguf" to 9_426_880L,
            "vision/mmproj-GLM-5.3-Flash-F16.gguf" to 1_128_046_944L,
            "mtp/model-q4_k_m.gguf" to 400_000_000L,
            "Maya-XS/GLM-5.3-Flash-Maya-XS-IQ1_S-00001-of-00002.gguf" to huge / 2,
            "Maya-XS/GLM-5.3-Flash-Maya-XS-IQ1_S-00002-of-00002.gguf" to huge - huge / 2,
        )
        assertNull(HubSearch.retainFitting(model, sizes, soc, twelveGig, ::textUnlessSidecar))
        assertNotNull(HubSearch.retainFitting(model, sizes, soc, twelveGig) { WeightKind.UNKNOWN })

        val fitting = mapOf(
            "vision/GLM-5.3-Flash-vocab.gguf" to 9_426_880L,
            "model-q4_k_m.gguf" to 4L * 1024 * 1024 * 1024,
            "model-q8_0.gguf" to 20L * 1024 * 1024 * 1024,
        )
        val kept = HubSearch.retainFitting(model, fitting, soc, twelveGig, ::textUnlessSidecar)
        assertNotNull(kept)
        assertEquals(4L * 1024 * 1024 * 1024, HubSearch.smallestModelBytes(kept!!.variants))
        assertEquals("4.0 GB – 20.0 GB", HubSearch.sizeRangeLabel(kept.variants))
        assertTrue(kept.variants.none { "vocab" in it.downloadUrl })
        assertNotNull(HubSearch.retainFitting(model, emptyMap(), soc, twelveGig))
        assertNotNull(
            HubSearch.retainFitting(model, mapOf("model-q4_k_m.gguf" to twelveGig), soc, twelveGig) {
                WeightKind.TEXT_MODEL
            },
        )
    }

    @Test
    fun aDsparkFileDoesNotKeepAModelThatExceedsRam() {
        val model = catalogModel(emptyList())
        val sizes = mapOf(
            "dspark-DeepSeek-V4.1-Flash-1017-Q8_0.gguf" to 7_976_914_240L,
            "mmproj-F16.gguf" to 971_004_064L,
            "UD-IQ1_S/model-00001-of-00003.gguf" to 40L * 1024 * 1024 * 1024,
            "UD-IQ1_S/model-00002-of-00003.gguf" to 40L * 1024 * 1024 * 1024,
            "UD-IQ1_S/model-00003-of-00003.gguf" to 40L * 1024 * 1024 * 1024,
        )
        assertNull(HubSearch.retainFitting(model, sizes, soc, twelveGig, ::textUnlessSidecar))
        assertNotNull(HubSearch.retainFitting(model, sizes, soc, twelveGig) { WeightKind.UNKNOWN })
    }

    @Test
    fun aVisionEncoderDoesNotKeepAModelThatExceedsRam() {
        val model = catalogModel(emptyList())
        val sizes = mapOf(
            "DeepSeek-V4-Flash-Vision-Encoder.gguf" to 932_857_760L,
            "DeepSeek-V4-Flash-DSpark-support.gguf" to 5_989_114_272L,
            "DeepSeek-V4-Flash-MTP-Q4K-Q8_0-F32.gguf" to 3_807_602_400L,
            "DeepSeek-V4-Flash-Vision-Exp-IQ2XXS-w2Q2K-AProjQ8-SExpQ8-OutQ8.gguf" to 86_720_111_776L,
        )
        assertNull(HubSearch.retainFitting(model, sizes, soc, twelveGig, ::textUnlessSidecar))
        assertNotNull(HubSearch.retainFitting(model, sizes, soc, twelveGig) { WeightKind.UNKNOWN })
    }

    @Test
    fun aHeaderDecidesEvenWhenTheNameDisagrees() {
        val model = catalogModel(emptyList())
        val namedLikeAModel = mapOf(
            "model-q4_k_m.gguf" to 500_000_000L,
            "real-iq1_s.gguf" to 80L * 1024 * 1024 * 1024,
        )
        assertNull(
            HubSearch.retainFitting(model, namedLikeAModel, soc, twelveGig) { path ->
                if (path.endsWith("model-q4_k_m.gguf")) WeightKind.OTHER else WeightKind.TEXT_MODEL
            },
        )
        val namedLikeAnEncoder = mapOf(
            "DeepSeek-V4-Flash-Vision-Encoder.gguf" to 500_000_000L,
        )
        val kept = HubSearch.retainFitting(model, namedLikeAnEncoder, soc, twelveGig) { WeightKind.TEXT_MODEL }
        assertNotNull(kept)
        assertTrue(kept!!.variants.any { "Vision-Encoder" in it.downloadUrl })
        assertEquals(500_000_000L, HubSearch.smallestModelBytes(kept.variants))
        assertEquals("477 MB", HubSearch.sizeRangeLabel(kept.variants))
    }

    @Test
    fun aSmallerUnreadFileKeepsTheRowAndALitertFileCounts() {
        val model = catalogModel(emptyList())
        val unread = mapOf(
            "DeepSeek-V4-Flash-Vision-Encoder.gguf" to 932_857_760L,
            "DeepSeek-V4-Flash-Vision-Exp-IQ2XXS.gguf" to 86_720_111_776L,
            "mmproj-F16.gguf" to 90L * 1024 * 1024 * 1024,
        )
        val calls = mutableListOf<String>()
        val unreadKept = HubSearch.retainFitting(model, unread, soc, twelveGig) { path ->
            calls += path
            when {
                path.contains("Vision-Encoder") -> WeightKind.UNKNOWN
                path.contains("mmproj") -> WeightKind.OTHER
                else -> WeightKind.TEXT_MODEL
            }
        }
        assertNotNull(unreadKept)
        assertTrue(calls.any { it.contains("mmproj") })
        assertTrue(unreadKept!!.variants.none { "mmproj" in it.downloadUrl })
        val litert = mapOf(
            "model.litertlm" to 500_000_000L,
            "model-q8_0.gguf" to 40L * 1024 * 1024 * 1024,
        )
        val kept = HubSearch.retainFitting(model, litert, soc, twelveGig) { WeightKind.TEXT_MODEL }
        assertNotNull(kept)
        assertTrue(kept!!.variants.any { it.downloadUrl.endsWith("model.litertlm") })
        assertEquals(500_000_000L, HubSearch.smallestModelBytes(kept.variants))
    }

    @Test
    fun aLargerQuantIsNotClassifiedOnceTheSmallestTextModelIsOverRam() {
        val model = catalogModel(emptyList())
        val huge = 40L * 1024 * 1024 * 1024
        val sizes = mapOf(
            "encoder.gguf" to 900_000_000L,
            "model-q2.gguf" to huge,
            "model-q8.gguf" to huge * 2,
        )
        val calls = mutableListOf<String>()
        assertNull(
            HubSearch.retainFitting(model, sizes, soc, twelveGig) { path ->
                calls += path
                if (path.endsWith("encoder.gguf")) WeightKind.OTHER else WeightKind.TEXT_MODEL
            },
        )
        assertEquals(listOf("encoder.gguf", "model-q2.gguf"), calls)
    }

    @Test
    fun aFinishedRowAppearsBeforeTheRowsAheadOfIt() {
        val slots = arrayOfNulls<CatalogModel>(3)
        val early = catalogModel(emptyList()).copy(id = "early")
        val late = catalogModel(emptyList()).copy(id = "late")
        assertEquals(listOf("late"), HubSearch.publishKept(slots, 2, late).map { it.id })
        assertEquals(listOf("early", "late"), HubSearch.publishKept(slots, 0, early).map { it.id })
    }

    @Test
    fun aFileUnderOneKilobyteShowsBytes() {
        assertEquals("", HubSearch.sizeText(0L))
        assertEquals("337 B", HubSearch.sizeText(337L))
        assertEquals("1 KB", HubSearch.sizeText(1024L))
    }

    @Test
    fun aFilteredPageAdvancesTwiceThenStops() {
        assertTrue(HubSearch.skipFilteredPage(rawCount = 25, fittedCount = 0, skipsUsed = 0, hasNext = true))
        assertTrue(HubSearch.skipFilteredPage(rawCount = 25, fittedCount = 0, skipsUsed = 1, hasNext = true))
        assertFalse(HubSearch.skipFilteredPage(rawCount = 25, fittedCount = 0, skipsUsed = 2, hasNext = true))
        assertFalse(HubSearch.skipFilteredPage(rawCount = 25, fittedCount = 1, skipsUsed = 0, hasNext = true))
        assertFalse(HubSearch.skipFilteredPage(rawCount = 0, fittedCount = 0, skipsUsed = 0, hasNext = true))
        assertFalse(HubSearch.skipFilteredPage(rawCount = 25, fittedCount = 0, skipsUsed = 0, hasNext = false))
    }

    @Test
    fun repoWithOnlyUnrecognizedFilesIsExcludedWhenCompatibleAndBadgedWhenOff() {
        val repo = "WaveCut/Inkling-2-Mini-UD-IQ4_XS-NInfer-v3"
        val sizes = mapOf(
            "Inkling-2-Mini-UD-IQ4_XS-ninfer-v3.ninfer" to 17_230_821_888L,
            "Inkling-2-Mini-UD-IQ4_XS-ninfer-v3.ninfer.conversion.json" to 463_218L,
            "README.md" to 17_691L,
            "NOTICE" to 2_499L,
        )
        val model = CatalogModel(
            id = "WaveCut-Inkling-2-Mini-UD-IQ4_XS-NInfer-v3",
            name = "Inkling-2-Mini-UD-IQ4_XS-NInfer-v3",
            modalityCode = "MULTIMODAL",
            tier = "",
            sizeText = "",
            description = "",
            hfRepo = repo,
            variants = emptyList(),
            confirmDownload = true,
        )
        assertNull(HubSearch.retainFitting(model, sizes, soc, twelveGig))
        val kept = HubSearch.retainClassified(model, sizes, soc, twelveGig, includeExcluded = true) {
            WeightClass(WeightKind.UNKNOWN)
        }
        assertNotNull(kept)
        assertEquals(HubSearch.FILES_LABEL, kept!!.incompatibleLabel)
        assertEquals(HubSearch.NO_MODEL_EXCLUSION, kept.incompatibleReason)
    }

    @Test
    fun emptyVariantManifestDraftListsAllRepoFilesUncheckedAndAppliesManualPick() {
        val repo = "WaveCut/Inkling-2-Mini-UD-IQ4_XS-NInfer-v3"
        val model = CatalogModel(
            id = "WaveCut-Inkling-2-Mini-UD-IQ4_XS-NInfer-v3",
            name = "Inkling-2-Mini-UD-IQ4_XS-NInfer-v3",
            modalityCode = "MULTIMODAL",
            tier = "",
            sizeText = "",
            description = "",
            hfRepo = repo,
            variants = emptyList(),
            confirmDownload = true,
        )
        val files = listOf(
            RepoFile("Inkling-2-Mini-UD-IQ4_XS-ninfer-v3.ninfer", 17_230_821_888L),
            RepoFile("README.md", 17_691L),
            RepoFile("NOTICE", 2_499L),
        )
        val (rows, confident) = HubSearch.manifestDraft(model.activeVariant, files)
        assertTrue(confident)
        assertEquals(3, rows.size)
        assertTrue(rows.none { it.checked })

        val edited = rows.map { row ->
            if (row.path.endsWith(".ninfer")) row.copy(checked = true) else row
        }
        val applied = HubSearch.applyManifest(model.activeVariant, repo, edited)
        assertEquals(
            "https://huggingface.co/$repo/resolve/main/Inkling-2-Mini-UD-IQ4_XS-ninfer-v3.ninfer",
            applied.downloadUrl,
        )
        assertEquals(1, applied.packageFiles.size)
        assertEquals(17_230_821_888L, applied.sizeBytes)
        assertTrue(applied.sizeText.isNotBlank())
    }

    @Test
    fun detectFormatReturnsBlankWhenNoFilesExist() {
        val model = CatalogModel(
            id = "empty",
            name = "empty",
            modalityCode = "TEXT_LLM",
            tier = "",
            sizeText = "",
            description = "",
            downloadUrl = "",
            packageFiles = emptyList(),
        )
        assertEquals("", model.detectFormat())
    }

    /** The header class these filename fixtures stand in for. The bound itself does not read the name. */
    private fun textUnlessSidecar(path: String): WeightKind = if (HubSearch.isSidecarGguf(path)) WeightKind.OTHER else WeightKind.TEXT_MODEL

    private fun catalogModel(variants: List<ModelVariant>) = CatalogModel(
        id = "acme-maya",
        name = "maya",
        modalityCode = "TEXT_LLM",
        tier = "",
        sizeText = "",
        description = "",
        hfRepo = "acme/maya",
        variants = variants,
    )

    private fun sizedVariant(
        quant: String,
        path: String,
        bytes: Long,
        format: String = "GGUF",
    ) = ModelVariant(
        quant = quant,
        format = format,
        sizeText = "",
        sizeBytes = bytes,
        downloadUrl = "https://huggingface.co/acme/m/resolve/main/$path",
    )
}
