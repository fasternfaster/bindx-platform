package org.bindx.chat.tools

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

internal data class WebCall(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
    val cancelled: () -> Boolean = { false },
)

internal data class WebHopResult(
    val status: Int = 0,
    val contentType: String = "",
    val body: String = "",
    val location: String? = null,
    val truncated: Boolean = false,
    val failure: String? = null,
)

internal data class WebFetched(
    val status: Int = 0,
    val contentType: String = "",
    val body: String = "",
    val truncated: Boolean = false,
    val failure: String? = null,
    val url: String = "",
)

/** One hop. Production opens a socket. Tests return a scripted result. */
internal fun interface WebHop {
    fun hop(call: WebCall): WebHopResult
}

/**
 * Addresses a Spoke tool may call. Chat-completion paths are the ones the manager posts,
 * on a public host or a LAN host. Cleartext http is limited to a local address.
 */
internal object WebAddress {
    const val CHAT_REFUSAL =
        "Refused. That address is a chat-completion URL, and chat stays on the BindX Web API path."
    const val CLEARTEXT_REFUSAL = "Cleartext http is only allowed for a local address. Use https."

    fun refusal(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "Say which address to open."
        val uri = runCatching { URI(trimmed) }.getOrNull()
            ?: return "That address is not an http or https URL."
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme != "http" && scheme != "https") return "That address is not an http or https URL."
        val host = uri.host?.trim().orEmpty()
        if (host.isEmpty()) return "That address is not an http or https URL."
        if (isChatCompletion(uri)) return CHAT_REFUSAL
        if (scheme == "http" && !isLocal(host)) return CLEARTEXT_REFUSAL
        return null
    }

    fun isChatCompletion(uri: URI): Boolean {
        val path = (uri.path ?: "").lowercase().trimEnd('/')
        if (path.endsWith("/v1/chat/completions")) return true
        if (path.endsWith("/v1/completions")) return true
        if (path.endsWith("/v1/responses")) return true
        if (path.endsWith("/v1/messages")) return true
        val rawPath = (uri.rawPath ?: "").lowercase()
        return rawPath.contains(":generatecontent") || rawPath.contains(":streamgeneratecontent")
    }

    fun resolve(base: String, location: String): String? {
        return runCatching { URI(base).resolve(location).toString() }.getOrNull()
    }

    /** Loopback, LAN, link-local, Tailscale, localhost, .local, .ts.net, or a single-label name. */
    fun isLocal(host: String): Boolean {
        val h = host.trim().lowercase().removePrefix("[").removeSuffix("]")
        if (h == "localhost" || h.endsWith(".local") || h.endsWith(".ts.net")) return true
        if (!h.contains(".") && !h.contains(":")) return true
        if (h.contains(":")) return isLocalIpv6(h)
        val parts = h.split(".")
        if (parts.size != 4) return false
        val bytes = parts.map { it.toIntOrNull() ?: return false }
        if (bytes.any { it !in 0..255 }) return false
        val b0 = bytes[0]
        val b1 = bytes[1]
        if (b0 == 127 || b0 == 10) return true
        if (b0 == 192 && b1 == 168) return true
        if (b0 == 172 && b1 in 16..31) return true
        if (b0 == 169 && b1 == 254) return true
        return b0 == 100 && b1 in 64..127
    }

    private fun isLocalIpv6(host: String): Boolean {
        if (host == "::1" || host == "0:0:0:0:0:0:0:1") return true
        val first = host.substringBefore(":").ifEmpty { return false }
        val value = first.toIntOrNull(16) ?: return false
        if (value in 0xFC00..0xFDFF) return true
        return value in 0xFE80..0xFEBF
    }
}

internal object WebExchange {
    const val MAX_REDIRECTS = 5

