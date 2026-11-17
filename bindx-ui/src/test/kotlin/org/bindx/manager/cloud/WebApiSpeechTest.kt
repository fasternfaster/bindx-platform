package org.bindx.manager.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebApiSpeechTest {
    @Test
    fun transcriptionUrlStripsATrailingV1AndRealtimeUsesTheSocketScheme() {
        assertEquals(
            "http://10.0.2.2:8080/v1/audio/transcriptions",
            WebApiSpeechUrls.transcription("http://10.0.2.2:8080/v1"),
        )
        assertEquals(
            "ws://10.0.2.2:8080/v1/realtime?intent=transcription&model=LFM3-Audio",
            WebApiSpeechUrls.realtime("http://10.0.2.2:8080", "LFM3-Audio"),
        )
        assertEquals(
            "wss://api.example.com/v1/realtime?intent=transcription&model=org%2Fgemma-4",
            WebApiSpeechUrls.realtime("https://api.example.com/v1/", "org/gemma-4"),
        )
    }

    @Test
    fun audioStreamMarkFollowsTheProviderBit() {
        assertTrue(WebApiAudioStream.declared(org.json.JSONObject().put("audio_stream", true)))
        assertFalse(WebApiAudioStream.declared(org.json.JSONObject().put("audio_stream", false)))
        assertFalse(WebApiAudioStream.declared(org.json.JSONObject().put("input_modalities", org.json.JSONArray().put("audio"))))
        assertFalse(WebApiAudioStream.declared(null))

        val marked = WebApiAudioStream.apply(emptyMap(), true)
        assertEquals("true", marked[WebApiAudioStream.KEY])
        assertTrue(WebApiAudioStream.apply(marked, false).isEmpty())
        assertTrue(WebApiAudioStream.apply(marked, null) === marked)
        assertEquals(true, WebApiAudioStream.flagFor("Gemma-4", "other", mapOf("gemma-4" to true)))
        assertEquals(null, WebApiAudioStream.flagFor("whisper", "Whisper", mapOf("lfm3a" to true)))
    }

    @Test
    fun transcriptParsesLlamaServerAndOpenAiShapes() {
        val llama = WebApiTranscription.parse(
            """{"type":"transcript.text.done","text":"hello there","usage":{"input_tokens":4,"output_tokens":2}}""",
        )
        assertEquals("hello there", llama!!.text)
        assertEquals(4, llama.inputTokens)
        assertEquals(2, llama.outputTokens)

        val openAi = WebApiTranscription.parse("""{"text":"from openai"}""")
        assertEquals("from openai", openAi!!.text)
        assertEquals(0, openAi.inputTokens)

        assertEquals("", WebApiTranscription.parse("""{"text":""}""")!!.text)
        assertNull(WebApiTranscription.parse("""{"type":"error"}"""))
        assertNull(WebApiTranscription.parse("not json"))
    }

    @Test
    fun twoClipsBecomeOneWavOfTheirPcm() {
        val first = WebApiTranscription.wavFromPcm16(byteArrayOf(1, 0, 2, 0))
        val second = WebApiTranscription.wavFromPcm16(byteArrayOf(3, 0))
        val joined = WebApiTranscription.concatWav(listOf(first, second))
        assertEquals(byteArrayOf(1, 0, 2, 0, 3, 0).toList(), WebApiTranscription.pcm16(joined).toList())
        assertTrue(WebApiTranscription.concatWav(listOf(first)).contentEquals(first))
    }

    @Test
    fun realtimeDeltasAccumulateAndACompletedItemDoesNotRepeatThem() {
        val events = WebApiRealtimeEvents()
        val session = events.apply(
            """{"type":"session.created","session":{"audio":{"input":{"format":{"type":"audio/pcm","rate":16000}}}}}""",
        )
        assertEquals(16000, (session as WebApiRealtimeEvents.Effect.Session).sampleRate)

        assertEquals("hel", (events.apply("""{"type":"conversation.item.input_audio_transcription.delta","delta":"hel"}""") as WebApiRealtimeEvents.Effect.Transcript).text)
        assertEquals("hello", (events.apply("""{"type":"conversation.item.input_audio_transcription.delta","delta":"lo"}""") as WebApiRealtimeEvents.Effect.Transcript).text)
        assertEquals(
            "hello",
            (events.apply("""{"type":"conversation.item.input_audio_transcription.completed","transcript":"hello"}""") as WebApiRealtimeEvents.Effect.Transcript).text,
        )
        assertEquals(
            "hello world",
            (events.apply("""{"type":"conversation.item.input_audio_transcription.delta","delta":"world"}""") as WebApiRealtimeEvents.Effect.Transcript).text,
        )
        assertTrue(events.apply("""{"type":"input_audio_buffer.committed"}""") is WebApiRealtimeEvents.Effect.Ignore)
        val missing = events.apply("""{"type":"session.created","session":{}}""")
        assertTrue(missing is WebApiRealtimeEvents.Effect.Failed)
        val error = events.apply("""{"type":"error","error":{"message":"no encoder"}}""")
        assertEquals("no encoder", (error as WebApiRealtimeEvents.Effect.Failed).message)
    }
}
