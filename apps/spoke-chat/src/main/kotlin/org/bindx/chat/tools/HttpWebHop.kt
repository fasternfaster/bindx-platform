package org.bindx.chat.tools

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.Charset
import kotlinx.coroutines.CancellationException

/** One HTTP hop from Spoke. Redirects stay in [WebExchange] so each address is checked. */
internal object HttpWebHop : WebHop {
    const val CONNECT_MS = 8_000
    const val READ_MS = 15_000

    override fun hop(call: WebCall): WebHopResult {
        if (call.cancelled()) throw CancellationException()
        val conn = URL(call.url).openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = CONNECT_MS
            conn.readTimeout = READ_MS
            conn.requestMethod = call.method
            if (!call.headers.keys.any { it.equals("User-Agent", ignoreCase = true) }) {
                conn.setRequestProperty("User-Agent", WebTools.USER_AGENT)
            }
            call.headers.forEach { (name, value) -> conn.setRequestProperty(name, value) }
            val payload = call.body
            if (payload != null && call.method != "GET" && call.method != "HEAD") {
                conn.doOutput = true
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            }
            val status = conn.responseCode
            val location = conn.getHeaderField("Location")
            val retryAfter = conn.getHeaderField("Retry-After")
            val type = conn.contentType.orEmpty()
            val contentBytes = conn.contentLengthLong
            if (call.method == "HEAD" || status in 300..399) {
                return WebHopResult(
                    status = status,
                    contentType = type,
                    location = location,
                    contentBytes = contentBytes,
                    retryAfter = retryAfter,
                )
            }
            val stream = if (status >= 400) conn.errorStream else conn.inputStream
            if (stream == null) {
                return WebHopResult(
                    status = status,
                    contentType = type,
                    location = location,
                    retryAfter = retryAfter,
                )
            }
            val charset = charsetOf(type)
            val read = if (call.filterPage) {
                val filtered = PageBytes.read(stream, call.cancelled, charset)
                WebHopResult(
                    status = status,
                    contentType = type,
                    body = filtered.html,
                    location = location,
                    truncated = filtered.truncated,
                    contentBytes = contentBytes,
                    strippedScriptBytes = filtered.strippedScriptBytes,
                    retryAfter = retryAfter,
                )
            } else {
                val capped = readCapped(stream, call.cancelled, WebTools.DOWNLOAD_CAP)
                WebHopResult(
                    status = status,
                    contentType = type,
                    body = String(capped.bytes, charset),
                    location = location,
                    truncated = capped.truncated,
                    contentBytes = contentBytes,
                    retryAfter = retryAfter,
                )
            }
            return read
        } finally {
            conn.disconnect()
        }
    }

    private data class Capped(val bytes: ByteArray, val truncated: Boolean)

    private fun readCapped(stream: InputStream, cancelled: () -> Boolean, cap: Int): Capped {
        stream.use {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (out.size() < cap) {
                if (cancelled()) throw CancellationException()
                val n = it.read(buf, 0, minOf(buf.size, cap - out.size()))
                if (n < 0) return Capped(out.toByteArray(), truncated = false)
                out.write(buf, 0, n)
            }
            if (cancelled()) throw CancellationException()
            val extra = it.read()
            return Capped(out.toByteArray(), truncated = extra >= 0)
        }
    }

    private fun charsetOf(contentType: String): Charset {
        val match = Regex("""(?i)charset=([^;\s]+)""").find(contentType) ?: return Charsets.UTF_8
        val name = match.groupValues[1].trim('"', '\'')
        return runCatching { Charset.forName(name) }.getOrDefault(Charsets.UTF_8)
    }
}