    fun execute(call: WebCall, hop: WebHop): WebFetched {
        var current = call
        var redirects = 0
        while (true) {
            val refusal = WebAddress.refusal(current.url)
            if (refusal != null) return WebFetched(failure = refusal)
            if (current.cancelled()) throw CancellationException()
            val result = try {
                hop.hop(current)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return WebFetched(failure = safeFailure(e))
            }
            if (result.failure != null) return WebFetched(failure = result.failure)
            if (result.status in 300..399) {
                if (redirects >= MAX_REDIRECTS) {
                    return WebFetched(failure = "The site redirected too many times.")
                }
                val location = result.location
                if (location.isNullOrBlank()) {
                    return WebFetched(failure = "The site redirected without an address.")
                }
                val next = WebAddress.resolve(current.url, location)
                    ?: return WebFetched(failure = "The site redirected to an address that could not be read.")
                redirects++
                val keepBody = result.status == 307 || result.status == 308
                current = current.copy(
                    method = if (keepBody) current.method else "GET",
                    url = next,
                    body = if (keepBody) current.body else null,
                )
                continue
            }
            return WebFetched(
                status = result.status,
                contentType = result.contentType,
                body = result.body,
                truncated = result.truncated,
                url = current.url,
            )
        }
    }

    fun safeFailure(error: Exception): String {
        val raw = error.message?.replace(Regex("""\?[^\s]*"""), "")?.trim().orEmpty()
        if (raw.isEmpty()) return "The site could not be reached."
        return raw.take(180)
    }
}

internal data class SearchHit(val title: String, val snippet: String, val url: String)

internal object PageText {
    private val TITLE = Regex("""(?is)<title[^>]*>(.*?)</title>""")
    private val TAG = Regex("""(?s)<[^>]+>""")
    private val NAMED = Regex("""&(?:nbsp|amp|lt|gt|quot|apos|#39);|&#\d+;|&#x[0-9a-fA-F]+;""")
    private val ANCHOR = Regex("""(?is)<a\b([^>]*)>(.*?)</a>""")
    private val HREF = Regex("""(?i)\bhref\s*=\s*["']([^"']+)["']""")
    private val HEADING = Regex("""(?is)<h([1-6])\b[^>]*>(.*?)</h\1>""")
    private val DROP = listOf("script", "style", "noscript", "nav", "header", "footer", "aside", "form", "svg", "iframe")

    /**
     * Main text of one page, as short labeled lines. Chrome (menus, scripts, forms) is dropped.
     * The model sees a title, headings, and paragraphs, not the whole document.
     */
    fun extract(html: String): String {
        val title = TITLE.find(html)?.groupValues?.get(1)?.let { decode(stripTags(it)).trim() }.orEmpty()
        var body = html
        for (tag in DROP) body = dropTag(body, tag)
        body = inner(body, "main") ?: inner(body, "article") ?: body
        body = links(body)
        body = headings(body)
        body = Regex("""(?is)<li\b[^>]*>""").replace(body, "\n- ")
        body = Regex("""(?is)<br\s*/?>""").replace(body, "\n")
        body = Regex("""(?is)</(?:p|div|tr|section|blockquote|li|ul|ol)>""").replace(body, "\n")
        body = decode(stripTags(body))
        body = body.replace('\u00a0', ' ')
        body = body.lines().joinToString("\n") { it.trim() }
        body = body.replace(Regex("""\n{3,}"""), "\n\n").trim()
        val text = if (title.isNotEmpty() && !body.startsWith(title)) "$title\n\n$body" else body
        return text
    }

    private fun headings(html: String): String = HEADING.replace(html) { match ->
        val level = match.groupValues[1].toIntOrNull() ?: 1
        val text = decode(stripTags(match.groupValues[2])).replace(Regex("""\s+"""), " ").trim()
        if (text.isEmpty()) "\n" else "\n" + "#".repeat(level) + " " + text + "\n"
    }

