package org.bindx.chat.viewmodel

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import java.util.ArrayDeque
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.bindx.chat.data.AttachmentItem
import org.bindx.chat.data.ConversationTree
import org.bindx.chat.data.MessageNode
import org.bindx.chat.tools.SpokeTools
import org.bindx.chat.tools.ToolAudit
import org.bindx.chat.tools.ToolLoop
import org.bindx.chat.tools.ToolRoundText
import org.bindx.chat.tools.ToolRun
import org.bindx.chat.ui.components.ModelOption
import org.bindx.client.BindXClient
import org.bindx.client.BindXException
import org.bindx.client.InferenceEvent
import org.bindx.core.BindXError
import org.bindx.core.GeneratedImage
import org.bindx.core.IBindXService
import org.bindx.core.InferenceAck
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStats
import org.bindx.core.Modality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Locks the outcomes of [InferenceCoordinator.streamInference] before the file split.
 * The stream itself is scripted. Routing, retry, cancel, timeout, and the final bubble text are not.
 */
class StreamInferenceCharacterizationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var client: BindXClient
    private lateinit var service: IBindXService

    @Before
    fun setUp() {
        context = SpokeStreamContext(tempFolder.newFolder("spoke-cache"))
        service = java.lang.reflect.Proxy.newProxyInstance(
            IBindXService::class.java.classLoader,
            arrayOf(IBindXService::class.java),
        ) { _, method, _ ->
            when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                java.lang.Float.TYPE -> 0f
                java.lang.Double.TYPE -> 0.0
                else -> null
            }
        } as IBindXService
        client = BindXClient(context, service)
    }

    @Test
    fun aTextReplyKeepsTheTokensAndCompletes() {
        val harness = harness(
            script(
                InferenceEvent.Routing("Qwen route"),
                InferenceEvent.Token("Hello"),
                complete(),
            ),
        )
        val node = harness.run(prompt = "hello", system = "Be brief")

        assertEquals("Hello", node.text)
        assertEquals("Qwen route", node.route)
        assertFalse(node.isError)
        assertFalse(node.isGenerating)
        assertEquals(1, node.completionTokens)
        assertEquals(listOf("Hello"), harness.completed)
        assertTrue(harness.failed.isEmpty())
        assertEquals(listOf(true, false), harness.generations)
        assertEquals(listOf(Modality.TEXT_LLM, null), harness.modalities)
        val request = harness.requests.single()
        assertEquals(Modality.TEXT_LLM, request.modality)
        assertEquals("qwen", request.preferredModelId)
        assertTrue(request.systemPrompt!!.startsWith("Be brief\nCurrent date: "))
        assertTrue(request.prompt.startsWith("System: Be brief\nCurrent date: "))
        assertTrue(request.prompt.endsWith("\n\nhello"))
        assertFalse(request.prompt.contains("Current time:"))
        assertTrue(request.historyInPrompt)
        assertFalse(request.allowWebApi)
        assertNull(request.textParams?.maxTokens)
        assertNull(request.textParams?.thoughtTier)
    }

    @Test
    fun aWebApiModelWithTheSameNameAsAnInstalledFileIsTheOneRequested() {
        val installed = textModel().copy(id = "LFM3-1.7B", name = "LFM3-1.7B")
        val web = textModel().copy(
            id = "webapi://ep/LFM3-1.7B",
            name = "LFM3-1.7B",
            isCloud = true,
            format = "API",
        )
        val harness = harness(script(InferenceEvent.Token("hi"), complete()))
        harness.run(
            prompt = "hello",
            models = listOf(installed, web),
            modelKey = web.id,
        )

        val request = harness.requests.single()
        assertEquals(web.id, request.preferredModelId)
        assertTrue(request.allowWebApi)
        assertEquals("hi", harness.completed.single())
    }

    @Test
    fun webApiTimingsUseServerReadAndGenerationAndLabelTtft() {
        val harness = harness(
            script(
                InferenceEvent.Token("Hello"),
                InferenceEvent.Complete(
                    finishReason = "STOP",
                    promptTokens = 236,
                    completionTokens = 99,
                    durationMs = 900L,
                    stats = InferenceStats(
                        promptTokens = 10,
                        completionTokens = 35,
                        durationMs = 900L,
                        ttftMs = 400L,
                        prefillMs = 31L,
                        generationMs = 661L,
                        contextTokens = 45,
                        apiTimings = true,
                    ),
                ),
            ),
        )
        val node = harness.run(prompt = "hello")
        val user = harness.tree.nodes[node.parentId]!!

        assertEquals(35, node.completionTokens)
        assertEquals(400L, node.loadDurationMs)
        assertEquals(661L, node.latencyMs - node.loadDurationMs)
        assertTrue(node.apiTimings)
        assertEquals(51.4f, node.tokensPerSec, 0.01f)
        assertEquals(10, node.promptTokens)
        assertEquals(31L, node.prefillMs)
        assertEquals(10, user.promptTokens)
        assertEquals(31L, user.prefillMs)
    }

    @Test
    fun anAskAnswerIsAUserTurnAndWorkedStaysOnThatCall() {
        val calls = """[{"id":"c1","name":"ask_user","arguments":"{\"question\":\"Tea or coffee?\",\"choices\":[\"Tea\",\"Coffee\"]}"}]"""
        val harness = harness(
            script(
                InferenceEvent.Token("Which one?"),
                InferenceEvent.Complete(
                    finishReason = "STOP",
                    promptTokens = 1,
                    completionTokens = 1,
                    durationMs = 20L,
                    stats = InferenceStats(toolCallsJson = calls),
                ),
            ),
            script(InferenceEvent.Token("Tea it is."), complete()),
            askUser = true,
        )
        var frozen = 0L
        var rowsWhileWaiting = 0
        harness.coordinator.askUser = {
            val ask = harness.tree.nodes.values.single { it.sender == "AI" && it.toolRounds.isNotEmpty() }
            frozen = ask.workDurationMs
            rowsWhileWaiting = harness.tree.getActiveDisplayThread().size
            assertFalse(ask.isGenerating)
            assertEquals("", ask.text)
            assertEquals("Which one?", ask.toolRounds.single().preface)
            assertEquals("", ask.toolRounds.single().result)
            assertNull(ToolRoundText.statusMark(ask.toolRounds.single().name, "", false))
            delay(150)
            "Tea"
        }
        val ask = harness.run(
            prompt = "drink?",
            models = listOf(textModel().copy(canCallTools = true)),
        )

        assertEquals(2, rowsWhileWaiting)
        assertTrue(frozen > 0L)
        assertEquals(frozen, ask.workDurationMs)
        assertEquals("", ask.text)
        assertEquals("Tea", ask.toolRounds.single().result)
        assertFalse(ask.toolRounds.single().error)
        val selection = harness.tree.nodes[ask.childrenIds.single()]!!
        assertEquals("USER", selection.sender)
        assertEquals("Tea", selection.text)
        val next = harness.tree.nodes[selection.childrenIds.single()]!!
        assertEquals("AI", next.sender)
        assertEquals("Tea it is.", next.text)
        assertEquals(0L, next.workDurationMs)
        assertEquals(0L, next.workStartedAtMs)
        assertTrue(next.toolRounds.isEmpty())
        val thread = harness.tree.getActiveDisplayThread()
        assertEquals(listOf("USER", "AI", "USER", "AI"), thread.map { it.node.sender })
        assertEquals("Tea", thread[2].node.text)
        assertEquals(listOf("Tea it is."), harness.completed)
        val followUp = harness.requests[1].prompt + harness.requests[1].chatMessagesJson.orEmpty()
        assertTrue(followUp.contains("Tea"))
        assertTrue(followUp.contains("ask_user"))
    }

    @Test
    fun aToolAfterTheAskStartsANewWorkingTimer() {
        val ask = """[{"id":"c1","name":"ask_user","arguments":"{\"question\":\"Tea or coffee?\",\"choices\":[\"Tea\",\"Coffee\"]}"}]"""
        val calc = """[{"id":"c2","name":"calculator","arguments":"{\"expression\":\"2+2\"}"}]"""
        val harness = harness(
            script(
                InferenceEvent.Complete(
                    finishReason = "STOP",
                    promptTokens = 1,
                    completionTokens = 1,
                    durationMs = 20L,
                    stats = InferenceStats(toolCallsJson = ask),
                ),
            ),
            script(
                InferenceEvent.Complete(
                    finishReason = "STOP",
                    promptTokens = 1,
                    completionTokens = 1,
                    durationMs = 20L,
                    stats = InferenceStats(toolCallsJson = calc),
                ),
            ),
            script(InferenceEvent.Token("Four."), complete()),
            askUser = true,
        )
        var frozen = 0L
        harness.coordinator.askUser = {
            val waiting = harness.tree.nodes.values.single { it.sender == "AI" }
            frozen = waiting.workDurationMs
            delay(150)
            "Tea"
        }
        val asked = harness.run(
            prompt = "drink?",
            models = listOf(textModel().copy(canCallTools = true)),
        )

        assertEquals(frozen, asked.workDurationMs)
        val selection = harness.tree.nodes[asked.childrenIds.single()]!!
        assertEquals("USER", selection.sender)
        val next = harness.tree.nodes[selection.childrenIds.single()]!!
        assertEquals("Four.", next.text)
        assertEquals("calculator", next.toolRounds.single().name)
        assertTrue(next.workDurationMs > 0L)
        assertTrue(next.workStartedAtMs - asked.workStartedAtMs >= 100L)
        assertEquals("4", next.toolRounds.single().result)
    }

    @Test
    fun aFinishedToolCallWritesOneInspectorRowOnTheChatSession() {
        val calls = """[{"id":"c1","name":"clock","arguments":"{}"}]"""
        val harness = harness(
            script(
                InferenceEvent.Token("Checking"),
                InferenceEvent.Complete(
                    finishReason = "STOP",
                    promptTokens = 1,
                    completionTokens = 1,
                    durationMs = 20L,
                    stats = InferenceStats(toolCallsJson = calls),
                ),
            ),
            script(InferenceEvent.Token("It is today."), complete()),
            toolsEnabled = true,
        )
        val node = harness.run(
            prompt = "what time is it",
            models = listOf(textModel().copy(canCallTools = true)),
        )

        assertEquals("It is today.", node.text)
        assertEquals(1, node.toolRounds.size)
        assertEquals("clock", node.toolRounds.single().name)
        assertEquals("{}", node.toolRounds.single().arguments)
        val row = harness.toolAudits.single()
        assertEquals("clock\n{}", row.prompt)
        assertTrue(row.responseText.contains("Date:"))
        assertEquals("Tool / clock", row.routeUsed)
        assertTrue(row.durationMs >= 0L)
        assertEquals(harness.sessionId, harness.auditedSessionId)
        assertTrue(harness.requests[1].toolsJson!!.contains("clock"))
        assertFalse(harness.requests[1].prompt.contains(ToolLoop.ANSWER_ONLY_LINE))
    }

    @Test
    fun theToolCapAsksForAnAnswerWithoutSchemas() {
        val calls = """[{"id":"c1","name":"clock","arguments":"{}"}]"""
        val harness = harness(
            script(
                InferenceEvent.Token("Checking"),
                InferenceEvent.Complete(
                    finishReason = "STOP",
                    promptTokens = 1,
                    completionTokens = 1,
                    durationMs = 20L,
                    stats = InferenceStats(toolCallsJson = calls),
                ),
            ),
            script(InferenceEvent.Token("It is afternoon."), complete()),
            maxRounds = 1,
        )
        val node = harness.run(
            prompt = "what time is it",
            models = listOf(textModel().copy(canCallTools = true)),
        )

        assertEquals("It is afternoon.", node.text)
        assertEquals(1, node.toolRounds.size)
        assertEquals(2, harness.requests.size)
        assertTrue(harness.requests[0].toolsJson!!.contains("clock"))
        assertNull(harness.requests[1].toolsJson)
        val messages = harness.requests[1].chatMessagesJson!!
        assertTrue(messages.contains("Date:"))
        assertTrue(messages.contains(ToolLoop.ANSWER_ONLY_LINE))
        assertFalse(harness.requests[0].chatMessagesJson!!.contains(ToolLoop.ANSWER_ONLY_LINE))
        val users = harness.tree.nodes.values.filter { it.sender == "USER" }
        assertEquals(listOf("what time is it"), users.map { it.text })
    }

    @Test
    fun theToolCapFillsABlankAnswerFromTheLastResult() {
        val calls = """[{"id":"c1","name":"clock","arguments":"{}"}]"""
        val harness = harness(
            script(
                InferenceEvent.Complete(
                    finishReason = "STOP",
                    promptTokens = 1,
                    completionTokens = 1,
                    durationMs = 20L,
                    stats = InferenceStats(toolCallsJson = calls),
                ),
            ),
            script(complete()),
            maxRounds = 1,
        )
        val node = harness.run(
            prompt = "what time is it",
            models = listOf(textModel().copy(canCallTools = true)),
        )

        assertTrue(node.text.startsWith(ToolLoop.CAP_NOTICE))
        assertTrue(node.text.contains("Date:"))
        assertFalse(node.isGenerating)
        assertEquals(1, node.toolRounds.size)
        assertEquals(listOf(node.text), harness.completed)
    }

    @Test
    fun theToolCapIgnoresAnotherCallAndStillAnswers() {
        val calls = """[{"id":"c1","name":"clock","arguments":"{}"}]"""
        val again = """[{"id":"c2","name":"calculator","arguments":"{\"expression\":\"1+1\"}"}]"""
        val harness = harness(
            script(
                InferenceEvent.Complete(
                    finishReason = "STOP",
                    promptTokens = 1,
                    completionTokens = 1,
                    durationMs = 20L,
                    stats = InferenceStats(toolCallsJson = calls),
                ),
            ),
            script(
                InferenceEvent.Complete(
                    finishReason = "STOP",
                    promptTokens = 1,
                    completionTokens = 1,
                    durationMs = 20L,
                    stats = InferenceStats(toolCallsJson = again),
                ),
            ),
            maxRounds = 1,
        )
        val node = harness.run(
            prompt = "what time is it",
            models = listOf(textModel().copy(canCallTools = true)),
        )

        assertEquals("clock", node.toolRounds.single().name)
        assertTrue(node.text.startsWith(ToolLoop.CAP_NOTICE))
        assertTrue(node.text.contains("Date:"))
        assertEquals(2, harness.requests.size)
        assertNull(harness.requests[1].toolsJson)
    }

    @Test
    fun aGenerateImageCallSavesThePictureAndContinuesTheAnswer() {
        val src = tempFolder.newFile("hub.png")
        src.writeBytes(byteArrayOf(1, 2, 3, 4))
        val calls = """[{"id":"c1","name":"generate_image","arguments":"{\"prompt\":\"create an image of a red barn\"}"}]"""
        val harness = harness(
            script(
                InferenceEvent.Token("Drawing"),
                InferenceEvent.Complete(
                    finishReason = "STOP",
                    promptTokens = 1,
                    completionTokens = 1,
                    durationMs = 20L,
                    stats = InferenceStats(toolCallsJson = calls),
                ),
            ),
            script(
                InferenceEvent.ImageReady(
                    GeneratedImage(
                        filePath = src.absolutePath,
                        width = 2,
                        height = 2,
                        byteSize = src.length(),
                    ),
                ),
                complete(),
            ),
            script(InferenceEvent.Token("Here it is."), complete()),
            generateImage = true,
        )
        val node = harness.run(
            prompt = "hello",
            models = listOf(textModel().copy(canCallTools = true), imageModel()),
            selectedImageGenModelId = "img",
        )

        assertEquals("Here it is.", node.text)
        val round = node.toolRounds.single()
        assertEquals("generate_image", round.name)
        assertFalse(round.error)
        assertEquals("Generated an image for: a red barn", round.result)
        assertTrue(round.imageUri.startsWith("file:"))
        assertEquals(Modality.TEXT_TO_IMAGE, harness.requests[1].modality)
        assertEquals("img", harness.requests[1].preferredModelId)
        assertEquals("a red barn", harness.requests[1].prompt)
        assertTrue(harness.modalities.contains(Modality.TEXT_TO_IMAGE))
    }

    @Test
    fun anUnreadablePictureStaysAToolErrorAndTheAnswerContinues() {
        val calls = """[{"id":"c1","name":"ask_about_picture","arguments":"{\"question\":\"what color is it\"}"}]"""
        val harness = harness(
            script(
                InferenceEvent.Token("Looking"),
                InferenceEvent.Complete(
                    finishReason = "STOP",
                    promptTokens = 1,
                    completionTokens = 1,
                    durationMs = 20L,
                    stats = InferenceStats(toolCallsJson = calls),
                ),
            ),
            script(InferenceEvent.Token("I could not see it."), complete()),
            askPicture = true,
        )
        val node = harness.run(
            prompt = "hello",
            models = listOf(textModel().copy(canCallTools = true), visionModel()),
            earlierPicture = AttachmentItem(
                name = "pic.png",
                mimeType = "image/png",
                uriString = "file:///missing.png",
            ),
            selectedVisionModelId = "see",
        )

        assertEquals("I could not see it.", node.text)
        assertFalse(node.isError)
        val round = node.toolRounds.single()
        assertEquals("ask_about_picture", round.name)
        assertTrue(round.error)
        assertEquals("Error: Could not answer about the picture.", round.result)
        assertTrue(harness.modalities.contains(Modality.VISION))
        assertTrue(harness.requests.none { it.modality == Modality.VISION })
    }

    @Test
    fun aThinkBlockSplitsFromTheAnswer() {
        val harness = harness(script(InferenceEvent.Token("<think>secret</think>Hi"), complete()))
        val node = harness.run(prompt = "hello")

        assertEquals("secret", node.thinkingText)
        assertEquals("Hi", node.text)
        assertEquals(listOf(true, false), harness.thinking)
        assertEquals(listOf("Hi"), harness.deltas)
        assertEquals(listOf("Hi"), harness.completed)
    }

    @Test
    fun aSecondThinkStartsANewPassAndTheToolClockStaysOnTheFirstPass() {
        val calls = """[{"id":"c1","name":"clock","arguments":"{}"}]"""
        val harness = harness(
            script(
                InferenceEvent.Token("<think>first</think>"),
                InferenceEvent.Complete(
                    finishReason = "STOP",
                    promptTokens = 11,
                    completionTokens = 4,
                    durationMs = 500L,
                    stats = InferenceStats(
                        promptTokens = 11,
                        completionTokens = 4,
                        durationMs = 500L,
                        loadMs = 100L,
                        ttftMs = 200L,
                        prefillMs = 50L,
                        contextTokens = 11,
                        toolCallsJson = calls,
                    ),
                ),
            ),
            script(
                InferenceEvent.Token("<think>second</think>Done"),
                InferenceEvent.Complete(
                    finishReason = "STOP",
                    promptTokens = 40,
                    completionTokens = 2,
                    durationMs = 900L,
                    stats = InferenceStats(
                        promptTokens = 40,
                        completionTokens = 2,
                        durationMs = 900L,
                        loadMs = 0L,
                        ttftMs = 100L,
                        prefillMs = 80L,
                        contextTokens = 40,
                    ),
                ),
            ),
            toolsEnabled = true,
        )
        val node = harness.run(
            prompt = "what time is it",
            models = listOf(textModel().copy(canCallTools = true)),
        )

        assertEquals("Done", node.text)
        assertEquals("second", node.thinkingText)
        assertEquals("first", node.toolRounds.single().thinking)
        assertEquals(300L, node.toolRounds.single().genMs)
        assertEquals(100L, node.toolRounds.single().loadMs)
        assertEquals(11, node.toolRounds.single().promptTokens)
        assertEquals(800L, node.latencyMs)
        assertEquals(0L, node.loadDurationMs)
        assertTrue(node.workDurationMs > 0L)
        val user = harness.tree.nodes.values.single { it.sender == "USER" }
        assertEquals(11, user.promptTokens)
        val shown = harness.tree.getActiveDisplayThread()
        assertEquals(11, shown[0].node.promptTokens)
        assertEquals(40, node.promptTokens)
    }

    @Test
    fun aCancelledErrorKeepsThePartialAndReportsTheCode() {
        val harness = harness(
            script(
                InferenceEvent.Token("Partial"),
                InferenceEvent.Error(BindXError.ERROR_CANCELLED, "stopped"),
            ),
        )
        val node = harness.run(prompt = "hello")

        assertEquals("Partial\n\n$GENERATION_STOPPED_MARK", node.text)
        assertFalse(node.isError)
        assertFalse(node.isGenerating)
        assertEquals(listOf(BindXError.ERROR_CANCELLED to "stopped"), harness.failed)
        assertTrue(harness.completed.isEmpty())
        assertEquals(listOf(true, false, false), harness.generations)
    }

    @Test
    fun aCancellationKeepsThePartialAndDoesNotReportFailure() {
        val harness = harness(
            script(InferenceEvent.Token("Half"), end = CancellationException("stop")),
        )
        val node = harness.run(prompt = "hello")

        assertEquals("Half\n\n$GENERATION_STOPPED_MARK", node.text)
        assertFalse(node.isError)
        assertTrue(harness.failed.isEmpty())
        assertTrue(harness.completed.isEmpty())
        assertEquals(listOf(true, false, false), harness.generations)
    }

    @Test
    fun silenceBecomesA408() {
        val idleSeconds = SpokeTurnWatch.idleTimeoutMs(Modality.TEXT_LLM) / 1000
        val harness = harness(
            flow {
                withTimeout(1) { delay(5_000) }
            },
        )
        val node = harness.run(prompt = "hello")

        assertTrue(node.isError)
        assertEquals(
            "Inference Error (408): Inference timed out after ${idleSeconds}s with no worker heartbeat, token, or diffusion step",
            node.text,
        )
        assertEquals(
            listOf(408 to "Inference timed out after ${idleSeconds}s with no worker heartbeat, token, or diffusion step"),
            harness.failed,
        )
        assertEquals(listOf(true, false, false), harness.generations)
    }

    @Test
    fun aBindXExceptionKeepsItsCode() {
        val harness = harness(script(end = BindXException(404, "missing")))
        val node = harness.run(prompt = "hello")

        assertTrue(node.isError)
        assertEquals("Inference Error (404): BindX error [404]: missing", node.text)
        assertEquals(listOf(404 to "BindX error [404]: missing"), harness.failed)
    }

    @Test
    fun aWrappedBindXExceptionKeepsItsCode() {
        val harness = harness(script(end = IllegalStateException(BindXException(403, "denied"))))
        val node = harness.run(prompt = "hello")

        assertEquals("Inference Error (403): BindX error [403]: denied", node.text)
        assertEquals(listOf(403 to "BindX error [403]: denied"), harness.failed)
    }

    @Test
    fun anUnexpectedExceptionIs500() {
        val harness = harness(script(end = IllegalStateException("boom")))
        val node = harness.run(prompt = "hello")

        assertEquals("Inference Error (500): boom", node.text)
        assertEquals(listOf(500 to "boom"), harness.failed)
    }

    @Test
    fun aTruncatedPipeRetriesThenSucceeds() {
        val harness = harness(
            script(InferenceEvent.Error(BindXError.ERROR_PIPE_TRUNCATED, "pipe")),
            script(InferenceEvent.Token("ok"), complete()),
        )
        val node = harness.run(prompt = "hello")

        assertEquals("ok", node.text)
        assertFalse(node.isError)
        assertEquals(2, harness.requests.size)
        assertEquals(listOf("Retrying 1/${LlmRetryPolicy.MAX_RETRIES}..."), harness.retries)
        assertEquals(listOf(1 to LlmRetryPolicy.MAX_RETRIES), harness.retryIndexes)
        assertEquals(listOf("ok"), harness.completed)
        assertTrue(harness.failed.isEmpty())
        assertEquals(listOf(true, true, false), harness.generations)
        assertEquals(harness.requests[0].modality, harness.requests[1].modality)
        assertTrue(harness.requests[0].requestId != harness.requests[1].requestId)
    }

    @Test
    fun anImageTurnDoesNotRetryATruncatedPipe() {
        val harness = harness(script(InferenceEvent.Error(BindXError.ERROR_PIPE_TRUNCATED, "pipe")))
        val node = harness.run(
            prompt = "a cat",
            requestedModality = Modality.TEXT_TO_IMAGE,
            models = listOf(textModel(), imageModel()),
        )

        assertEquals("Inference Error (508): pipe", node.text)
        assertTrue(node.isError)
        assertEquals(1, harness.requests.size)
        assertEquals(Modality.TEXT_TO_IMAGE, harness.requests.single().modality)
        assertEquals("img", harness.requests.single().preferredModelId)
        assertNull(harness.requests.single().systemPrompt)
        assertTrue(harness.retries.isEmpty())
        assertEquals(listOf(508 to "pipe"), harness.failed)
    }

    @Test
    fun anImageFinishWithoutAFileIs500() {
        val harness = harness(script(complete()))
        val node = harness.run(
            prompt = "a cat",
            requestedModality = Modality.TEXT_TO_IMAGE,
            models = listOf(textModel(), imageModel()),
        )

        assertTrue(node.isError)
        assertEquals("Inference Error (500): Image finished but the generated file could not be read", node.text)
        assertNull(node.generatedImageUri)
        assertEquals(listOf(500 to "Image finished but the generated file could not be read"), harness.failed)
        assertTrue(harness.completed.isEmpty())
        assertEquals(1, harness.requests.size)
    }

    @Test
    fun aStoppedImageTurnWithNoFileIsOnlyTheMark() {
        val harness = harness(script(InferenceEvent.Error(BindXError.ERROR_CANCELLED, "stopped")))
        val node = harness.run(
            prompt = "a cat",
            requestedModality = Modality.TEXT_TO_IMAGE,
            models = listOf(textModel(), imageModel()),
        )

        assertEquals(GENERATION_STOPPED_MARK, node.text)
        assertFalse(node.isError)
        assertNull(node.generatedImageUri)
        assertEquals(listOf(BindXError.ERROR_CANCELLED to "stopped"), harness.failed)
    }

    @Test
    fun aMissingImageModelIs404AndDoesNotOpenAStream() {
        val harness = harness()
        val node = harness.run(prompt = "/image a cat", models = listOf(textModel()))

        assertTrue(node.isError)
        assertEquals(
            "No text-to-image model is installed to generate images. Please install a Text-to-Image model in BindX.",
            node.text,
        )
        assertEquals(listOf(404 to node.text), harness.failed)
        assertTrue(harness.requests.isEmpty())
        assertEquals(listOf(true, false), harness.generations)
        assertEquals(listOf(null), harness.modalities)
    }

    @Test
    fun aMissingVisionModelIs404AndDoesNotOpenAStream() {
        val harness = harness()
        val node = harness.run(
            prompt = "what is this",
            requestedModality = Modality.TEXT_LLM,
            attachment = AttachmentItem(name = "pic.jpg", mimeType = "image/jpeg", uriString = "content://pic"),
        )

        assertTrue(node.isError)
        assertEquals("No vision model is installed to describe pictures.", node.text)
        assertEquals(listOf(404 to node.text), harness.failed)
        assertTrue(harness.requests.isEmpty())
    }

    @Test
    fun aSlashImagePromptIsStripped() {
        val harness = harness(script(InferenceEvent.Error(500, "later")))
        harness.run(
            prompt = "/image a cat",
            models = listOf(textModel(), imageModel()),
        )

        val request = harness.requests.single()
        assertEquals("a cat", request.prompt)
        assertEquals(Modality.TEXT_TO_IMAGE, request.modality)
        assertNull(request.systemPrompt)
    }

    @Test
    fun aDrawOrCreateImageRequestSendsOnlyThePicture() {
        val draw = harness(script(InferenceEvent.Error(500, "later")))
        draw.run(prompt = "draw a red barn", models = listOf(textModel(), imageModel()))
        assertEquals("a red barn", draw.requests.single().prompt)
        assertEquals(Modality.TEXT_TO_IMAGE, draw.requests.single().modality)

        val created = harness(script(InferenceEvent.Error(500, "later")))
        created.run(
            prompt = "create an image of a red barn at dusk",
            models = listOf(textModel(), imageModel()),
        )
        assertEquals("a red barn at dusk", created.requests.single().prompt)
    }

    @Test
    fun aRequestedTextTurnKeepsASlashPrompt() {
        val harness = harness(script(InferenceEvent.Token("no"), complete()))
        harness.run(prompt = "/image a cat", requestedModality = Modality.TEXT_LLM)

        val request = harness.requests.single()
        assertEquals(Modality.TEXT_LLM, request.modality)
        assertTrue(request.prompt.startsWith("System: Current date: "))
        assertTrue(request.prompt.endsWith("\n\na cat"))
        assertFalse(request.prompt.contains("Current time:"))
        assertEquals("qwen", request.preferredModelId)
    }

    @Test
    fun aMissingNodeLeavesGenerationOn() {
        val harness = harness()
        runBlocking {
            harness.coordinator.streamInference(
                scope = this,
                client = client,
                conversationTree = ConversationTree(),
                aiNodeId = "missing",
                prompt = "hello",
                currentModelName = "Qwen",
                availableModels = listOf(textModel()),
                customSystemPrompt = "",
                onDisplayRefresh = {},
                onVoiceTranscriptUpdated = {},
                onInferenceCompleted = { _, _ -> },
                onGenerationStateChanged = { harness.generations += it },
            )
        }

        assertEquals(listOf(true), harness.generations)
        assertTrue(harness.requests.isEmpty())
    }

    @Test
    fun aParamsNoteIsAddedWhileTheAnswerIsBlank() {
        val harness = harness(
            script(
                InferenceEvent.ParamsAcknowledged(
                    InferenceAck(requestId = "r", reasons = "CLAMPED", message = "clamped steps"),
                ),
                InferenceEvent.Token("Hi"),
                complete(),
            ),
        )
        val node = harness.run(prompt = "hello")

        assertEquals("Qwen | Hub adjusted: clamped steps", node.route)
        assertEquals("Hi", node.text)
    }

    @Test
    fun aParamsNoteBeforeRoutingIsPreservedOnceRoutingArrives() {
        val harness = harness(
            script(
                InferenceEvent.ParamsAcknowledged(
                    InferenceAck(
                        requestId = "r",
                        reasons = "IMPORTANT_OVERRIDE,HUB_FINAL_SAY",
                        message = "systemPrompt Important! Hub lock (PREPEND)",
                        systemPromptOverrideMode = "PREPEND",
                    ),
                ),
                InferenceEvent.Routing("Qwen"),
                InferenceEvent.Token("Hi"),
                complete(),
            ),
        )
        val node = harness.run(prompt = "hello")

        assertEquals("Qwen | Hub adjusted: systemPrompt Important! Hub lock (PREPEND)", node.route)
        assertEquals("Hi", node.text)
    }

    @Test
    fun imageLane2BytesAreIgnored() {
        val harness = harness(
            script(
                InferenceEvent.Token("nope"),
                InferenceEvent.Error(500, "fail"),
            ),
        )
        val node = harness.run(
            prompt = "a cat",
            requestedModality = Modality.TEXT_TO_IMAGE,
            models = listOf(textModel(), imageModel()),
        )

        assertFalse(node.text.contains("nope"))
        assertEquals("Inference Error (500): fail", node.text)
    }

    @Test
    fun disconnectedModelHaltsWith503AndPromptsUserWithoutSilentFallback() {
        val disconnectedModel = textModel().copy(
            isAvailable = false,
            classificationError = "Connection refused to remote server",
        )
        val harness = harness(script())
        val node = harness.run(
            prompt = "hello",
            system = "Be brief",
            models = listOf(disconnectedModel),
        )

        assertTrue(node.isError)
        assertFalse(node.isGenerating)
        assertTrue(node.text.contains("currently disconnected"))
        assertTrue(node.text.contains("Please select a different model in the Models pipeline."))
        assertTrue(harness.requests.isEmpty())
        assertEquals(1, harness.failed.size)
        assertEquals(503, harness.failed[0].first)
    }

    @Test
    fun streamInferenceAppendsBubblesAndRefreshesBeforeOpeningStream() {
        var refreshedBeforeOpen = false
        val tree = ConversationTree()
        val user = tree.addRootMessage("USER", "Give me 3 creative concepts for an on-device AI app.")
        val ai = tree.appendChild(user.id, "AI", "")
        ai.isGenerating = true
        var displayCount = 0

        val coordinator = object : InferenceCoordinator(context) {
            override fun openStream(client: BindXClient, request: InferenceRequest): Flow<InferenceEvent> {
                refreshedBeforeOpen = displayCount == 2 && ai.bubbleWaitStartedAtMs > 0L
                return script(InferenceEvent.Token("Idea 1"), complete())
            }
        }

        runBlocking {
            coordinator.streamInference(
                scope = this,
                client = client,
                conversationTree = tree,
                aiNodeId = ai.id,
                prompt = user.text,
                currentModelName = "Qwen",
                availableModels = listOf(textModel()),
                customSystemPrompt = "",
                onDisplayRefresh = { displayCount = tree.getActiveDisplayThread().size },
                onVoiceTranscriptUpdated = {},
                onInferenceCompleted = { _, _ -> },
                onGenerationStateChanged = {},
            )
        }

        assertTrue(refreshedBeforeOpen)
        assertEquals("Idea 1", ai.text)
    }

    @Test
    fun anUnofferedToolCallGetsHarnessRejectionAndLetsModelRecover() {
        val calls = """[{"id":"c1","name":"get_calendar","arguments":"{}"}]"""
        val harness = harness(
            script(
                InferenceEvent.Token("Checking calendar."),
                InferenceEvent.Complete(
                    finishReason = "STOP",
                    promptTokens = 10,
                    completionTokens = 4,
                    durationMs = 20L,
                    stats = InferenceStats(toolCallsJson = calls),
                ),
            ),
            script(
                InferenceEvent.Token("I don't have access to your calendar on this local model."),
                complete(),
            ),
            toolsEnabled = true,
        )
        val node = harness.run(
            prompt = "next calendar event",
            models = listOf(textModel().copy(canCallTools = true)),
        )

        assertEquals("I don't have access to your calendar on this local model.", node.text)
        assertFalse(node.isError)
        assertFalse(node.usedWeb)
        val round = node.toolRounds.single()
        assertEquals("get_calendar", round.name)
        assertTrue(round.error)
        assertTrue(round.result.contains("get_calendar"))
        assertTrue(round.result.contains("invalid or not available"))
        val pass2Messages = harness.requests[1].chatMessagesJson.orEmpty()
        assertTrue(pass2Messages.contains("invalid or not available"))
        assertTrue(pass2Messages.contains("clock"))
    }

    @Test
    fun thinkingWarningWaitsForTwoConsecutiveNonTrivialTurns() {
        val thinkingModel = textModel().copy(hubThinkingEnabled = true, canThink = true)
        val harness = harness(
            script(InferenceEvent.Token("Hello!"), complete()),
            script(InferenceEvent.Token("Quantum entanglement links particles."), complete()),
            script(InferenceEvent.Token("Classical correlation has no non-local state."), complete()),
        )

        val turn1 = harness.run(prompt = "hi", models = listOf(thinkingModel))
        assertTrue(turn1.thinkingExpected)
        assertFalse(turn1.thinkingExpectedButEmpty)

        val turn2 = harness.runNext(
            parentAiId = turn1.id,
            prompt = "Explain how quantum entanglement works",
            models = listOf(thinkingModel),
        )
        assertTrue(turn2.thinkingExpected)
        assertFalse(turn2.thinkingExpectedButEmpty)

        val turn3 = harness.runNext(
            parentAiId = turn2.id,
            prompt = "Now compare it with classical correlation",
            models = listOf(thinkingModel),
        )
        assertTrue(turn3.thinkingExpected)
        assertTrue(turn3.thinkingExpectedButEmpty)
    }

    @Test
    fun thinkingOnceSuppressesWarningOnSubsequentTurns() {
        val thinkingModel = textModel().copy(hubThinkingEnabled = true, canThink = true)
        val harness = harness(
            script(
                InferenceEvent.Token("<think>Let me reason through this.</think>"),
                InferenceEvent.Token("Entanglement is a quantum correlation."),
                complete(),
            ),
            script(InferenceEvent.Token("First unreasoned reply."), complete()),
            script(InferenceEvent.Token("Second unreasoned reply."), complete()),
            mutablePrefs = true,
        )

        val turn1 = harness.run(
            prompt = "Explain how quantum entanglement works",
            models = listOf(thinkingModel),
        )
        assertFalse(turn1.thinkingExpectedButEmpty)

        val turn2 = harness.runNext(
            parentAiId = turn1.id,
            prompt = "Now compare it with classical correlation",
            models = listOf(thinkingModel),
        )
        assertFalse(turn2.thinkingExpectedButEmpty)

        val turn3 = harness.runNext(
            parentAiId = turn2.id,
            prompt = "Give another concrete physics example please",
            models = listOf(thinkingModel),
        )
        assertFalse(turn3.thinkingExpectedButEmpty)
    }

    private fun complete() = InferenceEvent.Complete(
        finishReason = "STOP",
        promptTokens = 1,
        completionTokens = 1,
        durationMs = 20L,
    )

    private fun script(vararg events: InferenceEvent, end: Throwable? = null): Flow<InferenceEvent> = flow {
        events.forEach { emit(it) }
        if (end != null) throw end
    }

    private fun harness(
        vararg scripts: Flow<InferenceEvent>,
        maxRounds: Int = SpokeTools.DEFAULT_MAX_ROUNDS,
        askUser: Boolean = false,
        toolsEnabled: Boolean = false,
        generateImage: Boolean = false,
        askPicture: Boolean = false,
        mutablePrefs: Boolean = false,
    ): Harness {
        val customRounds = maxRounds != SpokeTools.DEFAULT_MAX_ROUNDS
        val needsTools = customRounds || askUser || toolsEnabled || generateImage || askPicture
        val ctx = if (!needsTools && !mutablePrefs) {
            context
        } else {
            SpokeStreamContext(
                tempFolder.newFolder(),
                ints = if (customRounds) mapOf(SpokeTools.KEY_MAX_ROUNDS to maxRounds) else emptyMap(),
                bools = if (!needsTools) {
                    emptyMap()
                } else {
                    buildMap {
                        put(SpokeTools.KEY_MASTER, true)
                        if (askUser) put(SpokeTools.KEY_ASK_USER, true)
                        if (generateImage) put(SpokeTools.KEY_GENERATE_IMAGE, true)
                        if (askPicture) put(SpokeTools.KEY_ASK_PICTURE, true)
                    }
                },
                mutablePrefs = mutablePrefs,
            )
        }
        val bound = if (ctx === context) client else BindXClient(ctx, service)
        return Harness(ctx, bound, ArrayDeque(scripts.toList()))
    }

    private fun textModel() = ModelOption(
        id = "qwen",
        name = "Qwen",
        modality = Modality.TEXT_LLM,
        tier = "NANO",
        sizeText = "0",
        note = "",
    )

    private fun visionModel() = ModelOption(
        id = "see",
        name = "See",
        modality = Modality.VISION,
        tier = "NANO",
        sizeText = "0",
        note = "",
    )

    private fun imageModel() = ModelOption(
        id = "img",
        name = "Image",
        modality = Modality.TEXT_TO_IMAGE,
        tier = "NANO",
        sizeText = "0",
        note = "",
    )

    private inner class Harness(
        private val context: Context,
        private val client: BindXClient,
        scripts: ArrayDeque<Flow<InferenceEvent>>,
    ) {
        val requests = mutableListOf<InferenceRequest>()
        val toolAudits = mutableListOf<ToolAudit.Row>()
        lateinit var tree: ConversationTree
        var sessionId: String? = null
        var auditedSessionId: String? = null
        val generations = mutableListOf<Boolean>()
        val modalities = mutableListOf<String?>()
        val failed = mutableListOf<Pair<Int, String>>()
        val completed = mutableListOf<String>()
        val retries = mutableListOf<String>()
        val retryIndexes = mutableListOf<Pair<Int, Int>>()
        val thinking = mutableListOf<Boolean>()
        val deltas = mutableListOf<String>()
        val coordinator = object : InferenceCoordinator(context) {
            override fun openStream(client: BindXClient, request: InferenceRequest): Flow<InferenceEvent> {
                requests += request
                return scripts.removeFirst()
            }

            override fun recordToolAudit(
                client: BindXClient,
                sessionId: String?,
                parentSessionId: String?,
                branchId: String?,
                name: String,
                arguments: String,
                outcome: ToolRun,
                durationMs: Long,
                timestampMs: Long,
            ) {
                auditedSessionId = sessionId
                toolAudits += ToolAudit.row(name, arguments, outcome, durationMs)
            }
        }

        fun run(
            prompt: String,
            system: String = "",
            requestedModality: String? = null,
            models: List<ModelOption> = listOf(textModel()),
            attachment: AttachmentItem? = null,
            earlierPicture: AttachmentItem? = null,
            selectedImageGenModelId: String? = null,
            selectedVisionModelId: String? = null,
            modelKey: String = "Qwen",
        ): MessageNode {
            tree = ConversationTree()
            sessionId = tree.auditSessionId
            val user = if (earlierPicture == null) {
                tree.addRootMessage(
                    sender = "USER",
                    text = prompt,
                    attachments = listOfNotNull(attachment),
                )
            } else {
                val old = tree.addRootMessage(
                    sender = "USER",
                    text = "earlier",
                    attachments = listOf(earlierPicture),
                )
                val noted = tree.appendChild(old.id, "AI", "noted")
                tree.appendChild(
                    noted.id,
                    "USER",
                    prompt,
                    attachments = listOfNotNull(attachment),
                )
            }
            val ai = tree.appendChild(user.id, "AI", "")
            return runOnAiNode(
                ai = ai,
                prompt = prompt,
                system = system,
                requestedModality = requestedModality,
                models = models,
                selectedImageGenModelId = selectedImageGenModelId,
                selectedVisionModelId = selectedVisionModelId,
                modelKey = modelKey,
            )
        }

        fun runNext(
            parentAiId: String,
            prompt: String,
            system: String = "",
            requestedModality: String? = null,
            models: List<ModelOption> = listOf(textModel()),
            attachment: AttachmentItem? = null,
            selectedImageGenModelId: String? = null,
            selectedVisionModelId: String? = null,
            modelKey: String = "Qwen",
        ): MessageNode {
            val user = tree.appendChild(
                parentAiId,
                "USER",
                prompt,
                attachments = listOfNotNull(attachment),
            )
            val ai = tree.appendChild(user.id, "AI", "")
            return runOnAiNode(
                ai = ai,
                prompt = prompt,
                system = system,
                requestedModality = requestedModality,
                models = models,
                selectedImageGenModelId = selectedImageGenModelId,
                selectedVisionModelId = selectedVisionModelId,
                modelKey = modelKey,
            )
        }

        private fun runOnAiNode(
            ai: MessageNode,
            prompt: String,
            system: String,
            requestedModality: String?,
            models: List<ModelOption>,
            selectedImageGenModelId: String?,
            selectedVisionModelId: String?,
            modelKey: String,
        ): MessageNode {
            runBlocking {
                coordinator.streamInference(
                    scope = this,
                    client = client,
                    conversationTree = tree,
                    aiNodeId = ai.id,
                    prompt = prompt,
                    currentModelName = modelKey,
                    availableModels = models,
                    customSystemPrompt = system,
                    onDisplayRefresh = {},
                    onVoiceTranscriptUpdated = {},
                    onVisibleTextDelta = { delta, _ -> deltas += delta },
                    onThinkingActiveChanged = { thinking += it },
                    onInferenceCompleted = { _, fullText -> completed += fullText },
                    onInferenceFailed = { code, message -> failed += code to message },
                    onInferenceRetrying = { index, max, message ->
                        retryIndexes += index to max
                        retries += message
                    },
                    onGenerationStateChanged = { generations += it },
                    requestedModality = requestedModality,
                    selectedImageGenModelId = selectedImageGenModelId,
                    selectedVisionModelId = selectedVisionModelId,
                    onActiveInferenceModality = { modalities += it },
                )
            }
            return ai
        }
    }
}

