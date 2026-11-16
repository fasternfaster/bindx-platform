package org.bindx.chat.tools

import java.net.URI
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebToolsTest {
    @Test
    fun searchReadsTitlesSnippetsAndUnwrappedAddresses() {
        val html = """
            <a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Ftide&amp;rut=1">Tide <b>table</b></a>
            <a class="result__snippet" href="https://example.com/tide">Today's tide is high.</a>
            <a href="https://other.example/q" class="result__a">Second</a>
            <td class="result__snippet">Another line.</td>
        """.trimIndent()
        val hits = WebTools.parseResults(html)
        assertEquals(2, hits.size)
        assertEquals("Tide table", hits[0].title)
        assertEquals("Today's tide is high.", hits[0].snippet)
        assertEquals("https://example.com/tide", hits[0].url)
        assertEquals("Second", hits[1].title)
        assertEquals("Another line.", hits[1].snippet)
        assertEquals("https://other.example/q", hits[1].url)

        val hop = ScriptHop {
            WebHopResult(status = 200, contentType = "text/html", body = html)
        }
        val ran = WebTools.search("tide table", hop, cancelled = { false })
        assertFalse(ran.error)
        assertTrue(ran.text.contains("1. Tide table"))
        assertEquals("https://html.duckduckgo.com/html/?q=tide+table", hop.calls.single().url)
        assertEquals("GET", hop.calls.single().method)
    }

    @Test
    fun searchWithNoHitsSaysSo() {
        val hop = ScriptHop { WebHopResult(status = 200, contentType = "text/html", body = "<html>nope</html>") }
        val ran = WebTools.search("""{"query":"nothing"}""", hop, cancelled = { false })
        assertFalse(ran.error)
        assertEquals("No results on the search page.", ran.text)
    }

    @Test
    fun openPageStripsScriptAndStyle() {
        val html = """
            <html><head><title>Hello</title><style>p{color:red}</style><script>secret()</script></head>
            <body><p>Visible &amp; clear</p></body></html>
        """.trimIndent()
        val hop = ScriptHop { WebHopResult(status = 200, contentType = "text/html; charset=utf-8", body = html) }
        val ran = WebTools.openPage("https://example.com/hello", hop, cancelled = { false })
        assertFalse(ran.error)
        assertTrue(ran.text.contains("Hello"))
        assertTrue(ran.text.contains("Visible & clear"))
        assertFalse(ran.text.contains("secret"))
        assertFalse(ran.text.contains("color:red"))
    }

    @Test
    fun openPageRefusesAPictureAndCutsALongPage() {
        val picture = ScriptHop { WebHopResult(status = 200, contentType = "image/png", body = "not text") }
        val refused = WebTools.openPage("https://example.com/a.png", picture, cancelled = { false })
        assertTrue(refused.error)
        assertEquals("This page is not readable text.", refused.text)

        val long = "word ".repeat(4000)
        val hop = ScriptHop { WebHopResult(status = 200, contentType = "text/plain", body = long, truncated = true) }
        val ran = WebTools.openPage("https://example.com/long", hop, cancelled = { false })
        assertFalse(ran.error)
        assertTrue(ran.text.endsWith("[truncated]"))
        assertTrue(ran.text.substringBefore("\n[truncated]").length <= WebTools.RESULT_CAP)
    }

    @Test
    fun chatCompletionUrlsAreRefusedOnAPublicHostAndALanHost() {
        val secret = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:streamGenerateContent?key=SECRET"
        val blocked = listOf(
            "https://api.openai.com/v1/chat/completions",
            "https://api.openai.com/v1/completions",
            "https://api.openai.com/v1/responses",
            "https://api.anthropic.com/v1/messages",
            "http://192.168.1.20:8080/v1/chat/completions",
            secret,
        )
        blocked.forEach { url ->
            val hop = ScriptHop { error("should not call $url") }
            val ran = WebTools.request("""{"url":"$url"}""", hop, cancelled = { false })
            assertTrue(url, ran.error)
            assertEquals(url, WebAddress.CHAT_REFUSAL, ran.text)
            assertFalse(ran.text.contains("SECRET"))
            assertTrue(hop.calls.isEmpty())
        }
        assertNull(WebAddress.refusal("https://api.openai.com/v1/models"))
        assertNull(WebAddress.refusal("http://192.168.1.20:8080/v1/models"))
    }

    @Test
    fun cleartextIsOnlyAllowedForALocalAddress() {
        assertEquals(WebAddress.CLEARTEXT_REFUSAL, WebAddress.refusal("http://example.com/page"))
        assertEquals("That address is not an http or https URL.", WebAddress.refusal("file:///etc/passwd"))
        assertNull(WebAddress.refusal("https://example.com/page"))
        assertNull(WebAddress.refusal("http://127.0.0.1/status"))
        assertNull(WebAddress.refusal("http://[::1]/status"))
        assertNull(WebAddress.refusal("http://ollama-box/health"))
        assertNull(WebAddress.refusal("http://10.1.2.3/"))
        assertNull(WebAddress.refusal("http://100.64.1.1/"))
        assertEquals(WebAddress.CLEARTEXT_REFUSAL, WebAddress.refusal("http://100.128.0.1/"))
        assertEquals(WebAddress.CLEARTEXT_REFUSAL, WebAddress.refusal("http://8.8.8.8/"))
        assertTrue(WebAddress.isChatCompletion(URI("https://example.com/v1/messages")))
        assertFalse(WebAddress.isChatCompletion(URI("https://example.com/v1/messages/inbox")))
    }

    @Test
    fun aRedirectToAChatCompletionUrlIsRefused() {
        val hop = ScriptHop {
            WebHopResult(status = 302, location = "https://api.openai.com/v1/chat/completions")
        }
        val ran = WebTools.openPage("https://example.com/go", hop, cancelled = { false })
        assertTrue(ran.error)
        assertEquals(WebAddress.CHAT_REFUSAL, ran.text)
        assertEquals(1, hop.calls.size)
    }

    @Test
    fun aRedirectKeepsTheMethodOnlyFor307() {
        var step = 0
        val hop = ScriptHop {
            step++
            if (step == 1) {
                WebHopResult(status = 303, location = "/done")
            } else {
                WebHopResult(status = 200, contentType = "text/plain", body = "ok")
            }
        }
        val ran = WebTools.request(
            """{"method":"POST","url":"https://example.com/start","body":"payload"}""",
            hop,
            cancelled = { false },
        )
        assertFalse(ran.text, ran.error)
        assertEquals("POST", hop.calls[0].method)
        assertEquals("payload", hop.calls[0].body)
        assertEquals("GET", hop.calls[1].method)
        assertEquals("https://example.com/done", hop.calls[1].url)
        assertEquals(null, hop.calls[1].body)
        assertTrue(ran.text.contains("ok"))
    }

    @Test
    fun webRequestRejectsABadMethodALongBodyAndABrokenHeader() {
        val hop = ScriptHop { WebHopResult(status = 200, body = "no") }
        val method = WebTools.request("""{"method":"TRACE","url":"https://example.com"}""", hop, cancelled = { false })
        assertTrue(method.error)
        assertEquals("That HTTP method is not allowed.", method.text)
        val body = "x".repeat(WebTools.BODY_CAP + 1)
        val long = WebTools.request(
            """{"url":"https://example.com","body":"$body"}""",
            hop,
            cancelled = { false },
        )
        assertEquals("The request body is too long.", long.text)
        val header = WebTools.request(
            """{"url":"https://example.com","headers":{"X-Ok":"bad\nvalue"}}""",
            hop,
            cancelled = { false },
        )
        assertEquals("A header is not allowed.", header.text)
        assertTrue(hop.calls.isEmpty())
    }

    @Test
    fun webRequestDropsHopHeadersAndReportsAnHttpError() {
        val hop = ScriptHop {
            WebHopResult(status = 404, contentType = "application/json", body = """{"missing":true}""")
        }
        val ran = WebTools.request(
            """{"method":"get","url":"https://example.com/item","headers":{"Host":"evil","Accept":"application/json"}}""",
            hop,
            cancelled = { false },
        )
        assertTrue(ran.error)
        assertTrue(ran.text.contains("HTTP 404"))
        assertTrue(ran.text.contains("missing"))
        assertEquals("GET", hop.calls.single().method)
        assertFalse(hop.calls.single().headers.keys.any { it.equals("Host", ignoreCase = true) })
        assertEquals("application/json", hop.calls.single().headers["Accept"])
    }

    @Test
    fun cancellationDoesNotCallTheSite() {
        val hop = ScriptHop { error("should not hop") }
        try {
            WebExchange.execute(
                WebCall(method = "GET", url = "https://example.com", cancelled = { true }),
                hop,
            )
            error("expected cancellation")
        } catch (e: CancellationException) {
            assertTrue(hop.calls.isEmpty())
        }
    }

    private class ScriptHop(private val next: () -> WebHopResult) : WebHop {
        val calls = ArrayList<WebCall>()
        override fun hop(call: WebCall): WebHopResult {
            calls.add(call)
            return next()
        }
    }
}