    private fun links(html: String): String = ANCHOR.replace(html) { match ->
        val href = HREF.find(match.groupValues[1])?.groupValues?.get(1).orEmpty()
        val label = decode(stripTags(match.groupValues[2])).replace(Regex("""\s+"""), " ").trim()
        val url = href.replace("&amp;", "&").trim()
        val readable = url.startsWith("http://") || url.startsWith("https://")
        when {
            label.isEmpty() && readable -> url
            readable && label != url -> "$label ($url)"
            else -> label
        }
    }

    fun stripTags(text: String): String = TAG.replace(text, " ")

    fun decode(text: String): String = NAMED.replace(text) { match ->
        when (val token = match.value) {
            "&nbsp;" -> " "
            "&amp;" -> "&"
            "&lt;" -> "<"
            "&gt;" -> ">"
            "&quot;" -> "\""
            "&apos;", "&#39;" -> "'"
            else -> {
                val number = if (token.startsWith("&#x", ignoreCase = true)) {
                    token.drop(3).dropLast(1).toIntOrNull(16)
                } else {
                    token.drop(2).dropLast(1).toIntOrNull()
                }
                number?.toChar()?.toString() ?: token
            }
        }
    }

    /** Drops every element of [tag], including nested copies of the same tag. */
    private fun dropTag(html: String, tag: String): String {
        val open = Regex("(?i)<$tag\\b")
        val sb = StringBuilder()
        var index = 0
        while (index < html.length) {
            val match = open.find(html, index)
            if (match == null) {
                sb.append(html.substring(index))
                break
            }
            sb.append(html.substring(index, match.range.first))
            index = skipElement(html, match.range.first, tag)
        }
        return sb.toString()
    }

    /** Inner HTML of the first [tag], or null when that element is absent. */
    private fun inner(html: String, tag: String): String? {
        val match = Regex("(?i)<$tag\\b").find(html) ?: return null
        val openEnd = tagEnd(html, match.range.first) ?: return null
        val closeAt = skipElement(html, match.range.first, tag)
        if (closeAt <= openEnd) return null
        val close = lastClose(html, openEnd, closeAt, tag) ?: return null
        val text = html.substring(openEnd, close).trim()
        return text.ifEmpty { null }
    }

    private fun lastClose(html: String, from: Int, until: Int, tag: String): Int? {
        val close = Regex("(?i)</$tag\\s*>")
        var at = from
        var found: Int? = null
        while (at < until) {
            val match = close.find(html, at) ?: break
            if (match.range.last + 1 > until) break
            found = match.range.first
            at = match.range.last + 1
        }
        return found
    }

    private fun skipElement(html: String, start: Int, tag: String): Int {
        val openEnd = tagEnd(html, start) ?: return (start + 1).coerceAtMost(html.length)
        val openTag = html.substring(start, openEnd)
        if (openTag.trimEnd().endsWith("/>")) return openEnd
        var depth = 1
        var index = openEnd
        while (index < html.length && depth > 0) {
            val lt = html.indexOf('<', index)
            if (lt < 0) return html.length
            if (html.startsWith("<!--", lt)) {
                val comment = html.indexOf("-->", lt + 4)
                index = if (comment < 0) html.length else comment + 3
                continue
            }
            val name = tagNameAt(html, lt)
            val end = if (name == null) null else tagEnd(html, lt)
            if (name == null || end == null) {
                index = lt + 1
                continue
            }
            val closing = html.getOrNull(lt + 1) == '/'
            val selfClosing = html.substring(lt, end).trimEnd().endsWith("/>")
            if (name.equals(tag, ignoreCase = true) && !selfClosing) {
                depth += if (closing) -1 else 1
            }
            index = end
        }
        return index
    }

    private fun tagNameAt(html: String, lt: Int): String? {
        var index = lt + 1
        if (index < html.length && html[index] == '/') index++
        if (index < html.length && html[index] == '!') return null
        val start = index
        while (index < html.length && (html[index].isLetterOrDigit() || html[index] == '-')) index++
        if (index == start) return null
        return html.substring(start, index)
    }

