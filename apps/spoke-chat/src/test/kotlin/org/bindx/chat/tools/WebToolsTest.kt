package org.bindx.chat.tools

import java.io.File
import java.net.URI
import java.nio.file.Files
import java.time.ZoneId
import java.time.ZonedDateTime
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
        assertTrue(ran.text.contains("Title: Tide table\nURL: https://example.com/tide\nSnippet: Today's tide is high."))
        assertTrue(ran.text.contains("\n\n---\n\n"))
        assertTrue(ran.text.contains("call open_page"))
        assertFalse(ran.text.contains("1. Tide table"))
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
        assertTrue(ran.text.contains("This page is complete."))
        assertFalse(ran.text.contains("[truncated]"))
        assertFalse(ran.text.contains("secret"))
        assertFalse(ran.text.contains("color:red"))
    }

    @Test
    fun openPageKeepsTheMainTextAndDropsTheMenu() {
        val html = """
            <html><head><title>Harbor</title></head>
            <body>
              <nav><a href="https://example.com/menu">Tide menu</a></nav>
              <main>
                <h1>Harbor tides</h1>
                <p>High at noon. See <a href="https://example.com/chart">the chart</a>.</p>
                <script>if (a < b) leak()</script>
              </main>
              <footer>Copyright dock</footer>
            </body></html>
        """.trimIndent()
        val root = Files.createTempDirectory("spoke-harbor").toFile()
        val pages = PageCache(root)
        val now = ZonedDateTime.of(2026, 11, 18, 9, 0, 0, 0, ZoneId.of("America/New_York"))
        val hop = ScriptHop { WebHopResult(status = 200, contentType = "text/html", body = html) }
        val ran = WebTools.openPage(
            "https://example.com/harbor",
            hop,
            cancelled = { false },
            pages = pages,
            chatId = "chat-1",
            now = now,
        )
        assertFalse(ran.error)
        assertTrue(ran.text.contains("Title: Harbor"))
        assertTrue(ran.text.contains("# Harbor tides"))
        assertTrue(ran.text.contains("Fetched: 2026-11-18 09:00:00"))
        assertTrue(ran.text.contains("refresh true downloads this page again."))
        assertFalse(ran.text.contains("High at noon."))
        assertFalse(ran.text.contains("Tide menu"))
        assertFalse(ran.text.contains("Copyright dock"))
        assertFalse(ran.text.contains("leak"))
        val heading = ran.text.lineSequence().first { it.contains("# Harbor tides") }
        val read = WebTools.readPage(
            """{"url":"https://example.com/harbor","offset_line":${heading.substringBefore(':')}}""",
            pages,
            "chat-1",
            now,
            0,
        )
        assertFalse(read.error)
        assertTrue(read.text.contains("High at noon."))
        assertTrue(read.text.contains("the chart (https://example.com/chart)"))
        assertEquals(1, hop.calls.size)
        val stored = File(root, "page_cache/pages").listFiles()!!.single().readText()
        assertFalse(stored.contains("<html"))
        assertFalse(stored.contains("Tide menu"))
    }

    @Test
    fun openPageResolvesALinkAndKeepsImageAlt() {
        val html = """
            <div>
              <h1>Dock</h1>
              <p>See <a href="/chart">the chart</a> and <a href="notes">notes</a>.</p>
              <img alt="Tide chart" src="file:///data/chart.png">
              <a href="file:///tmp/secret">Hidden</a>
            </div>
        """.trimIndent()
        val hop = ScriptHop { WebHopResult(status = 200, contentType = "text/plain", body = html) }
        val ran = WebTools.openPage("https://example.com/dock", hop, cancelled = { false })
        assertFalse(ran.error)
        assertTrue(ran.text.contains("# Dock"))
        assertTrue(ran.text.contains("the chart (https://example.com/chart)"))
        assertTrue(ran.text.contains("notes (https://example.com/notes)"))
        assertTrue(ran.text.contains("Tide chart"))
        assertTrue(ran.text.contains("Hidden"))
        assertFalse(ran.text.contains("file:"))
        assertFalse(ran.text.contains("chart.png"))
        assertFalse(ran.text.contains("<div"))
        assertFalse(ran.text.contains("<img"))
    }

    @Test
    fun webRequestKeepsRawHtmlAndNamesOpenPage() {
        val html = "<div><script>secret()</script><p>Visible</p></div>"
        val hop = ScriptHop { WebHopResult(status = 200, contentType = "text/html", body = html) }
        val ran = WebTools.request("https://example.com/raw", hop, cancelled = { false })
        assertFalse(ran.error)
        assertTrue(ran.text.contains(WebTools.HTML_HINT))
        assertTrue(ran.text.contains("<script>secret()</script>"))
        assertTrue(ran.text.contains("<p>Visible</p>"))
        assertFalse(ran.text.contains("# "))
    }

    @Test
    fun searchCapsALongSnippet() {
        val snippet = "word ".repeat(200)
        val html = """
            <a class="result__a" href="https://example.com/long">Long</a>
            <a class="result__snippet">$snippet</a>
        """.trimIndent()
        val hits = WebTools.parseResults(html)
        assertEquals(1, hits.size)
        assertTrue(hits[0].snippet.endsWith("…"))
        assertTrue(hits[0].snippet.length <= WebTools.SNIPPET_CAP + 1)
    }

    @Test
    fun aSmallerContextReturnsAShorterPageAndFewerSnippets() {
        val short = ResultCaps.forWindow(8_192)
        val limits = DocumentText.limitsFor(8_192)
        val pageHop = ScriptHop {
            WebHopResult(status = 200, contentType = "text/plain", body = "w".repeat(WebTools.PAGE_CAP + 20))
        }
        val page = WebTools.openPage(
            "https://example.com/long",
            pageHop,
            cancelled = { false },
            contextTokens = 8_192,
        )
        assertFalse(page.error)
        assertTrue(limits.sectionChars < WebTools.PAGE_CAP)
        assertEquals(short.pageChars, limits.sectionChars)
        assertTrue(page.text.contains("w".repeat(limits.sectionChars)))
        assertFalse(page.text.contains("w".repeat(limits.sectionChars + 1)))
        assertFalse(page.text.contains("w".repeat(WebTools.PAGE_CAP)))
        assertFalse(page.text.contains("[truncated]"))

        val html = (1..12).joinToString("\n") { n ->
            """<a class="result__a" href="https://example.com/$n">Title $n</a>
               <a class="result__snippet">Snippet $n</a>"""
        }
        assertEquals(WebTools.MAX_RESULTS, WebTools.parseResults(html).size)
        assertEquals(short.webSnippets, WebTools.parseResults(html, short.webSnippets).size)
        assertEquals(WebTools.MAX_RESULTS, ResultCaps.forWindow(32_768).webSnippets)

        val requestHop = ScriptHop {
            WebHopResult(status = 200, contentType = "text/plain", body = "q".repeat(30_000))
        }
        val request = WebTools.request("https://example.com/q", requestHop, cancelled = { false }, short)
        val body = request.text.substringBefore("\n[truncated]")
        assertTrue(body.length < WebTools.RESULT_CAP)
        assertTrue(body.length <= short.textChars)
    }

    @Test
    fun openPageRefusesAPictureAndCutsALongPage() {
        val root = Files.createTempDirectory("spoke-long-page").toFile()
        val pages = PageCache(root)
        val picture = ScriptHop { WebHopResult(status = 200, contentType = "image/png", body = "not text") }
        val refused = WebTools.openPage(
            "https://example.com/a.png",
            picture,
            cancelled = { false },
            pages = pages,
            chatId = "chat-1",
        )
        assertTrue(refused.error)
        assertEquals("This page is not readable text.", refused.text)
        assertTrue(File(root, "page_cache/pages").listFiles().isNullOrEmpty())

        val long = "word ".repeat(4000)
        val hop = ScriptHop { WebHopResult(status = 200, contentType = "text/plain", body = long, truncated = true) }
        val ran = WebTools.openPage(
            "https://example.com/long",
            hop,
            cancelled = { false },
            pages = pages,
            chatId = "chat-1",
        )
        assertFalse(ran.error)
        assertFalse(ran.text.contains("[truncated]"))
        assertFalse(ran.text.contains("This page is complete."))
        assertTrue(ran.text.contains("word word"))
        val kept = long.trim()
        assertFalse(ran.text.contains(kept))
        val stored = File(root, "page_cache/pages").listFiles()!!.single().readText()
        assertTrue(stored.contains(kept))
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
        val root = Files.createTempDirectory("spoke-chat-redirect").toFile()
        val pages = PageCache(root)
        val hop = ScriptHop {
            WebHopResult(status = 302, location = "https://api.openai.com/v1/chat/completions")
        }
        val ran = WebTools.openPage(
            "https://example.com/go",
            hop,
            cancelled = { false },
            pages = pages,
            chatId = "chat-1",
        )
        assertTrue(ran.error)
        assertEquals(WebAddress.CHAT_REFUSAL, ran.text)
        assertEquals(1, hop.calls.size)
        assertTrue(File(root, "page_cache/pages").listFiles().isNullOrEmpty())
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

    @Test
    fun openPageReusesACopyFetchedEarlierToday() {
        val root = Files.createTempDirectory("spoke-reuse").toFile()
        val pages = PageCache(root)
        val morning = at(2026, 11, 18, 9)
        val afternoon = morning.plusHours(5)
        var body = "Morning tide"
        val hop = ScriptHop { WebHopResult(status = 200, contentType = "text/plain", body = body) }
        val first = WebTools.openPage("https://example.com/tide", hop, { false }, pages, "chat-1", morning)
        assertFalse(first.error)
        assertTrue(first.text.contains("This page is complete."))
        assertTrue(first.text.contains("Morning tide"))
        assertEquals(1, hop.calls.size)

        body = "Afternoon tide"
        val second = WebTools.openPage(
            """{"url":"https://example.com/tide","refresh":false}""",
            hop,
            { false },
            pages,
            "chat-1",
            afternoon,
        )
        assertTrue(second.text.contains("Morning tide"))
        assertFalse(second.text.contains("Afternoon tide"))
        assertEquals(1, hop.calls.size)

        val tomorrow = morning.plusDays(1)
        pages.store(
            "chat-1",
            "https://example.com/later",
            "https://example.com/later",
            "Later",
            "Future body",
            tomorrow.toInstant().toEpochMilli(),
            false,
        )
        val future = WebTools.openPage("https://example.com/later", hop, { false }, pages, "chat-1", morning)
        assertTrue(future.text.contains("Future body"))
        assertEquals(1, hop.calls.size)
    }

    @Test
    fun openPageDownloadsAgainForRefreshAPreviousDayAndANewChat() {
        val root = Files.createTempDirectory("spoke-fresh").toFile()
        val pages = PageCache(root)
        val yesterday = at(2026, 11, 17, 23)
        val today = at(2026, 11, 18, 1)
        var body = "Yesterday"
        val hop = ScriptHop { WebHopResult(status = 200, contentType = "text/plain", body = body) }
        WebTools.openPage("https://example.com/day", hop, { false }, pages, "chat-1", yesterday)
        val held = WebTools.searchPage(
            """{"url":"https://example.com/day","query":"yesterday"}""",
            pages,
            "chat-1",
            today,
            0,
        )
        assertFalse(held.error)
        assertTrue(held.text.contains("Fetched: 2026-11-17 23:00:00"))
        assertTrue(held.text.contains("Yesterday"))
        assertEquals(1, hop.calls.size)

        body = "Today"
        val again = WebTools.openPage("https://example.com/day", hop, { false }, pages, "chat-1", today)
        assertTrue(again.text.contains("Today"))
        assertEquals(2, hop.calls.size)

        body = "Refreshed"
        val refreshed = WebTools.openPage(
            """{"url":"https://example.com/day","refresh":true}""",
            hop,
            { false },
            pages,
            "chat-1",
            today,
        )
        assertTrue(refreshed.text.contains("Refreshed"))
        assertFalse(refreshed.text.contains("Today"))
        assertEquals(3, hop.calls.size)

        body = "Other chat"
        val other = WebTools.openPage("https://example.com/day", hop, { false }, pages, "chat-2", today)
        assertTrue(other.text.contains("Other chat"))
        assertEquals(4, hop.calls.size)
    }

    @Test
    fun openPageDropsTheFragmentAndStoresTheFinalUrl() {
        val root = Files.createTempDirectory("spoke-final").toFile()
        val pages = PageCache(root)
        val now = at(2026, 11, 18, 9)
        var step = 0
        val hop = ScriptHop {
            step++
            if (step == 1) {
                WebHopResult(status = 302, location = "https://example.com/final#section")
            } else {
                WebHopResult(status = 200, contentType = "text/plain", body = "Landed text")
            }
        }
        val ran = WebTools.openPage(
            "https://Example.com/start#top",
            hop,
            { false },
            pages,
            "chat-1",
            now,
        )
        assertFalse(ran.error)
        assertTrue(ran.text.contains("Landed text"))
        assertEquals("https://example.com/start", hop.calls[0].url)
        assertEquals(2, hop.calls.size)
        val again = WebTools.openPage("https://example.com/start#other", hop, { false }, pages, "chat-1", now)
        assertTrue(again.text.contains("Landed text"))
        assertEquals(2, hop.calls.size)
        val byStart = WebTools.searchPage(
            """{"url":"https://example.com/start","query":"landed"}""",
            pages,
            "chat-1",
            now,
            0,
        )
        val byFinal = WebTools.searchPage(
            """{"url":"https://example.com/final#ignored","query":"landed"}""",
            pages,
            "chat-1",
            now,
            0,
        )
        assertFalse(byStart.error)
        assertFalse(byFinal.error)
        assertTrue(byFinal.text.contains("Landed text"))
        assertEquals(2, hop.calls.size)
    }

    @Test
    fun searchPageAndReadPageStayOnTheStoredCopy() {
        val root = Files.createTempDirectory("spoke-read").toFile()
        val pages = PageCache(root)
        val now = at(2026, 11, 18, 9)
        val text = (1..100).joinToString("\n") { "line $it" }
        val hop = ScriptHop { WebHopResult(status = 200, contentType = "text/plain", body = text) }
        WebTools.openPage("https://example.com/lines", hop, { false }, pages, "chat-1", now)
        val section = WebTools.readPage(
            """{"url":"https://example.com/lines"}""",
            pages,
            "chat-1",
            now,
            0,
        )
        assertTrue(section.text.contains("[https://example.com/lines \u2014 lines 1\u201340 of 100]"))
        val wide = WebTools.readPage(
            """{"url":"https://example.com/lines","max_lines":500}""",
            pages,
            "chat-1",
            now,
            0,
        )
        assertTrue(wide.text.contains("[https://example.com/lines \u2014 lines 1\u201380 of 100]"))
        val short = WebTools.readPage(
            """{"url":"https://example.com/lines"}""",
            pages,
            "chat-1",
            now,
            8_192,
        )
        assertTrue(short.text.contains("[https://example.com/lines \u2014 lines 1\u201320 of 100]"))
        val past = WebTools.readPage(
            """{"url":"https://example.com/lines","offset_line":101}""",
            pages,
            "chat-1",
            now,
            0,
        )
        assertFalse(past.error)
        assertEquals("That page ends before line 101.", past.text)
        val bad = WebTools.readPage(
            """{"url":"https://example.com/lines","offset_line":0}""",
            pages,
            "chat-1",
            now,
            0,
        )
        assertTrue(bad.error)
        assertEquals("offset_line starts at 1.", bad.text)
        assertEquals(1, hop.calls.size)

        val tides = (1..10).joinToString("\n") { "tide $it" }
        val tideHop = ScriptHop { WebHopResult(status = 200, contentType = "text/plain", body = tides) }
        WebTools.openPage("https://example.com/tides", tideHop, { false }, pages, "chat-1", now)
        val hits = WebTools.searchPage(
            """{"url":"https://example.com/tides","query":"TIDE"}""",
            pages,
            "chat-1",
            now,
            0,
        )
        assertFalse(hits.error)
        assertEquals(8, hits.text.lineSequence().count { it.startsWith("tide").not() && it.contains(": tide") })
        assertTrue(hits.text.contains("More lines match."))
        val fewer = WebTools.searchPage(
            """{"url":"https://example.com/tides","query":"tide"}""",
            pages,
            "chat-1",
            now,
            8_192,
        )
        assertEquals(4, fewer.text.lineSequence().count { it.contains(": tide") })
        assertTrue(fewer.text.contains("More lines match."))
        val miss = WebTools.searchPage(
            """{"url":"https://example.com/tides","query":"absent"}""",
            pages,
            "chat-1",
            now,
            0,
        )
        assertFalse(miss.error)
        assertTrue(miss.text.contains("No line contains \"absent\"."))
        assertEquals(1, tideHop.calls.size)
    }

    @Test
    fun aPageThisChatHasNotOpenedIsRefused() {
        val root = Files.createTempDirectory("spoke-closed").toFile()
        val pages = PageCache(root)
        val now = at(2026, 11, 18, 9)
        val hop = ScriptHop { WebHopResult(status = 200, contentType = "text/plain", body = "Stored") }
        WebTools.openPage("https://example.com/kept", hop, { false }, pages, "chat-1", now)
        val search = WebTools.searchPage(
            """{"url":"https://example.com/other","query":"stored"}""",
            pages,
            "chat-1",
            now,
            0,
        )
        val read = WebTools.readPage("""{"url":"https://example.com/other"}""", pages, "chat-1", now, 0)
        assertTrue(search.error)
        assertEquals("This chat has not opened that page.", search.text)
        assertEquals("This chat has not opened that page.", read.text)
        assertEquals(1, hop.calls.size)
        File(root, "page_cache/pages").listFiles()!!.forEach { it.delete() }
        val missing = WebTools.searchPage(
            """{"url":"https://example.com/kept","query":"stored"}""",
            pages,
            "chat-1",
            now,
            0,
        )
        assertTrue(missing.error)
        assertEquals("That page is not stored.", missing.text)
        assertEquals(1, hop.calls.size)

        val emptyHop = ScriptHop {
            WebHopResult(status = 200, contentType = "text/html", body = "<html><head><style>a{}</style></head></html>")
        }
        val empty = WebTools.openPage("https://example.com/empty", emptyHop, { false }, pages, "chat-1", now)
        assertFalse(empty.error)
        assertEquals("The page had no readable text.", empty.text)
        assertTrue(File(root, "page_cache/pages").listFiles().isNullOrEmpty())
    }

    @Test
    fun theRunnerSearchesAndReadsWithoutAnotherHop() {
        val root = Files.createTempDirectory("spoke-runner-page").toFile()
        val pages = PageCache(root)
        val now = at(2026, 11, 18, 9)
        val hop = ScriptHop { WebHopResult(status = 200, contentType = "text/plain", body = "Cached line") }
        val context = ToolTurnContext(now = now, web = hop, pages = pages, chatId = "chat-1")
        val opened = SpokeToolRunner.run("open_page", """{"url":"https://example.com/r"}""", context)
        assertFalse(opened.error)
        val again = SpokeToolRunner.run("open_page", """{"url":"https://example.com/r"}""", context)
        assertTrue(again.text.contains("Cached line"))
        assertEquals(1, hop.calls.size)
        val found = SpokeToolRunner.run(
            "search_page",
            """{"url":"https://example.com/r","query":"cached"}""",
            context,
        )
        assertFalse(found.error)
        assertTrue(found.text.contains("1: Cached line"))
        val read = SpokeToolRunner.run("read_page", """{"url":"https://example.com/r"}""", context)
        assertTrue(read.text.contains("[https://example.com/r \u2014 lines 1\u20131 of 1]"))
        assertTrue(read.text.contains("Cached line"))
        assertEquals(1, hop.calls.size)
        assertEquals(
            "https://example.com/r",
            ToolRoundText.summary("search_page", """{"url":"https://example.com/r","query":"q"}"""),
        )
        assertEquals(
            "https://example.com/r",
            ToolRoundText.summary("read_page", """{"url":"https://example.com/r"}"""),
        )
    }

    @Test
    fun anUnreadPageIsDroppedAfterSevenDaysAndARecentReadStays() {
        val root = Files.createTempDirectory("spoke-prune-age").toFile()
        val cache = PageCache(root)
        val fetched = at(2026, 11, 1, 12)
        val oldUrl = "https://example.com/old"
        val idleUrl = "https://example.com/idle"
        cache.store("chat-1", oldUrl, oldUrl, "Old", "kept", fetched.toInstant().toEpochMilli(), false)
        cache.store("chat-1", idleUrl, idleUrl, "Idle", "gone", fetched.toInstant().toEpochMilli(), false)
        val readAt = fetched.plusDays(6)
        assertTrue(cache.find("chat-1", oldUrl, readAt) is PageCache.Lookup.Ready)
        val later = fetched.plusDays(8)
        val stayed = cache.find("chat-1", oldUrl, later)
        assertTrue(stayed is PageCache.Lookup.Ready)
        assertEquals(fetched.toInstant().toEpochMilli(), (stayed as PageCache.Lookup.Ready).page.fetchedAt)
        assertTrue(cache.find("chat-1", idleUrl, later) is PageCache.Lookup.Missing)
    }

    @Test
    fun theCacheDropsTheLeastRecentlyReadFile() {
        val root = Files.createTempDirectory("spoke-prune-bytes").toFile()
        val cache = PageCache(root, maxBytes = 150)
        val start = at(2026, 11, 1, 12)
        val body = "x".repeat(400)
        listOf("a", "b", "c").forEachIndexed { index, name ->
            val url = "https://example.com/$name"
            cache.store(
                "chat-1",
                url,
                url,
                name,
                body,
                start.plusMinutes(index.toLong()).toInstant().toEpochMilli(),
                false,
            )
        }
        val left = File(root, "page_cache/pages").listFiles()!!.toList()
        assertEquals(1, left.size)
        assertTrue(left.single().readText().contains("https://example.com/c"))
        assertTrue(left.single().length() > 150)
    }

    @Test
    fun webRequestIsNotCached() {
        val root = Files.createTempDirectory("spoke-request").toFile()
        val pages = PageCache(root)
        val now = at(2026, 11, 18, 9)
        val hop = ScriptHop { WebHopResult(status = 200, contentType = "text/plain", body = "page body") }
        WebTools.openPage("https://example.com/page", hop, { false }, pages, "chat-1", now)
        val requestHop = ScriptHop {
            WebHopResult(status = 200, contentType = "text/plain", body = "request-body-marker")
        }
        val ran = WebTools.request("https://example.com/api", requestHop, { false })
        assertTrue(ran.text.contains("request-body-marker"))
        val files = File(root, "page_cache/pages").listFiles()!!
        assertEquals(1, files.size)
        assertFalse(files.single().readText().contains("request-body-marker"))
    }

    private fun at(year: Int, month: Int, day: Int, hour: Int): ZonedDateTime =
        ZonedDateTime.of(year, month, day, hour, 0, 0, 0, ZoneId.of("America/New_York"))

    private class ScriptHop(private val next: () -> WebHopResult) : WebHop {
        val calls = ArrayList<WebCall>()
        override fun hop(call: WebCall): WebHopResult {
            calls.add(call)
            return next()
        }
    }
}
