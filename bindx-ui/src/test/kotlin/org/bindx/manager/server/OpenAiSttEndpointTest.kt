package org.bindx.manager.server

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.bindx.client.InferenceEvent
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiSttEndpointTest {

    private class FakeSttBackend : LocalApiBackend {
        var lastRequest: LocalApiSttRequest? = null

        override suspend fun listModels(
            grantedModalities: Set<String>,
            allowUpstreamWebApiProxy: Boolean,
        ): List<LocalApiModelEntry> = emptyList()

        override fun streamText(request: LocalApiTextRequest): Flow<InferenceEvent> = emptyFlow()

        override suspend fun transcribeAudio(request: LocalApiSttRequest): LocalApiSttResult {
            lastRequest = request
            return LocalApiSttResult(text = "Hello from BindX Whisper")
        }

        override fun cancel(requestId: String) = Unit
    }

    @Test
    fun `POST v1 audio transcriptions enforces SPEECH_TO_TEXT grant, resamples WAV to 16k mono, and formats json-text-verbose`() {
        val store = LocalApiClientStore(InMemoryBackingStore())
        val noSttKey = store.createClient("NoStt", listOf("TEXT_LLM")).apiKey
        val sttKey = store.createClient("WhisperClient", listOf("SPEECH_TO_TEXT")).apiKey
        val backend = FakeSttBackend()

        // Create a 0.25s 48 kHz stereo PCM16 WAV (will be downmixed + resampled to 16 kHz mono)
        val srcPcm = ByteArray(12_000 * 2 * 2) // 0.25s * 48000 samples * 2 channels * 2 bytes
        val srcWav = OpenAiAudioCodec.encodeWavFromPcm(srcPcm, sampleRate = 48_000, channels = 2)

        val server = LocalHttpServer(
            bindAddress = "127.0.0.1",
            port = 0,
            sslContext = null,
            serverInstanceId = "inst-stt",
            router = OpenAiRouter(store, backend, allowUpstreamWebApiProxyProvider = { false }),
        )
        server.start()
        try {
            val http = OkHttpClient()

            fun buildMultipart(format: String): MultipartBody = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("model", "whisper-tiny.bin")
                .addFormDataPart("language", "en")
                .addFormDataPart("response_format", format)
                .addFormDataPart("file", "clip.wav", srcWav.toRequestBody("audio/wav".toMediaType()))
                .build()

            // Ungranted client -> 403 Forbidden
            val reqDenied = Request.Builder()
                .url("http://127.0.0.1:${server.actualPort}/v1/audio/transcriptions")
                .header("Authorization", "Bearer $noSttKey")
                .post(buildMultipart("json"))
                .build()
            http.newCall(reqDenied).execute().use { resp ->
                assertEquals(403, resp.code)
            }

            // JSON format
            val reqJson = Request.Builder()
                .url("http://127.0.0.1:${server.actualPort}/v1/audio/transcriptions")
                .header("Authorization", "Bearer $sttKey")
                .post(buildMultipart("json"))
                .build()
            http.newCall(reqJson).execute().use { resp ->
                assertEquals(200, resp.code)
                val obj = JSONObject(resp.body!!.string())
                assertEquals("Hello from BindX Whisper", obj.getString("text"))
                // Verify resampled WAV is 16 kHz mono
                val parsedOut = OpenAiAudioCodec.parseWav(backend.lastRequest!!.wav16kMonoBytes)!!
                assertEquals(16_000, parsedOut.second)
                assertEquals(1, parsedOut.third)
            }

            // Plain text format
            val reqText = Request.Builder()
                .url("http://127.0.0.1:${server.actualPort}/v1/audio/transcriptions")
                .header("Authorization", "Bearer $sttKey")
                .post(buildMultipart("text"))
                .build()
            http.newCall(reqText).execute().use { resp ->
                assertEquals(200, resp.code)
                assertTrue(resp.header("Content-Type").orEmpty().startsWith("text/plain"))
                assertEquals("Hello from BindX Whisper", resp.body!!.string())
            }

            // verbose_json format
            val reqVerbose = Request.Builder()
                .url("http://127.0.0.1:${server.actualPort}/v1/audio/transcriptions")
                .header("Authorization", "Bearer $sttKey")
                .post(buildMultipart("verbose_json"))
                .build()
            http.newCall(reqVerbose).execute().use { resp ->
                assertEquals(200, resp.code)
                val obj = JSONObject(resp.body!!.string())
                assertEquals("transcribe", obj.getString("task"))
                assertEquals("en", obj.getString("language"))
                assertEquals("Hello from BindX Whisper", obj.getString("text"))
                assertTrue(obj.getDouble("duration") > 0.2)
            }
        } finally {
            server.stop()
        }
    }
}