    private fun tagEnd(html: String, lt: Int): Int? {
        var index = lt + 1
        var quote: Char? = null
        while (index < html.length) {
            val char = html[index]
            when {
                quote != null && char == quote -> quote = null
                quote == null && (char == '"' || char == '\'') -> quote = char
                quote == null && char == '>' -> return index + 1
            }
            index++
        }
        return null
    }
}

internal object WebTools {
    const val SEARCH_URL = "https://html.duckduckgo.com/html/"
    const val USER_AGENT = "BindXSpoke/1.0"
    const val RESULT_CAP = 12_000
    /** First-section character ceiling. Web request keeps [RESULT_CAP]. */
    const val PAGE_CAP = 4_000
    const val SNIPPET_CAP = 280
    const val DOWNLOAD_CAP = 512 * 1024
    const val BODY_CAP = 32_000
    const val MAX_RESULTS = 5
    const val SEARCH_HINT =
        "These are short snippets. To read one page, call open_page with {\"url\": \"<URL>\"}."

    private val FETCHED = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private val HEADING = Regex("""^#{1,6}\s+\S""")
    private val METHODS = setOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD")
    private val HEADER_NAME = Regex("""[A-Za-z0-9-]+""")
    private val DROPPED_HEADERS = setOf("host", "content-length", "connection", "transfer-encoding")
    private val RESULT_A = Regex(
        """(?is)<a\b([^>]*\bclass\s*=\s*["'][^"']*\bresult__a\b[^"']*["'][^>]*)>(.*?)</a>""",
    )
    private val RESULT_SNIPPET = Regex(
        """(?is)<(a|td|span|div)\b[^>]*\bclass\s*=\s*["'][^"']*\bresult__snippet\b[^"']*["'][^>]*>(.*?)</\1>""",
    )
    private val HREF_ATTR = Regex("""(?i)\bhref\s*=\s*["']([^"']*)["']""")

    fun search(
        arguments: String,
        hop: WebHop,
        cancelled: () -> Boolean,
        budget: ResultCaps.Budget = ResultCaps.forWindow(0),
    ): ToolRun {
        val query = queryOf(arguments)
        if (query.isEmpty()) return ToolRun("Say what to look for.", error = true)
        val url = SEARCH_URL + "?q=" + URLEncoder.encode(query, Charsets.UTF_8.name())
        val fetched = WebExchange.execute(
            WebCall(
                method = "GET",
                url = url,
                headers = mapOf("Accept" to "text/html", "User-Agent" to USER_AGENT),
                cancelled = cancelled,
            ),
            hop,
        )
        if (fetched.failure != null) return ToolRun(fetched.failure, error = true)
        if (fetched.status !in 200..299) return ToolRun("Search failed (HTTP ${fetched.status}).", error = true)
        val hits = parseResults(fetched.body, budget.webSnippets)
        if (hits.isEmpty()) return ToolRun("No results on the search page.", error = false)
        return ToolRun(present(format(hits), fetched.truncated, budget.textChars), error = false)
    }

    fun openPage(
        arguments: String,
        hop: WebHop,
        cancelled: () -> Boolean,
        pages: PageCache? = null,
        chatId: String = "",
        now: ZonedDateTime = ZonedDateTime.now(),
        contextTokens: Int = 0,
    ): ToolRun {
        val raw = urlOf(arguments) ?: return ToolRun("Say which address to open.", error = true)
        val refusal = WebAddress.refusal(raw)
        if (refusal != null) return ToolRun(refusal, error = true)
        val requested = PageCache.normalize(raw)
        val refresh = refreshOf(arguments)
        val cached = if (!refresh && pages != null && chatId.isNotBlank()) {
            pages.fresh(chatId, requested, now)
        } else {
            null
        }
        val page = if (cached != null) {
            cached
        } else {
            when (val downloaded = download(requested, hop, cancelled, pages, chatId, now)) {
                is FetchedPage.Stop -> return downloaded.run
                is FetchedPage.Ready -> downloaded.page
            }
        }
        return ToolRun(render(page, contextTokens, now), error = false)
    }

