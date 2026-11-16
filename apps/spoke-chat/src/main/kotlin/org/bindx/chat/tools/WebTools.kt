package org.bindx.chat.tools

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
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
    private val SCRIPT = Regex("""(?is)<script\b[^>]*>.*?</script>""")
    private val STYLE = Regex("""(?is)<style\b[^>]*>.*?</style>""")
    private val NOSCRIPT = Regex("""(?is)<noscript\b[^>]*>.*?</noscript>""")
    private val TITLE = Regex("""(?is)<title[^>]*>(.*?)</title>""")
    private val TAG = Regex("""(?s)<[^>]+>""")
    private val NAMED = Regex("""&(?:nbsp|amp|lt|gt|quot|apos|#39);|&#\d+;|&#x[0-9a-fA-F]+;""")

    fun extract(html: String): String {
        val title = TITLE.find(html)?.groupValues?.get(1)?.let { decode(stripTags(it)).trim() }.orEmpty()
        var body = SCRIPT.replace(html, " ")
        body = STYLE.replace(body, " ")
        body = NOSCRIPT.replace(body, " ")
        body = decode(stripTags(body))
        body = body.replace('\u00a0', ' ')
        body = body.lines().joinToString("\n") { it.trim() }
        body = body.replace(Regex("""\n{3,}"""), "\n\n").trim()
        val text = if (title.isNotEmpty() && !body.startsWith(title)) "$title\n\n$body" else body
        return text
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
}

internal object WebTools {
    const val SEARCH_URL = "https://html.duckduckgo.com/html/"
    const val USER_AGENT = "BindXSpoke/1.0"
    const val RESULT_CAP = 12_000
    const val DOWNLOAD_CAP = 512 * 1024
    const val BODY_CAP = 32_000
    const val MAX_RESULTS = 5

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

    fun search(arguments: String, hop: WebHop, cancelled: () -> Boolean): ToolRun {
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
        val hits = parseResults(fetched.body)
        if (hits.isEmpty()) return ToolRun("No results on the search page.", error = false)
        return ToolRun(present(format(hits), fetched.truncated), error = false)
    }

    fun openPage(arguments: String, hop: WebHop, cancelled: () -> Boolean): ToolRun {
        val url = urlOf(arguments) ?: return ToolRun("Say which address to open.", error = true)
        val fetched = WebExchange.execute(readCall(url, cancelled), hop)
        if (fetched.failure != null) return ToolRun(fetched.failure, error = true)
        if (fetched.status !in 200..299) return ToolRun("The page failed (HTTP ${fetched.status}).", error = true)
        if (!isReadable(fetched.contentType, fetched.body)) {
            return ToolRun("This page is not readable text.", error = true)
        }
        val text = if (isHtml(fetched.contentType, fetched.body)) PageText.extract(fetched.body) else fetched.body.trim()
        if (text.isBlank()) return ToolRun("The page had no readable text.", error = false)
        return ToolRun(present(text, fetched.truncated), error = false)
    }

    fun request(arguments: String, hop: WebHop, cancelled: () -> Boolean): ToolRun {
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
        return ToolRun(present(text, fetched.truncated), error = fetched.status >= 400)
    }

    fun present(text: String, truncated: Boolean): String {
        val trimmed = text.trim()
        if (trimmed.length <= RESULT_CAP && !truncated) return trimmed
        if (trimmed.length <= RESULT_CAP) return trimmed + "\n[truncated]"
        return trimmed.take(RESULT_CAP).trimEnd() + "\n[truncated]"
    }

    fun parseResults(html: String): List<SearchHit> {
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
            val snippet = snippets.firstOrNull { it.first > end }?.second.orEmpty()
            hits.add(SearchHit(title, snippet, url!!))
            if (hits.size == MAX_RESULTS) break
        }
        return hits
    }

    private fun cleanInline(raw: String): String =
        PageText.decode(PageText.stripTags(raw)).replace(Regex("""\s+"""), " ").trim()

    fun format(hits: List<SearchHit>): String = hits.mapIndexed { index, hit ->
        "${index + 1}. ${hit.title}\n${hit.snippet}\n${hit.url}"
    }.joinToString("\n\n")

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
}
