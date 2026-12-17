package org.bindx.manager.cloud

import org.bindx.runtime.engine.ContextTokenBeat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebApiContextCountTest {

    @Test
    fun streamedTextMovesTheCountBeforeUsageArrives() {
        var now = 1_000L
        val count = WebApiContextCount(initialPromptTokens = 8, beat = ContextTokenBeat(intervalMs = 150L) { now })

        val first = count.onDelta(CloudStreamer.ParsedTokenDelta(text = "Hello"))
        assertEquals(9, first)
        now = 1_050L
        assertNull(count.onDelta(CloudStreamer.ParsedTokenDelta(text = " world")))
        now = 1_200L
        val second = count.onDelta(CloudStreamer.ParsedTokenDelta(text = " again"))
        assertTrue(second != null && second > first!!)
    }

    @Test
    fun providerTotalReplacesTheEstimateWhenTheTurnEnds() {
        var now = 0L
        val count = WebApiContextCount(initialPromptTokens = 2, beat = ContextTokenBeat { now })
        count.onDelta(CloudStreamer.ParsedTokenDelta(text = "Hello there"))
        now = 200L
        val usage = CloudStreamer.ParsedTokenDelta(
            text = "",
            promptTokens = 11,
            completionTokens = 4,
            contextTokens = 15,
        )
        assertEquals(15, count.onDelta(usage))
        assertEquals(15, count.finalCount())
        assertNull(count.finish())
    }

    @Test
    fun finishPublishesATotalThatWasCoalesced() {
        var now = 1_000L
        val count = WebApiContextCount(initialPromptTokens = 8, beat = ContextTokenBeat(intervalMs = 150L) { now })
        assertEquals(9, count.onDelta(CloudStreamer.ParsedTokenDelta(text = "Hello")))
        now = 1_010L
        assertNull(
            count.onDelta(
                CloudStreamer.ParsedTokenDelta(
                    text = "",
                    promptTokens = 11,
                    completionTokens = 4,
                    contextTokens = 15,
                ),
            ),
        )
        assertEquals(15, count.finalCount())
        assertEquals(15, count.finish())
    }

    @Test
    fun geminiTotalIncludesThoughtsAndAnthropicSumsInputAndOutput() {
        assertEquals(30, webApiUsageContext(total = 30, prompt = 10, completion = 5, extra = 15))
        assertEquals(30, webApiUsageContext(total = 0, prompt = 10, completion = 5, extra = 15))

        var now = 0L
        val count = WebApiContextCount(initialPromptTokens = 1, beat = ContextTokenBeat { now })
        assertEquals(20, count.onDelta(CloudStreamer.ParsedTokenDelta(text = "", promptTokens = 20)))
        now = 200L
        count.onDelta(CloudStreamer.ParsedTokenDelta(text = "An answer"))
        now = 400L
        count.onDelta(CloudStreamer.ParsedTokenDelta(text = "", completionTokens = 7))
        assertEquals(27, count.finalCount())
    }

    @Test
    fun emptyRoleChunkDoesNotPublish() {
        val count = WebApiContextCount(initialPromptTokens = 4)
        assertNull(count.onDelta(CloudStreamer.ParsedTokenDelta(text = "")))
    }

    @Test
    fun llamaTimingsPerTokenUpdatesLiveCompletionWithoutShrinkingCachedPrompt() {
        var now = 1_000L
        val count = WebApiContextCount(initialPromptTokens = 500, beat = ContextTokenBeat(intervalMs = 150L) { now })

        // First token arrives with short code text (2 chars -> chars/4 would be 1)
        // and llama.cpp timings_per_token reporting predicted_n = 40, prompt_n = 12 (rest cached).
        val first = count.onDelta(
            CloudStreamer.ParsedTokenDelta(
                text = "{}",
                timings = WebApiTimings.Sample(
                    promptTokens = 12,
                    promptMs = 15L,
                    completionTokens = 40,
                    generationMs = 350L,
                ),
            ),
        )
        assertEquals(540, first)
        assertEquals(540, count.live())
    }

    @Test
    fun sseChunkCountPreventsUndercountingShortCodeTokensWhenTimingsAreAbsent() {
        var now = 1_000L
        val count = WebApiContextCount(initialPromptTokens = 500, beat = ContextTokenBeat(intervalMs = 150L) { now })

        repeat(100) { idx ->
            now = 1_000L + idx * 10L
            count.onDelta(CloudStreamer.ParsedTokenDelta(text = if (idx % 2 == 0) "{" else "}"))
        }

        // 100 1-char SSE deltas -> chars/4 would be 25, but 100 unmerged SSE chunks = 100 tokens.
        assertEquals(600, count.live())
    }
}