private class SpokeStreamContext(
    private val dir: File,
    private val ints: Map<String, Int> = emptyMap(),
    private val bools: Map<String, Boolean> = emptyMap(),
    mutablePrefs: Boolean = false,
) : android.app.Activity() {
    private val prefs: SharedPreferences = if (mutablePrefs) {
        MutableSpokePrefs(ints, bools)
    } else if (ints.isEmpty() && bools.isEmpty()) {
        EmptySpokePrefs
    } else {
        MappedSpokePrefs(ints, bools)
    }

    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = prefs

    override fun getCacheDir(): File = dir

    override fun getFilesDir(): File = dir
}

private class MutableSpokePrefs(
    ints: Map<String, Int>,
    bools: Map<String, Boolean>,
) : SharedPreferences by EmptySpokePrefs {
    private val intMap = ints.toMutableMap()
    private val boolMap = bools.toMutableMap()

    override fun getInt(key: String?, defValue: Int): Int =
        if (key == null) defValue else intMap[key] ?: defValue

    override fun getBoolean(key: String?, defValue: Boolean): Boolean =
        if (key == null) defValue else boolMap[key] ?: defValue

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val pendingBools = mutableMapOf<String, Boolean?>()
        private val pendingInts = mutableMapOf<String, Int?>()
        override fun putString(key: String?, value: String?) = this
        override fun putStringSet(key: String?, values: MutableSet<String>?) = this
        override fun putInt(key: String?, value: Int) = apply { if (key != null) pendingInts[key] = value }
        override fun putLong(key: String?, value: Long) = this
        override fun putFloat(key: String?, value: Float) = this
        override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pendingBools[key] = value }
        override fun remove(key: String?) = apply {
            if (key != null) {
                pendingBools[key] = null
                pendingInts[key] = null
            }
        }
        override fun clear() = apply {
            intMap.clear()
            boolMap.clear()
        }
        override fun commit(): Boolean {
            apply()
            return true
        }
        override fun apply() {
            for ((k, v) in pendingBools) {
                if (v == null) boolMap.remove(k) else boolMap[k] = v
            }
            for ((k, v) in pendingInts) {
                if (v == null) intMap.remove(k) else intMap[k] = v
            }
        }
    }
}

private class MappedSpokePrefs(
    private val ints: Map<String, Int>,
    private val bools: Map<String, Boolean>,
) : SharedPreferences by EmptySpokePrefs {
    override fun getInt(key: String?, defValue: Int): Int =
        if (key == null) defValue else ints[key] ?: defValue

    override fun getBoolean(key: String?, defValue: Boolean): Boolean =
        if (key == null) defValue else bools[key] ?: defValue
}

private object EmptySpokePrefs : SharedPreferences {
    override fun getAll(): MutableMap<String, *> = mutableMapOf<String, Any>()

    override fun getString(key: String?, defValue: String?): String? = defValue

    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues

    override fun getInt(key: String?, defValue: Int): Int = defValue

    override fun getLong(key: String?, defValue: Long): Long = defValue

    override fun getFloat(key: String?, defValue: Float): Float = defValue

    override fun getBoolean(key: String?, defValue: Boolean): Boolean = defValue

    override fun contains(key: String?): Boolean = false

    override fun edit(): SharedPreferences.Editor = throw UnsupportedOperationException()

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
}
