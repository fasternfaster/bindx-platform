package org.bindx.runtime.engine.worker

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import org.bindx.core.BindXError
import org.bindx.core.InferenceRequest
import org.bindx.core.TokenPipeWriter
import org.bindx.runtime.engine.AudioClip
import org.bindx.runtime.engine.CompositeInferenceEngine
import org.bindx.runtime.engine.EnginePrompt
import org.bindx.runtime.engine.HardwareAssetMatrix
import org.bindx.runtime.engine.LlamaEngine
import org.bindx.runtime.engine.TokenListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Characterization of WorkerTextTurn's session routing and speech-out failures, recorded before the
 * Sprint 26 split so the split can be checked against it. Engines are mocks; only the call shape is pinned.
 */
class WorkerTextTurnCharacterizationTest {
    private data class Gen(val prompt: String, val applyTemplate: Boolean, val maxThought: Int, val warm: Boolean, val audio: Int)

    private val chat = "101:org.bindx.chat:chat-1"
    private val oneShot = "101:org.bindx.chat:ephemeral-1"
    private val listener = TokenListener { true }

    private val context = mockk<Context>(relaxed = true).also {
        every { it.getSystemService(any<String>()) } returns null
    }
    private val engine = mockk<CompositeInferenceEngine>(relaxed = true)
    private val turn = WorkerTextTurn(context, engines = { engine }, openModelFd = { 0 }).also { it.slots.bindModel("m") }

    private fun spec(maxThought: Int = -1) = WorkerLoadSpec(
        modelUri = "content://m", sizeBytes = 1, format = "GGUF", nCtx = 2048, nThreads = 4,
        temperature = 0f, topP = 1f, topK = 1, maxTokens = 64, projectorUri = null, acceleration = "CPU",
        applyChatTemplate = true, expectShaderCompile = false, modelId = "m", modality = "TEXT_LLM",
        displayName = "M", swapFrom = "", swapTo = "", maxThoughtTokens = maxThought,
    )

    private fun request(session: String, silent: Boolean = false) = InferenceRequest(requestId = "r1", prompt = "p", sessionId = session, silent = silent)

    private fun clip() = AudioClip(ByteBuffer.allocateDirect(16), 4)

