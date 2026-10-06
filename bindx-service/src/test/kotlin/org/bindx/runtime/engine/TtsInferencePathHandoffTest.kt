package org.bindx.runtime.engine

import android.os.ParcelFileDescriptor
import io.mockk.every
import io.mockk.mockk
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.bindx.core.IInferenceCallback
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.internal.IInferenceWorker
import org.bindx.runtime.internal.IInferenceWorkerCallback
import org.bindx.runtime.service.InferenceMemoryStaging
import org.bindx.runtime.service.PipedCallback
import org.bindx.runtime.service.TtsInferencePath
import org.bindx.runtime.service.TtsWarmState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsInferencePathHandoffTest {
    @Test
    fun voiceChangeUnloadsThenHandsOffAndStoresTypedAudioColumns() = runBlocking {
        val writeEnd = mockk<ParcelFileDescriptor>(relaxed = true)
        var dispatched = false
        var closedAfterDispatch = false
        every { writeEnd.close() } answers { closedAfterDispatch = dispatched }
        val order = mutableListOf<String>()
        val audits = mutableListOf<InferenceAuditLog>()
        val warm = TtsWarmState().also { it.modelId = "other-voice" }
        val path = path(audits, warm) { worker ->
            every { worker.unloadResident(any()) } answers { order += "unload:${invocation.args[0]}" }
            every { worker.executeInference(any(), any(), any(), any(), any()) } answers {
                dispatched = true
                order += "execute"
                val callback = invocation.args[3] as IInferenceWorkerCallback
                callback.onExecutionFinished(
                    2,
                    3,
                    15L,
                    """{"audioFile":"/tmp/tts_audio/a.wav","audioBytes":8,"promptTokens":3,"completionTokens":1,"modelId":"piper"}""",
                )
            }
        }
        path.execute(
            request = InferenceRequest(requestId = "tts", prompt = "hello", modality = Modality.TTS),
            selectedModel = model(),
            appInfo = appInfo(),
            callback = PipedCallback(mockk<IInferenceCallback>(relaxed = true), null),
            startTime = 1L,
            tokenWriteEnd = writeEnd,
        )
        assertEquals(listOf("unload:TTS", "execute"), order)
        assertTrue(closedAfterDispatch)
        assertEquals("file:///tmp/tts_audio/a.wav", audits.single().audioUri)
        assertEquals(8L, audits.single().audioBytes)
        assertNull(audits.single().responseText)
        assertEquals(3, audits.single().promptTokens)
        assertEquals("piper", warm.modelId)
    }

    @Test
    fun dispatchFailureClosesTheWriteEnd() = runBlocking {
        val writeEnd = mockk<ParcelFileDescriptor>(relaxed = true)
        var dispatched = false
        var closedAfterDispatch = false
        every { writeEnd.close() } answers { closedAfterDispatch = dispatched }
        val path = path(mutableListOf(), TtsWarmState()) { worker ->
            every { worker.executeInference(any(), any(), any(), any(), any()) } answers {
                dispatched = true
                throw IllegalStateException("transact failed")
            }
        }
        path.execute(
            request = InferenceRequest(requestId = "tts2", prompt = "hello", modality = Modality.TTS),
            selectedModel = model(),
            appInfo = appInfo(),
            callback = PipedCallback(mockk<IInferenceCallback>(relaxed = true), null),
            startTime = 1L,
            tokenWriteEnd = writeEnd,
        )
        assertTrue(closedAfterDispatch)
    }

    private fun path(
        audits: MutableList<InferenceAuditLog>,
        warm: TtsWarmState,
        stubWorker: (IInferenceWorker) -> Unit,
    ): TtsInferencePath {
        val worker = mockk<IInferenceWorker>(relaxed = true)
        stubWorker(worker)
        val lifecycle = mockk<LifecycleManager>(relaxed = true)
        every { lifecycle.isModelLoaded } returns AtomicBoolean(false)
        every { lifecycle.loadedModelModality } returns null
        every { lifecycle.loadedModelId } returns null
        val app = mockk<BindXApplication>(relaxed = true)
        every { app.lifecycleManager } returns lifecycle
        return TtsInferencePath(
            app = app,
            activeJobs = ConcurrentHashMap<String, Job>(),
            ttsJobs = ConcurrentHashMap<String, Job>(),
            ttsWarm = warm,
            openWorker = { worker },
            insertAudit = { audits += it },
            recordAppTokens = { _, _, _ -> },
        )
    }

    private fun model() = LocalModelEntity(
        modelId = "piper",
        displayName = "Piper",
        modality = Modality.TTS,
        tier = "NANO",
        contextWindow = 0,
        fileUriString = "file:///tmp/voice.onnx",
        sizeBytes = 10L,
    )

    private fun appInfo() = AuthorizedApp(
        packageName = "org.bindx.chat",
        certHash = "cert",
        appName = "Spoke",
        allowedModalities = Modality.TTS,
    )
}
