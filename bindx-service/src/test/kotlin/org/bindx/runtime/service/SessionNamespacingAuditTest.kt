package org.bindx.runtime.service

import android.os.ParcelFileDescriptor
import android.os.SharedMemory
import io.mockk.every
import io.mockk.mockk
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.bindx.core.IInferenceCallback
import org.bindx.core.InferenceRequest
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.engine.AuditReplayRow
import org.bindx.runtime.engine.LifecycleManager
import org.bindx.runtime.engine.WorkerProcessManager
import org.bindx.runtime.internal.IInferenceWorker
import org.bindx.runtime.internal.IInferenceWorkerCallback
import org.bindx.runtime.ui.inspector.groupAuditLogs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionNamespacingAuditTest {

    private fun createTextPath(
        audits: MutableList<InferenceAuditLog>,
        worker: IInferenceWorker = mockk(relaxed = true),
        replay: (suspend (String) -> List<AuditReplayRow>)? = null,
    ): TextInferencePath {
        val lifecycle = mockk<LifecycleManager>(relaxed = true)
        every { lifecycle.isModelLoaded } returns AtomicBoolean(true)
        every { lifecycle.loadedModelId } returns "m1"
        val manager = mockk<WorkerProcessManager>(relaxed = true)
        val app = mockk<BindXApplication>(relaxed = true)
        every { app.lifecycleManager } returns lifecycle
        every { app.workerProcessManager } returns manager

        return TextInferencePath(
            context = mockk(relaxed = true),
            app = app,
            memory = InferenceMemoryStaging(mockk(relaxed = true), app),
            activeJobs = ConcurrentHashMap<String, Job>(),
            ttsWarm = TtsWarmState(),
            openWorker = { worker },
            tuningPrefs = { mockk(relaxed = true) },
            insertAudit = { audits += it },
            recordAppTokens = { _, _, _ -> },
            replayRows = replay,
        )
    }

    private fun dummyModel() = LocalModelEntity(
        modelId = "m1",
        displayName = "Nano Model",
        modality = "TEXT_LLM",
        tier = "NANO",
        contextWindow = 2048,
        fileUriString = "file:///dummy/model.gguf",
        sizeBytes = 100L,
    )

    @Test
    fun `text path writes canonical composite session key eliminating empty sinkhole on omitted session`() = runBlocking {
        val audits = mutableListOf<InferenceAuditLog>()
        val worker = mockk<IInferenceWorker>(relaxed = true)
        every { worker.executeInference(any(), any(), any(), any(), any()) } answers {
            val cb = invocation.args[3] as IInferenceWorkerCallback
            cb.onExecutionFinished(1, 5, 20L, """{"responseText":"world","completionTokens":1}""")
        }
        val path = createTextPath(audits, worker)
        val appInfo = AuthorizedApp(
            packageName = "org.bindx.chat",
            certHash = "cert",
            appName = "Spoke Chat",
            allowedModalities = "TEXT_LLM",
        )

        // Request with omitted sessionId
        path.execute(
            request = InferenceRequest(requestId = "r1", prompt = "hello", modality = "TEXT_LLM", sessionId = null),
            selectedModel = dummyModel(),
            appInfo = appInfo,
            callback = PipedCallback(mockk(relaxed = true), null),
            startTime = 1L,
            tokenWriteEnd = mockk(relaxed = true),
        )

        assertEquals(1, audits.size)
        val log = audits.single()
        assertTrue("Session ID must not be empty (zero sinkhole)", log.sessionId.isNotBlank())
        assertTrue("Session ID must contain package prefix", log.sessionId.contains("org.bindx.chat"))
        assertTrue("Omitted session must be minted an ephemeral UUID", log.sessionId.contains("ephemeral-"))
    }

    @Test
    fun `two distinct apps submitting identical clientSessionId remain strictly partitioned in audit and inspector`() = runBlocking {
        val audits = mutableListOf<InferenceAuditLog>()
        val path = createTextPath(audits, workerThatFinishesOk())
        val (appChat, appNotes) = chatAndNotesApps()

        // Both apps pass the exact same clientSessionId "project_plan"
        path.execute(
            request = InferenceRequest(requestId = "r_chat", prompt = "Chat message", modality = "TEXT_LLM", sessionId = "project_plan"),
            selectedModel = dummyModel(),
            appInfo = appChat,
            callback = PipedCallback(mockk(relaxed = true), null),
            startTime = 1L,
            tokenWriteEnd = mockk(relaxed = true),
        )
        path.execute(
            request = InferenceRequest(requestId = "r_notes", prompt = "Note summary", modality = "TEXT_LLM", sessionId = "project_plan"),
            selectedModel = dummyModel(),
            appInfo = appNotes,
            callback = PipedCallback(mockk(relaxed = true), null),
            startTime = 2L,
            tokenWriteEnd = mockk(relaxed = true),
        )

        assertEquals(2, audits.size)
        val chatLog = audits.first { it.packageName == "org.bindx.chat" }
        val notesLog = audits.first { it.packageName == "org.bindx.notes" }

        assertNotEquals(chatLog.sessionId, notesLog.sessionId)
        assertTrue(chatLog.sessionId.contains("org.bindx.chat:project_plan"))
        assertTrue(notesLog.sessionId.contains("org.bindx.notes:project_plan"))

        // Verify Inspector grouping strictly partitions into separate app rollups and session cards
        val rollups = groupAuditLogs(audits)
        assertEquals(2, rollups.size)
        val chatRollup = rollups.first { it.packageName == "org.bindx.chat" }
        val notesRollup = rollups.first { it.packageName == "org.bindx.notes" }
        assertEquals(1, chatRollup.sessions.size)
        assertEquals(1, notesRollup.sessions.size)
        assertNotEquals(chatRollup.sessions[0].sessionId, notesRollup.sessions[0].sessionId)
    }

    @Test
    fun `text path stores an already canonical parent and branch and a trunk stores neither`() = runBlocking {
        val audits = mutableListOf<InferenceAuditLog>()
        val path = createTextPath(audits, workerThatFinishesOk())
        val (appChat, appNotes) = chatAndNotesApps()
        path.execute(
            request = InferenceRequest(requestId = "trunk", prompt = "hello", modality = "TEXT_LLM", sessionId = "chat-file"),
            selectedModel = dummyModel(),
            appInfo = appChat,
            callback = PipedCallback(mockk(relaxed = true), null),
            startTime = 1L,
            tokenWriteEnd = mockk(relaxed = true),
        )
        val appA = CanonicalSessionId.canonicalize(10142, "org.bindx.chat", "chat-file")
        val applied = CanonicalSessionId.apply(
            callingUid = 10199,
            packageName = "org.bindx.notes",
            request = InferenceRequest(
                requestId = "branched",
                prompt = "fork",
                modality = "TEXT_LLM",
                sessionId = "branch-turn",
                parentSessionId = appA,
                branchId = " node-9 ",
            ),
        )
        path.execute(
            request = applied,
            selectedModel = dummyModel(),
            appInfo = appNotes,
            callback = PipedCallback(mockk(relaxed = true), null),
            startTime = 2L,
            tokenWriteEnd = mockk(relaxed = true),
        )

        val trunk = audits.first { it.requestId == "trunk" }
        assertNull(trunk.parentSessionId)
        assertNull(trunk.branchId)
        assertTrue(trunk.sessionId.contains("org.bindx.chat:chat-file"))

        val branched = audits.first { it.requestId == "branched" }
        assertEquals(applied.parentSessionId, branched.parentSessionId)
        assertEquals("node-9", branched.branchId)
        assertNotEquals(appA, branched.parentSessionId)
        assertTrue(branched.sessionId.contains("org.bindx.notes:"))
    }

    @Test
    fun `silent text turn without audio still writes audit row`() = runBlocking {
        val audits = mutableListOf<InferenceAuditLog>()
        val worker = mockk<IInferenceWorker>(relaxed = true)
        every { worker.executeInference(any(), any(), any(), any(), any()) } answers {
            val cb = invocation.args[3] as IInferenceWorkerCallback
            cb.onExecutionFinished(1, 5, 20L, """{"responseText":"title","completionTokens":1}""")
        }
        val path = createTextPath(audits, worker)
        path.execute(
            request = InferenceRequest(
                requestId = "silent",
                prompt = "Name this chat",
                modality = "TEXT_LLM",
                sessionId = "chat-file",
                silent = true,
            ),
            selectedModel = dummyModel(),
            appInfo = AuthorizedApp("org.bindx.chat", "cert", "Spoke Chat", "TEXT_LLM"),
            callback = PipedCallback(mockk(relaxed = true), null),
            startTime = 1L,
            tokenWriteEnd = mockk(relaxed = true),
        )
        assertEquals(1, audits.size)
        assertEquals("silent", audits.first().requestId)
    }

    @Test
    fun `silent voice detection turn with audio writes no audit row`() = runBlocking {
        val audits = mutableListOf<InferenceAuditLog>()
        val worker = mockk<IInferenceWorker>(relaxed = true)
        every { worker.executeInference(any(), any(), any(), any(), any()) } answers {
            val cb = invocation.args[3] as IInferenceWorkerCallback
            cb.onExecutionFinished(1, 5, 20L, """{"responseText":"hello","completionTokens":1}""")
        }
        val path = createTextPath(audits, worker)
        path.execute(
            request = InferenceRequest(
                requestId = "silent-voice",
                prompt = "Transcribe the audio.",
                modality = "TEXT_LLM",
                sessionId = null,
                silent = true,
                audioMemories = listOf(mockk<SharedMemory>(relaxed = true)),
            ),
            selectedModel = dummyModel(),
            appInfo = AuthorizedApp("org.bindx.chat", "cert", "Spoke Chat", "TEXT_LLM"),
            callback = PipedCallback(mockk(relaxed = true), null),
            startTime = 1L,
            tokenWriteEnd = mockk(relaxed = true),
        )
        assertTrue(audits.isEmpty())
    }

    @Test
    fun `delta prompt is expanded before the worker sees it`() = runBlocking {
        val audits = mutableListOf<InferenceAuditLog>()
        val worker = mockk<IInferenceWorker>(relaxed = true)
        var seen = ""
        every { worker.executeInference(any(), any(), any(), any(), any()) } answers {
            seen = (invocation.args[0] as InferenceRequest).prompt
            val cb = invocation.args[3] as IInferenceWorkerCallback
            cb.onExecutionFinished(1, 5, 20L, """{"responseText":"ok","completionTokens":1}""")
        }
        val path = createTextPath(audits, worker) {
            listOf(AuditReplayRow("Hello", "hi"))
        }
        path.execute(
            request = InferenceRequest(
                requestId = "delta",
                prompt = "Next",
                modality = "TEXT_LLM",
                sessionId = "chat-file",
            ),
            selectedModel = dummyModel(),
            appInfo = AuthorizedApp("org.bindx.chat", "cert", "Spoke Chat", "TEXT_LLM"),
            callback = PipedCallback(mockk(relaxed = true), null),
            startTime = 1L,
            tokenWriteEnd = mockk(relaxed = true),
        )
        assertEquals("User: Hello\nAssistant: hi\n\nUser: Next", seen)
        assertEquals("Next", audits.single().promptText)
    }

    private fun runTurn(
        path: TextInferencePath,
        request: InferenceRequest,
        callback: PipedCallback = PipedCallback(mockk(relaxed = true), null),
    ) = runBlocking {
        path.execute(
            request = request,
            selectedModel = dummyModel(),
            appInfo = AuthorizedApp("org.bindx.chat", "cert", "Spoke Chat", "TEXT_LLM"),
            callback = callback,
            startTime = 1L,
            tokenWriteEnd = mockk(relaxed = true),
        )
    }

    private fun workerThatRecordsThePrompt(seen: MutableList<String>, finishJson: String = """{"responseText":"ok","completionTokens":1}"""): IInferenceWorker {
        val worker = mockk<IInferenceWorker>(relaxed = true)
        every { worker.executeInference(any(), any(), any(), any(), any()) } answers {
            seen += (invocation.args[0] as InferenceRequest).prompt
            val cb = invocation.args[3] as IInferenceWorkerCallback
            cb.onExecutionFinished(1, 5, 20L, finishJson)
        }
        return worker
    }

    @Test
    fun `a client that sends its own history is never given the session rows`() {
        // The session holds the first answer twice: the original and a regenerated one, plus a discarded branch.
        val rows = listOf(
            AuditReplayRow("Describe these", "first answer"),
            AuditReplayRow("Describe these", "regenerated answer"),
            AuditReplayRow("Another branch question", "another branch answer"),
        )
        val seen = mutableListOf<String>()
        val path = createTextPath(mutableListOf(), workerThatRecordsThePrompt(seen)) { rows }
        val branchPrompt = "User: Describe these\nAssistant: regenerated answer\n\nUser: And the car?"
        runTurn(
            path,
            InferenceRequest(
                requestId = "own-history",
                prompt = branchPrompt,
                modality = "TEXT_LLM",
                sessionId = "chat-file",
                historyInPrompt = true,
            ),
        )
        assertEquals(listOf(branchPrompt), seen)
    }

    @Test
    fun `a switch to another branch sends only that branch history`() {
        val rows = listOf(
            AuditReplayRow("Q1", "A1"),
            AuditReplayRow("Q2 on the old branch", "A2 old"),
            AuditReplayRow("Q2 on the new branch", "A2 new"),
        )
        val seen = mutableListOf<String>()
        val path = createTextPath(mutableListOf(), workerThatRecordsThePrompt(seen)) { rows }
        val oldBranch = "User: Q1\nAssistant: A1\n\nUser: Q2 on the old branch\nAssistant: A2 old\n\nUser: Q3"
        val newBranch = "User: Q1\nAssistant: A1\n\nUser: Q2 on the new branch\nAssistant: A2 new\n\nUser: Q3"
        for (prompt in listOf(oldBranch, newBranch)) {
            runTurn(
                path,
                InferenceRequest(requestId = "b-${prompt.length}", prompt = prompt, modality = "TEXT_LLM", sessionId = "chat-file", historyInPrompt = true),
            )
        }
        assertEquals(listOf(oldBranch, newBranch), seen)
    }

    @Test
    fun `a client without the flag still gets the session rows as history`() {
        val seen = mutableListOf<String>()
        val path = createTextPath(mutableListOf(), workerThatRecordsThePrompt(seen)) {
            listOf(AuditReplayRow("Hello", "hi"))
        }
        runTurn(path, InferenceRequest(requestId = "delta2", prompt = "Next", modality = "TEXT_LLM", sessionId = "chat-file"))
        assertEquals(listOf("User: Hello\nAssistant: hi\n\nUser: Next"), seen)
    }

    @Test
    fun `a reply that hit the token cap reports LENGTH to the client and the audit`() {
        val audits = mutableListOf<InferenceAuditLog>()
        val client = mockk<org.bindx.core.IInferenceCallback>(relaxed = true)
        val path = createTextPath(
            audits,
            workerThatRecordsThePrompt(mutableListOf(), """{"responseText":"cut off","completionTokens":1024,"finishReason":"LENGTH"}"""),
        )
        runTurn(
            path,
            InferenceRequest(requestId = "capped", prompt = "Tell me everything", modality = "TEXT_LLM", sessionId = "chat-file"),
            PipedCallback(client, null),
        )
        io.mockk.verify { client.onComplete(match { it.finishReason == "LENGTH" }) }
        assertTrue(audits.single().appliedParamsJson.orEmpty().contains("\"finishReason\":\"LENGTH\""))
    }

    @Test
    fun `a reply that ended on its own reports STOP`() {
        val audits = mutableListOf<InferenceAuditLog>()
        val client = mockk<org.bindx.core.IInferenceCallback>(relaxed = true)
        val path = createTextPath(audits, workerThatRecordsThePrompt(mutableListOf()))
        runTurn(
            path,
            InferenceRequest(requestId = "done", prompt = "Hi", modality = "TEXT_LLM", sessionId = "chat-file"),
            PipedCallback(client, null),
        )
        io.mockk.verify { client.onComplete(match { it.finishReason == "STOP" }) }
    }

    private fun workerThatFinishesOk(): IInferenceWorker {
        val worker = mockk<IInferenceWorker>(relaxed = true)
        every { worker.executeInference(any(), any(), any(), any(), any()) } answers {
            val cb = invocation.args[3] as IInferenceWorkerCallback
            cb.onExecutionFinished(1, 5, 20L, """{"responseText":"ok","completionTokens":1}""")
        }
        return worker
    }

    private fun chatAndNotesApps(): Pair<AuthorizedApp, AuthorizedApp> {
        val chat = AuthorizedApp(
            packageName = "org.bindx.chat",
            certHash = "cert1",
            appName = "Spoke Chat",
            allowedModalities = "TEXT_LLM",
        )
        val notes = AuthorizedApp(
            packageName = "org.bindx.notes",
            certHash = "cert2",
            appName = "Smart Notes",
            allowedModalities = "TEXT_LLM",
        )
        return chat to notes
    }
}
