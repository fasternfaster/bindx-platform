package org.bindx.chat.ui

import android.app.Activity
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.bindx.chat.data.AttachmentItem
import org.bindx.chat.data.ConversationTree
import org.bindx.chat.data.MessageNode
import org.bindx.chat.tools.ToolRound
import org.bindx.chat.ui.components.ModelOption
import org.bindx.chat.ui.components.assessSpokeContextBudget
import org.bindx.chat.ui.components.buildContextCapacityDisplayState
import org.bindx.chat.ui.components.computeContextBreakdown
import org.bindx.chat.ui.components.formatContextGrewNotice
import org.bindx.chat.ui.components.resolveSpokeGaugeMaxContext
import org.bindx.chat.viewmodel.InferenceCoordinator
import org.bindx.client.BindXClient
import org.bindx.client.InferenceEvent
import org.bindx.client.ModelContextTuning
import org.bindx.core.IBindXService
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStats
import org.bindx.core.Modality
import org.bindx.runtime.common.ContextBudget
import org.bindx.runtime.engine.LoadAccelerator
import org.bindx.runtime.engine.MemoryBudget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SpokeContextCapacityTest {
    @get:Rule
    val tempFolder = TemporaryFolder()
    private fun localModel(
        contextWindow: Int = 8192,
        loadedContextWindow: Int = 0,
        growContext: Boolean = false,
    ) = ModelOption(
        id = "gemma-4-2b",
        name = "Gemma 4 2B",
        modality = Modality.TEXT_LLM,
        tier = "SMALL",
        sizeText = "1.5 GB",
        sizeBytes = 1_500_000_000L,
        contextWindow = contextWindow,
        loadedContextWindow = loadedContextWindow,
        growContext = growContext,
    )

    private fun localTuning(
        saved: Int = 8192,
        loaded: Int = 2048,
        grow: Boolean = false,
        totalRamBytes: Long = 8L * 1024L * 1024L * 1024L,
        availRamBytes: Long = 3L * 1024L * 1024L * 1024L,
        lmkdRejected: Int = 0,
        lmkdLoaded: Int = 0,
    ) = ModelContextTuning(
        modelId = "gemma-4-2b",
        displayName = "Gemma 4 2B",
        modality = Modality.TEXT_LLM,
        isCloud = false,
        supportsContextControl = true,
        supportsGrow = true,
        savedContextTokens = saved,
        loadedContextTokens = loaded,
        maxAnswerTokens = 1024,
        growToCeiling = grow,
        sliderMin = 512,
        sliderStep = 512,
        sliderMax = 32768,
        typedMin = 512,
        typedMax = 262144,
        recommendedContext = 4096,
        recommendedSource = "default",
        weightBytes = 1_500_000_000L,
        accelerator = "GPU",
        hasProjector = false,
        cachedBinaryBytes = 0L,
        availRamBytes = availRamBytes,
        totalRamBytes = totalRamBytes,
        lowMemory = false,
        memoryMeasured = totalRamBytes > 0L,
        lmkdRejected = lmkdRejected,
        lmkdLoaded = lmkdLoaded,
    )

    @Test
    fun gaugeUsesLoadedWindowForLocalAndCeilingForWebApi() {
        val local = localModel(contextWindow = 8192, loadedContextWindow = 2048, growContext = true)
        assertEquals(3584, resolveSpokeGaugeMaxContext(local, activeLoadedWindow = 3584, tuning = null))
        assertEquals(2048, resolveSpokeGaugeMaxContext(local, activeLoadedWindow = 0, tuning = null))

        val unloaded = localModel(contextWindow = 8192, loadedContextWindow = 0, growContext = false)
        assertEquals(8192, resolveSpokeGaugeMaxContext(unloaded, activeLoadedWindow = 0, tuning = null))

        val cloud = ModelOption(
            id = "webapi://openai/gpt-4o",
            name = "GPT-4o",
            modality = Modality.TEXT_LLM,
            tier = "LARGE",
            sizeText = "API",
            isCloud = true,
            contextWindow = 128000,
            loadedContextWindow = 2048,
        )
        assertEquals(128000, resolveSpokeGaugeMaxContext(cloud, activeLoadedWindow = 2048, tuning = null))
    }

    @Test
    fun displayStateEnablesRamAndGrowOnlyForOnDeviceTextAndVision() {
        val localState = buildContextCapacityDisplayState(
            usedTokens = 900,
            effectiveWindow = 2048,
            model = localModel(contextWindow = 8192, loadedContextWindow = 2048, growContext = true),
            tuning = localTuning(saved = 8192, loaded = 2048, grow = true),
        )
        assertTrue(localState.showAdjustControls)
        assertTrue(localState.showRamImpact)
        assertTrue(localState.showGrowToggle)
        assertFalse(localState.isCloud)
        assertEquals(8192, localState.ceilingTokens)
        assertEquals(2048, localState.loadedTokens)

        val cloudModel = ModelOption(
            id = "webapi://openai/gpt-4o",
            name = "GPT-4o",
            modality = Modality.TEXT_LLM,
            tier = "LARGE",
            sizeText = "API",
            isCloud = true,
            contextWindow = 65536,
        )
        val cloudTuning = localTuning().copy(
            modelId = cloudModel.id,
            displayName = "GPT-4o",
            isCloud = true,
            supportsContextControl = false,
            supportsGrow = false,
            savedContextTokens = 65536,
            loadedContextTokens = 0,
        )
        val cloudState = buildContextCapacityDisplayState(
            usedTokens = 1200,
            effectiveWindow = 65536,
            model = cloudModel,
            tuning = cloudTuning,
        )
        assertFalse(cloudState.showAdjustControls)
        assertFalse(cloudState.showRamImpact)
        assertFalse(cloudState.showGrowToggle)
        assertTrue(cloudState.isCloud)

        val ttsModel = localModel().copy(modality = Modality.TTS)
        val ttsState = buildContextCapacityDisplayState(0, 2048, ttsModel, tuning = null)
        assertFalse(ttsState.showAdjustControls)
    }

    @Test
    fun budgetAssessmentWarnsWithoutClampingSelectedTokensAndFormatsLmkd() {
        val tightDevice = localTuning(
            totalRamBytes = 4L * 1024L * 1024L * 1024L,
            availRamBytes = 1500L * 1024L * 1024L,
            lmkdRejected = 16384,
            lmkdLoaded = 8192,
        )
        val assessment = assessSpokeContextBudget(contextTokens = 32768, tuning = tightDevice)
        assertNotNull(assessment)
        assertEquals(32768, assessment!!.contextTokens)
        assertTrue(assessment.overBudget)
        assertEquals(ContextBudget.WARNING, assessment.warning)

        assertEquals(
            "16384 was too high and caused lmkd. The context that loaded is 8192.",
            ContextBudget.lmkdMessage(tightDevice.lmkdRejected, tightDevice.lmkdLoaded),
        )

        val cloudTuning = tightDevice.copy(isCloud = true, supportsGrow = false)
        assertNull(assessSpokeContextBudget(contextTokens = 32768, tuning = cloudTuning))
    }

    @Test
    fun budgetAssessmentUsesMoeCacheBytesForStreamingModels() {
        val device12G = MemoryBudget(
            availMemBytes = 8L * 1024L * 1024L * 1024L,
            totalMemBytes = 12L * 1024L * 1024L * 1024L,
            lowMemory = false,
        )
        val weight47G = 47L * 1024L * 1024L * 1024L
        val moeCache2G = 2048L * 1024L * 1024L
        val streamingTuning = localTuning(
            totalRamBytes = device12G.totalMemBytes,
            availRamBytes = device12G.availMemBytes,
        ).copy(
            weightBytes = weight47G,
            moeCacheBytes = moeCache2G,
        )

        val assessment = assessSpokeContextBudget(contextTokens = 4096, tuning = streamingTuning)
        val expected = ContextBudget.assess(
            nCtx = 4096,
            weightBytes = weight47G,
            accelerator = LoadAccelerator.GPU,
            budget = device12G,
            moeCacheBytes = moeCache2G,
        )
        assertNotNull(assessment)
        assertEquals(expected.peak.totalBytes, assessment!!.peak.totalBytes)
        assertEquals(expected.peak.weightBytes, assessment.peak.weightBytes)
        assertEquals(expected.peak.kvBytes, assessment.peak.kvBytes)
        assertFalse(assessment.overBudget)

        val unstreamed = assessSpokeContextBudget(
            contextTokens = 4096,
            tuning = streamingTuning.copy(moeCacheBytes = 0L),
        )
        assertTrue(unstreamed!!.overBudget)
    }

    @Test
    fun growNoticeFormatsReloadAnnouncement() {
        val stats = InferenceStats(
            promptTokens = 1600,
            completionTokens = 100,
            loadedContextTokens = 3584,
            contextGrew = true,
        )
        assertEquals(
            "Context grew to ${stats.loadedContextTokens} tokens and the conversation was reloaded.",
            formatContextGrewNotice(stats.loadedContextTokens),
        )
    }

    @Test
    fun streamInferenceForwardsLoadedContextStatsAndGrewFlag() {
        val cacheDir = tempFolder.newFolder("spoke-ctx-test")
        val fakePrefs = java.lang.reflect.Proxy.newProxyInstance(
            android.content.SharedPreferences::class.java.classLoader,
            arrayOf(android.content.SharedPreferences::class.java),
        ) { _, method, args ->
            when (method.name) {
                "contains" -> false
                "getBoolean", "getInt", "getLong", "getFloat", "getString" -> args?.getOrNull(1)
                "getAll" -> mutableMapOf<String, Any>()
                else -> null
            }
        } as android.content.SharedPreferences
        val fakeActivity = object : Activity() {
            override fun getFilesDir(): File = cacheDir
            override fun getCacheDir(): File = cacheDir
            override fun getSharedPreferences(name: String?, mode: Int): android.content.SharedPreferences = fakePrefs
        }
        val fakeService = java.lang.reflect.Proxy.newProxyInstance(
            IBindXService::class.java.classLoader,
            arrayOf(IBindXService::class.java),
        ) { _, method, _ ->
            when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                else -> null
            }
        } as IBindXService
        val client = BindXClient(fakeActivity, fakeService)
        val expectedStats = InferenceStats(
            promptTokens = 1500,
            completionTokens = 10,
            contextTokens = 1510,
            loadedContextTokens = 3584,
            contextGrew = true,
        )
        val coordinator = object : InferenceCoordinator(fakeActivity) {
            override fun openStream(client: BindXClient, request: InferenceRequest): Flow<InferenceEvent> = flowOf(
                InferenceEvent.Token("Hi"),
                InferenceEvent.Complete(
                    finishReason = "STOP",
                    promptTokens = 1500,
                    completionTokens = 10,
                    durationMs = 25L,
                    stats = expectedStats,
                ),
            )
        }
        val tree = ConversationTree()
        val user = tree.addRootMessage(sender = "USER", text = "Hello")
        val ai = tree.appendChild(user.id, "AI", "")
        val observedStats = mutableListOf<InferenceStats>()
        runBlocking {
            coordinator.streamInference(
                scope = this,
                client = client,
                conversationTree = tree,
                aiNodeId = ai.id,
                prompt = "Hello",
                currentModelName = "Gemma 4 2B",
                availableModels = listOf(localModel(contextWindow = 8192, loadedContextWindow = 2048, growContext = true)),
                customSystemPrompt = "",
                onDisplayRefresh = {},
                onVoiceTranscriptUpdated = {},
                onInferenceCompleted = { _, _ -> },
                onInferenceFailed = { _, _ -> },
                onGenerationStateChanged = {},
                onCompleteStats = { observedStats += it },
            )
        }
        val captured = observedStats.single()
        assertEquals(3584, captured.loadedContextTokens)
        assertTrue(captured.contextGrew)
    }

    @Test
    fun contextBreakdownScalesProportionallyAndSlicesFromLastMemoryAnchor() {
        val oldUser = MessageNode(sender = "USER", text = "Old question before compression ".repeat(20))
        val anchor = MessageNode(sender = "AI", text = "Anchor summary", route = "Context Memory Anchor")
        val recentUser = MessageNode(
            sender = "USER",
            text = "What is the weather in NYC?",
            attachments = listOf(AttachmentItem(name = "notes.txt", mimeType = "text/plain", extractedText = "Sunny notes")),
        )
        val recentAi = MessageNode(
            sender = "AI",
            text = "It is sunny in NYC.",
            thinkingText = "I should call the weather tool first.",
            toolRounds = listOf(
                ToolRound(
                    id = "c1",
                    name = "web_search",
                    arguments = """{"query":"NYC weather"}""",
                    result = "72F sunny",
                    error = false,
                    preface = "Checking weather.",
                    thinking = "Formulating search query.",
                ),
            ),
        )

        val breakdown = computeContextBreakdown(
            activeBranch = listOf(oldUser, anchor, recentUser, recentAi),
            systemPrompt = "You are a concise assistant.",
            offeredToolsChars = 240,
            usedTokens = 200,
            windowTokens = 2048,
        )

        assertEquals(
            200,
            breakdown.toolsAndSystemTokens +
                breakdown.toolCallsTokens +
                breakdown.thinkingTokens +
                breakdown.conversationTokens,
        )
        assertTrue(breakdown.toolsAndSystemTokens > 0)
        assertTrue(breakdown.toolCallsTokens > 0)
        assertTrue(breakdown.thinkingTokens > 0)
        assertTrue(breakdown.conversationTokens > 0)
        assertTrue(breakdown.toolsAndSystemTokens > breakdown.toolCallsTokens)

        // Compare against branch without oldUser: exact same result because anchor slices earlier turns.
        val withoutOld = computeContextBreakdown(
            activeBranch = listOf(anchor, recentUser, recentAi),
            systemPrompt = "You are a concise assistant.",
            offeredToolsChars = 240,
            usedTokens = 200,
            windowTokens = 2048,
        )
        assertEquals(withoutOld, breakdown)

        val empty = computeContextBreakdown(
            activeBranch = listOf(recentUser),
            systemPrompt = "System",
            offeredToolsChars = 100,
            usedTokens = 0,
            windowTokens = 2048,
        )
        assertEquals(0, empty.toolsAndSystemTokens)
        assertEquals(0, empty.toolCallsTokens)
        assertEquals(0, empty.thinkingTokens)
        assertEquals(0, empty.conversationTokens)
    }

    @Test
    fun toolsAndSystemTokensStayFixedDuringLiveThinkingAndToolStreaming() {
        val user = MessageNode(id = "u1", sender = "USER", text = "Build an interactive solar system")
        val aiEarly = MessageNode(
            id = "a1",
            sender = "AI",
            text = "",
            isGenerating = true,
            thinkingText = "Planning layout.",
        )
        val aiMidThinking = MessageNode(
            id = "a1",
            sender = "AI",
            text = "",
            isGenerating = true,
            thinkingText = "Planning layout. ".repeat(120),
        )
        val aiStreamingTool = MessageNode(
            id = "a1",
            sender = "AI",
            text = "",
            isGenerating = true,
            thinkingText = "Planning layout. ".repeat(120),
            liveToolName = "canvas_write",
            liveToolArguments = """{"content":"${"<div>planet</div>\n".repeat(100)}"}""",
        )

        val systemPrompt = "You are a helpful coding assistant."
        val offeredToolsChars = 4_000

        val b1 = computeContextBreakdown(listOf(user, aiEarly), systemPrompt, offeredToolsChars, usedTokens = 1_200, windowTokens = 32_768)
        val b2 = computeContextBreakdown(listOf(user, aiMidThinking), systemPrompt, offeredToolsChars, usedTokens = 1_900, windowTokens = 32_768)
        val b3 = computeContextBreakdown(listOf(user, aiStreamingTool), systemPrompt, offeredToolsChars, usedTokens = 2_800, windowTokens = 32_768)

        assertEquals(b1.toolsAndSystemTokens, b2.toolsAndSystemTokens)
        assertEquals(b2.toolsAndSystemTokens, b3.toolsAndSystemTokens)
        assertTrue(b2.thinkingTokens > b1.thinkingTokens)
        assertTrue(b3.toolCallsTokens > b2.toolCallsTokens)
        assertEquals(2_800, b3.toolsAndSystemTokens + b3.toolCallsTokens + b3.thinkingTokens + b3.conversationTokens)
    }

    @Test
    fun contextBreakdownExcludesPriorTurnsThinkingWhenPreservationIsOff() {
        val u1 = MessageNode(id = "u1", sender = "USER", text = "First question")
        val a1 = MessageNode(
            id = "a1",
            sender = "AI",
            text = "Short answer.",
            thinkingText = "Very long earlier thinking. ".repeat(200),
        )
        val u2 = MessageNode(id = "u2", sender = "USER", text = "Follow up")
        val a2 = MessageNode(id = "a2", sender = "AI", text = "Second answer.", thinkingText = null)

        val omitted = computeContextBreakdown(
            activeBranch = listOf(u1, a1, u2, a2),
            systemPrompt = "System",
            offeredToolsChars = 400,
            usedTokens = 500,
            windowTokens = 8192,
            includePriorThinking = false,
        )
        assertEquals(0, omitted.thinkingTokens)

        val preserved = computeContextBreakdown(
            activeBranch = listOf(u1, a1, u2, a2),
            systemPrompt = "System",
            offeredToolsChars = 400,
            usedTokens = 500,
            windowTokens = 8192,
            includePriorThinking = true,
        )
        assertTrue(preserved.thinkingTokens > 0)
    }
}
