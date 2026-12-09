package org.bindx.runtime.ui.inspector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InspectorToolDefinitionsTest {
    @Test
    fun parseInspectorToolDefinitions_extractsToolsSkillsAndParams() {
        val raw = """
            [
              {
                "type": "function",
                "function": {
                  "name": "searxng_search",
                  "description": "Searches the web via SearXNG.",
                  "parameters": {
                    "type": "object",
                    "properties": {
                      "query": { "type": "string", "description": "What to look up." },
                      "offset": { "type": "integer", "description": "0-based index." },
                      "max_results": { "type": "integer", "description": "Batch size." }
                    },
                    "required": ["query"]
                  }
                }
              },
              {
                "type": "function",
                "function": {
                  "name": "skill_summarize",
                  "description": "Skill: summarize text.",
                  "parameters": {
                    "type": "object",
                    "properties": {
                      "text": { "type": "string", "description": "Input text." }
                    },
                    "required": ["text"]
                  }
                }
              }
            ]
        """.trimIndent()

        val defs = parseInspectorToolDefinitions(raw)
        assertEquals(2, defs.size)

        val search = defs[0]
        assertEquals("searxng_search", search.name)
        assertEquals("Searches the web via SearXNG.", search.description)
        assertEquals("searxng_search(query*, max_results, offset)", search.compactSignature())
        assertEquals(3, search.params.size)
        assertTrue(search.params.first { it.name == "query" }.required)
        assertFalse(search.params.first { it.name == "offset" }.required)

        val skill = defs[1]
        assertEquals("skill_summarize", skill.name)
        assertEquals("skill_summarize(text*)", skill.compactSignature())
    }

    @Test
    fun parseAndPrettyPrint_handleBlankAndMalformedJson() {
        assertTrue(parseInspectorToolDefinitions(null).isEmpty())
        assertTrue(parseInspectorToolDefinitions("").isEmpty())
        assertTrue(parseInspectorToolDefinitions("not json").isEmpty())

        val pretty = prettyPrintToolsJson("""[{"type":"function","function":{"name":"clock"}}]""")
        assertTrue(pretty.contains("\n"))
        assertTrue(pretty.contains("\"clock\""))
        assertEquals("raw text", prettyPrintToolsJson("raw text"))
    }
}
