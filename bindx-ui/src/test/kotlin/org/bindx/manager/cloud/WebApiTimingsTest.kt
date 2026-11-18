package org.bindx.manager.cloud

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WebApiTimingsTest {
    @Test
    fun sampleReadsPromptAndGeneration() {
        val json = JSONObject(
            """
            {"choices":[],"usage":{"prompt_tokens":236,"completion_tokens":35},
             "timings":{"cache_n":226,"prompt_n":10,"prompt_ms":30.958,"prompt_per_second":323.0,
                        "predicted_n":35,"predicted_ms":661.064,"predicted_per_second":51.43}}
            """.trimIndent(),
        )
        val sample = WebApiTimings.sample(json)!!
        assertEquals(10, sample.promptTokens)
        assertEquals(31L, sample.promptMs)
        assertEquals(35, sample.completionTokens)
        assertEquals(661L, sample.generationMs)
    }

    @Test
    fun sampleIsNullWithoutTimings() {
        assertNull(WebApiTimings.sample(JSONObject("""{"usage":{"prompt_tokens":1}}""")))
        assertNull(WebApiTimings.sample(JSONObject("""{"timings":{"prompt_n":3,"predicted_n":1}}""")))
    }

    @Test
    fun aFullyCachedPromptStaysAtZeroTokens() {
        val cached = WebApiTimings.sample(
            JSONObject("""{"timings":{"cache_n":226,"prompt_n":0,"prompt_ms":0,"predicted_n":1,"predicted_ms":20.4}}"""),
        )!!
        assertEquals(0, cached.promptTokens)
        assertEquals(0L, cached.promptMs)
        assertEquals(1, cached.completionTokens)
        assertEquals(20L, cached.generationMs)
    }

}