    fun searchPage(
        arguments: String,
        pages: PageCache?,
        chatId: String,
        now: ZonedDateTime,
        contextTokens: Int,
    ): ToolRun {
        val raw = urlOf(arguments) ?: return ToolRun("Say which address to open.", error = true)
        val query = queryOf(arguments)
        if (query.isEmpty()) return ToolRun("Say what to look for.", error = true)
        val refusal = WebAddress.refusal(raw)
        if (refusal != null) return ToolRun(refusal, error = true)
        val page = when (val loaded = load(pages, chatId, PageCache.normalize(raw), now)) {
            is Loaded.Fail -> return ToolRun(loaded.message, error = true)
            is Loaded.Ok -> loaded.page
        }
        val limits = DocumentText.limitsFor(contextTokens)
        val found = DocumentText.search(DocumentText.linesOf(page.text), query, limits.searchHits)
        val body = if (found.hits.isEmpty()) {
            "No line contains \"${ToolRoundText.oneLine(query)}\"."
        } else {
            val lines = ArrayList(found.hits)
            if (found.extra > 0) lines.add("More lines match.")
            lines.joinToString("\n")
        }
        return ToolRun(withFetched(page, now, body), error = false)
    }

    fun readPage(
        arguments: String,
        pages: PageCache?,
        chatId: String,
        now: ZonedDateTime,
        contextTokens: Int,
    ): ToolRun {
        val raw = urlOf(arguments) ?: return ToolRun("Say which address to open.", error = true)
        val refusal = WebAddress.refusal(raw)
        if (refusal != null) return ToolRun(refusal, error = true)
        val page = when (val loaded = load(pages, chatId, PageCache.normalize(raw), now)) {
            is Loaded.Fail -> return ToolRun(loaded.message, error = true)
            is Loaded.Ok -> loaded.page
        }
        val lines = DocumentText.linesOf(page.text)
        if (lines.isEmpty()) return ToolRun(withFetched(page, now, DocumentText.emptyHeader(page.url)), error = false)
        val offset = when (val parsed = positiveInt(arguments, "offset_line")) {
            Arg.Absent -> 1
            is Arg.Ok -> parsed.value
            Arg.Bad -> return ToolRun("offset_line starts at 1.", error = true)
        }
        val limits = DocumentText.limitsFor(contextTokens)
        val maxLines = when (val parsed = positiveInt(arguments, "max_lines")) {
            Arg.Absent -> null
            is Arg.Ok -> parsed.value
            Arg.Bad -> return ToolRun("max_lines is a positive number.", error = true)
        }
        if (offset > lines.size) return ToolRun("That page ends before line $offset.", error = false)
        val span = if (maxLines == null) {
            DocumentText.section(lines, offset, limits.sectionLines, limits.readChars)
        } else {
            DocumentText.range(lines, offset, maxLines.coerceAtMost(limits.readLines), limits.readChars)
        }
        val header = DocumentText.header(page.url, span.start, span.end, lines.size)
        return ToolRun(withFetched(page, now, header + "\n" + span.text), error = false)
    }

    fun request(
        arguments: String,
        hop: WebHop,
        cancelled: () -> Boolean,
        budget: ResultCaps.Budget = ResultCaps.forWindow(0),
    ): ToolRun {
        val call = parseRequest(arguments, cancelled)
        if (call.error != null) return ToolRun(call.error, error = true)
        val fetched = WebExchange.execute(call.call, hop)
        if (fetched.failure != null) return ToolRun(fetched.failure, error = true)
        if (!isReadable(fetched.contentType, fetched.body)) {
            return ToolRun("The response is not text.", error = true)
        }
        val type = fetched.contentType.substringBefore(";").trim()
        val head = if (type.isEmpty()) "HTTP ${fetched.status}" else "HTTP ${fetched.status}\n$type"
        val text = if (fetched.body.isBlank()) head else "$head\n\n${fetched.body.trim()}"
        return ToolRun(present(text, fetched.truncated, budget.textChars), error = fetched.status >= 400)
    }

