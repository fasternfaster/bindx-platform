package org.bindx.chat.ui.components

import org.bindx.chat.tools.SearchHit
import org.bindx.chat.tools.ToolRound
import org.bindx.chat.tools.WebTools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WebSearchBubbleTest {
    @Test
    fun `parseWebSearchSources parses formatted WebTools results and ignores hint block`() {
        val formatted = WebTools.format(
            hits = listOf(
                SearchHit(
                    title = "Kotlin Coroutines Guide",
                    snippet = "Asynchronous programming with coroutines.",
                    url = "https://kotlinlang.org/docs/coroutines-guide.html",
                ),
                SearchHit(
                    title = "Jetpack Compose",
                    snippet = "Android's modern toolkit for native UI.",
                    url = "https://developer.android.com/compose",
                ),
            ),
            query = "kotlin compose",
            offset = 0,
            totalKnown = 10,
            hasMore = true,
        )
        val rounds = listOf(
            ToolRound(
                id = "r1",
                name = "web_search",
                arguments = """{"query":"kotlin compose"}""",
                result = formatted,
                error = false,
                preface = "",
            ),
        )

        val sources = parseWebSearchSources(rounds)
        assertEquals(2, sources.size)
        assertEquals("Kotlin Coroutines Guide", sources[0].title)
        assertEquals("https://kotlinlang.org/docs/coroutines-guide.html", sources[0].url)
        assertEquals("Asynchronous programming with coroutines.", sources[0].snippet)
        assertEquals("Jetpack Compose", sources[1].title)
        assertEquals("https://developer.android.com/compose", sources[1].url)
        assertEquals("Android's modern toolkit for native UI.", sources[1].snippet)
    }

    @Test
    fun `parseWebSearchSources ignores errors, other tools, and deduplicates by URL`() {
        val hit1 = SearchHit("Result One", "First snippet", "https://example.com/1")
        val hit2 = SearchHit("Result Two", "Second snippet", "https://example.com/2")
        val rounds = listOf(
            ToolRound(
                id = "r1",
                name = "web_search",
                arguments = """{"query":"a"}""",
                result = WebTools.format(listOf(hit1)),
                error = false,
                preface = "",
            ),
            ToolRound(
                id = "r2",
                name = "web_search",
                arguments = """{"query":"b"}""",
                result = WebTools.format(listOf(hit1, hit2)),
                error = false,
                preface = "",
            ),
            ToolRound(
                id = "r3",
                name = "web_search",
                arguments = """{"query":"err"}""",
                result = WebTools.format(listOf(SearchHit("Ignored", "Err", "https://example.com/err"))),
                error = true,
                preface = "",
            ),
            ToolRound(
                id = "r4",
                name = "open_page",
                arguments = """{"url":"https://example.com/1"}""",
                result = "Title: Should Not Match\nURL: https://example.com/other\nSnippet: Nope",
                error = false,
                preface = "",
            ),
        )

        val sources = parseWebSearchSources(rounds)
        assertEquals(2, sources.size)
        assertEquals("https://example.com/1", sources[0].url)
        assertEquals("https://example.com/2", sources[1].url)
    }

    @Test
    fun `parseWebSearchSources returns empty for no-results text`() {
        val rounds = listOf(
            ToolRound(
                id = "r1",
                name = "web_search",
                arguments = """{"query":"nothing"}""",
                result = "No results on the search page.",
                error = false,
                preface = "",
            ),
        )
        assertTrue(parseWebSearchSources(rounds).isEmpty())
    }

    @Test
    fun `webSearchHeaderLabel formats singular, plural, and query`() {
        assertEquals("Web Search - 1 source", webSearchHeaderLabel(1))
        assertEquals("Web Search - 5 sources", webSearchHeaderLabel(5))
        assertEquals(
            "Web Search - \"kotlin compose\" (5 sources)",
            webSearchHeaderLabel(5, listOf("kotlin compose")),
        )
        assertEquals(
            "Web Search - \"kotlin\", \"compose\" (1 source)",
            webSearchHeaderLabel(1, listOf("kotlin", "compose")),
        )
    }

    @Test
    fun `parseWebSearchQueries extracts unique non-error queries`() {
        val rounds = listOf(
            ToolRound(
                id = "r1",
                name = "web_search",
                arguments = """{"query":"Kotlin Coroutines"}""",
                result = "Title: A\nURL: https://a.test\nSnippet: S",
                error = false,
                preface = "",
            ),
            ToolRound(
                id = "r2",
                name = "web_search",
                arguments = """{"query":"kotlin coroutines","offset":5}""",
                result = "Title: B\nURL: https://b.test\nSnippet: S",
                error = false,
                preface = "",
            ),
            ToolRound(
                id = "r3",
                name = "web_search",
                arguments = """{"query":"failed query"}""",
                result = "Error",
                error = true,
                preface = "",
            ),
        )
        assertEquals(listOf("Kotlin Coroutines"), parseWebSearchQueries(rounds))
    }

    @Test
    fun `formatWebSearchSourceForCopy includes title url and snippet`() {
        val text = formatWebSearchSourceForCopy(
            WebSearchSource(
                title = "Example Title",
                url = "https://example.com",
                snippet = "Short description.",
            ),
        )
        assertEquals("Example Title\nhttps://example.com\nShort description.", text)
    }
}
