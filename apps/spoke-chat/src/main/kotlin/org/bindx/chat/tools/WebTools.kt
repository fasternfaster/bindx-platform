package org.bindx.chat.tools

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import net.dankito.readability4j.Readability4J
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

internal data class WebCall(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
    val cancelled: () -> Boolean = { false },
    /** Open page skips style and script while reading. Search and Web request stay raw. */
    val filterPage: Boolean = false,
)

internal data class WebHopResult(
    val status: Int = 0,
    val contentType: String = "",
    val body: String = "",
    val location: String? = null,
    val truncated: Boolean = false,
    val failure: String? = null,
    /** Response Content-Length when the server sent one. Negative when it did not. */
    val contentBytes: Long = -1L,
    /** `<script>` bytes Open page discarded while reading. Search and Web request stay at 0. */
    val strippedScriptBytes: Int = 0,
    val retryAfter: String? = null,
)

internal data class WebFetched(
    val status: Int = 0,
    val contentType: String = "",
    val body: String = "",
    val truncated: Boolean = false,
    val failure: String? = null,
    val url: String = "",
    /** Response Content-Length when the server sent one. Negative when it did not. */
    val contentBytes: Long = -1L,
    /** `<script>` bytes Open page discarded while reading. */
    val strippedScriptBytes: Int = 0,
    val retryAfter: String? = null,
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

    /** Loopback host only: localhost, 127.0.0.0/8, or IPv6 ::1 forms. */
    fun isLoopback(host: String): Boolean {
        val h = host.trim().trimEnd('.').removePrefix("[").removeSuffix("]").trimEnd('.').lowercase()
        if (h == "localhost") return true
        if (h.contains(":")) return isLoopbackIpv6(h)
        val parts = h.split(".")
        if (parts.size != 4) return false
        if (parts.any { it.isEmpty() || !it.all { ch -> ch in '0'..'9' } }) return false
        val octets = parts.map { it.toIntOrNull() ?: return false }
        return octets.all { it in 0..255 } && octets[0] == 127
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

    private fun isLoopbackIpv6(host: String): Boolean {
        val doubleColon = host.indexOf("::")
        if (doubleColon >= 0) {
            if (host.indexOf("::", doubleColon + 2) >= 0) return false
            val leftRaw = host.substring(0, doubleColon)
            val rightRaw = host.substring(doubleColon + 2)
            if (rightRaw.isEmpty()) return false
            val left = if (leftRaw.isEmpty()) emptyList() else leftRaw.split(":")
            val right = rightRaw.split(":")
            if (left.size + right.size >= 8) return false
            val all = left + right
            return all.dropLast(1).all { parseHexGroup(it) == 0 } && parseHexGroup(all.last()) == 1
        }
        val groups = host.split(":")
        if (groups.size != 8) return false
        return groups.dropLast(1).all { parseHexGroup(it) == 0 } && parseHexGroup(groups.last()) == 1
    }

    private fun parseHexGroup(group: String): Int? {
        if (group.isEmpty() || group.length > 4) return null
        if (!group.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
        return group.toIntOrNull(16)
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
    const val MAX_RATE_LIMIT_RETRIES = 2
    const val INITIAL_BACKOFF_MS = 1_000L
    const val MAX_RETRY_WAIT_MS = 15_000L
    private const val SLEEP_SLICE_MS = 100L

    fun execute(
        call: WebCall,
        hop: WebHop,
        sleep: (Long, () -> Boolean) -> Unit = ::sleepCancellable,
        nowMs: () -> Long = System::currentTimeMillis,
    ): WebFetched {
        var current = call
        var redirects = 0
        var rateLimitRetries = 0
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
            if (result.status == 429 && rateLimitRetries < MAX_RATE_LIMIT_RETRIES) {
                val retryAfterMs = parseRetryAfterMs(result.retryAfter, nowMs())
                if (retryAfterMs != null && retryAfterMs > MAX_RETRY_WAIT_MS) {
                    return WebFetched(
                        status = result.status,
                        contentType = result.contentType,
                        body = result.body,
                        truncated = result.truncated,
                        url = current.url,
                        contentBytes = result.contentBytes,
                        strippedScriptBytes = result.strippedScriptBytes,
                        retryAfter = result.retryAfter,
                    )
                }
                val waitMs = retryAfterMs ?: (INITIAL_BACKOFF_MS shl rateLimitRetries).coerceAtMost(MAX_RETRY_WAIT_MS)
                sleep(waitMs, current.cancelled)
                rateLimitRetries++
                continue
            }
            return WebFetched(
                status = result.status,
                contentType = result.contentType,
                body = result.body,
                truncated = result.truncated,
                url = current.url,
                contentBytes = result.contentBytes,
                strippedScriptBytes = result.strippedScriptBytes,
                retryAfter = result.retryAfter,
            )
        }
    }

    fun parseRetryAfterMs(header: String?, nowMs: Long = System.currentTimeMillis()): Long? {
        val trimmed = header?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val seconds = trimmed.toLongOrNull()
        if (seconds != null) {
            if (seconds < 0L) return null
            return seconds.coerceAtMost(Long.MAX_VALUE / 1_000L) * 1_000L
        }
        val parsed = runCatching {
            ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
        }.getOrNull() ?: return null
        return (parsed - nowMs).coerceAtLeast(0L)
    }

    private fun sleepCancellable(totalMs: Long, cancelled: () -> Boolean) {
        if (totalMs <= 0L) {
            if (cancelled()) throw CancellationException()
            return
        }
        var remaining = totalMs
        while (remaining > 0L) {
            if (cancelled()) throw CancellationException()
            val slice = minOf(remaining, SLEEP_SLICE_MS)
            try {
                Thread.sleep(slice)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw CancellationException()
            }
            remaining -= slice
        }
        if (cancelled()) throw CancellationException()
    }

    fun safeFailure(error: Exception): String {
        val raw = error.message?.replace(Regex("""\?[^\s]*"""), "")?.trim().orEmpty()
        if (raw.isEmpty()) return "The site could not be reached."
        return raw.take(180)
    }
}

internal data class SearchHit(val title: String, val snippet: String, val url: String)

enum class WebSearchEngine(val id: String, val label: String) {
    DUCKDUCKGO("duckduckgo", "DuckDuckGo"),
    WIKIPEDIA("wikipedia", "Wikipedia"),
    CUSTOM("custom", "Custom"),
    ;

    companion object {
        fun fromId(raw: String?): WebSearchEngine =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: DUCKDUCKGO
    }
}

data class WebSearchConfig(
    val engine: WebSearchEngine = WebSearchEngine.DUCKDUCKGO,
    val maxResults: Int = WebTools.DEFAULT_RESULTS,
    val customUrl: String = "",
    val customHeaders: Map<String, String> = emptyMap(),
) {
    override fun toString(): String {
        val redacted = customHeaders.keys.associateWith { "***" }
        return "WebSearchConfig(engine=$engine, maxResults=$maxResults, customUrl=$customUrl, customHeaders=$redacted)"
    }
}

internal class WebSearchCache(
    private val maxEntries: Int = 20,
    private val ttlMillis: Long = 10 * 60 * 1000L,
) {
    data class Key(
        val engine: WebSearchEngine,
        val customUrl: String,
        val normalizedQuery: String,
    )

    data class Entry(
        val hits: List<SearchHit>,
        val truncated: Boolean,
        val fetchedAtMs: Long,
    )

    private val entries = object : LinkedHashMap<Key, Entry>(maxEntries + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Entry>?): Boolean =
            size > maxEntries
    }

    @Synchronized
    fun get(key: Key, nowMs: Long = System.currentTimeMillis()): Entry? {
        val entry = entries[key] ?: return null
        if (nowMs - entry.fetchedAtMs > ttlMillis) {
            entries.remove(key)
            return null
        }
        return entry
    }

    @Synchronized
    fun put(
        key: Key,
        hits: List<SearchHit>,
        truncated: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        entries[key] = Entry(hits = hits, truncated = truncated, fetchedAtMs = nowMs)
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }
}

internal data class PageMeta(
    val title: String = "",
    val description: String = "",
    val feed: String = "",
)

internal enum class PageKind { TEXT, SHELL, CHALLENGE, PAYWALL }

internal data class PageRead(
    val kind: PageKind,
    val text: String = "",
    val meta: PageMeta = PageMeta(),
)

internal object PageText {
    private val TAG = Regex("""(?s)<[^>]+>""")
    private val NAMED = Regex("""&(?:nbsp|amp|lt|gt|quot|apos|#39);|&#\d+;|&#x[0-9a-fA-F]+;""")
    private val WHITESPACE = Regex("""\s+""")
    private val HEADING_TAG = Regex("""h[1-6]""")
    private val DROP = setOf("script", "style", "noscript", "nav", "header", "footer", "aside", "form", "svg", "iframe")
    private val BLOCKS = setOf(
        "p", "div", "section", "article", "blockquote", "tr", "table", "ul", "ol",
        "pre", "figure", "figcaption", "address",
    )

    /**
     * Attached HTML and DOCX. Readability4J stays on this path.
     * Open page uses [read] instead.
     * [baseUrl] resolves a relative link. An http or https address is kept
     * with its anchor text. Image alt text is kept. Image bytes and file paths are not.
     */
    fun extract(html: String, baseUrl: String = ""): String {
        if (html.isBlank()) return ""
        val base = if (baseUrl.startsWith("http://") || baseUrl.startsWith("https://")) baseUrl else ""
        val document = Jsoup.parse(html, base)
        val parsed = runCatching {
            Readability4J(base.ifEmpty { "about:blank" }, html).parse()
        }.getOrNull()
        val article = parsed?.articleContent?.takeIf { it.text().isNotBlank() }
        if (base.isNotEmpty() && isFrontPage(document, article, base)) {
            val list = frontList(document, base)
            if (list.isNotEmpty()) {
                val title = document.title().replace(WHITESPACE, " ").trim()
                return if (title.isNotEmpty() && !list.startsWith(title)) "$title\n\n$list" else list
            }
        }
        val body = cleanup(buildString { render(article ?: document.body(), base, this) })
        val title = parsed?.title?.replace(WHITESPACE, " ")?.trim().orEmpty()
            .ifEmpty { document.title().replace(WHITESPACE, " ").trim() }
        return if (title.isNotEmpty() && !body.startsWith(title)) "$title\n\n$body" else body
    }

    /**
     * Open page text. Chrome is stripped and the rest is serialized in document order.
     * A JavaScript shell, a bot check, or a short paywall comes back as a status instead of an empty article.
     */
    fun read(html: String, baseUrl: String = "", strippedScriptBytes: Int = 0): PageRead {
        if (html.isBlank()) return PageRead(PageKind.TEXT)
        val base = if (baseUrl.startsWith("http://") || baseUrl.startsWith("https://")) baseUrl else ""
        val document = Jsoup.parse(html, base)
        val meta = meta(html, baseUrl, document)
        if (isChallenge(document)) return PageRead(PageKind.CHALLENGE, meta = meta)
        if (isPaywall(document)) return PageRead(PageKind.PAYWALL, meta = meta)
        if (isShell(document, strippedScriptBytes, html.length)) return PageRead(PageKind.SHELL, meta = meta)
        val root = document.body() ?: return PageRead(PageKind.TEXT, meta = meta)
        val body = PagePen(base).render(root)
        if (body.isBlank()) return PageRead(PageKind.TEXT, meta = meta)
        val text = if (meta.title.isNotEmpty() && !body.startsWith(meta.title)) "${meta.title}\n\n$body" else body
        return PageRead(PageKind.TEXT, text = text, meta = meta)
    }

    fun meta(html: String, baseUrl: String = "", parsed: Document? = null): PageMeta {
        if (html.isBlank() && parsed == null) return PageMeta()
        val base = if (baseUrl.startsWith("http://") || baseUrl.startsWith("https://")) baseUrl else ""
        val document = parsed ?: Jsoup.parse(html, base)
        val title = document.title().replace(WHITESPACE, " ").trim().take(200)
        val description = listOf(
            document.selectFirst("meta[name=description]")?.attr("content"),
            document.selectFirst("meta[property=og:description]")?.attr("content"),
        ).firstOrNull { !it.isNullOrBlank() }.orEmpty().replace(WHITESPACE, " ").trim().take(400)
        val feed = document.select("link[rel=alternate]").firstNotNullOfOrNull { link ->
            val type = link.attr("type").lowercase()
            if (!type.contains("rss+xml") && !type.contains("atom+xml")) return@firstNotNullOfOrNull null
            httpUrl(link.attr("href"), base)
        }.orEmpty()
        return PageMeta(title, description, feed)
    }

    /** A heading slug. `Starship V3` and `starship-v3` both become `starship-v3`. */
    fun slug(raw: String): String =
        raw.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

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

    private fun render(node: Node, base: String, out: StringBuilder) {
        when (node) {
            is TextNode -> out.append(node.getWholeText())
            is Element -> renderElement(node, base, out)
        }
    }

    private fun renderElement(node: Element, base: String, out: StringBuilder) {
        val name = node.normalName()
        if (name in DROP) return
        when {
            name == "br" -> out.append('\n')
            name == "img" -> appendAlt(node, out)
            name == "a" -> appendLink(node, base, out)
            name == "li" -> {
                newLine(out)
                out.append("- ")
                node.childNodes().forEach { render(it, base, out) }
                newLine(out)
            }
            HEADING_TAG.matches(name) -> {
                val text = inline(node, base)
                if (text.isNotEmpty()) {
                    newLine(out)
                    out.append("#".repeat(name.drop(1).toInt())).append(' ').append(text)
                    newLine(out)
                }
            }
            else -> {
                val block = name in BLOCKS
                if (block) newLine(out)
                node.childNodes().forEach { render(it, base, out) }
                if (block) newLine(out)
            }
        }
    }

    private fun appendAlt(node: Element, out: StringBuilder) {
        val alt = node.attr("alt").replace(WHITESPACE, " ").trim()
        if (alt.isNotEmpty()) out.append(alt)
    }

    private fun appendLink(node: Element, base: String, out: StringBuilder) {
        val label = inline(node, base)
        val url = httpUrl(node.attr("href"), base)
        when {
            label.isEmpty() && url != null -> out.append(url)
            url != null && label != url -> out.append(label).append(" (").append(url).append(')')
            else -> out.append(label)
        }
    }

    private fun inline(node: Element, base: String): String =
        buildString { node.childNodes().forEach { render(it, base, this) } }
            .replace(WHITESPACE, " ")
            .trim()

    /** An address the model can open. A file path, a script, and a data URL stay out. */
    private fun httpUrl(href: String, base: String): String? {
        var raw = href.trim()
        if (raw.isEmpty() || raw.startsWith("#")) return null
        val lower = raw.lowercase()
        if (lower.startsWith("javascript:") || lower.startsWith("data:") ||
            lower.startsWith("file:") || lower.startsWith("about:")
        ) {
            return null
        }
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            if (!base.startsWith("http://") && !base.startsWith("https://")) return null
            raw = runCatching { URI(base).resolve(raw).toString() }.getOrNull() ?: return null
        }
        val resolved = raw.lowercase()
        if (!resolved.startsWith("http://") && !resolved.startsWith("https://")) return null
        if (resolved.startsWith("file:") || resolved.startsWith("about:")) return null
        return raw
    }

    private fun newLine(out: StringBuilder) {
        if (out.isNotEmpty() && out.last() != '\n') out.append('\n')
    }

    private fun cleanup(raw: String): String {
        val lines = raw.replace('\u00a0', ' ').lines().joinToString("\n") { it.trim() }
        return lines.replace(Regex("""\n{3,}"""), "\n\n").trim()
    }

    private fun plain(document: Document): String {
        val root = document.body()?.clone() ?: return ""
        root.select(CHROME).remove()
        root.select("script, style, svg, noscript, iframe").remove()
        return root.text().replace(WHITESPACE, " ").trim()
    }

    fun isChallengeHtml(html: String): Boolean {
        if (html.isBlank()) return false
        val lower = html.lowercase()
        if (lower.contains("unfortunately, bots use duckduckgo too") || lower.contains("anomaly-modal")) {
            return true
        }
        return isChallenge(Jsoup.parse(html))
    }

    private fun isChallenge(document: Document): Boolean {
        val title = document.title().lowercase()
        val text = plain(document)
        if (title.contains("just a moment") || title.contains("attention required")) return true
        if (title.contains("access denied") && text.length < PAYWALL_TEXT) return true
        val widget = document.selectFirst(
            ".g-recaptcha, .h-captcha, .cf-turnstile, #cf-challenge, #challenge-form, " +
                ".cf-browser-verification, #px-captcha",
        ) != null
        if (widget && text.length < CHALLENGE_TEXT) return true
        val lower = text.lowercase()
        return text.length < PAYWALL_TEXT && (
            lower.contains("verify you are human") ||
                lower.contains("are you a robot") ||
                lower.contains("enable javascript and cookies")
            )
    }

    private fun isPaywall(document: Document): Boolean {
        val marker = document.selectFirst(
            "[class*=paywall], [id*=paywall], meta[property=article:content_tier][content=locked]",
        ) != null
        return marker && plain(document).length < PAYWALL_TEXT
    }

    private fun isShell(document: Document, scriptBytes: Int, keptBytes: Int): Boolean {
        if (plain(document).length >= SHELL_TEXT) return false
        if (document.getElementById("root") != null) return true
        if (document.getElementById("app") != null) return true
        if (document.getElementById("__next") != null) return true
        if (document.selectFirst("app-root") != null) return true
        if (document.select("noscript").text().lowercase().contains("javascript")) return true
        return scriptBytes >= HEAVY_SCRIPT && scriptBytes * 2 >= keptBytes.coerceAtLeast(1)
    }

    private fun bulk(main: Element, root: Element): Boolean {
        val mainText = main.text().length
        val rootText = root.text().length
        if (mainText == 0) return false
        if (rootText == 0 || mainText * 2 >= rootText) return true
        val mainLinks = main.select("a[href]").size
        val rootLinks = root.select("a[href]").size
        return mainLinks >= 4 && mainLinks * 2 >= rootLinks
    }

    /**
     * Open page serializer. A link that is the only content of its block stays on its own line.
     * The same address twice in a row keeps the longer label. Tracking parameters are dropped.
     */
    private class PagePen(private val base: String) {
        private val out = StringBuilder()
        private var lastKey: String? = null
        private var lastAt = 0
        private var lastRendered = ""

        fun render(body: Element): String {
            val root = body.clone()
            root.select(CHROME).remove()
            val main = root.selectFirst("main, [role=main]")
            val scope = if (main != null && bulk(main, root)) main else root
            walk(scope)
            return cleanup(out.toString())
        }

        private fun walk(node: Node) {
            when (node) {
                is TextNode -> out.append(node.wholeText.replace(WHITESPACE, " "))
                is Element -> element(node)
            }
        }

        private fun element(node: Element) {
            val name = node.normalName()
            if (name in DROP) return
            when {
                name == "br" -> out.append('\n')
                name == "img" -> appendAlt(node, out)
                name == "a" -> writeAnchor(node)
                name == "pre" -> writePre(node)
                name == "table" -> writeTable(node)
                name == "code" -> {
                    val text = node.text().replace(WHITESPACE, " ").trim()
                    if (text.isNotEmpty()) out.append('`').append(text).append('`')
                }
                name == "blockquote" -> {
                    val text = inline(node)
                    if (text.isEmpty()) return
                    newLine(out)
                    out.append("> ").append(text)
                    newLine(out)
                }
                HEADING_TAG.matches(name) -> {
                    val text = inline(node)
                    if (text.isEmpty()) return
                    newLine(out)
                    out.append("#".repeat(name.drop(1).toInt())).append(' ').append(text)
                    newLine(out)
                }
                name == "li" -> {
                    newLine(out)
                    out.append("- ")
                    node.childNodes().forEach { walk(it) }
                    newLine(out)
                }
                else -> {
                    val block = name in BLOCKS || name == "main"
                    if (block) newLine(out)
                    node.childNodes().forEach { walk(it) }
                    if (block) newLine(out)
                }
            }
        }

        private fun writeAnchor(node: Element) {
            val rendered = formatLink(node)
            if (rendered.isEmpty()) return
            if (!ownLine(node) && !previousIsAnchor(node)) {
                out.append(rendered)
                return
            }
            val key = linkKey(node)
            if (key != null && key == lastKey && out.substring(lastAt + lastRendered.length).isBlank()) {
                if (rendered.length <= lastRendered.length) return
                out.setLength(lastAt)
                out.append(rendered)
                newLine(out)
                lastRendered = rendered
                return
            }
            newLine(out)
            lastAt = out.length
            lastKey = key
            lastRendered = rendered
            out.append(rendered)
            newLine(out)
        }

        private fun formatLink(node: Element): String {
            val label = inline(node)
            val url = httpUrl(node.attr("href"), base)?.let { cleanUrl(it) ?: it }
            return when {
                label.isEmpty() && url != null -> url
                url != null && label != url -> "$label ($url)"
                else -> label
            }
        }

        private fun linkKey(node: Element): String? {
            val url = httpUrl(node.attr("href"), base) ?: return null
            val cleaned = cleanUrl(url) ?: return null
            return dedupKey(cleaned)
        }

        private fun previousIsAnchor(node: Element): Boolean {
            var prev = node.previousSibling()
            while (prev is TextNode && prev.wholeText.isBlank()) prev = prev.previousSibling()
            return prev is Element && prev.normalName() == "a"
        }

        private fun ownLine(node: Element): Boolean {
            val parent = node.parent() ?: return false
            if (parent.normalName() !in OWN_LINE) return false
            return parent.childNodes().all { child ->
                when (child) {
                    is TextNode -> child.wholeText.isBlank()
                    is Element -> child.normalName() == "a" || child.normalName() == "br"
                    else -> true
                }
            }
        }

        private fun inline(node: Element): String {
            val pen = StringBuilder()
            node.childNodes().forEach { appendInline(it, pen) }
            return pen.toString().replace(WHITESPACE, " ").trim()
        }

        private fun appendInline(node: Node, pen: StringBuilder) {
            when (node) {
                is TextNode -> pen.append(node.wholeText.replace(WHITESPACE, " "))
                is Element -> when (node.normalName()) {
                    "script", "style", "svg", "noscript" -> Unit
                    "br" -> pen.append(' ')
                    "img" -> appendAlt(node, pen)
                    "a" -> pen.append(formatLink(node))
                    "code" -> {
                        val text = node.text().replace(WHITESPACE, " ").trim()
                        if (text.isNotEmpty()) pen.append('`').append(text).append('`')
                    }
                    else -> node.childNodes().forEach { appendInline(it, pen) }
                }
            }
        }

        private fun writePre(node: Element) {
            val code = node.wholeText().replace("\r\n", "\n").trim('\n')
            if (code.isBlank()) return
            val fence = if (code.contains("```")) "````" else "```"
            newLine(out)
            out.append(fence).append('\n')
            out.append(code)
            if (!code.endsWith('\n')) out.append('\n')
            out.append(fence).append('\n')
        }

        private fun writeTable(table: Element) {
            val rows = ArrayList<List<String>>()
            fun addRow(tr: Element) {
                val cells = tr.children().filter { it.normalName() == "th" || it.normalName() == "td" }
                if (cells.isEmpty()) return
                rows.add(cells.map { inline(it).replace("|", "\\|") })
            }
            for (child in table.children()) {
                when (child.normalName()) {
                    "tr" -> addRow(child)
                    "thead", "tbody", "tfoot" ->
                        child.children().filter { it.normalName() == "tr" }.forEach { addRow(it) }
                }
            }
            if (rows.isEmpty()) return
            val width = rows.maxOf { it.size }
            fun line(cells: List<String>): String {
                val padded = (0 until width).joinToString(" | ") { cells.getOrElse(it) { "" } }
                return "| $padded |"
            }
            newLine(out)
            out.append(line(rows.first())).append('\n')
            out.append("| ").append((0 until width).joinToString(" | ") { "---" }).append(" |\n")
            rows.drop(1).forEach { out.append(line(it)).append('\n') }
        }
    }

    /**
     * A homepage lists stories. A deep article with several paragraphs stays an article.
     * A shallow path only breaks that tie when the page also has many story links.
     */
    private fun isFrontPage(document: Document, article: Element?, base: String): Boolean {
        val root = document.body()?.clone() ?: return false
        root.select(CHROME).remove()
        val links = storyLinks(root, base).size
        val prose = if (article == null) 0 else proseCount(article)
        val threshold = if (shallow(base)) SHALLOW_LINKS else STORY_LINKS
        if (prose >= PROSE_PARAGRAPHS) return shallow(base) && links >= threshold
        return links >= threshold
    }

    private fun frontList(document: Document, base: String): String {
        val root = document.body()?.clone() ?: return ""
        root.select(CHROME).remove()
        val all = storyLinks(root, base)
        val main = root.selectFirst("main")
        val chosen = if (main != null && storyLinks(main, base).size * 2 >= all.size) {
            storyLinks(main, base)
        } else {
            all
        }
        return chosen.joinToString("\n") { "${it.text} (${it.url})" }
    }

    private fun proseCount(article: Element): Int {
        var count = 0
        for (paragraph in article.select("p")) {
            val copy = paragraph.clone()
            copy.select("a").remove()
            if (copy.text().replace(WHITESPACE, " ").trim().length >= PROSE_CHARS) count++
        }
        return count
    }

    private fun storyLinks(scope: Element, base: String): List<Story> {
        val pageHost = hostOf(base)
        if (pageHost.isEmpty()) return emptyList()
        val found = LinkedHashMap<String, Story>()
        var order = 0
        for (link in scope.select("a[href]")) {
            val raw = link.attr("href").trim()
            val lower = raw.lowercase()
            if (raw.isEmpty() || raw.startsWith("#") || lower.startsWith("javascript:") ||
                lower.startsWith("mailto:") || lower.startsWith("file:")
            ) {
                continue
            }
            val text = link.text().replace(WHITESPACE, " ").trim()
            if (text.split(WHITESPACE).count { it.isNotEmpty() } < STORY_WORDS) continue
            val absolute = link.absUrl("href")
            if (!absolute.startsWith("http://") && !absolute.startsWith("https://")) continue
            if (hostOf(absolute) != pageHost) continue
            val clean = cleanUrl(absolute) ?: continue
            val key = dedupKey(clean)
            val current = found[key]
            if (current == null) {
                found[key] = Story(key, clean, text, order)
                order++
            } else if (text.length > current.text.length) {
                found[key] = current.copy(text = text, url = clean)
            }
        }
        return found.values.sortedBy { it.order }
    }

    private fun cleanUrl(raw: String): String? {
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host ?: return null
        if (scheme != "http" && scheme != "https") return null
        val query = uri.rawQuery?.split("&")?.filter { part ->
            if (part.isEmpty()) return@filter false
            val name = runCatching {
                URLDecoder.decode(part.substringBefore("="), Charsets.UTF_8.name())
            }.getOrDefault(part.substringBefore("=")).lowercase()
            !name.startsWith("utm_") && name != "fbclid" && name != "gclid" && name != "ref"
        }?.joinToString("&")?.ifBlank { null }
        var path = uri.rawPath ?: ""
        if (path.length > 1 && path.endsWith("/")) path = path.dropLast(1)
        return URI(scheme, uri.userInfo, host, uri.port, path, query, null).toString()
    }

    private fun dedupKey(clean: String): String {
        val uri = URI(clean)
        val host = uri.host?.lowercase()?.removePrefix("www.").orEmpty()
        return URI(uri.scheme, null, host, uri.port, uri.path, uri.query, null).toString()
    }

    private fun hostOf(url: String): String =
        runCatching { URI(url).host.orEmpty() }.getOrDefault("").lowercase().removePrefix("www.")

    private fun shallow(url: String): Boolean {
        val path = runCatching { URI(url).path }.getOrNull().orEmpty().trim('/')
        if (path.isEmpty()) return true
        val parts = path.split('/')
        if (parts.size > 2) return false
        return parts.all { part ->
            part.length in 1..24 && !part.all { it.isDigit() } && !YEAR.containsMatchIn(part)
        }
    }

    private data class Story(val key: String, val url: String, val text: String, val order: Int)

    private const val PROSE_PARAGRAPHS = 3
    private const val PROSE_CHARS = 80
    private const val STORY_LINKS = 12
    private const val SHALLOW_LINKS = 8
    private const val STORY_WORDS = 3
    private const val SHELL_TEXT = 200
    private const val CHALLENGE_TEXT = 800
    private const val PAYWALL_TEXT = 400
    private const val HEAVY_SCRIPT = 2_048
    private val OWN_LINE = setOf(
        "main", "body", "section", "article", "div", "li", "td", "th", "blockquote",
    )
    private const val CHROME =
        "nav, header, footer, aside, form, [role=navigation], [role=banner], [role=contentinfo], [aria-hidden=true]"
    private val YEAR = Regex("""\d{4}""")
}

