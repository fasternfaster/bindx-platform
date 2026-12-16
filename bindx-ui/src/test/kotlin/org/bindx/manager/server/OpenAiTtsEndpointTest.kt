package org.bindx.manager.server

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.bindx.client.InferenceEvent
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class OpenAiTtsEndpointTest {

    private class FakeTtsBackend(
        private val samplePcm: ByteArray = ByteArray(1600) { (it % 127).toByte() },
    ) : LocalApiBackend {
        var lastRequest: LocalApiTtsRequest? = null

        override suspend fun listModels(
            grantedModalities: Set<String>,
            allowUpstreamWebApiProxy: Boolean,
        ): List<LocalApiModelEntry> = emptyList()

        override fun streamText(request: LocalApiTextRequest): Flow<InferenceEvent> = emptyFlow()

        override suspend fun synthesizeSpeech(request: LocalApiTtsRequest): LocalApiTtsResult {
            lastRequest = request
            return LocalApiTtsResult(pcm16Mono = samplePcm, sampleRate = 24_000)
        }

        override fun cancel(requestId: String) = Unit
    }

    @Test
    fun `POST v1 audio speech gates on TEXT_TO_SPEECH and returns audio-wav and audio-pcm bytes`() {
        val store = LocalApiClientStore(InMemoryBackingStore())
        val noTtsKey = store.createClient("NoTts", listOf("TEXT_LLM")).apiKey
        val ttsKey = store.createClient("VoiceClient", listOf("TEXT_TO_SPEECH")).apiKey
        val samplePcm = ByteArray(1600) { (it % 100).toByte() }
        val backend = FakeTtsBackend(samplePcm)

        val server = LocalHttpServer(
            bindAddress = "127.0.0.1",
            port = 0,
            sslContext = null,
            serverInstanceId = "inst-tts",
            router = OpenAiRouter(store, backend, allowUpstreamWebApiProxyProvider = { false }),
        )
        server.start()
        try {
            val http = OkHttpClient()
            val jsonMedia = "application/json".toMediaType()

            val wavReqBody = """
                {
                  "model": "piper-en-us",
                  "input": "Hello from BindX TTS!",
                  "voice": "amy",
                  "response_format": "wav",
                  "speed": 1.1
                }
            """.trimIndent()

            // Ungranted client -> 403
            val deniedReq = Request.Builder()
                .url("http://127.0.0.1:${server.actualPort}/v1/audio/speech")
                .header("Authorization", "Bearer $noTtsKey")
                .post(wavReqBody.toRequestBody(jsonMedia))
                .build()
            http.newCall(deniedReq).execute().use { resp ->
                assertEquals(403, resp.code)
            }

            // WAV response
            val wavReq = Request.Builder()
                .url("http://127.0.0.1:${server.actualPort}/v1/audio/speech")
                .header("Authorization", "Bearer $ttsKey")
                .post(wavReqBody.toRequestBody(jsonMedia))
                .build()
            http.newCall(wavReq).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals("audio/wav", resp.header("Content-Type"))
                val bytes = resp.body!!.bytes()
                val parsed = OpenAiAudioCodec.parseWav(bytes)
                assertNotNull(parsed)
                assertEquals(24_000, parsed!!.second)
                assertEquals(1, parsed.third)
                assertArrayEquals(samplePcm, parsed.first)
                assertEquals("amy", backend.lastRequest!!.voice)
            }

            // Raw PCM response
            val pcmReqBody = """
                {
                  "model": "phonon-tts",
                  "input": "Raw PCM test",
                  "response_format": "pcm"
                }
            """.trimIndent()
            val pcmReq = Request.Builder()
                .url("http://127.0.0.1:${server.actualPort}/v1/audio/speech")
                .header("Authorization", "Bearer $ttsKey")
                .post(pcmReqBody.toRequestBody(jsonMedia))
                .build()
            http.newCall(pcmReq).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals("audio/pcm", resp.header("Content-Type"))
                assertEquals("24000", resp.header("X-Audio-Sample-Rate"))
                assertArrayEquals(samplePcm, resp.body!!.bytes())
            }
        } finally {
            server.stop()
        }
    }
}
