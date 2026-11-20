package org.bindx.runtime.common.ui

import org.bindx.runtime.engine.HardwareAssetMatrix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModalityFilterTest {
    private data class M(
        val name: String,
        val primary: String,
        val csv: String,
        val size: Long,
        val format: String = "GGUF",
        val uri: String = "$name.gguf",
        val tier: String = "SMALL",
        val currentAccel: String = "GPU",
    )

    private val omni = M("LFM3 Omni", "TEXT_LLM", "TEXT_LLM,VISION,VIDEO,STT,TTS", 1048, "GGUF", "lfm3-omni.gguf", "MEDIUM", "GPU")
    private val audio = M("LFM3 Audio", "TEXT_LLM", "TEXT_LLM,STT,TTS", 1100, "GGUF", "lfm3-audio.gguf", "MEDIUM", "GPU")
    private val qwenSmall = M("Qwen 0.5B", "TEXT_LLM", "TEXT_LLM", 400, "GGUF", "qwen-0.5b.gguf", "NANO", "GPU")
    private val qwenLarge = M("Qwen 1.5B", "TEXT_LLM", "TEXT_LLM", 1040, "GGUF", "qwen-1.5b.gguf", "SMALL", "GPU")
    private val gemmaLiteRt = M("Gemma 3N LiteRT", "TEXT_LLM", "TEXT_LLM", 2100, "LiteRT", "gemma-3n.litertlm", "LARGE", "NPU")
    private val piper = M("Piper Amy", "TTS", "", 60, "ONNX", "piper-amy.onnx", "NANO", "CPU")
    private val whisper = M("Whisper", "STT", "", 75, "GGML", "ggml-tiny.bin", "NANO", "CPU")
    private val all = listOf(qwenSmall, piper, omni, whisper, audio, qwenLarge)
    private fun keys(m: M) = ModelListKeys(
        tags = ModalityTags.of(m.primary, m.csv),
        name = m.name,
        sizeBytes = m.size,
        format = m.format,
        backendTags = detectHardwareBackendTags(m.uri, m.primary, m.format, m.currentAccel),
        tier = m.tier,
        currentAccel = m.currentAccel,
    )

    @Test
    fun tagsAreCanonicalOrderedAndExpandMultimodal() {
        assertEquals(listOf("TEXT_LLM", "VISION", "VIDEO", "STT", "TTS"), ModalityTags.of("TEXT_LLM", "TTS,STT,VIDEO,VISION"))
        assertEquals(listOf("TEXT_LLM", "VISION"), ModalityTags.of("MULTIMODAL"))
        assertEquals(listOf("TEXT_LLM", "STT", "TTS"), ModalityTags.of("MULTIMODAL", "TEXT_LLM,STT,TTS"))
        assertTrue(ModalityTags.isMultimodal("TEXT_LLM", "TEXT_LLM,STT,TTS"))
        assertFalse(ModalityTags.isMultimodal("TTS"))
    }

    @Test
    fun aMultimodalModelMatchesEachOfItsModalities() {
        assertEquals(setOf(omni, audio, piper), filterAndSortModels(all, ModalityFilter.TTS, ModelSort.NAME, ::keys).toSet())
        assertEquals(setOf(omni, audio), filterAndSortModels(all, ModalityFilter.MULTIMODAL, ModelSort.NAME, ::keys).toSet())
        assertEquals(listOf(omni), filterAndSortModels(all, ModalityFilter.VISION, ModelSort.NAME, ::keys))
    }

    @Test
    fun sortsByModalityThenSizeDescendingNameSizeAndFormatAndSupportsReverseOrder() {
        // MODALITY: multimodal first (audio 1100 > omni 1048), then single-modality by ModalityTags.ORDER and size descending (qwenLarge 1040 > qwenSmall 400).
        assertEquals(
            listOf(audio, omni, qwenLarge, qwenSmall, whisper, piper),
            filterAndSortModels(all, ModalityFilter.ALL, ModelSort.MODALITY, ::keys),
        )
        assertEquals(
            listOf(audio, omni, piper, qwenSmall, qwenLarge, whisper),
            filterAndSortModels(all, ModalityFilter.ALL, ModelSort.NAME, ::keys),
        )
        // Reverse A-Z (Z-A ↓)
        assertEquals(
            listOf(whisper, qwenLarge, qwenSmall, piper, omni, audio),
            filterAndSortModels(all, ModalityFilter.ALL, ModelSort.NAME, ::keys, sortAscending = false),
        )
        assertEquals(
            listOf(piper, whisper, qwenSmall, qwenLarge, omni, audio),
            filterAndSortModels(all, ModalityFilter.ALL, ModelSort.SIZE, ::keys),
        )
        // FORMAT: alphabetical by format (GGML, GGUF by size desc, ONNX)
        assertEquals(
            listOf(whisper, audio, omni, qwenLarge, qwenSmall, piper),
            filterAndSortModels(all, ModalityFilter.ALL, ModelSort.FORMAT, ::keys),
        )
        assertEquals(ModelSort.NAME, ModelSort.MODALITY.next())
        assertEquals(ModelSort.SIZE, ModelSort.NAME.next())
        assertEquals(ModelSort.FORMAT, ModelSort.SIZE.next())
        assertEquals(ModelSort.MODALITY, ModelSort.FORMAT.next())
    }

    @Test
    fun hierarchicalFilterCategoriesCoverModalityTierFormatAccelCapabilityAndCurrentAccel() {
        val withLiteRt = all + gemmaLiteRt
        val keyed = withLiteRt.map(::keys)
        val hierarchy = availableHierarchicalFilters(keyed)

        assertTrue(hierarchy.containsKey(FilterCategory.MODALITY))
        assertEquals(listOf("Nano", "Small", "Medium", "Large"), hierarchy[FilterCategory.TIER]?.map { it.label })
        assertEquals(listOf("GGUF", "LiteRT", "ONNX", "GGML"), hierarchy[FilterCategory.FORMAT]?.map { it.label })
        assertEquals(listOf("NPU Ready", "GPU", "CPU"), hierarchy[FilterCategory.ACCEL_CAPABILITY]?.map { it.label })
        assertEquals(listOf("NPU", "GPU", "CPU"), hierarchy[FilterCategory.CURRENT_ACCEL]?.map { it.label })

        val state = ModalityListState()
        assertEquals("Show: All", formatFilterButtonSummary(withLiteRt.size, withLiteRt.size, state.nameQuery, state.hasNarrowingChip()))
        assertEquals("Sort: Modality \u2191", formatSortButtonLabel(state.sort, state.sortAscending))
        assertEquals("Sort: A-Z \u2191", formatSortButtonLabel(ModelSort.NAME, true))
        assertEquals("Sort: Z-A \u2193", formatSortButtonLabel(ModelSort.NAME, false))

        // Add STT chip -> "3 of 7"
        val sttChip = hierarchy[FilterCategory.MODALITY]!!.first { it.label == "STT" }
        state.toggleChip(sttChip)
        val sttShown = filterAndSortModels(withLiteRt, state, ::keys)
        assertEquals("3 of 7", formatFilterButtonSummary(withLiteRt.size, sttShown.size, state.nameQuery, state.hasNarrowingChip()))
        assertEquals(setOf(omni, audio, whisper), sttShown.toSet())

        // Add Tier = Nano chip -> "1 of 7" (AND-ed -> only Whisper)
        val nanoChip = hierarchy[FilterCategory.TIER]!!.first { it.label == "Nano" }
        state.toggleChip(nanoChip)
        val nanoShown = filterAndSortModels(withLiteRt, state, ::keys)
        assertEquals("1 of 7", formatFilterButtonSummary(withLiteRt.size, nanoShown.size, state.nameQuery, state.hasNarrowingChip()))
        assertEquals(listOf(whisper), nanoShown)

        // Reset restores "Show: All" and leaves a name query in place
        state.nameQuery = "whisper"
        state.resetFilters()
        assertEquals("whisper", state.nameQuery)
        assertFalse(state.hasNarrowingChip())
        assertEquals("1 of 7", formatFilterButtonSummary(withLiteRt.size, 1, state.nameQuery, state.hasNarrowingChip()))
        state.nameQuery = ""
        assertEquals("Show: All", formatFilterButtonSummary(withLiteRt.size, withLiteRt.size, state.nameQuery, state.hasNarrowingChip()))
        assertEquals(withLiteRt.size, filterAndSortModels(withLiteRt, state, ::keys).size)

        // Filter by Current Accel = NPU -> only Gemma 3N LiteRT
        val npuCurrentChip = hierarchy[FilterCategory.CURRENT_ACCEL]!!.first { it.label == "NPU" }
        state.toggleChip(npuCurrentChip)
        assertEquals(listOf(gemmaLiteRt), filterAndSortModels(withLiteRt, state, ::keys))

        // Verify filter chips map to the exact model-card task and format icons
        val ggufChip = hierarchy[FilterCategory.FORMAT]!!.first { it.label == "GGUF" }
        val liteRtChip = hierarchy[FilterCategory.FORMAT]!!.first { it.label == "LiteRT" }
        assertEquals(org.bindx.runtime.common.R.drawable.ic_task_stt, filterChipIconRes(sttChip))
        assertEquals(org.bindx.runtime.common.R.drawable.ic_fmt_gguf, filterChipIconRes(ggufChip))
        assertEquals(org.bindx.runtime.common.R.drawable.ic_fmt_litert, filterChipIconRes(liteRtChip))
    }

    @Test
    fun hardwareBackendFilterChipsMatchCapabilities() {
        val withLiteRt = all + gemmaLiteRt
        val hwAvailable = availableHardwareBackendFilters(withLiteRt.map { keys(it).backendTags })
        assertEquals(
            listOf(HardwareBackendFilter.NPU_READY, HardwareBackendFilter.GPU, HardwareBackendFilter.CPU),
            hwAvailable,
        )
        assertEquals(
            listOf(gemmaLiteRt),
            filterAndSortModels(withLiteRt, ModalityFilter.ALL, ModelSort.MODALITY, ::keys, HardwareBackendFilter.NPU_READY),
        )
        assertEquals(
            setOf(omni, audio, qwenSmall, qwenLarge, gemmaLiteRt),
            filterAndSortModels(withLiteRt, ModalityFilter.ALL, ModelSort.MODALITY, ::keys, HardwareBackendFilter.GPU).toSet(),
        )
    }

    @Test
    fun preDownloadSocRecommendationsDistinguishFlagshipSnapdragonAndStandardSoc() {
        val npuOnSnapdragon = HardwareAssetMatrix.preDownloadRecommendation(
            downloadUrlOrPath = "https://example.com/gemma.litertlm",
            modality = "TEXT_LLM",
            socModel = "SM8750",
        )
        assertTrue(npuOnSnapdragon.isNpuRecommended)
        assertTrue(npuOnSnapdragon.badge.contains("Hexagon NPU"))

        val ggufOnTensor = HardwareAssetMatrix.preDownloadRecommendation(
            downloadUrlOrPath = "https://example.com/qwen.gguf",
            modality = "TEXT_LLM",
            socModel = "TENSOR_G4",
        )
        assertFalse(ggufOnTensor.isNpuRecommended)
        assertTrue(ggufOnTensor.badge.contains("CPU"))
    }

    @Test
    fun onlyFiltersWithModelsAreOffered() {
        assertEquals(
            listOf(ModalityFilter.ALL, ModalityFilter.MULTIMODAL, ModalityFilter.TEXT, ModalityFilter.VISION, ModalityFilter.VIDEO, ModalityFilter.STT, ModalityFilter.TTS),
            availableModalityFilters(all.map { keys(it).tags }),
        )
    }

    @Test
    fun sizeTextParses() {
        assertEquals(500L shl 20, sizeTextToBytes("500 MB"))
        assertEquals((1.5 * (1L shl 30)).toLong(), sizeTextToBytes("~1.5GB"))
        assertEquals(0L, sizeTextToBytes("unknown"))
    }

    @Test
    fun nameQueryKeepsMatchesAndStillSorts() {
        val state = ModalityListState(sort = ModelSort.NAME, sortAscending = false)
        state.nameQuery = "  qwen "
        assertEquals(listOf(qwenLarge, qwenSmall), filterAndSortModels(all, state, ::keys))
        state.nameQuery = "piper"
        state.toggleChip(ModelFilterChip.fromModality(ModalityFilter.TEXT))
        assertEquals(emptyList<M>(), filterAndSortModels(all, state, ::keys))
        state.resetFilters()
        assertEquals("piper", state.nameQuery)
        assertEquals(listOf(piper), filterAndSortModels(all, state, ::keys))
        state.nameQuery = "   "
        assertEquals(all.size, filterAndSortModels(all, state, ::keys).size)
        assertTrue(matchesNameQuery("GPT-4o", "gpt"))
        assertFalse(matchesNameQuery("GPT-4o", "claude"))
    }

    @Test
    fun multimodalOutlineIsWhite() {
        assertEquals(MultimodalWhite, modalityOutlineColor("TEXT_LLM", "TEXT_LLM,STT,TTS"))
        assertEquals(MultimodalWhite, modalityOutlineColor("TEXT_LLM", "TEXT_LLM,VISION"))
    }
}