internal object WebTools {
    const val SEARCH_URL = "https://html.duckduckgo.com/html/"
    const val WIKIPEDIA_API_URL = "https://en.wikipedia.org/w/api.php"
    const val WIKIPEDIA_USER_AGENT = "BindX-SpokeChat/1.0 (Android; https://bindx.org)"
    const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    val NAVIGATION_HEADERS = mapOf(
        "User-Agent" to USER_AGENT,
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8",
        "Accept-Language" to "en-US,en;q=0.9",
        "Sec-CH-UA" to "\"Chromium\";v=\"131\", \"Not_A Brand\";v=\"24\"",
        "Sec-CH-UA-Mobile" to "?1",
        "Sec-CH-UA-Platform" to "\"Android\"",
        "Sec-Fetch-Dest" to "document",
        "Sec-Fetch-Mode" to "navigate",
        "Sec-Fetch-Site" to "none",
        "Sec-Fetch-User" to "?1",
        "Upgrade-Insecure-Requests" to "1",
    )
    const val RESULT_CAP = 12_000
    /** First-section character ceiling. Web request keeps [RESULT_CAP]. */
    const val PAGE_CAP = 4_000
    /** Opening preview. A heading does not end it. A smaller context still shortens the character budget. */
    const val PREVIEW_LINES = 56
    const val PREVIEW_CHARS = 3_000
    const val SNIPPET_CAP = 280
    const val DOWNLOAD_CAP = 512 * 1024
    const val BODY_CAP = 32_000
    const val MAX_RESULTS = 5
    const val MIN_RESULTS = 1
    const val DEFAULT_RESULTS = 5
    const val MAX_RESULTS_SETTING = 20
    const val SEARCH_HINT =
        "These are short snippets. To read one page, call open_page with {\"url\": \"<URL>\"}."
    const val HTML_HINT = "This response is HTML. To read the page, call open_page."

