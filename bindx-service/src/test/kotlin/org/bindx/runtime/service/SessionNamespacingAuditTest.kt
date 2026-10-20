package org.bindx.runtime.service

import android.os.ParcelFileDescriptor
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
        val worker = mockk<IInferenceWorker>(relaxed = true)
        every { worker.executeInference(any(), any(), any(), any(), any()) } answers {
            val cb = invocation.args[3] as IInferenceWorkerCallback
            cb.onExecutionFinished(1, 5, 20L, """{"responseText":"ok","completionTokens":1}""")
        }
        val path = createTextPath(audits, worker)

        val appChat = AuthorizedApp(
            packageName = "org.bindx.chat",
            certHash = "cert1",
            appName = "Spoke Chat",
            allowedModalities = "TEXT_LLM",
        )
        val appNotes = AuthorizedApp(
            packageName = "org.bindx.notes",
            certHash = "cert2",
            appName = "Smart Notes",
            allowedModalities = "TEXT_LLM",
        )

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
        val worker = mockk<IInferenceWorker>(relaxed = true)
        every { worker.executeInference(any(), any(), any(), any(), any()) } answers {
            val cb = invocation.args[3] as IInferenceWorkerCallback
            cb.onExecutionFinished(1, 5, 20L, """{"responseText":"ok","completionTokens":1}""")
        }
        val path = createTextPath(audits, worker)
        val appChat = AuthorizedApp(
            packageName = "org.bindx.chat",
            certHash = "cert1",
            appName = "Spoke Chat",
            allowedModalities = "TEXT_LLM",
        )
        val appNotes = AuthorizedApp(
            packageName = "org.bindx.notes",
            certHash = "cert2",
            appName = "Smart Notes",
            allowedModalities = "TEXT_LLM",
        )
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
    fun `silent text turn writes no audit row`() = runBlocking {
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
}
