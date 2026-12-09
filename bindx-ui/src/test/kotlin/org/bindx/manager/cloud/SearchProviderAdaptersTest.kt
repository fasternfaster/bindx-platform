package org.bindx.manager.cloud

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchProviderAdaptersTest {
    @Test
    fun buildPlatformToolsJson_emitsEnabledConfiguredToolsWithNoSecrets() {
        val configs = listOf(
            SearchProviderConfig(id = "brave", preset = SearchProviderPreset.BRAVE, enabled = true),
            SearchProviderConfig(id = "firecrawl", preset = SearchProviderPreset.FIRECRAWL, enabled = true),
            SearchProviderConfig(id = "tavily", preset = SearchProviderPreset.TAVILY, enabled = false),
            SearchProviderConfig(id = "exa", preset = SearchProviderPreset.EXA, enabled = true),
        )
        val json = SearchProviderAdapters.buildPlatformToolsJson(configs) { cfg ->
            cfg.preset != SearchProviderPreset.EXA // Exa unconfigured
        }

        assertFalse(json.contains("SEARCH_KEY"))
        val arr = JSONArray(json)
        assertEquals(3, arr.length()) // brave_search, firecrawl_search, firecrawl_extract

        val names = (0 until arr.length()).map { arr.getJSONObject(it).getString("toolName") }
        assertEquals(listOf("brave_search", "firecrawl_search", "firecrawl_extract"), names)

        val fcExtract = arr.getJSONObject(2)
        assertEquals("web_extract", fcExtract.getString("capability"))
        assertEquals("search_provider", fcExtract.getString("source"))
        assertTrue(fcExtract.getBoolean("leavesPhone"))
        assertEquals("format", fcExtract.getJSONArray("options").getJSONObject(0).getString("key"))
    }

    @Test
    fun validateSearchUrl_enforcesSec048LanExemption() {
        assertNull(SearchProviderAdapters.validateSearchUrl("https://api.search.brave.com"))
        assertNull(SearchProviderAdapters.validateSearchUrl("http://localhost:8080"))
        assertNull(SearchProviderAdapters.validateSearchUrl("http://192.168.1.42:8080"))
        assertNull(SearchProviderAdapters.validateSearchUrl("http://searx.local:8080"))

        assertNotNull(SearchProviderAdapters.validateSearchUrl("http://example.com/search"))
        assertNotNull(SearchProviderAdapters.validateSearchUrl("ftp://example.com"))
        assertNotNull(SearchProviderAdapters.validateSearchUrl(""))
    }

    @Test
    fun formatSearchResponse_parsesAllPresets() {
        val brave = SearchProviderAdapters.formatSearchResponse(
            SearchProviderPreset.BRAVE,
            """{"web":{"results":[{"title":"BindX","url":"https://bindx.org","description":"Local AI"}]}}""",
        )
        assertTrue(brave.contains("BindX"))
        assertTrue(brave.contains("https://bindx.org"))

        val serper = SearchProviderAdapters.formatSearchResponse(
            SearchProviderPreset.SERPER,
            """{"organic":[{"title":"Serper Hit","link":"https://example.com","snippet":"Snippet"}]}""",
        )
        assertTrue(serper.contains("Serper Hit"))

        val kagi = SearchProviderAdapters.formatSearchResponse(
            SearchProviderPreset.KAGI,
            """{"data":[{"t":0,"title":"Kagi Hit","url":"https://kagi.com","snippet":"Clean"}]}""",
        )
        assertTrue(kagi.contains("Kagi Hit"))

        val tavily = SearchProviderAdapters.formatSearchResponse(
            SearchProviderPreset.TAVILY,
            """{"results":[{"title":"Tavily Hit","url":"https://tavily.com","content":"Content"}]}""",
        )
        assertTrue(tavily.contains("Tavily Hit"))
    }

    @Test
    fun formatExtractResponse_parsesFirecrawlParallelAndJina() {
        val fc = SearchProviderAdapters.formatExtractResponse(
            SearchProviderPreset.FIRECRAWL,
            """{"data":{"markdown":"# Title\nBody"}}""",
        )
        assertEquals("# Title\nBody", fc)

        val par = SearchProviderAdapters.formatExtractResponse(
            SearchProviderPreset.PARALLEL,
            """{"results":[{"full_content":"Extracted text"}]}""",
        )
        assertEquals("Extracted text", par)

        val jina = SearchProviderAdapters.formatExtractResponse(
            SearchProviderPreset.JINA,
            "# Jina Markdown",
        )
        assertEquals("# Jina Markdown", jina)
    }
}
