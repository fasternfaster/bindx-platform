package org.bindx.chat.tools

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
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
        assertFalse(hop.calls.single().filterPage)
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
        assertTrue(hop.calls.single().filterPage)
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
        assertTrue(ran.text.contains("High at noon."))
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
        val hop = ScriptHop { WebHopResult(status = 200, contentType = "text/html", body = html) }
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
        assertFalse(hop.calls.single().filterPage)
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
        assertTrue(ran.text.contains("This download was cut."))
        assertTrue(ran.text.contains("word word"))
        val kept = long.trim()
        assertFalse(ran.text.contains(kept))
        val stored = File(root, "page_cache/pages").listFiles()!!.single().readText()
        assertTrue(stored.contains(kept))
    }

    @Test
    fun openPageShowsTheContentLengthWhenTheServerSendsIt() {
        val root = Files.createTempDirectory("spoke-sized-page").toFile()
        val pages = PageCache(root)
        val hop = ScriptHop {
            WebHopResult(status = 200, contentType = "text/plain", body = "hello page", contentBytes = 9000)
        }
        val ran = WebTools.openPage(
            "https://example.com/sized",
            hop,
            cancelled = { false },
            pages = pages,
            chatId = "chat-1",
        )
        assertFalse(ran.error)
        assertTrue(ran.text.contains("Size: 9000 bytes"))
        assertTrue(ran.text.contains("Lines: 1"))
        val again = WebTools.readPage(
            """{"url":"https://example.com/sized"}""",
            pages,
            "chat-1",
            java.time.ZonedDateTime.now(),
            0,
        )
        assertTrue(again.text.contains("9000 bytes"))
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
        assertEquals("offset starts at 1.", bad.text)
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
        assertTrue(hits.text.contains("2 more lines match."))
        val fewer = WebTools.searchPage(
            """{"url":"https://example.com/tides","query":"tide"}""",
            pages,
            "chat-1",
            now,
            8_192,
        )
        assertEquals(4, fewer.text.lineSequence().count { it.contains(": tide") })
        assertTrue(fewer.text.contains("6 more lines match."))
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

    @Test
    fun openPageListsFrontPageHeadlinesAndKeepsAnArticle() {
        val links = (1..12).joinToString("") { n ->
            """<a href="/story-$n">Headline number $n from the front page</a>"""
        }
        val front = """
            <html><head><title>Front</title></head><body>
            <nav><a href="/live">Live TV</a></nav>
            <main>$links</main>
            </body></html>
        """.trimIndent()
        val listed = WebTools.openPage(
            "https://example.com/",
            ScriptHop { WebHopResult(status = 200, contentType = "text/html", body = front) },
            cancelled = { false },
        )
        assertFalse(listed.error)
        assertTrue(listed.text.contains("Headline number 1 from the front page (https://example.com/story-1)"))
        assertTrue(listed.text.contains("Headings:\n3:"))
        assertFalse(listed.text.contains("Live TV"))
        assertFalse(listed.text.contains("# "))

        val prose = "The tide was high at noon and the boats stayed in the harbor until the evening watch ended. "
        val article = """
            <html><head><title>Harbor</title></head><body><article>
            <h1>Harbor tides</h1>
            <p>$prose</p><p>$prose</p><p>$prose</p>
            ${(1..12).joinToString("") { n -> """<a href="/r$n">Related story number $n today</a>""" }}
            </article></body></html>
        """.trimIndent()
        val root = Files.createTempDirectory("article-guard").toFile()
        val pages = PageCache(root)
        val now = ZonedDateTime.now()
        val kept = WebTools.openPage(
            "https://example.com/2026/11/18/harbor-tides",
            ScriptHop { WebHopResult(status = 200, contentType = "text/html", body = article) },
            cancelled = { false },
            pages = pages,
            chatId = "chat-1",
            now = now,
        )
        assertTrue(kept.text.contains("# Harbor tides"))
        assertTrue(kept.text.contains("The tide was high at noon"))
        assertTrue(kept.text.contains("Related story number 1 today ("))
        val read = WebTools.readPage(
            """{"url":"https://example.com/2026/11/18/harbor-tides","offset_line":3}""",
            pages,
            "chat-1",
            now,
            0,
        )
        assertTrue(read.text.contains("The tide was high at noon"))

        val section = """
            <html><head><title>World</title></head><body><main>
            <p>$prose</p><p>$prose</p><p>$prose</p>
            ${(1..8).joinToString("") { n -> """<a href="/w$n">World story number $n today</a>""" }}
            </main></body></html>
        """.trimIndent()
        val stories = WebTools.openPage(
            "https://example.com/world",
            ScriptHop { WebHopResult(status = 200, contentType = "text/html", body = section) },
            cancelled = { false },
        )
        assertTrue(stories.text.contains("World story number 1 today (https://example.com/w1)"))
        assertTrue(stories.text.contains("The tide was high at noon"))
    }

    @Test
    fun aFrontPageKeepsTheStoryIdAndDropsTrackingParameters() {
        val links = (1..7).joinToString("") { n ->
            """<a href="/other-$n">Another front page story $n</a>"""
        }
        val html = """
            <html><head><title>Front</title></head><body><main>
            <a href="/story?id=42&amp;utm_source=x">Short title here</a>
            <a href="https://www.example.com/story?id=42&amp;utm_medium=y">The longer headline about the same story</a>
            <a href="https://other.example/ad">An external advertisement link</a>
            <a href="file:///tmp/secret">Hidden file on disk</a>
            $links
            </main></body></html>
        """.trimIndent()
        val text = PageText.extract(html, "https://example.com/")
        assertTrue(text.contains("The longer headline about the same story (https://www.example.com/story?id=42)"))
        assertFalse(text.contains("Short title here"))
        assertFalse(text.contains("utm_"))
        assertFalse(text.contains("other.example"))
        assertFalse(text.contains("file:"))
        assertEquals(1, text.lines().count { it.contains("id=42") })
    }

    @Test
    fun thePageReaderSkipsStyleAndScriptWithoutChangingTheRawCap() {
        val html = "<style>" + "x".repeat(50_000) + "</style><script>SECRET</script>" +
            "<h2>Markets fall after the long vote</h2>"
        val filtered = PageBytes.read(
            ChunkStream(html.toByteArray(Charsets.UTF_8), 3),
            cancelled = { false },
            charset = Charsets.UTF_8,
        )
        assertFalse(filtered.truncated)
        assertTrue(filtered.html.contains("Markets fall after the long vote"))
        assertFalse(filtered.html.contains("SECRET"))
        assertFalse(filtered.html.contains("xxx"))
        assertTrue(filtered.strippedScriptBytes >= 6)

        val scripting = PageBytes.read(
            ByteArrayInputStream("<scripting>keep this phrase intact</scripting>".toByteArray()),
            cancelled = { false },
            charset = Charsets.UTF_8,
        )
        assertTrue(scripting.html.contains("keep this phrase intact"))

        val wire = PageBytes.read(
            ByteArrayInputStream(("<script>" + "S".repeat(200) + "</script><p>Kept after the script block</p>").toByteArray()),
            cancelled = { false },
            charset = Charsets.UTF_8,
            maxWireBytes = 80,
        )
        assertTrue(wire.truncated)
        assertFalse(wire.html.contains("Kept after"))

        val content = PageBytes.read(
            ByteArrayInputStream(("<p>" + "a".repeat(300) + "</p>").toByteArray()),
            cancelled = { false },
            charset = Charsets.UTF_8,
            maxContentBytes = 32,
        )
        assertTrue(content.truncated)
        assertTrue(content.html.length <= 32)
        assertTrue(content.html.startsWith("<p>"))
    }

    @Test
    fun openPageKeepsHeadlinesAfterStrippingALargeScriptStyleAndSvg() {
        val html = "<html><head><title>CNN</title><style>" + "x".repeat(80_000) + "</style><script>" +
            "y".repeat(80_000) + "</script></head><body><nav>Menu</nav><svg>" + "z".repeat(20_000) +
            "</svg><main>" +
            (1..12).joinToString("") { n ->
                """<a href="/2026/11/18/story-$n">Headline number $n from the wire</a>"""
            } +
            "</main></body></html>"
        val filtered = PageBytes.read(
            ByteArrayInputStream(html.toByteArray(Charsets.UTF_8)),
            cancelled = { false },
            charset = Charsets.UTF_8,
        )
        assertFalse(filtered.truncated)
        assertTrue(filtered.strippedScriptBytes >= 80_000)
        assertFalse(filtered.html.contains("yyyy"))
        assertFalse(filtered.html.contains("xxxx"))
        val ran = WebTools.openPage(
            "https://www.cnn.com/",
            ScriptHop {
                WebHopResult(
                    status = 200,
                    contentType = "text/html",
                    body = filtered.html,
                    strippedScriptBytes = filtered.strippedScriptBytes,
                )
            },
            cancelled = { false },
        )
        assertFalse(ran.error)
        assertTrue(ran.text.contains("Headline number 1 from the wire (https://www.cnn.com/2026/11/18/story-1)"))
        assertFalse(ran.text.contains("yyyy"))
        assertFalse(ran.text.contains("Menu"))
        assertTrue(ran.text.contains("This page is complete."))
    }

    @Test
    fun aShortSlugArticleKeepsParagraphsHeadingsCodeAndATable() {
        val prose = "The tide was high at noon and the boats stayed in the harbor until the evening watch ended. "
        val html = """
            <html><head><title>Harbor</title></head><body>
            <header><a href="/home">Home port today</a></header>
            <article>
              <h1>Harbor tides</h1>
              <p>$prose</p>
              <p>See <a href="/chart">the chart</a> and run <code>tide --now</code>.</p>
              <pre><code># not a heading${"\n"}print("harbor")</code></pre>
              <table><tr><th>Watch</th><th>Height</th></tr><tr><td>Noon</td><td>3 m</td></tr></table>
              <h2>Evening</h2>
              <p>$prose</p>
            </article>
            </body></html>
        """.trimIndent()
        val ran = WebTools.openPage(
            "https://example.com/harbor",
            ScriptHop { WebHopResult(status = 200, contentType = "text/html", body = html) },
            cancelled = { false },
        )
        assertFalse(ran.error)
        assertTrue(ran.text.contains("# Harbor tides"))
        assertTrue(ran.text.contains("## Evening"))
        assertTrue(ran.text.contains(prose.trim()))
        assertTrue(ran.text.contains("the chart (https://example.com/chart)"))
        assertTrue(ran.text.contains("`tide --now`"))
        assertTrue(ran.text.contains("```"))
        assertTrue(ran.text.contains("print(\"harbor\")"))
        assertTrue(ran.text.contains("| Watch | Height |"))
        assertTrue(ran.text.contains("| Noon | 3 m |"))
        assertFalse(ran.text.contains("Home port today"))
        assertFalse(ran.text.contains("Headings:\nnone"))
        val index = ran.text.substringAfter("Headings:\n").substringBefore("\n\n")
        assertFalse(index.contains("not a heading"))
    }

    @Test
    fun aFragmentStartsThePreviewAtThatHeadingAndAMissSaysSo() {
        val html = """
            <html><head><title>Updates</title></head><body>
            <h2 id="early">Early</h2>
            <p>EARLY_MARKER paragraph that should not lead the preview.</p>
            <h2 id="starship-v3">Starship V3</h2>
            <p>BOOSTER_MARKER stays in this section.</p>
            </body></html>
        """.trimIndent()
        val root = Files.createTempDirectory("spoke-fragment").toFile()
        val pages = PageCache(root)
        val now = at(2026, 11, 18, 9)
        val hop = ScriptHop { WebHopResult(status = 200, contentType = "text/html", body = html) }
        val ran = WebTools.openPage(
            "https://example.com/updates#starship-v3",
            hop,
            cancelled = { false },
            pages = pages,
            chatId = "chat-1",
            now = now,
        )
        assertFalse(ran.error)
        assertTrue(ran.text.contains("Opened at #starship-v3."))
        assertTrue(ran.text.contains("BOOSTER_MARKER"))
        assertFalse(ran.text.contains("EARLY_MARKER"))
        assertTrue(ran.text.contains("# Early"))
        val miss = WebTools.openPage(
            "https://example.com/updates#missing-part",
            hop,
            cancelled = { false },
            pages = pages,
            chatId = "chat-1",
            now = now,
        )
        assertTrue(miss.text.contains("No section matches #missing-part."))
        assertTrue(miss.text.contains("EARLY_MARKER"))
        assertEquals(1, hop.calls.size)
    }

    @Test
    fun aJavaScriptShellReturnsRequiresJsAndIsNotStored() {
        val html = """
            <html><head>
              <title>SpaceX Updates</title>
              <meta name="description" content="Launches and milestones">
              <link rel="alternate" type="application/rss+xml" href="/updates.rss">
            </head><body>
              <app-root></app-root>
              <noscript>You need to enable JavaScript to run this app.</noscript>
            </body></html>
        """.trimIndent()
        val root = Files.createTempDirectory("spoke-shell").toFile()
        val pages = PageCache(root)
        val ran = WebTools.openPage(
            "https://www.spacex.com/updates",
            ScriptHop { WebHopResult(status = 200, contentType = "text/html", body = html) },
            cancelled = { false },
            pages = pages,
            chatId = "chat-1",
        )
        assertFalse(ran.error)
        assertTrue(ran.text.contains("status: requires_js"))
        assertTrue(ran.text.contains("Title: SpaceX Updates"))
        assertTrue(ran.text.contains("Description: Launches and milestones"))
        assertTrue(ran.text.contains("Feed: https://www.spacex.com/updates.rss"))
        assertTrue(ran.text.contains("site:spacex.com/updates"))
        assertTrue(ran.text.contains("Do not open this address again."))
        assertTrue(File(root, "page_cache/pages").listFiles().isNullOrEmpty())

        val heavy = WebTools.openPage(
            "https://example.com/app",
            ScriptHop {
                WebHopResult(
                    status = 200,
                    contentType = "text/html",
                    body = "<html><head><title>App</title></head><body><div>Loading</div></body></html>",
                    strippedScriptBytes = 5_000,
                )
            },
            cancelled = { false },
        )
        assertTrue(heavy.text.contains("status: requires_js"))
        assertTrue(heavy.text.contains("Title: App"))
    }

    @Test
    fun aRefusalOrAPaywallReturnsAStatusAndPlainTextStaysRaw() {
        val root = Files.createTempDirectory("spoke-status").toFile()
        val pages = PageCache(root)
        val denied = WebTools.openPage(
            "https://example.com/secret",
            ScriptHop {
                WebHopResult(status = 403, contentType = "text/html", body = "<html><head><title>Denied</title></head></html>")
            },
            cancelled = { false },
            pages = pages,
            chatId = "chat-1",
        )
        assertFalse(denied.error)
        assertTrue(denied.text.contains("status: blocked"))
        assertTrue(denied.text.contains("HTTP 403"))
        assertTrue(denied.text.contains("Title: Denied"))

        val captcha = """
            <html><head><title>Check</title></head><body><div class="g-recaptcha"></div><p>Verify you are human</p></body></html>
        """.trimIndent()
        val bot = WebTools.openPage(
            "https://example.com/check",
            ScriptHop { WebHopResult(status = 200, contentType = "text/html", body = captcha) },
            cancelled = { false },
        )
        assertTrue(bot.text.contains("status: blocked"))
        assertTrue(bot.text.contains("bot check"))

        val prose = "The tide was high at noon and the boats stayed in the harbor until the evening watch ended. "
        val article = """
            <html><head><title>Harbor</title></head><body>
            <article><h1>Harbor tides</h1><p>${prose.repeat(6)}</p><p>${prose.repeat(6)}</p><div class="g-recaptcha"></div></article>
            </body></html>
        """.trimIndent()
        val kept = WebTools.openPage(
            "https://example.com/harbor-captcha",
            ScriptHop { WebHopResult(status = 200, contentType = "text/html", body = article) },
            cancelled = { false },
        )
        assertFalse(kept.text.contains("status: blocked"))
        assertTrue(kept.text.contains("# Harbor tides"))

        val pay = """
            <html><head><title>Locked</title>
            <meta property="og:description" content="Subscribers only">
            </head><body><div class="paywall">Subscribe to continue reading this story.</div></body></html>
        """.trimIndent()
        val wall = WebTools.openPage(
            "https://example.com/locked",
            ScriptHop { WebHopResult(status = 200, contentType = "text/html", body = pay) },
            cancelled = { false },
        )
        assertTrue(wall.text.contains("status: paywalled"))
        assertTrue(wall.text.contains("Description: Subscribers only"))

        val rawHop = ScriptHop { WebHopResult(status = 200, contentType = "text/plain", body = "<h1>Dock</h1>") }
        val raw = WebTools.openPage("https://example.com/plain", rawHop, cancelled = { false })
        assertTrue(raw.text.contains("<h1>Dock</h1>"))
        assertFalse(raw.text.contains("# Dock"))

        val json = WebTools.openPage(
            "https://example.com/data.json",
            ScriptHop { WebHopResult(status = 200, contentType = "application/json", body = """{"ok":true}""") },
            cancelled = { false },
        )
        assertTrue(json.text.contains("""{"ok":true}"""))
        assertTrue(File(root, "page_cache/pages").listFiles().isNullOrEmpty())
    }

    @Test
    fun openPageDropsTrackingParametersAndKeepsTheLongerAdjacentHeadline() {
        val links = (1..6).joinToString("") { n ->
            """<a href="/other-$n">Another front page story $n</a>"""
        }
        val html = """
            <html><head><title>Front</title></head><body><main>
            <a href="/story?id=42&amp;utm_source=x">Short title here</a>
            <a href="https://www.example.com/story?id=42&amp;utm_medium=y">The longer headline about the same story</a>
            <a href="https://other.example/ad">An external advertisement link</a>
            $links
            </main></body></html>
        """.trimIndent()
        val text = PageText.read(html, "https://example.com/").text
        assertTrue(text.contains("The longer headline about the same story (https://www.example.com/story?id=42)"))
        assertFalse(text.contains("Short title here"))
        assertFalse(text.contains("utm_"))
        assertTrue(text.contains("An external advertisement link (https://other.example/ad)"))
        assertEquals(1, text.lines().count { it.contains("id=42") })
    }

    @Test
    fun openPageFallsBackOn403AndExtractsRenderedHtml() {
        val primary = ScriptHop { WebHopResult(status = 403, contentType = "text/html", body = "<h1>Access Denied</h1>") }
        val fallback = ScriptHop {
            WebHopResult(
                status = 200,
                contentType = "text/html",
                body = "<html><head><title>Tesla</title></head><body><main><p>Model Y and Model 3 electric vehicles.</p></main></body></html>",
            )
        }
        val ran = WebTools.openPage(
            "https://www.tesla.com/",
            primary,
            cancelled = { false },
            fallback = fallback,
        )
        assertFalse(ran.error)
        assertEquals(1, primary.calls.size)
        assertEquals(1, fallback.calls.size)
        assertFalse(fallback.calls.single().filterPage)
        assertTrue(ran.text.contains("Model Y and Model 3 electric vehicles."))
    }

    @Test
    fun openPageFallsBackOnJsShellAndChallenge() {
        val shellHop = ScriptHop {
            WebHopResult(
                status = 200,
                contentType = "text/html",
                body = "<html><body><div id=\"root\"></div><noscript>Enable JavaScript</noscript></body></html>",
            )
        }
        val challengeHop = ScriptHop {
            WebHopResult(
                status = 200,
                contentType = "text/html",
                body = "<html><head><title>Just a moment...</title></head><body><div class=\"cf-turnstile\"></div></body></html>",
            )
        }
        val rendered = ScriptHop {
            WebHopResult(
                status = 200,
                contentType = "text/html",
                body = "<html><head><title>Hydrated</title></head><body><main><p>Rendered by WebView.</p></main></body></html>",
            )
        }
        val fromShell = WebTools.openPage("https://spa.example/", shellHop, cancelled = { false }, fallback = rendered)
        val fromChallenge = WebTools.openPage("https://cf.example/", challengeHop, cancelled = { false }, fallback = rendered)
        assertTrue(fromShell.text.contains("Rendered by WebView."))
        assertTrue(fromChallenge.text.contains("Rendered by WebView."))
        assertEquals(2, rendered.calls.size)
    }

    @Test
    fun openPageSkipsFallbackWhenPrimarySucceedsAndKeepsPrimaryRefusalOnFallbackFailure() {
        val okPrimary = ScriptHop {
            WebHopResult(
                status = 200,
                contentType = "text/html",
                body = "<html><head><title>Static</title></head><body><main><p>${"Readable article text. ".repeat(12)}</p></main></body></html>",
            )
        }
        val unusedFallback = ScriptHop { error("Fallback should not run on normal HTML") }
        val ok = WebTools.openPage("https://static.example/", okPrimary, cancelled = { false }, fallback = unusedFallback)
        assertTrue(ok.text.contains("Readable article text."))
        assertEquals(0, unusedFallback.calls.size)

        val blockedPrimary = ScriptHop {
            WebHopResult(status = 403, contentType = "text/html", body = "<html><head><title>Denied</title></head></html>")
        }
        val failingFallback = ScriptHop { WebHopResult(failure = "The page timed out.") }
        val blocked = WebTools.openPage(
            "https://blocked.example/",
            blockedPrimary,
            cancelled = { false },
            fallback = failingFallback,
        )
        assertFalse(blocked.error)
        assertTrue(blocked.text.contains("status: blocked"))
    }

    @Test
    fun searchSupportsConfiguredCountAndCachedPagination() {
        val html = (1..7).joinToString("\n") { i ->
            """
            <a class="result__a" href="https://example.com/$i">Result $i</a>
            <a class="result__snippet">Snippet $i</a>
            """.trimIndent()
        }
        val hop = ScriptHop { WebHopResult(status = 200, contentType = "text/html", body = html) }
        val cache = WebSearchCache()
        val config = WebSearchConfig(engine = WebSearchEngine.DUCKDUCKGO, maxResults = 3)

        val first = WebTools.search("""{"query":"tides"}""", hop, cancelled = { false }, config = config, cache = cache)
        assertFalse(first.error)
        assertTrue(first.text.contains("Title: Result 1"))
        assertTrue(first.text.contains("Title: Result 3"))
        assertFalse(first.text.contains("Title: Result 4"))
        assertTrue(first.text.contains("Showing results 1-3 of 7."))
        assertTrue(first.text.contains("\"offset\": 3"))
        assertEquals(1, hop.calls.size)

        val second = WebTools.search(
            """{"query":"tides","offset":3,"count":3}""",
            hop,
            cancelled = { false },
            config = config,
            cache = cache,
        )
        assertFalse(second.error)
        assertTrue(second.text.contains("Title: Result 4"))
        assertTrue(second.text.contains("Title: Result 6"))
        assertTrue(second.text.contains("Showing results 4-6 of 7."))
        assertTrue(second.text.contains("\"offset\": 6"))
        assertEquals(1, hop.calls.size)

        val third = WebTools.search(
            """{"query":"tides","offset":6}""",
            hop,
            cancelled = { false },
            config = config,
            cache = cache,
        )
        assertFalse(third.error)
        assertTrue(third.text.contains("Title: Result 7"))
        assertFalse(third.text.contains("For more results"))

        val pastEnd = WebTools.search(
            """{"query":"tides","offset":7}""",
            hop,
            cancelled = { false },
            config = config,
            cache = cache,
        )
        assertFalse(pastEnd.error)
        assertEquals("No more results for this query.", pastEnd.text)
    }

    @Test
    fun searchSupportsWikipediaApiWithPagination() {
        val wikiJson = """
            {
              "query": {
                "search": [
                  {"title": "Kotlin (programming language)", "snippet": "<span class=\"searchmatch\">Kotlin</span> is a cross-platform language."},
                  {"title": "JetBrains", "snippet": "Creator of <span class=\"searchmatch\">Kotlin</span> &amp; IDEs."}
                ]
              }
            }
        """.trimIndent()
        val wikiHop = ScriptHop { WebHopResult(status = 200, contentType = "application/json", body = wikiJson) }
        val wikiConfig = WebSearchConfig(engine = WebSearchEngine.WIKIPEDIA, maxResults = 2)
        val res = WebTools.search("""{"query":"kotlin","offset":2}""", wikiHop, cancelled = { false }, config = wikiConfig)
        assertFalse(res.error)
        assertTrue(res.text.contains("Title: Kotlin (programming language)"))
        assertTrue(res.text.contains("URL: https://en.wikipedia.org/wiki/Kotlin_%28programming_language%29"))
        assertTrue(res.text.contains("Snippet: Kotlin is a cross-platform language."))
        assertTrue(res.text.contains("Snippet: Creator of Kotlin & IDEs."))
        assertTrue(res.text.contains("\"offset\": 4"))

        val call = wikiHop.calls.single()
        assertEquals(
            "https://en.wikipedia.org/w/api.php?action=query&list=search&format=json&utf8=1&srsearch=kotlin&srlimit=2&sroffset=2",
            call.url,
        )
        assertEquals("application/json", call.headers["Accept"])
        assertEquals(WebTools.WIKIPEDIA_USER_AGENT, call.headers["User-Agent"])
    }

    @Test
    fun searchSupportsCustomEngineHeadersAndJsonResults() {
        val jsonBody = """
            {"results":[
              {"title":"SearX One","url":"https://searx.example/1","content":"SearX snippet"},
              {"title":"SearX Two","url":"https://searx.example/2","content":"Second snippet"}
            ]}
        """.trimIndent()
        val hop = ScriptHop { WebHopResult(status = 200, contentType = "application/json", body = jsonBody) }
        val config = WebSearchConfig(
            engine = WebSearchEngine.CUSTOM,
            maxResults = 2,
            customUrl = "https://search.example/search?q={query}&format=json&pageno={page}&count={count}",
            customHeaders = mapOf("Authorization" to "Bearer secret-token", "X-Custom" to "val"),
        )
        val ran = WebTools.search("""{"query":"local llm","offset":2}""", hop, cancelled = { false }, config = config)
        assertFalse(ran.error)
        assertTrue(ran.text.contains("Title: SearX One"))
        assertTrue(ran.text.contains("Snippet: SearX snippet"))
        val call = hop.calls.single()
        assertEquals("https://search.example/search?q=local+llm&format=json&pageno=2&count=2", call.url)
        assertEquals("Bearer secret-token", call.headers["Authorization"])
        assertEquals("val", call.headers["X-Custom"])

        assertFalse(config.toString().contains("secret-token"))

        val missing = WebTools.search(
            """{"query":"test"}""",
            hop,
            cancelled = { false },
            config = WebSearchConfig(engine = WebSearchEngine.CUSTOM, customUrl = ""),
        )
        assertTrue(missing.error)
    }

    @Test
    fun searchRejectsBadOffsetOrCount() {
        val hop = ScriptHop { WebHopResult(status = 200, contentType = "text/html", body = "") }
        val negOffset = WebTools.search("""{"query":"test","offset":-1}""", hop, cancelled = { false })
        assertTrue(negOffset.error)
        val zeroCount = WebTools.search("""{"query":"test","count":0}""", hop, cancelled = { false })
        assertTrue(zeroCount.error)
    }

    @Test
    fun exchangeRetries429WithExponentialBackoffAndHonorsRetryAfter() {
        var attempt = 0
        val sleeps = ArrayList<Long>()
        val hop = ScriptHop {
            attempt++
            if (attempt <= 2) {
                WebHopResult(status = 429, contentType = "text/plain", body = "slow down")
            } else {
                WebHopResult(status = 200, contentType = "text/plain", body = "ok")
            }
        }
        val fetched = WebExchange.execute(
            WebCall(method = "GET", url = "https://example.com/rate"),
            hop,
            sleep = { ms, _ -> sleeps.add(ms) },
        )
        assertEquals(200, fetched.status)
        assertEquals("ok", fetched.body)
        assertEquals(listOf(1_000L, 2_000L), sleeps)

        val retryAfterSleeps = ArrayList<Long>()
        var headerAttempt = 0
        val now = 1_700_000_000_000L
        val dateHeader = ZonedDateTime.ofInstant(
            java.time.Instant.ofEpochMilli(now + 4_000L),
            ZoneId.of("GMT"),
        ).format(java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
        val headerHop = ScriptHop {
            headerAttempt++
            when (headerAttempt) {
                1 -> WebHopResult(status = 429, retryAfter = "3")
                2 -> WebHopResult(status = 429, retryAfter = dateHeader)
                else -> WebHopResult(status = 200, body = "done")
            }
        }
        val withHeader = WebExchange.execute(
            WebCall(method = "GET", url = "https://example.com/rate2"),
            headerHop,
            sleep = { ms, _ -> retryAfterSleeps.add(ms) },
            nowMs = { now },
        )
        assertEquals(200, withHeader.status)
        assertEquals(listOf(3_000L, 4_000L), retryAfterSleeps)

        val tooLongHop = ScriptHop { WebHopResult(status = 429, retryAfter = "60") }
        val tooLongSleeps = ArrayList<Long>()
        val skipped = WebExchange.execute(
            WebCall(method = "GET", url = "https://example.com/long"),
            tooLongHop,
            sleep = { ms, _ -> tooLongSleeps.add(ms) },
        )
        assertEquals(429, skipped.status)
        assertEquals(1, tooLongHop.calls.size)
        assertTrue(tooLongSleeps.isEmpty())

        val always429 = ScriptHop { WebHopResult(status = 429) }
        val exhaustedSleeps = ArrayList<Long>()
        val exhausted = WebExchange.execute(
            WebCall(method = "GET", url = "https://example.com/exhausted"),
            always429,
            sleep = { ms, _ -> exhaustedSleeps.add(ms) },
        )
        assertEquals(429, exhausted.status)
        assertEquals(WebExchange.MAX_RATE_LIMIT_RETRIES + 1, always429.calls.size)
        assertEquals(listOf(1_000L, 2_000L), exhaustedSleeps)
    }

    @Test
    fun exchangeCancelsDuring429Sleep() {
        var cancelled = false
        val hop = ScriptHop { WebHopResult(status = 429, retryAfter = "2") }
        var threw = false
        try {
            WebExchange.execute(
                WebCall(method = "GET", url = "https://example.com/cancel", cancelled = { cancelled }),
                hop,
                sleep = { _, isCancelled ->
                    cancelled = true
                    if (isCancelled()) throw CancellationException()
                },
            )
        } catch (_: CancellationException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun challengeDetectionAndTakeoverResumeWorkForOpenPageAndSearch() {
        val challengeHtml = "<html><head><title>Just a moment...</title></head><body><div class=\"cf-turnstile\"></div></body></html>"
        val challengeHop = ScriptHop { WebHopResult(status = 200, contentType = "text/html", body = challengeHtml) }
        val blockedPage = WebTools.openPage("https://example.com/article", challengeHop, cancelled = { false })
        assertTrue(blockedPage.text.contains("status: blocked"))
        assertEquals("https://example.com/article", blockedPage.challengeUrl)

        val root = Files.createTempDirectory("spoke-takeover").toFile()
        val pages = PageCache(root)
        val solvedHtml = "<html><head><title>Solved</title></head><body><main><h1>Article</h1><p>${"Clean article content. ".repeat(15)}</p></main></body></html>"
        val resumedPage = WebTools.openPageFromHtml(
            requestedUrl = "https://example.com/article",
            finalUrl = "https://example.com/article",
            html = solvedHtml,
            pages = pages,
            chatId = "chat-takeover",
        )
        assertFalse(resumedPage.error)
        assertTrue(resumedPage.text.contains("Clean article content."))

        val ddgBlockedHop = ScriptHop {
            WebHopResult(status = 202, contentType = "text/html", body = "<html><body>Unfortunately, bots use DuckDuckGo too.</body></html>")
        }
        val blockedSearch = WebTools.search("""{"query":"tides"}""", ddgBlockedHop, cancelled = { false })
        assertTrue(blockedSearch.error)
        assertTrue(blockedSearch.challengeUrl.startsWith("https://html.duckduckgo.com/html/?q=tides"))

        val solvedSearchHtml = """
            <a class="result__a" href="https://example.com/tide">Tide Table</a>
            <a class="result__snippet">High tide at noon.</a>
        """.trimIndent()
        val resumedSearch = WebTools.searchFromHtml("""{"query":"tides"}""", solvedSearchHtml)
        assertFalse(resumedSearch.error)
        assertTrue(resumedSearch.text.contains("Title: Tide Table"))
    }

    private class ChunkStream(private val data: ByteArray, private val chunk: Int) : InputStream() {
        private var at = 0
        override fun read(): Int = if (at >= data.size) -1 else data[at++].toInt() and 0xFF
        override fun read(buffer: ByteArray, off: Int, len: Int): Int {
            if (at >= data.size) return -1
            val n = minOf(len, chunk, data.size - at)
            data.copyInto(buffer, off, at, at + n)
            at += n
            return n
        }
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