    fun present(text: String, truncated: Boolean, cap: Int = RESULT_CAP): String {
        val trimmed = text.trim()
        if (trimmed.length <= cap && !truncated) return trimmed
        if (trimmed.length <= cap) return trimmed + "\n[truncated]"
        return trimmed.take(cap).trimEnd() + "\n[truncated]"
    }

    fun parseResults(html: String, maxResults: Int = MAX_RESULTS): List<SearchHit> {
        val titles = RESULT_A.findAll(html).map { match ->
            val href = HREF_ATTR.find(match.groupValues[1])?.groupValues?.get(1)
            val title = cleanInline(match.groupValues[2])
            Triple(match.range.last, title, href?.let { unwrap(it) })
        }.filter { it.second.isNotEmpty() && !it.third.isNullOrBlank() }.toList()
        val snippets = RESULT_SNIPPET.findAll(html).map { match ->
            match.range.first to cleanInline(match.groupValues[2])
        }.toList()
        val hits = ArrayList<SearchHit>()
        for ((end, title, url) in titles) {
            val snippet = clip(snippets.firstOrNull { it.first > end }?.second.orEmpty(), SNIPPET_CAP)
            hits.add(SearchHit(clip(title, 160), snippet, url!!))
            if (hits.size == maxResults) break
        }
        return hits
    }

    private fun cleanInline(raw: String): String =
        PageText.decode(PageText.stripTags(raw)).replace(Regex("""\s+"""), " ").trim()

    fun format(hits: List<SearchHit>): String {
        val blocks = hits.joinToString("\n\n---\n\n") { hit ->
            "Title: ${hit.title}\nURL: ${hit.url}\nSnippet: ${hit.snippet}"
        }
        return "$blocks\n\n---\n\n$SEARCH_HINT"
    }

    private fun clip(text: String, cap: Int): String =
        if (text.length <= cap) text else text.take(cap).trimEnd() + "…"

    fun unwrap(href: String): String {
        val cleaned = href.replace("&amp;", "&")
        val query = runCatching { URI(cleaned).rawQuery }.getOrNull() ?: return cleaned
        for (part in query.split("&")) {
            val eq = part.indexOf('=')
            if (eq <= 0 || part.substring(0, eq) != "uddg") continue
            return URLDecoder.decode(part.substring(eq + 1), Charsets.UTF_8.name())
        }
        return cleaned
    }

    private fun queryOf(arguments: String): String {
        val field = SpokeToolRunner.stringField(arguments, "query")
        if (field != null) return field.trim()
        val trimmed = arguments.trim()
        if (trimmed.startsWith("{")) return ""
        return trimmed
    }

    private fun urlOf(arguments: String): String? {
        val field = SpokeToolRunner.stringField(arguments, "url")
        if (field != null) return field.trim().ifEmpty { null }
        val trimmed = arguments.trim()
        if (trimmed.startsWith("{")) return null
        return trimmed.ifEmpty { null }
    }

    private fun readCall(url: String, cancelled: () -> Boolean): WebCall = WebCall(
        method = "GET",
        url = url,
        headers = mapOf("Accept" to "text/html, text/plain", "User-Agent" to USER_AGENT),
        cancelled = cancelled,
    )

    private data class ParsedRequest(val call: WebCall, val error: String?)

