package org.bindx.runtime.engine

import android.content.Context
import android.content.SharedPreferences
import android.os.ParcelFileDescriptor
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.bindx.core.IInferenceCallback
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.core.TextPipeHelper
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.audio.WavPcm
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.InferenceAuditLog
import org.bindx.runtime.data.db.LocalModelEntity
import org.bindx.runtime.internal.IInferenceWorker
import org.bindx.runtime.internal.IInferenceWorkerCallback
import org.bindx.runtime.service.PipedCallback
import org.bindx.runtime.service.SttInferencePath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SttInferencePathHandoffTest {
    @Test
    fun largePromptUsesTheSecondPipeAndKeepsTheAuditText() = runBlocking {
        val writeEnd = mockk<ParcelFileDescriptor>(relaxed = true)
        var dispatched = false
        var closedAfterDispatch = false
        every { writeEnd.close() } answers { closedAfterDispatch = dispatched }
        val seen = slot<InferenceRequest>()
        val audits = mutableListOf<InferenceAuditLog>()
        val prompt = wavPrompt(pcmBytes = 700_000)
        assertTrue(TextPipeHelper.shouldUsePipe(prompt))
        val path = path(audits) { worker ->
            every { worker.executeInference(capture(seen), any(), any(), any(), any()) } answers {
                dispatched = true
                assertTrue(invocation.args[2] is ParcelFileDescriptor)
                val callback = invocation.args[3] as IInferenceWorkerCallback
                callback.onExecutionFinished(1, 12, 30L, """{"responseText":"hello there","completionTokens":3}""")
            }
        }
        path.execute(
            request = InferenceRequest(requestId = "stt-big", prompt = prompt, modality = Modality.STT),
            selectedModel = model(),
            appInfo = appInfo(),
            callback = PipedCallback(mockk<IInferenceCallback>(relaxed = true), null),
            startTime = 1L,
            tokenWriteEnd = writeEnd,
        )
        assertEquals("", seen.captured.prompt)
        val row = audits.single()
        assertNull(row.promptText)
        val audioUri = row.audioUri.orEmpty()
        assertTrue(audioUri, audioUri.startsWith("file://"))
        val wav = java.io.File(audioUri.removePrefix("file://"))
        assertTrue(wav.isFile)
        assertEquals("stt_audio", wav.parentFile?.name)
        assertEquals(wav.length(), row.audioBytes)
        assertEquals("hello there", audits.single().responseText)
        assertEquals(12, audits.single().promptTokens)
        assertTrue(closedAfterDispatch)
    }

    @Test
    fun dispatchFailureClosesTheWriteEnd() = runBlocking {
        val writeEnd = mockk<ParcelFileDescriptor>(relaxed = true)
        var dispatched = false
        var closedAfterDispatch = false
        every { writeEnd.close() } answers { closedAfterDispatch = dispatched }
        val path = path(mutableListOf()) { worker ->
            every { worker.executeInference(any(), any(), any(), any(), any()) } answers {
                dispatched = true
                throw IllegalStateException("transact failed")
            }
        }
        path.execute(
            request = InferenceRequest(requestId = "stt", prompt = wavPrompt(320), modality = Modality.STT),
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
        stubWorker: (IInferenceWorker) -> Unit,
    ): SttInferencePath {
        val worker = mockk<IInferenceWorker>(relaxed = true)
        stubWorker(worker)
        val lifecycle = mockk<LifecycleManager>(relaxed = true)
        every { lifecycle.isModelLoaded } returns AtomicBoolean(false)
        every { lifecycle.loadedModelId } returns null
        every { lifecycle.loadedModelModality } returns null
        val cache = File(System.getProperty("java.io.tmpdir"), "bindx-stt-audit")
        cache.mkdirs()
        val prefs = mockk<SharedPreferences>(relaxed = true)
        every { prefs.getBoolean(any<String>(), any<Boolean>()) } returns true
        val app = mockk<BindXApplication>(relaxed = true)
        every { app.lifecycleManager } returns lifecycle
        every { app.cacheDir } returns cache
        every { app.getSharedPreferences(any<String>(), any<Int>()) } returns prefs
        val context = mockk<Context>(relaxed = true)
        every { context.getSharedPreferences(any(), any()) } returns mockk(relaxed = true)
        return SttInferencePath(
            context = context,
            app = app,
            activeJobs = ConcurrentHashMap<String, Job>(),
            openWorker = { worker },
            insertAudit = { audits += it },
            recordAppTokens = { _, _, _ -> },
        )
    }

    private fun wavPrompt(pcmBytes: Int): String {
        val wav = WavPcm.wrapPcmWithWavHeader(ByteArray(pcmBytes), 16_000, 1, 16)
        val b64 = java.util.Base64.getEncoder().encodeToString(wav)
        return "data:audio/wav;base64,$b64"
    }

    private fun model() = LocalModelEntity(
        modelId = "whisper",
        displayName = "Whisper",
        modality = Modality.STT,
        tier = "NANO",
        contextWindow = 0,
        fileUriString = "file:///tmp/whisper.bin",
        sizeBytes = 10L,
    )

    private fun appInfo() = AuthorizedApp(
        packageName = "org.bindx.chat",
        certHash = "cert",
        appName = "Spoke",
        allowedModalities = Modality.STT,
    )
}
