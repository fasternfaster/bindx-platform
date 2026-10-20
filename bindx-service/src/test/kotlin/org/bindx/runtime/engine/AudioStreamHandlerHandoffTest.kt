package org.bindx.runtime.engine

import android.content.Context
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.bindx.core.AudioRingMemoryHelper
import org.bindx.core.BindXError
import org.bindx.core.IAudioStreamCallback
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.internal.IInferenceWorker
import org.bindx.runtime.internal.IInferenceWorkerCallback
import org.bindx.runtime.security.AppAuthenticator
import org.bindx.runtime.service.AudioStreamHandler
import org.bindx.runtime.service.CanonicalSessionId
import org.bindx.runtime.service.ConsentNotificationManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioStreamHandlerHandoffTest {
    @Test
    fun sessionChunksAndEndReachTheWorkerAndPartialsReturn() = runTest {
        val worker = mockk<IInferenceWorker>(relaxed = true)
        val started = slot<InferenceRequest>()
        val pointers = mutableListOf<Long>()
        var ended: String? = null
        var callback: IInferenceWorkerCallback? = null
        every { worker.startAudioSession(capture(started), any(), any()) } answers {
            callback = invocation.args[2] as IInferenceWorkerCallback
        }
        every { worker.advanceAudioWritePointer(any(), any()) } answers {
            val bytes = invocation.args[1] as Long
            pointers += bytes
            callback?.onPartialTranscript(invocation.args[0] as String, "hel")
        }
        every { worker.endAudioSession(any()) } answers {
            ended = invocation.args[0] as String
            callback?.onExecutionFinished(
                0,
                2,
                11L,
                """{"responseText":"hello","promptTokens":2,"completionTokens":1,"route":"Sherpa-ONNX Streaming STT"}""",
            )
        }
        val partials = mutableListOf<String>()
        var finalText = ""
        val client = mockk<IAudioStreamCallback>(relaxed = true)
        every { client.onPartialToken(any()) } answers { partials += invocation.args[0] as String }
        every { client.onFinalTranscript(any()) } answers { finalText = invocation.args[0] as String }
        val audits = mutableListOf<InferenceAuditLog>()
        val appInfo = AuthorizedApp(
            packageName = "org.bindx.chat",
            certHash = "cert",
            appName = "Spoke",
            allowedModalities = Modality.STT,
        )
        val auth = mockk<AppAuthenticator>()
        coEvery { auth.authenticateCaller(any(), any()) } returns AppAuthenticator.AuthResult.Approved(appInfo)
        val lifecycle = mockk<org.bindx.runtime.engine.LifecycleManager>(relaxed = true)
        every { lifecycle.checkModalityAllowed(any()) } returns true
        val app = mockk<BindXApplication>(relaxed = true)
        every { app.appAuthenticator } returns auth
        every { app.lifecycleManager } returns lifecycle
        val context = mockk<Context>(relaxed = true)
        every { context.applicationContext } returns app
        val handler = AudioStreamHandler(
            context = context,
            consentManager = mockk<ConsentNotificationManager>(relaxed = true),
            openWorker = { worker },
            insertAudit = { audits += it },
            keepVoice = { false },
            handlerScope = this,
        )
        val request = InferenceRequest(requestId = "mic", prompt = "", modality = Modality.STT, sessionId = "s")
        val memory = handler.handleStartAudioStream(callingUid = 1, request = request, callback = client)
        advanceUntilIdle()
        // WARMING_UP opens the pre-ready write gate (IAudioStreamCallback.onReady).
        callback?.onStatusUpdate(3, "STT", 0L)
        advanceUntilIdle()

        AudioRingMemoryHelper.mapReadWrite(memory).use { mapped ->
            AudioRingMemoryHelper.writeCircular(
                buffer = mapped.byteBuffer,
                pcmData = byteArrayOf(1, 0, 2, 0),
                writeOffset = 0L,
            )
            handler.handleAdvanceAudioWritePointer("mic", 4L)
        }
        handler.handleEndAudioStream("mic")
        advanceUntilIdle()

        assertEquals("mic", started.captured.requestId)
        io.mockk.verify { client.onStatusUpdate(3, "STT", 0L) }
        io.mockk.verify { client.onReady() }
        assertEquals(listOf(4L), pointers)
        assertEquals("mic", ended)
        assertEquals(listOf("hel"), partials)
        assertEquals("hello", finalText)
        assertEquals("hello", audits.single().responseText)
        assertEquals("Sherpa-ONNX Streaming STT", audits.single().routeUsed)
        assertEquals(2, audits.single().promptTokens)
    }

    @Test
    fun voiceRetentionRecordsPcmBytesFromRingBuffer() = runTest {
        val worker = mockk<IInferenceWorker>(relaxed = true)
        var callback: IInferenceWorkerCallback? = null
        every { worker.startAudioSession(any(), any(), any()) } answers {
            callback = invocation.args[2] as IInferenceWorkerCallback
        }
        every { worker.endAudioSession(any()) } answers {
            callback?.onExecutionFinished(
                0,
                1,
                20L,
                """{"responseText":"test voice","promptTokens":1,"completionTokens":1,"route":"Sherpa-ONNX Streaming STT"}""",
            )
        }
        val audits = mutableListOf<InferenceAuditLog>()
        val appInfo = AuthorizedApp(
            packageName = "org.bindx.chat",
            certHash = "cert",
            appName = "Spoke",
            allowedModalities = Modality.STT,
        )
        val auth = mockk<AppAuthenticator>()
        coEvery { auth.authenticateCaller(any(), any()) } returns AppAuthenticator.AuthResult.Approved(appInfo)
        val lifecycle = mockk<org.bindx.runtime.engine.LifecycleManager>(relaxed = true)
        every { lifecycle.checkModalityAllowed(any()) } returns true
        val app = mockk<BindXApplication>(relaxed = true)
        every { app.appAuthenticator } returns auth
        every { app.lifecycleManager } returns lifecycle
        val context = mockk<Context>(relaxed = true)
        every { context.applicationContext } returns app
        val filesDir = java.nio.file.Files.createTempDirectory("bindx-stream-audit").toFile()
        every { context.filesDir } returns filesDir
        val handler = AudioStreamHandler(
            context = context,
            consentManager = mockk<ConsentNotificationManager>(relaxed = true),
            openWorker = { worker },
            insertAudit = { audits += it },
            keepVoice = { true },
            handlerScope = this,
        )
        val request = InferenceRequest(requestId = "mic-retention", prompt = "", modality = Modality.STT, sessionId = "s2")
        val client = mockk<IAudioStreamCallback>(relaxed = true)
        val memory = handler.handleStartAudioStream(callingUid = 1, request = request, callback = client)
        advanceUntilIdle()
        callback?.onStatusUpdate(3, "STT", 0L)
        advanceUntilIdle()

        val samplePcm = ByteArray(320) { (it % 128).toByte() }
        AudioRingMemoryHelper.mapReadWrite(memory).use { mapped ->
            AudioRingMemoryHelper.writeCircular(
                buffer = mapped.byteBuffer,
                pcmData = samplePcm,
                writeOffset = 0L,
            )
            handler.handleAdvanceAudioWritePointer("mic-retention", 320L)
        }
        handler.handleEndAudioStream("mic-retention")
        advanceUntilIdle()

        assertEquals(1, audits.size)
        val row = audits.single()
        assertEquals("test voice", row.responseText)
        assertNull(row.promptText)
        val audioUri = row.audioUri.orEmpty()
        val wav = java.io.File(audioUri.removePrefix("file://"))
        assertTrue(audioUri, audioUri.startsWith("file://") && wav.isFile)
        assertEquals(java.io.File(filesDir, "stt_audio").canonicalFile, wav.parentFile?.canonicalFile)
        assertEquals(320L + 44L, row.audioBytes)
    }

    @Test
    fun branchWithoutParentWritesNoAuditRow() = runTest {
        val audits = mutableListOf<InferenceAuditLog>()
        val context = mockk<Context>(relaxed = true)
        val handler = AudioStreamHandler(
            context = context,
            consentManager = mockk(relaxed = true),
            insertAudit = { audits += it },
            handlerScope = this,
        )
        val client = mockk<IAudioStreamCallback>(relaxed = true)
        val request = InferenceRequest(
            requestId = "bad-branch",
            prompt = "",
            modality = Modality.STT,
            branchId = "node-1",
        )
        handler.handleStartAudioStream(callingUid = 7, request = request, callback = client)
        io.mockk.verify {
            client.onError(BindXError.ERROR_FORBIDDEN, CanonicalSessionId.BRANCH_REQUIRES_PARENT)
        }
        handler.handleEndAudioStream("bad-branch")
        advanceUntilIdle()
        assertEquals(0, audits.size)
    }
}