    private fun parseRequest(arguments: String, cancelled: () -> Boolean): ParsedRequest {
        val rawUrl = urlOf(arguments)
        val trimmed = arguments.trim()
        if (rawUrl == null) return ParsedRequest(WebCall("GET", ""), "Say which address to call.")
        if (!trimmed.startsWith("{")) {
            return ParsedRequest(readCall(rawUrl, cancelled), null)
        }
        val obj = runCatching { JSONObject(trimmed) }.getOrNull()
            ?: return ParsedRequest(WebCall("GET", ""), "Say which address to call.")
        val method = obj.optString("method").trim().ifEmpty { "GET" }.uppercase()
        if (method !in METHODS) return ParsedRequest(WebCall("GET", ""), "That HTTP method is not allowed.")
        val body = if (!obj.has("body") || obj.isNull("body")) null else obj.optString("body")
        if (body != null && body.length > BODY_CAP) {
            return ParsedRequest(WebCall("GET", ""), "The request body is too long.")
        }
        val headers = LinkedHashMap<String, String>()
        if (obj.has("headers") && !obj.isNull("headers")) {
            val headerObj = obj.optJSONObject("headers")
                ?: return ParsedRequest(WebCall("GET", ""), "Headers must be a JSON object.")
            if (headerObj.length() > 20) return ParsedRequest(WebCall("GET", ""), "Too many headers.")
            val names = headerObj.keys()
            while (names.hasNext()) {
                val name = names.next()
                val value = if (headerObj.isNull(name)) "" else headerObj.optString(name)
                if (!HEADER_NAME.matches(name) || name.length > 80 || value.length > 500 ||
                    value.contains('\n') || value.contains('\r')
                ) {
                    return ParsedRequest(WebCall("GET", ""), "A header is not allowed.")
                }
                if (name.lowercase() in DROPPED_HEADERS) continue
                headers[name] = value
            }
        }
        if (!headers.keys.any { it.equals("User-Agent", ignoreCase = true) }) {
            headers["User-Agent"] = USER_AGENT
        }
        val payload = if (method == "GET" || method == "HEAD") null else body
        return ParsedRequest(
            WebCall(method = method, url = rawUrl, headers = headers, body = payload, cancelled = cancelled),
            null,
        )
    }

    private fun isHtml(contentType: String, body: String): Boolean {
        val type = contentType.lowercase()
        if (type.contains("html") || type.contains("xml")) return true
        val sample = body.trimStart().take(200).lowercase()
        return sample.startsWith("<!doctype html") || sample.startsWith("<html") || sample.startsWith("<head") || sample.startsWith("<body")
    }

    private fun isReadable(contentType: String, body: String): Boolean {
        val type = contentType.lowercase().substringBefore(";").trim()
        if (type.startsWith("image/") || type.startsWith("audio/") || type.startsWith("video/")) return false
        if (type == "application/octet-stream" || type == "application/pdf" || type == "application/zip") return false
        if (type.isEmpty() || type.startsWith("text/") || type == "application/json" || type.endsWith("+json") ||
            type == "application/xml" || type.endsWith("+xml") || type == "application/xhtml+xml" ||
            type == "application/javascript"
        ) {
            return !body.contains('\u0000')
        }
        return !body.contains('\u0000')
    }

    private fun download(
        requested: String,
        hop: WebHop,
        cancelled: () -> Boolean,
        pages: PageCache?,
        chatId: String,
        now: ZonedDateTime,
    ): FetchedPage {
        val fetched = WebExchange.execute(readCall(requested, cancelled), hop)
        if (fetched.failure != null) return FetchedPage.Stop(ToolRun(fetched.failure, error = true))
        if (fetched.status !in 200..299) {
            return FetchedPage.Stop(ToolRun("The page failed (HTTP ${fetched.status}).", error = true))
        }
        if (!isReadable(fetched.contentType, fetched.body)) {
            return FetchedPage.Stop(ToolRun("This page is not readable text.", error = true))
        }
        val text = if (isHtml(fetched.contentType, fetched.body)) PageText.extract(fetched.body) else fetched.body.trim()
        if (text.isBlank()) return FetchedPage.Stop(ToolRun("The page had no readable text.", error = false))
        val finalUrl = PageCache.normalize(fetched.url.ifBlank { requested })
        val title = titleOf(text)
        val fetchedAt = now.toInstant().toEpochMilli()
        val page = if (pages != null && chatId.isNotBlank()) {
            pages.store(chatId, requested, finalUrl, title, text, fetchedAt, fetched.truncated)
        } else {
            PageCache.Page(finalUrl, title, fetchedAt, fetchedAt, fetched.truncated, text)
        }
        return FetchedPage.Ready(page)
    }