    fun clampResults(value: Int): Int = value.coerceIn(MIN_RESULTS, MAX_RESULTS_SETTING)

    private val FETCHED = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private val HEADING = Regex("""^#{1,6}\s+\S""")
    private val STORY_LINE = Regex("""^.+ \(https?://\S+\)$""")
    private const val STORY_INDEX = 8
    private val HTML_TAGS = setOf(
        "div", "p", "article", "main", "section", "header", "footer", "nav",
        "h1", "h2", "h3", "h4", "h5", "h6", "ul", "ol", "li", "table", "blockquote",
    )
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
        config: WebSearchConfig = WebSearchConfig(),
        cache: WebSearchCache? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): ToolRun {
        val query = queryOf(arguments)
        if (query.isEmpty()) return ToolRun("Say what to look for.", error = true)
        val offset = when (val parsed = SpokeToolRunner.nonNegativeInt(arguments, "offset")) {
            ParsedInt.Absent -> 0
            is ParsedInt.Ok -> parsed.value
            ParsedInt.Bad -> return ToolRun("offset starts at 0.", error = true)
        }
        val requestedCount = when (val parsed = SpokeToolRunner.positiveInt(arguments, "count", "limit")) {
            ParsedInt.Absent -> clampResults(config.maxResults)
            is ParsedInt.Ok -> clampResults(parsed.value)
            ParsedInt.Bad -> return ToolRun("count is a positive number.", error = true)
        }
        val effectiveCount = if (budget.webSnippets < MAX_RESULTS) {
            requestedCount.coerceAtMost(budget.webSnippets.coerceAtLeast(1))
        } else {
            requestedCount
        }
        if (config.engine == WebSearchEngine.CUSTOM && config.customUrl.isBlank()) {
            return ToolRun(
                "Custom search engine URL is not configured in Settings > Tools > Web Access.",
                error = true,
            )
        }

        val supportsServerPagination = config.engine == WebSearchEngine.WIKIPEDIA ||
            (config.engine == WebSearchEngine.CUSTOM &&
                (config.customUrl.contains("{offset}") || config.customUrl.contains("{page}")))
        val cacheKey = WebSearchCache.Key(
            engine = config.engine,
            customUrl = if (config.engine == WebSearchEngine.CUSTOM) config.customUrl.trim() else "",
            normalizedQuery = query.trim().lowercase(),
        )

        if (!supportsServerPagination) {
            val cached = cache?.get(cacheKey, nowMs)
            val entry = if (cached != null) {
                cached
            } else {
                val url = buildSearchUrl(config, query, effectiveCount, offset = 0)
                val headers = buildSearchHeaders(config)
                val fetched = WebExchange.execute(
                    WebCall(method = "GET", url = url, headers = headers, cancelled = cancelled),
                    hop,
                )
                if (fetched.failure != null) return ToolRun(fetched.failure, error = true)
                if (fetched.status == 202 ||
                    ((fetched.status == 403 || fetched.status == 429) &&
                        isHtml(fetched.contentType, fetched.body) &&
                        PageText.isChallengeHtml(fetched.body))
                ) {
                    return ToolRun(
                        "Search was blocked by a bot check (HTTP ${fetched.status}).",
                        error = true,
                        challengeUrl = url,
                        challengeReason = "The search engine showed a CAPTCHA or bot check.",
                    )
                }
                if (fetched.status !in 200..299) return ToolRun("Search failed (HTTP ${fetched.status}).", error = true)
                if (isHtml(fetched.contentType, fetched.body) && PageText.isChallengeHtml(fetched.body)) {
                    return ToolRun(
                        "Search was blocked by a bot check.",
                        error = true,
                        challengeUrl = url,
                        challengeReason = "The search engine showed a CAPTCHA or bot check.",
                    )
                }
                val parsed = parseEngineResults(config.engine, fetched.contentType, fetched.body, Int.MAX_VALUE)
                if (parsed.isNotEmpty()) {
                    cache?.put(cacheKey, parsed, fetched.truncated, nowMs)
                }
                WebSearchCache.Entry(parsed, fetched.truncated, nowMs)
            }
            if (entry.hits.isEmpty()) {
                return ToolRun(
                    if (offset == 0) "No results on the search page." else "No more results for this query.",
                    error = false,
                )
            }
            val slice = entry.hits.drop(offset).take(effectiveCount)
            if (slice.isEmpty()) return ToolRun("No more results for this query.", error = false)
            val hasMore = offset + slice.size < entry.hits.size
            return ToolRun(
                present(
                    format(slice, query, offset, entry.hits.size, hasMore),
                    entry.truncated,
                    budget.textChars,
                ),
                error = false,
            )
        }

        val cached = cache?.get(cacheKey, nowMs)
        if (offset > 0 && cached != null && offset < cached.hits.size) {
            val slice = cached.hits.drop(offset).take(effectiveCount)
            val hasMore = (offset + slice.size < cached.hits.size) || cached.hits.size >= effectiveCount
            return ToolRun(
                present(
                    format(slice, query, offset, totalKnown = null, hasMore = hasMore),
                    cached.truncated,
                    budget.textChars,
                ),
                error = false,
            )
        }

        val url = buildSearchUrl(config, query, effectiveCount, offset)
        val headers = buildSearchHeaders(config)
        val fetched = WebExchange.execute(
            WebCall(method = "GET", url = url, headers = headers, cancelled = cancelled),
            hop,
        )
        if (fetched.failure != null) return ToolRun(fetched.failure, error = true)
        if (fetched.status == 202 ||
            ((fetched.status == 403 || fetched.status == 429) &&
                isHtml(fetched.contentType, fetched.body) &&
                PageText.isChallengeHtml(fetched.body))
        ) {
            return ToolRun(
                "Search was blocked by a bot check (HTTP ${fetched.status}).",
                error = true,
                challengeUrl = url,
                challengeReason = "The search engine showed a CAPTCHA or bot check.",
            )
        }
        if (fetched.status !in 200..299) return ToolRun("Search failed (HTTP ${fetched.status}).", error = true)
        if (isHtml(fetched.contentType, fetched.body) && PageText.isChallengeHtml(fetched.body)) {
            return ToolRun(
                "Search was blocked by a bot check.",
                error = true,
                challengeUrl = url,
                challengeReason = "The search engine showed a CAPTCHA or bot check.",
            )
        }
        val allHits = parseEngineResults(config.engine, fetched.contentType, fetched.body, Int.MAX_VALUE)
        if (offset == 0 && allHits.isNotEmpty()) {
            cache?.put(cacheKey, allHits, fetched.truncated, nowMs)
        }
        val slice = allHits.take(effectiveCount)
        if (slice.isEmpty()) {
            return ToolRun(
                if (offset == 0) "No results on the search page." else "No more results for this query.",
                error = false,
            )
        }
        val hasMore = allHits.size > slice.size || slice.size >= effectiveCount
        return ToolRun(
            present(
                format(slice, query, offset, totalKnown = null, hasMore = hasMore),
                fetched.truncated,
                budget.textChars,
            ),
            error = false,
        )
    }

    fun searchFromHtml(
        arguments: String,
        html: String,
        budget: ResultCaps.Budget = ResultCaps.forWindow(0),
        config: WebSearchConfig = WebSearchConfig(),
        cache: WebSearchCache? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): ToolRun {
        val query = queryOf(arguments)
        if (query.isEmpty()) return ToolRun("Say what to look for.", error = true)
        if (PageText.isChallengeHtml(html)) {
            return ToolRun("The search page still shows a bot check.", error = false)
        }
        val offset = when (val parsed = SpokeToolRunner.nonNegativeInt(arguments, "offset")) {
            ParsedInt.Absent -> 0
            is ParsedInt.Ok -> parsed.value
            ParsedInt.Bad -> return ToolRun("offset starts at 0.", error = true)
        }
        val requestedCount = when (val parsed = SpokeToolRunner.positiveInt(arguments, "count", "limit")) {
            ParsedInt.Absent -> clampResults(config.maxResults)
            is ParsedInt.Ok -> clampResults(parsed.value)
            ParsedInt.Bad -> return ToolRun("count is a positive number.", error = true)
        }
        val effectiveCount = if (budget.webSnippets < MAX_RESULTS) {
            requestedCount.coerceAtMost(budget.webSnippets.coerceAtLeast(1))
        } else {
            requestedCount
        }
        val allHits = parseEngineResults(config.engine, "text/html", html, Int.MAX_VALUE)
        if (allHits.isEmpty()) return ToolRun("No results on the search page.", error = false)
        val cacheKey = WebSearchCache.Key(
            engine = config.engine,
            customUrl = if (config.engine == WebSearchEngine.CUSTOM) config.customUrl.trim() else "",
            normalizedQuery = query.trim().lowercase(),
        )
        cache?.put(cacheKey, allHits, truncated = false, nowMs = nowMs)
        val slice = allHits.drop(offset).take(effectiveCount)
        if (slice.isEmpty()) return ToolRun("No more results for this query.", error = false)
        val hasMore = offset + slice.size < allHits.size
        return ToolRun(
            present(
                format(slice, query, offset, allHits.size, hasMore),
                truncated = false,
                cap = budget.textChars,
            ),
            error = false,
        )
    }

    fun openPageFromHtml(
        requestedUrl: String,
        finalUrl: String,
        html: String,
        pages: PageCache? = null,
        chatId: String = "",
        now: ZonedDateTime = ZonedDateTime.now(),
        contextTokens: Int = 0,
    ): ToolRun {
        val requested = PageCache.normalize(requestedUrl)
        val normalizedFinal = PageCache.normalize(finalUrl.ifBlank { requestedUrl })
        val fragment = fragmentOf(requestedUrl)
        val read = PageText.read(html, normalizedFinal, strippedScriptBytes = 0)
        val text = when (read.kind) {
            PageKind.SHELL -> return ToolRun(refusal("requires_js", shellDetail(normalizedFinal), read.meta), error = false)
            PageKind.CHALLENGE -> {
                val detail = "The site returned a bot check. Do not open this address again. " + searchHint(normalizedFinal)
                return ToolRun(refusal("blocked", detail, read.meta), error = false)
            }
            PageKind.PAYWALL -> {
                val detail = "This page is behind a paywall. Do not open this address again. " + searchHint(normalizedFinal)
                return ToolRun(refusal("paywalled", detail, read.meta), error = false)
            }
            PageKind.TEXT -> read.text
        }
        if (text.isBlank()) return ToolRun("The page had no readable text.", error = false)
        val title = titleOf(text)
        val fetchedAt = now.toInstant().toEpochMilli()
        val page = if (pages != null && chatId.isNotBlank()) {
            pages.store(chatId, requested, normalizedFinal, title, text, fetchedAt, cut = false, bytes = -1L)
        } else {
            PageCache.Page(normalizedFinal, title, fetchedAt, fetchedAt, cut = false, text = text, bytes = -1L)
        }
        return ToolRun(render(page, contextTokens, now, fragment), error = false)
    }

    fun openPage(
        arguments: String,
        hop: WebHop,
        cancelled: () -> Boolean,
        pages: PageCache? = null,
        chatId: String = "",
        now: ZonedDateTime = ZonedDateTime.now(),
        contextTokens: Int = 0,
        fallback: WebHop? = null,
    ): ToolRun {
        val raw = urlOf(arguments) ?: return ToolRun("Say which address to open.", error = true)
        val refusal = WebAddress.refusal(raw)
        if (refusal != null) return ToolRun(refusal, error = true)
        val requested = PageCache.normalize(raw)
        val fragment = fragmentOf(raw)
        val refresh = refreshOf(arguments)
        val cached = if (!refresh && pages != null && chatId.isNotBlank()) {
            pages.fresh(chatId, requested, now)
        } else {
            null
        }
        val page = if (cached != null) {
            cached
        } else {
            when (val downloaded = download(requested, hop, fallback, cancelled, pages, chatId, now)) {
                is FetchedPage.Stop -> return downloaded.run
                is FetchedPage.Ready -> downloaded.page
            }
        }
        return ToolRun(render(page, contextTokens, now, fragment), error = false)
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
            if (found.extra > 0) lines.add(DocumentText.moreMatches(found.extra))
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
        val offset = when (val parsed = SpokeToolRunner.positiveInt(arguments, "offset", "offset_line")) {
            ParsedInt.Absent -> 1
            is ParsedInt.Ok -> parsed.value
            ParsedInt.Bad -> return ToolRun("offset starts at 1.", error = true)
        }
        val limits = DocumentText.limitsFor(contextTokens)
        val maxLines = when (val parsed = SpokeToolRunner.positiveInt(arguments, "limit", "max_lines")) {
            ParsedInt.Absent -> null
            is ParsedInt.Ok -> parsed.value
            ParsedInt.Bad -> return ToolRun("limit is a positive number.", error = true)
        }
        if (offset > lines.size) return ToolRun("That page ends before line $offset.", error = false)
        val span = if (maxLines == null) {
            DocumentText.section(lines, offset, limits.sectionLines, limits.readChars)
        } else {
            DocumentText.range(lines, offset, maxLines.coerceAtMost(limits.readLines), limits.readChars)
        }
        val header = DocumentText.header(page.url, span.start, span.end, lines.size, page.bytes)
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
        val note = if (isHtml(fetched.contentType, fetched.body)) "\n$HTML_HINT" else ""
        val text = if (fetched.body.isBlank()) head + note else "$head$note\n\n${fetched.body.trim()}"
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

    fun format(
        hits: List<SearchHit>,
        query: String,
        offset: Int,
        totalKnown: Int?,
        hasMore: Boolean,
    ): String {
        val base = format(hits)
        if (!hasMore) return base
        val nextOffset = offset + hits.size
        val range = if (totalKnown != null) {
            "Showing results ${offset + 1}-$nextOffset of $totalKnown."
        } else {
            "Showing results ${offset + 1}-$nextOffset."
        }
        return "$base\n$range For more results, call web_search with {\"query\": ${JSONObject.quote(query)}, \"offset\": $nextOffset}."
    }

    fun buildSearchUrl(
        config: WebSearchConfig,
        query: String,
        count: Int,
        offset: Int,
    ): String {
        val encodedQuery = URLEncoder.encode(query, Charsets.UTF_8.name())
        val safeCount = count.coerceAtLeast(1)
        val page = (offset / safeCount) + 1
        return when (config.engine) {
            WebSearchEngine.DUCKDUCKGO -> "$SEARCH_URL?q=$encodedQuery"
            WebSearchEngine.WIKIPEDIA ->
                "$WIKIPEDIA_API_URL?action=query&list=search&format=json&utf8=1" +
                    "&srsearch=$encodedQuery&srlimit=$safeCount&sroffset=$offset"
            WebSearchEngine.CUSTOM -> {
                val template = config.customUrl.trim()
                val hasQueryPlaceholder = template.contains("{query}")
                var resolved = template
                    .replace("{query}", encodedQuery)
                    .replace("{count}", safeCount.toString())
                    .replace("{offset}", offset.toString())
                    .replace("{page}", page.toString())
                if (!hasQueryPlaceholder) {
                    val separator = if (resolved.contains("?")) "&" else "?"
                    resolved = "$resolved${separator}q=$encodedQuery"
                }
                resolved
            }
        }
    }

    fun buildSearchHeaders(config: WebSearchConfig): Map<String, String> {
        if (config.engine == WebSearchEngine.WIKIPEDIA) {
            return mapOf(
                "User-Agent" to WIKIPEDIA_USER_AGENT,
                "Accept" to "application/json",
            )
        }
        if (config.engine != WebSearchEngine.CUSTOM || config.customHeaders.isEmpty()) {
            return NAVIGATION_HEADERS
        }
        val merged = LinkedHashMap<String, String>(NAVIGATION_HEADERS.size + config.customHeaders.size)
        val lowerToKey = HashMap<String, String>(NAVIGATION_HEADERS.size + config.customHeaders.size)
        for ((k, v) in NAVIGATION_HEADERS) {
            merged[k] = v
            lowerToKey[k.lowercase()] = k
        }
        for ((rawKey, rawVal) in config.customHeaders) {
            val key = rawKey.trim()
            if (!HEADER_NAME.matches(key) || key.length > 80) continue
            if (rawVal.length > 500 || rawVal.contains('\n') || rawVal.contains('\r')) continue
            val lower = key.lowercase()
            if (lower in DROPPED_HEADERS) continue
            lowerToKey.remove(lower)?.let { merged.remove(it) }
            merged[key] = rawVal
            lowerToKey[lower] = key
        }
        return merged
    }

    private fun parseEngineResults(
        engine: WebSearchEngine,
        contentType: String,
        body: String,
        maxResults: Int,
    ): List<SearchHit> = when (engine) {
        WebSearchEngine.DUCKDUCKGO -> parseResults(body, maxResults)
        WebSearchEngine.WIKIPEDIA -> parseWikipediaResults(body, maxResults)
        WebSearchEngine.CUSTOM -> parseCustomResults(contentType, body, maxResults)
    }

    fun parseWikipediaResults(json: String, maxResults: Int = MAX_RESULTS): List<SearchHit> {
        if (json.isBlank()) return emptyList()
        val array = runCatching { JSONObject(json) }
            .getOrNull()
            ?.optJSONObject("query")
            ?.optJSONArray("search")
            ?: return emptyList()
        val hits = ArrayList<SearchHit>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val title = obj.optString("title").replace(Regex("""\s+"""), " ").trim()
            if (title.isEmpty()) continue
            val encodedTitle = URLEncoder.encode(title.replace(' ', '_'), Charsets.UTF_8.name())
                .replace("+", "%20")
                .replace("%2F", "/")
            val url = "https://en.wikipedia.org/wiki/$encodedTitle"
            val snippet = clip(cleanInline(obj.optString("snippet")), SNIPPET_CAP)
            hits.add(SearchHit(clip(title, 160), snippet, url))
            if (hits.size >= maxResults) break
        }
        return hits
    }

    fun parseCustomResults(
        contentType: String,
        body: String,
        maxResults: Int = MAX_RESULTS,
    ): List<SearchHit> {
        val trimmed = body.trimStart()
        val looksJson = contentType.contains("json", ignoreCase = true) ||
            trimmed.startsWith("{") ||
            trimmed.startsWith("[")
        if (looksJson) {
            val jsonHits = parseJsonSearchResults(trimmed, maxResults)
            if (jsonHits.isNotEmpty() || contentType.contains("json", ignoreCase = true)) {
                return jsonHits
            }
        }
        val doc = Jsoup.parse(body)
        val searx = ArrayList<SearchHit>()
        for (item in doc.select("article.result")) {
            val anchor = item.selectFirst("h3 a, h4 a, a.url_header, a[href]") ?: continue
            val url = httpSearchUrl(anchor.attr("href")) ?: continue
            val title = anchor.text().replace(Regex("""\s+"""), " ").trim()
            if (title.isEmpty()) continue
            val snippet = item.selectFirst("p.content, .content, p")?.text()
                ?.replace(Regex("""\s+"""), " ")?.trim().orEmpty()
            searx.add(SearchHit(clip(title, 160), clip(snippet, SNIPPET_CAP), url))
            if (searx.size >= maxResults) return searx
        }
        if (searx.isNotEmpty()) return searx

        val ddg = parseResults(body, maxResults)
        if (ddg.isNotEmpty()) return ddg

        val fallback = ArrayList<SearchHit>()
        val seen = HashSet<String>()
        for (anchor in doc.select("a[href]")) {
            val url = httpSearchUrl(anchor.attr("href")) ?: continue
            val title = anchor.text().replace(Regex("""\s+"""), " ").trim()
            if (title.isEmpty() || !seen.add(url)) continue
            fallback.add(SearchHit(clip(title, 160), "", url))
            if (fallback.size >= maxResults) break
        }
        return fallback
    }

    private fun parseJsonSearchResults(raw: String, maxResults: Int): List<SearchHit> {
        val array = if (raw.startsWith("[")) {
            runCatching { org.json.JSONArray(raw) }.getOrNull()
        } else {
            val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
            root.optJSONArray("results")
                ?: root.optJSONObject("web")?.optJSONArray("results")
                ?: root.optJSONArray("organic")
                ?: root.optJSONArray("items")
        } ?: return emptyList()

        val hits = ArrayList<SearchHit>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val url = listOf("url", "link", "href")
                .firstNotNullOfOrNull { key -> obj.optString(key).trim().ifEmpty { null } }
                ?.let { httpSearchUrl(it) }
                ?: continue
            val title = listOf("title", "name")
                .firstNotNullOfOrNull { key -> obj.optString(key).trim().ifEmpty { null } }
                ?.replace(Regex("""\s+"""), " ")
                ?: url
            val snippet = listOf("snippet", "content", "description")
                .firstNotNullOfOrNull { key -> obj.optString(key).trim().ifEmpty { null } }
                ?.replace(Regex("""\s+"""), " ")
                .orEmpty()
            hits.add(SearchHit(clip(title, 160), clip(snippet, SNIPPET_CAP), url))
            if (hits.size >= maxResults) break
        }
        return hits
    }

    private fun httpSearchUrl(raw: String): String? {
        val trimmed = raw.trim()
        val lower = trimmed.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
        return trimmed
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
        headers = NAVIGATION_HEADERS,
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
        val sample = body.trimStart().take(300).lowercase()
        if (sample.startsWith("<!doctype html") || sample.startsWith("<html") ||
            sample.startsWith("<head") || sample.startsWith("<body")
        ) {
            return true
        }
        val tag = Regex("""^</?([a-z][a-z0-9]*)\b""").find(sample)?.groupValues?.get(1) ?: return false
        return tag in HTML_TAGS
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

    private fun needsFallback(fetched: WebFetched, read: PageRead?): Boolean {
        if (fetched.status == 401 || fetched.status == 403 || fetched.status == 429) return true
        if (fetched.status == 503 && isHtml(fetched.contentType, fetched.body)) return true
        return read != null && (read.kind == PageKind.SHELL || read.kind == PageKind.CHALLENGE)
    }

    private fun download(
        requested: String,
        hop: WebHop,
        fallback: WebHop?,
        cancelled: () -> Boolean,
        pages: PageCache?,
        chatId: String,
        now: ZonedDateTime,
    ): FetchedPage {
        val primary = WebExchange.execute(readCall(requested, cancelled).copy(filterPage = true), hop)
        if (primary.failure != null) return FetchedPage.Stop(ToolRun(primary.failure, error = true))
        val primaryUrl = PageCache.normalize(primary.url.ifBlank { requested })
        val primaryRead = if (
            primary.status in 200..299 && !storeRaw(primary.contentType) && isHtml(primary.contentType, primary.body)
        ) {
            PageText.read(primary.body, primaryUrl, primary.strippedScriptBytes)
        } else {
            null
        }
        val second = if (fallback != null && needsFallback(primary, primaryRead)) {
            WebExchange.execute(readCall(primaryUrl, cancelled).copy(filterPage = false), fallback)
                .takeIf { it.failure == null }
        } else {
            null
        }
        val fetched = second ?: primary
        val finalUrl = PageCache.normalize(fetched.url.ifBlank { requested })
        if (fetched.status == 401 || fetched.status == 403 || fetched.status == 429) {
            val htmlPage = isHtml(fetched.contentType, fetched.body)
            val meta = if (htmlPage) PageText.meta(fetched.body, finalUrl) else PageMeta()
            val detail = "The site refused this page (HTTP ${fetched.status}). Do not open this address again. " +
                searchHint(finalUrl)
            val hasChallenge = (fetched.status == 403 || fetched.status == 429) &&
                htmlPage &&
                PageText.isChallengeHtml(fetched.body)
            return FetchedPage.Stop(
                ToolRun(
                    refusal("blocked", detail, meta),
                    error = false,
                    challengeUrl = if (hasChallenge) finalUrl else "",
                    challengeReason = if (hasChallenge) "This site showed a CAPTCHA or bot check." else "",
                ),
            )
        }
        if (fetched.status !in 200..299) {
            return FetchedPage.Stop(ToolRun("The page failed (HTTP ${fetched.status}).", error = true))
        }
        if (!isReadable(fetched.contentType, fetched.body)) {
            return FetchedPage.Stop(ToolRun("This page is not readable text.", error = true))
        }
        val text = if (storeRaw(fetched.contentType)) {
            fetched.body.trim()
        } else if (isHtml(fetched.contentType, fetched.body)) {
            val read = if (second == null && primaryRead != null) {
                primaryRead
            } else {
                PageText.read(fetched.body, finalUrl, fetched.strippedScriptBytes)
            }
            when (read.kind) {
                PageKind.SHELL -> return FetchedPage.Stop(ToolRun(refusal("requires_js", shellDetail(finalUrl), read.meta), error = false))
                PageKind.CHALLENGE -> {
                    val detail = "The site returned a bot check. Do not open this address again. " + searchHint(finalUrl)
                    return FetchedPage.Stop(
                        ToolRun(
                            refusal("blocked", detail, read.meta),
                            error = false,
                            challengeUrl = finalUrl,
                            challengeReason = "This site showed a CAPTCHA or bot check.",
                        ),
                    )
                }
                PageKind.PAYWALL -> {
                    val detail = "This page is behind a paywall. Do not open this address again. " + searchHint(finalUrl)
                    return FetchedPage.Stop(ToolRun(refusal("paywalled", detail, read.meta), error = false))
                }
                PageKind.TEXT -> read.text
            }
        } else {
            fetched.body.trim()
        }
        if (text.isBlank()) return FetchedPage.Stop(ToolRun("The page had no readable text.", error = false))
        val title = titleOf(text)
        val fetchedAt = now.toInstant().toEpochMilli()
        val page = if (pages != null && chatId.isNotBlank()) {
            pages.store(
                chatId,
                requested,
                finalUrl,
                title,
                text,
                fetchedAt,
                fetched.truncated,
                fetched.contentBytes,
            )
        } else {
            PageCache.Page(
                finalUrl,
                title,
                fetchedAt,
                fetchedAt,
                fetched.truncated,
                text,
                fetched.contentBytes,
            )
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

    private fun render(page: PageCache.Page, contextTokens: Int, now: ZonedDateTime, fragment: String): String {
        val lines = DocumentText.linesOf(page.text)
        val limits = DocumentText.limitsFor(contextTokens)
        val found = headingAnchor(lines, fragment)
        val start = if (found == 0) 1 else found
        val chars = minOf(PREVIEW_CHARS, limits.sectionChars)
        val section = DocumentText.range(lines, start, PREVIEW_LINES, chars)
        val headings = headingIndex(lines)
        val complete = when {
            start == 1 && covers(section, lines, page.cut) -> "\nThis page is complete."
            page.cut -> "\nThis download was cut."
            else -> ""
        }
        val located = when {
            fragment.isNotEmpty() && found == 0 -> "No section matches #$fragment.\n"
            found > 1 -> "Opened at #$fragment.\n"
            else -> ""
        }
        return buildString {
            append("Title: ").append(page.title).append('\n')
            append("Lines: ").append(lines.size).append('\n')
            if (page.bytes > 0L) {
                append("Size: ").append(page.bytes).append(" bytes\n")
            }
            append("Fetched: ").append(format(page.fetchedAt, now)).append('\n')
            append("refresh true downloads this page again.\n")
            append("Headings:\n")
            append(if (headings.isEmpty()) "none" else headings.joinToString("\n"))
            append("\n\n")
            append(located)
            append(section.text)
            append(complete)
        }
    }

    /**
     * Markdown headings fill the index. A line inside a fenced block does not.
     * A front page has none, so its `Headline (url)` lines fill the index instead.
     */
    private fun headingIndex(lines: List<String>): List<String> {
        val markdown = ArrayList<String>()
        var fence = false
        for ((index, line) in lines.withIndex()) {
            if (line.startsWith("```")) {
                fence = !fence
                continue
            }
            if (!fence && HEADING.containsMatchIn(line)) markdown.add("${index + 1}: $line")
        }
        if (markdown.isNotEmpty()) return markdown
        val stories = lines.mapIndexedNotNull { index, line ->
            if (STORY_LINE.matches(line)) "${index + 1}: $line" else null
        }
        return if (stories.size >= STORY_INDEX) stories else emptyList()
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

    /** 0 when [fragment] names no heading. 1 when the address has no fragment. */
    private fun headingAnchor(lines: List<String>, fragment: String): Int {
        val want = PageText.slug(fragment)
        if (want.isEmpty()) return 1
        var fence = false
        for ((index, line) in lines.withIndex()) {
            if (line.startsWith("```")) {
                fence = !fence
                continue
            }
            if (fence || !HEADING.containsMatchIn(line)) continue
            val text = line.dropWhile { it == '#' }.trim()
            if (PageText.slug(text) == want) return index + 1
        }
        return 0
    }

    private fun fragmentOf(raw: String): String {
        val hash = raw.trim().substringAfter('#', "")
        if (hash.isEmpty()) return ""
        return runCatching { URLDecoder.decode(hash, Charsets.UTF_8.name()) }.getOrDefault(hash).trim()
    }

    private fun storeRaw(contentType: String): Boolean {
        val type = contentType.lowercase().substringBefore(';').trim()
        return type == "text/plain" || type == "text/markdown" || type == "text/x-markdown" ||
            type == "application/json" || type.endsWith("+json")
    }

    private fun searchHint(url: String): String {
        val uri = runCatching { URI(url) }.getOrNull()
        val host = uri?.host?.removePrefix("www.").orEmpty()
        if (host.isEmpty()) return "Call web_search for the topic."
        val path = uri?.rawPath.orEmpty().trimEnd('/')
        val site = if (path.isEmpty()) host else host + path
        return "Call web_search for the topic or for site:$site."
    }

    private fun shellDetail(url: String): String =
        "This page is a JavaScript app. The download has no article text. Do not open this address again. " +
            searchHint(url)

    private fun refusal(kind: String, detail: String, meta: PageMeta): String = buildString {
        append("status: ").append(kind).append('\n')
        if (meta.title.isNotEmpty()) append("Title: ").append(meta.title).append('\n')
        if (meta.description.isNotEmpty()) append("Description: ").append(meta.description).append('\n')
        if (meta.feed.isNotEmpty()) append("Feed: ").append(meta.feed).append('\n')
        append(detail)
    }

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

    private sealed class FetchedPage {
        data class Ready(val page: PageCache.Page) : FetchedPage()
        data class Stop(val run: ToolRun) : FetchedPage()
    }

    private sealed class Loaded {
        data class Ok(val page: PageCache.Page) : Loaded()
        data class Fail(val message: String) : Loaded()
    }
}