    /** A llama mock that records each generate call and answers from [results] in order (true when exhausted). */
    private fun llama(calls: MutableList<Gen>, results: List<Boolean> = emptyList(), spanKnown: Boolean = true): LlamaEngine {
        val l = mockk<LlamaEngine>(relaxed = true)
        every { l.thoughtSpanKnown() } returns spanKnown
        every { l.stateSizeBytes() } returns 0L
        every { l.captureState() } returns byteArrayOf(7)
        every { l.restoreState(any()) } returns true
        every { l.asrPreset(any()) } returns null
        every { l.generate(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            calls += Gen(arg(0), arg(6), arg(7), arg(9), arg<List<AudioClip>>(11).size)
            results.getOrElse(calls.size - 1) { true }
        }
        return l
    }

    private fun committedChat(): List<Any> {
        turn.slots.switchTo(chat, null, permissibleBytes = 0L)
        turn.slots.commit("Hello", "hi there")
        return turn.slots.activeTurns.toList()
    }

    private val followUp = "User: Hello\nAssistant: hi there\n\nUser: And the river?"

    @Test
    fun oneShotTextReadsTheWholeJoinedPrompt() {
        val calls = mutableListOf<Gen>()
        val l = llama(calls)
        assertTrue(turn.generateSession(request(oneShot), null, l, engine, "q", "sys", spec(), emptyList(), "", listener))
        assertEquals(listOf(Gen(EnginePrompt.join("q", "sys"), true, -1, false, 0)), calls)
        verify { l.clearKv() }
    }

    @Test
    fun warmFollowUpReadsOnlyTheNewUserText() {
        val stored = committedChat()
        val calls = mutableListOf<Gen>()
        val l = llama(calls)
        assertTrue(turn.generateSession(request(chat), null, l, engine, followUp, null, spec(), emptyList(), "", listener))
        assertEquals(listOf(Gen("And the river?", false, -1, true, 0)), calls)
        assertEquals(stored, turn.slots.activeTurns.toList())
    }

    @Test
    fun warmMissWithNoTokensRereadsTheWholePromptAndDropsTurns() {
        val stored = committedChat()
        val calls = mutableListOf<Gen>()
        val l = llama(calls, results = listOf(false, true))
        assertTrue(turn.generateSession(request(chat), null, l, engine, followUp, null, spec(), emptyList(), "", listener))
        assertEquals(
            listOf(Gen("And the river?", false, -1, true, 0), Gen(EnginePrompt.join(followUp, null), true, -1, false, 0)),
            calls,
        )
        assertTrue(turn.slots.activeTurns.isEmpty())
    }

    @Test
    fun unknownThoughtSpanFallsBackToAFullPrefill() {
        val stored = committedChat()
        val calls = mutableListOf<Gen>()
        val l = llama(calls, spanKnown = false)
        assertTrue(turn.generateSession(request(chat), null, l, engine, followUp, null, spec(), emptyList(), "", listener))
        assertEquals(listOf(Gen(EnginePrompt.join(followUp, null), true, -1, false, 0)), calls)
        assertTrue(turn.slots.activeTurns.isEmpty())
    }

    @Test
    fun transcriptionIsAThrowawayWithThinkingOffThatKeepsTheChat() {
        val stored = committedChat()
        val calls = mutableListOf<Gen>()
        val l = llama(calls)
        assertTrue(turn.generateSession(request(chat, silent = true), null, l, engine, "Transcribe", null, spec(), emptyList(), "", listener, listOf(clip())))
        assertEquals(listOf(Gen("Transcribe", true, 0, false, 1)), calls)
        verify { l.restoreState(byteArrayOf(7)) }
        assertEquals(stored, turn.slots.activeTurns.toList())
        assertEquals(chat, turn.slots.activeId)
    }

    @Test
    fun speechInReadsTheWholePromptWithTheClipsAndDropsTurns() {
        val stored = committedChat()
        val calls = mutableListOf<Gen>()
        val l = llama(calls)
        assertTrue(turn.generateSession(request(chat), null, l, engine, followUp, "sys", spec(), emptyList(), "", listener, listOf(clip(), clip())))
        assertEquals(listOf(Gen(EnginePrompt.join(followUp, "sys"), true, -1, false, 2)), calls)
        assertTrue(turn.slots.activeTurns.isEmpty())
    }

    @Test
    fun silentOneShotWithoutASnapshotFailsWithoutGenerating() {
        val calls = mutableListOf<Gen>()
        val l = llama(calls)
        every { l.captureState() } returns null
        assertFalse(turn.generateSession(request(oneShot, silent = true), null, l, engine, "q", null, spec(), emptyList(), "", listener))
        assertTrue(calls.isEmpty())
    }

    @Test
    fun silentTurnOnTheChatRestoresTheKvAndKeepsTurns() {
        val stored = committedChat()
        val calls = mutableListOf<Gen>()
        val l = llama(calls)
        assertTrue(turn.generateSession(request(chat, silent = true), null, l, engine, followUp, null, spec(), emptyList(), "", listener))
        assertEquals(listOf(Gen("And the river?", false, -1, true, 0)), calls)
        verify { l.restoreState(byteArrayOf(7)) }
        assertEquals(stored, turn.slots.activeTurns.toList())
    }

    @Test
    fun noLlamaOrLiteRtStreamsTheJoinedPromptThroughTheComposite() {
        every { engine.streamInference(any(), any()) } answers {
            arg<TokenListener>(1).onToken("x")
            Unit
        }
        assertTrue(turn.generateSession(request(oneShot), null, null, engine, "q", "sys", spec(), emptyList(), "", listener))
        verify { engine.streamInference(EnginePrompt.join("q", "sys"), any()) }
    }

    private class Events : WorkerTurnEvents {
        val errors = mutableListOf<Pair<Int, String>>()
        var finished = 0
        override fun onStatus(code: Int, detail: String, elapsedMs: Long) = Unit
        override fun onError(code: Int, message: String) {
            errors += code to message
        }
        override fun onFinished(chunksWritten: Int, promptTokens: Int, durationMs: Long, auditJson: String) {
            finished++
        }
    }

    @Test
    fun speakOutRefusesAnUnknownVoiceBeforeTouchingTheEngine() {
        val l = llama(mutableListOf())
        val events = Events()
        turn.speakOut(request(chat), l, "Hi.", "robot", spec(), TokenPipeWriter(ByteArrayOutputStream()), events, 0L, false, 0L) { false }
        assertEquals(BindXError.ERROR_BAD_REQUEST, events.errors.single().first)
        assertTrue(events.errors.single().second.startsWith("Unknown LFM3 voice 'robot'"))
        verify(exactly = 0) { l.speechOut(any(), any(), any(), any(), any(), any()) }
        assertEquals(0, events.finished)
    }

    @Test
    fun speakOutReportsANativeFailureAsInternal() {
        val l = llama(mutableListOf())
        every { l.speechOut(any(), any(), any(), any(), any(), any()) } throws IllegalStateException("no vocoder")
        val events = Events()
        mockkObject(HardwareAssetMatrix)
        every { HardwareAssetMatrix.getSocModel() } returns ""
        try {
            turn.speakOut(request(chat), l, "Hi.", null, spec(), TokenPipeWriter(ByteArrayOutputStream()), events, 0L, false, 0L) { false }
        } finally {
            unmockkObject(HardwareAssetMatrix)
        }
        assertEquals(listOf(BindXError.ERROR_INTERNAL to "no vocoder"), events.errors)
        assertEquals(0, events.finished)
    }

    @Test
    fun workerLoadSpec_roundTripsDraftUri() {
        val raw = spec().copy(draftUri = "content://models/mtp-gemma.gguf").toJson()
        assertEquals("content://models/mtp-gemma.gguf", WorkerLoadSpec.fromJson(raw).draftUri)
        assertEquals(null, WorkerLoadSpec.fromJson(spec().toJson()).draftUri)
    }

    @Test
    fun contextWindowChangeForcesColdReloadAndDiscardsWarmKvInRam() {
        val loadedConfigs = mutableListOf<org.bindx.runtime.engine.EngineConfig>()
        val eng = mockk<CompositeInferenceEngine>(relaxed = true)
        every { eng.isReady() } answers { loadedConfigs.isNotEmpty() }
        every { eng.loadModel(any(), any(), any()) } answers {
            loadedConfigs += arg<org.bindx.runtime.engine.EngineConfig>(2)
            true
        }
        val tmpRoot = java.io.File.createTempFile("bindx_wt_", "_dir").apply {
            delete()
            mkdirs()
        }
        val localContext = mockk<Context>(relaxed = true).also {
            every { it.getSystemService(any<String>()) } returns null
            every { it.filesDir } returns tmpRoot
        }
        val localTurn = WorkerTextTurn(localContext, engines = { eng }, openModelFd = { 12 })
        val pfd = mockk<android.os.ParcelFileDescriptor>(relaxed = true)
        io.mockk.mockkStatic(android.net.Uri::class)
        every { android.net.Uri.parse(any()) } returns mockk(relaxed = true)
        io.mockk.mockkObject(org.bindx.core.TokenPipeHelper)
        every { org.bindx.core.TokenPipeHelper.openWriter(any()) } returns TokenPipeWriter(ByteArrayOutputStream())
        every { org.bindx.core.TokenPipeHelper.closePipe(any()) } returns Unit
        try {
            val preloadReq = request(chat).copy(executionMode = org.bindx.core.ExecutionMode.PRELOAD)
            val events = Events()
            localTurn.run(preloadReq, pfd, null, spec().copy(nCtx = 2048), events)
            assertEquals("errors=${events.errors}", 1, loadedConfigs.size)
            assertEquals(2048, loadedConfigs.last().contextLength)

            localTurn.slots.bindModel("m")
            localTurn.slots.switchTo(chat, null, permissibleBytes = 0L)
            localTurn.slots.commit("hello", "world")
            assertEquals(2, localTurn.slots.activeTurns.size)

            // Same context keeps resident engine and warm KV slots.
            localTurn.run(preloadReq, pfd, null, spec().copy(nCtx = 2048), events)
            assertEquals(1, loadedConfigs.size)
            assertEquals(2, localTurn.slots.activeTurns.size)

            // Raised context triggers cold reload and clears warm KV in RAM only (no session_kv/ write).
            localTurn.run(preloadReq, pfd, null, spec().copy(nCtx = 3584), events)
            assertEquals(2, loadedConfigs.size)
            assertEquals(3584, loadedConfigs.last().contextLength)
            assertEquals(0, localTurn.slots.activeTurns.size)
            assertFalse(java.io.File(tmpRoot, "session_kv").exists())
        } finally {
            io.mockk.unmockkObject(org.bindx.core.TokenPipeHelper)
            io.mockk.unmockkStatic(android.net.Uri::class)
            tmpRoot.deleteRecursively()
        }
    }
}
