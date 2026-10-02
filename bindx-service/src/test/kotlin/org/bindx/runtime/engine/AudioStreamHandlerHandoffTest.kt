package org.bindx.runtime.engine

import android.content.Context
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.bindx.core.AudioChunk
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
import org.bindx.runtime.service.ConsentNotificationManager
import org.junit.Assert.assertEquals
import org.junit.Test

class AudioStreamHandlerHandoffTest {
    @Test
    fun sessionChunksAndEndReachTheWorkerAndPartialsReturn() = runTest {
        val worker = mockk<IInferenceWorker>(relaxed = true)
        val started = slot<InferenceRequest>()
        val pushed = mutableListOf<AudioChunk>()
        var ended: String? = null
        var callback: IInferenceWorkerCallback? = null
        every { worker.startAudioSession(capture(started), any()) } answers {
            callback = invocation.args[1] as IInferenceWorkerCallback
        }
        every { worker.pushAudioChunk(any(), any()) } answers {
            val chunk = invocation.args[1] as AudioChunk
            pushed += chunk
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
        handler.handleStartAudioStream(callingUid = 1, request = request, callback = client)
        advanceUntilIdle()
        val chunk = AudioChunk(pcmData = byteArrayOf(1, 0, 2, 0), isLast = false, sequenceNumber = 1L)
        handler.handleAudioChunk("mic", chunk)
        handler.handleEndAudioStream("mic")
        advanceUntilIdle()
        assertEquals("mic", started.captured.requestId)
        assertEquals(1, pushed.size)
        assertEquals(4, pushed.single().pcmData.size)
        assertEquals("mic", ended)
        assertEquals(listOf("hel"), partials)
        assertEquals("hello", finalText)
        assertEquals("hello", audits.single().responseText)
        assertEquals("Sherpa-ONNX Streaming STT", audits.single().routeUsed)
        assertEquals(2, audits.single().promptTokens)
    }
}
