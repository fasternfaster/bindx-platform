package org.bindx.manager.marketplace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PackageManifestTest {
    @Test
    fun oneProjectorAttachesToEveryQuant() {
        val packs = PackageManifest.plan(
            listOf(
                RepoFile("qwen-q4_k_m.gguf"),
                RepoFile("qwen-q8_0.gguf"),
                RepoFile("mmproj-qwen.gguf"),
                RepoFile("README.md"),
            ),
        )
        assertEquals(listOf("Q4_K_M", "Q8_0"), packs.map { it.label })
        assertEquals(listOf("mmproj-qwen.gguf"), packs[0].companions)
        assertEquals(listOf("mmproj-qwen.gguf"), packs[1].companions)
        assertTrue(packs.all { it.confident })
    }

    @Test
    fun severalProjectorsPairByQuant() {
        val packs = PackageManifest.plan(
            listOf(
                RepoFile("qwen-q4_k_m.gguf"),
                RepoFile("qwen-q8_0.gguf"),
                RepoFile("mmproj-f16.gguf"),
                RepoFile("mmproj-q8_0.gguf"),
            ),
        )
        assertEquals(listOf("mmproj-f16.gguf"), packs.first { it.label == "Q4_K_M" }.companions)
        assertEquals(listOf("mmproj-q8_0.gguf"), packs.first { it.label == "Q8_0" }.companions)
    }

    @Test
    fun splitGgufIsOnePackage() {
        val packs = PackageManifest.plan(
            listOf(
                RepoFile("model-Q4_K_M-00002-of-00003.gguf"),
                RepoFile("model-Q4_K_M-00001-of-00003.gguf"),
                RepoFile("model-Q4_K_M-00003-of-00003.gguf"),
                RepoFile("model-Q8_0.gguf"),
            ),
        )
        val split = packs.first { it.label == "Q4_K_M" }
        assertEquals("model-Q4_K_M-00001-of-00003.gguf", split.primary)
        assertEquals(
            listOf("model-Q4_K_M-00002-of-00003.gguf", "model-Q4_K_M-00003-of-00003.gguf"),
            split.companions,
        )
        assertTrue(split.confident)
        assertEquals("model-Q8_0.gguf", packs.first { it.label == "Q8_0" }.primary)
    }

    @Test
    fun missingShardStaysEditable() {
        val split = PackageManifest.plan(
            listOf(
                RepoFile("model-Q4_K_M-00001-of-00003.gguf"),
                RepoFile("model-Q4_K_M-00003-of-00003.gguf"),
            ),
        ).single()
        assertFalse(split.confident)
        assertEquals(2, split.paths.size)
    }

    @Test
    fun partAndLetterSplitsGroup() {
        val packs = PackageManifest.plan(
            listOf(
                RepoFile("foo-q5_k_m.gguf.part2of2"),
                RepoFile("foo-q5_k_m.gguf.part1of2"),
                RepoFile("bar.gguf-split-b"),
                RepoFile("bar.gguf-split-a"),
            ),
        )
        val parts = packs.first { it.label == "Q5_K_M" }
        assertEquals("foo-q5_k_m.gguf.part1of2", parts.primary)
        assertTrue(parts.confident)
        val letters = packs.first { it.primary.endsWith("split-a") }
        assertEquals("bar.gguf-split-b", letters.companions.single())
        assertFalse(letters.confident)
    }

    @Test
    fun subfolderQuantStaysSeparate() {
        val packs = PackageManifest.plan(
            listOf(
                RepoFile("model-q4_k_m.gguf"),
                RepoFile("extra/model-q4_k_m.gguf"),
            ),
        )
        assertEquals(listOf("Q4_K_M", "extra / Q4_K_M"), packs.map { it.label })
    }

    @Test
    fun vocabMmprojAndMtpAreNotModelPacks() {
        val packs = PackageManifest.plan(
            listOf(
                RepoFile("Maya-XS/GLM-5.3-Flash-Maya-XS-IQ1_S-00001-of-00002.gguf"),
                RepoFile("Maya-XS/GLM-5.3-Flash-Maya-XS-IQ1_S-00002-of-00002.gguf"),
                RepoFile("vision/GLM-5.3-Flash-vocab.gguf"),
                RepoFile("vision/mmproj-GLM-5.3-Flash-F16.gguf"),
                RepoFile("mtp/model-q4_k_m.gguf"),
            ),
        )
        val pack = packs.single()
        assertEquals("Maya-XS / IQ1_S", pack.label)
        assertTrue(pack.paths.any { it.endsWith("00001-of-00002.gguf") })
        assertTrue(pack.paths.any { it.endsWith("00002-of-00002.gguf") })
        assertTrue(pack.paths.none { "vocab" in it })
        assertTrue(pack.paths.none { it.startsWith("mtp/") })
    }

    @Test
    fun ggufGroupsKeepSidecarsForTheHeaderRead() {
        val groups = PackageManifest.ggufGroups(
            listOf(
                RepoFile("DeepSeek-V4-Flash-Vision-Encoder.gguf"),
                RepoFile("DeepSeek-V4-Flash-Vision-Exp-IQ2XXS.gguf"),
                RepoFile("Maya-XS/model-00001-of-00002.gguf"),
                RepoFile("Maya-XS/model-00002-of-00002.gguf"),
            ),
        )
        assertEquals(3, groups.size)
        assertTrue(groups.any { it == listOf("DeepSeek-V4-Flash-Vision-Encoder.gguf") })
        assertTrue(groups.any { it.size == 2 && it.all { path -> path.startsWith("Maya-XS/") } })
    }

    @Test
    fun aVisionEncoderIsNotAModelPack() {
        val packs = PackageManifest.plan(
            listOf(
                RepoFile("DeepSeek-V4-Flash-Vision-Encoder.gguf"),
                RepoFile("DeepSeek-V4-Flash-Vision-Exp-IQ2XXS-w2Q2K-AProjQ8-SExpQ8-OutQ8.gguf"),
                RepoFile("DeepSeek-V4.1-Flash-Vision.gguf"),
            ),
        )
        val pack = packs.single()
        assertTrue(pack.paths.none { it.contains("Vision-Encoder") || it.endsWith("-Vision.gguf") })
        assertTrue(pack.paths.single().contains("Vision-Exp"))
    }

    @Test
    fun safetensorsIndexUsesShardsAndTokenizerFiles() {
        val pack = PackageManifest.plan(
            listOf(
                RepoFile("model.safetensors.index.json"),
                RepoFile("model-00002-of-00002.safetensors"),
                RepoFile("model-00001-of-00002.safetensors"),
                RepoFile("config.json"),
                RepoFile("tokenizer.json"),
                RepoFile("chat_template.jinja"),
                RepoFile("README.md"),
                RepoFile(".gitattributes"),
            ),
        ).single()
        assertEquals("Safetensors", pack.label)
        assertEquals("model-00001-of-00002.safetensors", pack.primary)
        assertTrue(pack.companions.contains("model-00002-of-00002.safetensors"))
        assertTrue(pack.companions.contains("config.json"))
        assertTrue(pack.companions.contains("tokenizer.json"))
        assertTrue(pack.companions.contains("chat_template.jinja"))
        assertTrue(pack.companions.contains("model.safetensors.index.json"))
        assertFalse(pack.companions.any { it.contains("README") })
        assertTrue(pack.confident)
    }

    @Test
    fun weightMapReplacesTheShardGuess() {
        val files = listOf(
            RepoFile("model.safetensors.index.json"),
            RepoFile("model-00001-of-00002.safetensors"),
            RepoFile("model-00002-of-00002.safetensors"),
            RepoFile("decoy.safetensors"),
            RepoFile("config.json"),
        )
        val pack = PackageManifest.plan(
            files,
            mapOf("model.safetensors.index.json" to listOf("model-00001-of-00002.safetensors")),
        ).single()
        assertEquals("model-00001-of-00002.safetensors", pack.primary)
        assertFalse(pack.paths.any { it == "decoy.safetensors" || it == "model-00002-of-00002.safetensors" })
        assertTrue(pack.companions.contains("config.json"))
    }

    @Test
    fun ggufLeavesTokenizerFilesUnchecked() {
        val packs = PackageManifest.plan(
            listOf(
                RepoFile("model-q4_k_m.gguf"),
                RepoFile("config.json"),
                RepoFile("tokenizer.json"),
            ),
        )
        assertEquals(1, packs.size)
        assertTrue(packs.single().companions.isEmpty())
    }

    @Test
    fun exl2UsesMeasurementAndTensors() {
        val pack = PackageManifest.plan(
            listOf(
                RepoFile("measurement.json"),
                RepoFile("output.safetensors"),
                RepoFile("config.json"),
            ),
        ).single()
        assertEquals("EXL2", pack.label)
        assertEquals("EXL2", pack.format)
        assertEquals("output.safetensors", pack.primary)
        assertTrue(pack.companions.contains("measurement.json"))
        assertTrue(pack.companions.contains("config.json"))
    }

    @Test
    fun configuredSubfolderIsItsOwnPackage() {
        val packs = PackageManifest.plan(
            listOf(
                RepoFile("model-q4_k_m.gguf"),
                RepoFile("adapter/config.json"),
                RepoFile("adapter/adapter_model.safetensors"),
                RepoFile("voices/voice.safetensors"),
            ),
        )
        assertEquals(listOf("Q4_K_M", "adapter / Safetensors"), packs.map { it.label })
        assertEquals("adapter/adapter_model.safetensors", packs[1].primary)
    }

    @Test
    fun omniProjectorsMatchTheSelectedQuant() {
        val packs = PackageManifest.plan(
            listOf(
                RepoFile("LFM3-Omni-2B-Q4_K_M.gguf"),
                RepoFile("LFM3-Omni-2B-Q8_0.gguf"),
                RepoFile("mmproj-LFM3-Omni-2B-Q8_0.gguf"),
                RepoFile("mmproj-LFM3-Omni-2B-Q4_K_M.gguf"),
                RepoFile("mmproj-LFM3-Omni-2B-F16.gguf"),
            ),
        )
        assertEquals("LFM3-Omni-2B-Q4_K_M.gguf", packs.first { it.label == "Q4_K_M" }.primary)
        assertEquals(listOf("mmproj-LFM3-Omni-2B-Q4_K_M.gguf"), packs.first { it.label == "Q4_K_M" }.companions)
        assertEquals(listOf("mmproj-LFM3-Omni-2B-Q8_0.gguf"), packs.first { it.label == "Q8_0" }.companions)
    }

    @Test
    fun unmatchedQuantUsesTheProjectorWithoutAQuant() {
        val packs = PackageManifest.plan(
            listOf(
                RepoFile("model-q4_k_m.gguf"),
                RepoFile("mmproj-f16.gguf"),
                RepoFile("mmproj-model.gguf"),
            ),
        )
        assertEquals(listOf("mmproj-model.gguf"), packs.single().companions)
    }

    @Test
    fun aQuantWithoutItsOwnProjectorUsesTheSharedF16File() {
        val packs = PackageManifest.plan(
            listOf(
                RepoFile("gemma-4-12b-it-Q4_K_M.gguf"),
                RepoFile("gemma-4-12b-it-Q8_0.gguf"),
                RepoFile("mmproj-BF16.gguf"),
                RepoFile("mmproj-F16.gguf"),
                RepoFile("mmproj-F32.gguf"),
            ),
        )
        assertEquals(listOf("mmproj-F16.gguf"), packs.first { it.label == "Q4_K_M" }.companions)
        assertEquals(listOf("mmproj-F16.gguf"), packs.first { it.label == "Q8_0" }.companions)
    }

    @Test
    fun aMatchingQuantBeatsTheSharedFullPrecisionProjector() {
        val packs = PackageManifest.plan(
            listOf(
                RepoFile("model-Q8_0.gguf"),
                RepoFile("mmproj-Q8_0.gguf"),
                RepoFile("mmproj-BF16.gguf"),
            ),
        )
        assertEquals(listOf("mmproj-Q8_0.gguf"), packs.single().companions)
    }

    @Test
    fun anUnmatchedQuantDoesNotBorrowAnotherQuant() {
        val packs = PackageManifest.plan(
            listOf(
                RepoFile("model-Q5_K_M.gguf"),
                RepoFile("mmproj-Q4_K_M.gguf"),
                RepoFile("mmproj-Q8_0.gguf"),
            ),
        )
        assertTrue(packs.single().companions.isEmpty())
    }

    @Test
    fun theOnlyProjectorIsUsedWhenNoQuantMatches() {
        val packs = PackageManifest.plan(
            listOf(
                RepoFile("model-q4_k_m.gguf"),
                RepoFile("mmproj-f16.gguf"),
            ),
        )
        assertEquals(listOf("mmproj-f16.gguf"), packs.single().companions)
    }

    @Test
    fun weightMapParsesFilenames() {
        val names = PackageManifest.parseWeightMap(
            """{"weight_map":{"blk.0.weight":"model-00001-of-00002.safetensors","blk.1.weight":"model-00002-of-00002.safetensors"}}""",
        )
        assertEquals(
            listOf("model-00001-of-00002.safetensors", "model-00002-of-00002.safetensors"),
            names,
        )
    }
}