    private fun load(pages: PageCache?, chatId: String, url: String, now: ZonedDateTime): Loaded {
        if (pages == null || chatId.isBlank()) return Loaded.Fail("This chat has not opened that page.")
        return when (val found = pages.find(chatId, url, now)) {
            PageCache.Lookup.NotOpened -> Loaded.Fail("This chat has not opened that page.")
            PageCache.Lookup.Missing -> Loaded.Fail("That page is not stored.")
            is PageCache.Lookup.Ready -> Loaded.Ok(found.page)
        }
    }

    private fun render(page: PageCache.Page, contextTokens: Int, now: ZonedDateTime): String {
        val lines = DocumentText.linesOf(page.text)
        val limits = DocumentText.limitsFor(contextTokens)
        val section = DocumentText.section(lines, 1, limits.sectionLines, limits.sectionChars)
        val headings = lines.mapIndexedNotNull { index, line ->
            if (HEADING.containsMatchIn(line)) "${index + 1}: $line" else null
        }
        val complete = if (covers(section, lines, page.cut)) "\nThis page is complete." else ""
        return buildString {
            append("Title: ").append(page.title).append('\n')
            append("Lines: ").append(lines.size).append('\n')
            append("Fetched: ").append(format(page.fetchedAt, now)).append('\n')
            append("refresh true downloads this page again.\n")
            append("Headings:\n")
            append(if (headings.isEmpty()) "none" else headings.joinToString("\n"))
            append("\n\n")
            append(section.text)
            append(complete)
        }
    }

    /** A character cut inside the last line is not the whole page. A cut download is not either. */
    private fun covers(section: DocumentText.Page, lines: List<String>, cut: Boolean): Boolean {
        if (cut || lines.isEmpty() || section.end < lines.size) return false
        val exact = lines.subList(section.start - 1, lines.size).joinToString("\n")
        return section.text == exact
    }

    private fun withFetched(page: PageCache.Page, now: ZonedDateTime, body: String): String =
        "Fetched: ${format(page.fetchedAt, now)}\n$body"

    private fun format(epochMillis: Long, now: ZonedDateTime): String =
        Instant.ofEpochMilli(epochMillis).atZone(now.zone).format(FETCHED)

    private fun titleOf(text: String): String {
        val line = text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
        return line.replace(Regex("""\s+"""), " ").trim().take(200)
    }

    private fun refreshOf(arguments: String): Boolean {
        val trimmed = arguments.trim()
        if (!trimmed.startsWith("{")) return false
        val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return false
        return obj.optBoolean("refresh", false)
    }

    private fun positiveInt(arguments: String, key: String): Arg {
        val raw = SpokeToolRunner.stringField(arguments, key)?.trim() ?: return Arg.Absent
        val value = raw.toIntOrNull() ?: return Arg.Bad
        if (value < 1) return Arg.Bad
        return Arg.Ok(value)
    }

    private sealed class FetchedPage {
        data class Ready(val page: PageCache.Page) : FetchedPage()
        data class Stop(val run: ToolRun) : FetchedPage()
    }

    private sealed class Loaded {
        data class Ok(val page: PageCache.Page) : Loaded()
        data class Fail(val message: String) : Loaded()
    }

    private sealed class Arg {
        data object Absent : Arg()
        data object Bad : Arg()
        data class Ok(val value: Int) : Arg()
    }
}
