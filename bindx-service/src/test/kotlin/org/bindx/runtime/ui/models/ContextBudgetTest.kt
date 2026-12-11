package org.bindx.runtime.ui.models

import org.bindx.runtime.engine.AccelerationPreference
import org.bindx.runtime.engine.LoadAccelerator
import org.bindx.runtime.engine.MemoryBudget
import org.bindx.runtime.engine.PeakResourceInput
import org.bindx.runtime.engine.PeakResourcePredictor
import org.bindx.runtime.storage.AttentionLayout
import org.bindx.runtime.storage.hybridLayerKinds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextBudgetTest {
    private val mib = 1024L * 1024L
    private val gib = 1024L * mib

    @Test
    fun typedContextKeepsAnyIntegerInsideTheBounds() {
        assertEquals(10000, parseTypedContext("10000"))
        assertEquals(513, parseTypedContext("513"))
        assertEquals(1000, parseTypedContext("01000"))
        assertEquals(131072, parseTypedContext("131072"))
        assertEquals(512, parseTypedContext("100"))
        assertEquals(200000, parseTypedContext("200000"))
        assertEquals(262144, parseTypedContext("300000"))
        assertNull(parseTypedContext(""))
        assertNull(parseTypedContext("12.5"))
        assertEquals(10000, initialContextSelection(linear = true, savedOrRecommended = 10000, steps = textVisionContextSteps()))
    }

    @Test
    fun sliderStepIs512AndDoesNotApplyToTypedEntry() {
        assertEquals(10240, snapContextSlider(10000))
        assertEquals(9728, contextSliderDown(10000))
        assertEquals(10240, contextSliderUp(10000))
        assertEquals(32768, contextSliderDown(100000))
        assertEquals(32768, contextSliderUp(100000))
        assertEquals(512, contextSliderDown(512))
        assertEquals(1024, contextSliderUp(600))
        val steps = textVisionContextSteps()
        assertTrue(steps.contains(1536))
        assertFalse(steps.all { Integer.bitCount(it) == 1 })
    }

    @Test
    fun warningFollowsPeakAgainstPermissibleRamNotATokenThreshold() {
        val roomy = MemoryBudget(availMemBytes = 200L * mib, totalMemBytes = 12L * gib, lowMemory = false)
        val highContext = ContextBudget.assess(
            nCtx = 32768,
            weightBytes = 100L * mib,
            accelerator = LoadAccelerator.CPU,
            budget = roomy,
        )
        assertFalse(highContext.overBudget)
        assertNull(highContext.warning)
        assertEquals(32768, highContext.contextTokens)

        val tight = MemoryBudget(availMemBytes = 6L * gib, totalMemBytes = 8L * gib, lowMemory = false)
        val lowContext = ContextBudget.assess(
            nCtx = 512,
            weightBytes = 8L * gib,
            accelerator = LoadAccelerator.GPU,
            budget = tight,
        )
        assertTrue(lowContext.overBudget)
        assertEquals(512, lowContext.contextTokens)
        assertTrue(lowContext.warning!!.contains("several attempts"))
        assertTrue(lowContext.warning!!.contains("restarts the inference worker"))
        assertFalse(lowContext.warning!!.contains("10000"))
    }

    @Test
    fun lowMemoryUsesFreeRamAndANormalBudgetIgnoresIt() {
        val poorAvail = MemoryBudget(availMemBytes = 200L * mib, totalMemBytes = 12L * gib, lowMemory = false)
        val fitsTotal = ContextBudget.assess(4096, 500L * mib, LoadAccelerator.CPU, poorAvail)
        assertFalse(fitsTotal.overBudget)
        assertTrue(fitsTotal.peakBytes > poorAvail.availMemBytes)

        val low = poorAvail.copy(lowMemory = true)
        val underPressure = ContextBudget.assess(4096, 500L * mib, LoadAccelerator.CPU, low)
        assertTrue(underPressure.overBudget)
        assertEquals(4096, underPressure.contextTokens)
    }

    @Test
    fun noMemoryReadingDoesNotWarn() {
        val unread = MemoryBudget(availMemBytes = 0, totalMemBytes = 0, lowMemory = false)
        val result = ContextBudget.assess(131072, 8L * gib, LoadAccelerator.GPU, unread)
        assertFalse(result.overBudget)
        assertNull(result.warning)
        assertNull(ContextBudget.permissibleBytes(unread))
    }

    @Test
    fun overBudgetMatchesPeakAbovePermissible() {
        val budget = MemoryBudget(availMemBytes = 2L * gib, totalMemBytes = 8L * gib, lowMemory = false)
        val nCtx = 16384
        val result = ContextBudget.assess(nCtx, 3L * gib, LoadAccelerator.GPU, budget, hasProjector = true, cachedBinaryBytes = 80L * mib)
        val permissible = ContextBudget.permissibleBytes(budget)
        val peak = PeakResourcePredictor.estimate(
            PeakResourceInput(3L * gib, LoadAccelerator.GPU, nCtx = nCtx, hasProjector = true, cachedBinaryBytes = 80L * mib),
        )
        assertEquals(peak.totalBytes, result.peakBytes)
        assertEquals(peak.totalBytes > permissible!!, result.overBudget)
        assertEquals(nCtx, result.contextTokens)
    }

    @Test
    fun sliderTopLeavesOneGigabyteAfterWeightsKvAndScratch() {
        val gib = 1024L * 1024L * 1024L
        assertEquals(1L * gib, CONTEXT_RAM_BUFFER_BYTES)
        val weights = (1.05 * gib).toLong()
        val hybrid = hybridLayout(declaredContext = 262_144)
        assertEquals(262_144, maxContextSliderTokens(weights, 12L * gib, hybrid, 262_144))
        val hybridOnFive = maxContextSliderTokens(weights, 5L * gib, hybrid, 262_144)
        assertTrue(hybridOnFive < 262_144)
        assertTrue(contextFootprintBytes(hybridOnFive, weights, hybrid) <= 5L * gib - CONTEXT_RAM_BUFFER_BYTES)
        assertTrue(contextFootprintBytes(hybridOnFive + 512, weights, hybrid) > 5L * gib - CONTEXT_RAM_BUFFER_BYTES)

        val dense = AttentionLayout(
            kvHeadsPerLayer = List(24) { 4 },
            slidingWindowPerLayer = List(24) { false },
            headDim = 128,
            swaHeadDim = 128,
            slidingWindow = 0,
            convKernel = 0,
            embeddingLength = 2048,
            declaredContext = 262_144,
        )
        val denseOnFive = maxContextSliderTokens(weights, 5L * gib, dense, 262_144)
        assertTrue(denseOnFive < hybridOnFive)

        // 12 GB phone -> 11 GB ceiling; 8 GB phone -> 7 GB ceiling (including GPU + projector).
        val top12 = maxContextSliderTokens(
            weightBytes = 3L * gib,
            totalRamBytes = 12L * gib,
            layout = null,
            declaredContext = 131_072,
            accelerator = LoadAccelerator.GPU,
            hasProjector = true,
        )
        val peak12 = PeakResourcePredictor.estimate(
            PeakResourceInput(3L * gib, LoadAccelerator.GPU, nCtx = top12, hasProjector = true),
        )
        assertTrue(peak12.totalBytes <= 11L * gib)
        val peak12Next = PeakResourcePredictor.estimate(
            PeakResourceInput(3L * gib, LoadAccelerator.GPU, nCtx = top12 + 512, hasProjector = true),
        )
        assertTrue(peak12Next.totalBytes > 11L * gib)

        val top8 = maxContextSliderTokens(
            weightBytes = 3L * gib,
            totalRamBytes = 8L * gib,
            layout = null,
            declaredContext = 131_072,
            accelerator = LoadAccelerator.GPU,
            hasProjector = true,
        )
        val peak8 = PeakResourcePredictor.estimate(
            PeakResourceInput(3L * gib, LoadAccelerator.GPU, nCtx = top8, hasProjector = true),
        )
        assertTrue(peak8.totalBytes <= 7L * gib)
        assertTrue(top8 < top12)

        // No header: the name is not a stand-in for the layer mix, so 256K does not fit.
        val unnamed = maxContextSliderTokens(weights, 12L * gib, null, 262_144)
        assertTrue(unnamed < 262_144)

        assertEquals(512, maxContextSliderTokens(8L * gib, 8L * gib, hybrid, 262_144))
        assertEquals(32_768, maxContextSliderTokens(weights, 0L, hybrid, 262_144))

        val kv256 = contextKvBytes(262_144, weights, hybrid)
        assertTrue(kv256 in 3_200_000_000L..3_300_000_000L)
    }

    private fun hybridLayout(declaredContext: Int): AttentionLayout {
        val kinds = hybridLayerKinds
        return AttentionLayout(
            kvHeadsPerLayer = kinds.map { if (it == "c") 0 else 4 },
            slidingWindowPerLayer = kinds.map { it == "s" },
            headDim = 128,
            swaHeadDim = 128,
            slidingWindow = 256,
            convKernel = 7,
            embeddingLength = 2048,
            declaredContext = declaredContext,
        )
    }

    @Test
    fun acceleratorFollowsTheLoadTheModelWouldUse() {
        assertEquals(LoadAccelerator.CPU, contextLoadAccelerator("file:///m/gemma.gguf", AccelerationPreference.AUTO))
        assertEquals(LoadAccelerator.GPU, contextLoadAccelerator("file:///m/gemma.gguf", AccelerationPreference.PREFER_GPU))
        assertEquals(LoadAccelerator.NPU, contextLoadAccelerator("file:///m/gemma.gguf", AccelerationPreference.PREFER_NPU))
        assertEquals(LoadAccelerator.CPU, contextLoadAccelerator("file:///m/gemma.gguf", AccelerationPreference.CPU_ONLY))
        assertEquals(LoadAccelerator.GPU, contextLoadAccelerator("file:///m/gemma.litertlm", AccelerationPreference.AUTO))
        assertEquals(LoadAccelerator.GPU, contextLoadAccelerator("file:///m/gemma.litertlm", AccelerationPreference.PREFER_GPU))
        assertEquals(LoadAccelerator.NPU, contextLoadAccelerator("file:///m/gemma.litertlm", AccelerationPreference.PREFER_NPU))
        assertEquals(LoadAccelerator.CPU, contextLoadAccelerator("file:///m/gemma.litertlm", AccelerationPreference.CPU_ONLY))
        assertEquals(LoadAccelerator.NPU, contextLoadAccelerator("file:///m/sd.serialized.bin", AccelerationPreference.AUTO))
        assertTrue(contextHasProjector("file:///m/gemma.gguf", "file:///m/mmproj.gguf"))
        assertFalse(contextHasProjector("file:///m/gemma.litertlm", "file:///m/mmproj.gguf"))
        assertFalse(contextHasProjector("file:///m/gemma.gguf", null))
    }

    @Test
    fun lmkdNoteNamesTheRejectedContextAndTheContextThatLoaded() {
        val note = ContextBudget.lmkdMessage(rejected = 16384, loaded = 10240)
        assertTrue(note.contains("16384"))
        assertTrue(note.contains("10240"))
        assertTrue(note.contains("too high"))
        assertTrue(note.contains("lmkd"))
    }

    @Test
    fun cloudContextBoundsAllowOneMillionAndFormatMegatokens() {
        assertEquals(1_048_576, parseTypedContext("1048576", CLOUD_CONTEXT_MAX))
        assertEquals(262_144, parseTypedContext("1048576"))
        assertEquals("1M", formatContextLabel(1_048_576))
        assertEquals("1M", formatContextLabel(1_000_000))
        assertEquals(0, contextSliderStops(1_048_576, CLOUD_CONTEXT_MAX))
        assertEquals(listOf(512, 262_656, 524_800, 786_432, 1_048_576), contextSliderTickLabels(1_048_576, CLOUD_CONTEXT_MAX))
    }
}
