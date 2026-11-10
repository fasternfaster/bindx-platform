package org.bindx.manager.marketplace

import kotlinx.coroutines.runBlocking
import org.bindx.manager.ui.model.ModelVariant
import org.bindx.manager.ui.model.PackageFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HubSearchTest {
    private val soc = "SM8750"
    private val twelveGig = 12L * 1024 * 1024 * 1024

    @Test
    fun oneQueryUsesTheSelectedModalityAndFormat() {
        val text = HubSearch.pageUrl(LiveQuery(search = "qwen"))
        assertTrue(text.contains("pipeline_tag=text-generation"))
        assertTrue(text.contains("filter=gguf"))
        assertTrue(text.contains("search=qwen"))
        assertTrue(text.contains("sort=downloads"))
        assertTrue(text.contains("direction=-1"))
        assertTrue(text.contains("limit=25"))
        assertTrue(text.contains("full=true"))
        assertFalse(text.contains("whisper.cpp"))
        assertFalse(text.contains("image-text-to-text"))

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
}
