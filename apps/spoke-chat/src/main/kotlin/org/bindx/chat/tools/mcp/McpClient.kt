package org.bindx.chat.tools.mcp

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.charset.Charset
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import org.bindx.chat.tools.ResultCaps
import org.bindx.chat.tools.ToolRun
import org.json.JSONArray
import org.json.JSONObject

/** Raw HTTP POST response returned by [McpHttpTransport]. */
internal data class McpHttpResponse(
    val code: Int,
    val contentType: String,
    val sessionId: String?,
    val location: String?,
    val body: String,
)

/** Single-hop HTTP POST transport seam for MCP JSON-RPC calls. */
internal fun interface McpHttpTransport {
    fun post(
        url: String,
        headers: Map<String, String>,
        jsonBody: String,
    ): McpHttpResponse
}

/**
 * Production [McpHttpTransport] backed by [HttpURLConnection].
 * Disables automatic redirects (`instanceFollowRedirects = false`) so every hop is checked
 * through [McpAddressPolicy] before opening a socket.
 */
internal class HttpMcpTransport(
    private val validateTarget: (String) -> Unit = { url ->
        McpAddressPolicy.validate(url).getOrThrow()
    },
) : McpHttpTransport {
    override fun post(
        url: String,
        headers: Map<String, String>,
        jsonBody: String,
    ): McpHttpResponse {
        validateTarget(url)
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = McpJsonRpcClient.CONNECT_TIMEOUT_MS
            conn.readTimeout = McpJsonRpcClient.READ_TIMEOUT_MS
            conn.requestMethod = "POST"
            conn.doOutput = true
            setDefaultHeaderIfAbsent(conn, headers, "Content-Type", "application/json")
            setDefaultHeaderIfAbsent(conn, headers, "Accept", "application/json, text/event-stream")
            setDefaultHeaderIfAbsent(conn, headers, "User-Agent", "BindX-Spoke-Chat/1.0")
            headers.forEach { (key, value) -> conn.setRequestProperty(key, value) }
            conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val contentType = conn.contentType.orEmpty()
            val sessionId = conn.getHeaderField(HEADER_SESSION_ID)
            val location = conn.getHeaderField("Location")
            if (code in 300..399) {
                return McpHttpResponse(
                    code = code,
                    contentType = contentType,
                    sessionId = sessionId,
                    location = location,
                    body = "",
                )
            }
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val body = if (stream == null) {
                ""
            } else {
                val (bytes, truncated) = readCapped(stream, McpJsonRpcClient.MAX_RESPONSE_BYTES)
                if (truncated) {
                    throw IOException("MCP server response exceeded 512 KB limit.")
                }
                String(bytes, charsetOf(contentType))
            }
            return McpHttpResponse(
                code = code,
                contentType = contentType,
                sessionId = sessionId,
                location = location,
                body = body,
            )
        } finally {
            conn.disconnect()
        }
    }

    /** Executes an HTTP POST validating initial URL and up to 3 redirect hops against [webAccess]. */
    fun post(
        url: String,
        headers: Map<String, String>,
        jsonBody: String,
        webAccess: Boolean,
    ): McpHttpResponse = McpJsonRpcClient.postWithRedirects(url, headers, jsonBody, webAccess, this)

    private fun setDefaultHeaderIfAbsent(
        conn: HttpURLConnection,
        headers: Map<String, String>,
        name: String,
        value: String,
    ) {
        if (!headers.keys.any { it.equals(name, ignoreCase = true) }) {
            conn.setRequestProperty(name, value)
        }
    }

    private fun readCapped(stream: InputStream, cap: Int): Pair<ByteArray, Boolean> {
        stream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (out.size() < cap) {
                val n = input.read(buf, 0, minOf(buf.size, cap - out.size()))
                if (n < 0) return out.toByteArray() to false
                out.write(buf, 0, n)
            }
            val extra = input.read()
            return out.toByteArray() to (extra >= 0)
        }
    }

    private fun charsetOf(contentType: String): Charset {
        val match = Regex("""(?i)charset=([^;\s]+)""").find(contentType) ?: return Charsets.UTF_8
        val name = match.groupValues[1].trim('"', '\'')
        return runCatching { Charset.forName(name) }.getOrDefault(Charsets.UTF_8)
    }

    companion object {
        const val HEADER_SESSION_ID = "Mcp-Session-Id"
    }
}

/** One tool discovered via MCP `tools/list`. */
internal data class McpDiscoveredTool(
    val remoteName: String,
    val description: String,
    val inputSchemaJson: String,
)

/** Handshake result returned by [McpJsonRpcClient.connectAndListTools]. */
internal data class McpConnectResult(
    val sessionId: String?,
    val tools: List<McpDiscoveredTool>,
)

/**
 * MCP Streamable HTTP JSON-RPC 2.0 client (`SPOKE-17`).
 * Runs exclusively inside Spoke Chat, never inside the daemon (`SEC-01`).
 */
internal class McpJsonRpcClient(
    private val transport: McpHttpTransport = HttpMcpTransport(),
) {
    private val nextRequestId = AtomicInteger(1)

    /** Performs `initialize`, best-effort `notifications/initialized`, and paginated `tools/list`. */
    fun connectAndListTools(
        server: McpServerConfig,
        webAccess: Boolean,
    ): Result<McpConnectResult> = runCatching {
        ensureAllowed(server.url, webAccess)
        val initId = nextRequestId.getAndIncrement()
        val initBody = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", initId)
            .put("method", "initialize")
            .put(
                "params",
                JSONObject()
                    .put("protocolVersion", PROTOCOL_VERSION)
                    .put("capabilities", JSONObject())
                    .put(
                        "clientInfo",
                        JSONObject()
                            .put("name", "BindX Spoke Chat")
                            .put("version", "1.0"),
                    ),
            )
            .toString()
        val initResponse = postWithRedirects(
            url = server.url,
            headers = emptyMap(),
            jsonBody = initBody,
            webAccess = webAccess,
            transport = transport,
        )
        parseJsonRpcResult(initResponse, initId)
        var sessionId = initResponse.sessionId?.trim()?.takeIf { it.isNotEmpty() }

        val notifBody = JSONObject()
            .put("jsonrpc", "2.0")
            .put("method", "notifications/initialized")
            .toString()
        val notifResponse = try {
            postWithRedirects(
                url = server.url,
                headers = sessionHeaders(sessionId),
                jsonBody = notifBody,
                webAccess = webAccess,
                transport = transport,
            )
        } catch (e: McpPolicyViolationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (sessionId == null && notifResponse != null) {
            sessionId = notifResponse.sessionId?.trim()?.takeIf { it.isNotEmpty() }
        }

        val discovered = LinkedHashMap<String, McpDiscoveredTool>()
        val seenCursors = HashSet<String>()
        var cursor: String? = null
        for (page in 0 until MAX_LIST_PAGES) {
            val listId = nextRequestId.getAndIncrement()
            val params = JSONObject()
            if (cursor != null) params.put("cursor", cursor)
            val listBody = JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", listId)
                .put("method", "tools/list")
                .put("params", params)
                .toString()
            val listResponse = postWithRedirects(
                url = server.url,
                headers = sessionHeaders(sessionId),
                jsonBody = listBody,
                webAccess = webAccess,
                transport = transport,
            )
            val result = parseJsonRpcResult(listResponse, listId)
            val toolsArray = result.optJSONArray("tools")
            if (toolsArray != null) {
                for (i in 0 until toolsArray.length()) {
                    val toolObj = toolsArray.optJSONObject(i) ?: continue
                    val remoteName = toolObj.optString("name").trim()
                    if (remoteName.isEmpty()) continue
                    val description = toolObj.optString("description").trim()
                        .ifEmpty { toolObj.optString("title").trim() }
                    val schema = normalizeInputSchema(toolObj.optJSONObject("inputSchema"))
                    discovered.putIfAbsent(
                        remoteName,
                        McpDiscoveredTool(
                            remoteName = remoteName,
                            description = description,
                            inputSchemaJson = schema,
                        ),
                    )
                }
            }
            val next = if (result.has("nextCursor") && !result.isNull("nextCursor")) {
                result.optString("nextCursor", "").trim().takeIf { it.isNotEmpty() }
            } else {
                null
            }
            if (next == null || !seenCursors.add(next)) break
            cursor = next
        }
        McpConnectResult(
            sessionId = sessionId,
            tools = discovered.values.toList(),
        )
    }

    /** Executes one `tools/call` request after re-validating [server] against [webAccess]. */
    fun callTool(
        server: McpServerConfig,
        sessionId: String?,
        remoteToolName: String,
        argumentsJson: String,
        webAccess: Boolean,
        contextTokens: Int,
    ): ToolRun {
        val policyError = runCatching { ensureAllowed(server.url, webAccess) }.exceptionOrNull()
        if (policyError != null) {
            return ToolRun(
                text = policyError.message ?: McpAddressPolicy.WEB_ACCESS_REQUIRED,
                error = true,
            )
        }
        val trimmedArgs = argumentsJson.ifBlank { "{}" }.trim()
        val argsObj = if (trimmedArgs.startsWith("{")) {
            runCatching { JSONObject(trimmedArgs) }.getOrNull()
        } else {
            null
        }
        if (argsObj == null) {
            return ToolRun(
                text = "Invalid JSON arguments for tool '$remoteToolName'.",
                error = true,
            )
        }
        return try {
            val callId = nextRequestId.getAndIncrement()
            val callBody = JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", callId)
                .put("method", "tools/call")
                .put(
                    "params",
                    JSONObject()
                        .put("name", remoteToolName)
                        .put("arguments", argsObj),
                )
                .toString()
            val response = postWithRedirects(
                url = server.url,
                headers = sessionHeaders(sessionId),
                jsonBody = callBody,
                webAccess = webAccess,
                transport = transport,
            )
            val result = parseJsonRpcResult(response, callId)
            val isError = result.optBoolean("isError", false)
            val rawText = extractToolResultText(result, remoteToolName, isError)
            val clipped = ResultCaps.forWindow(contextTokens).clip(rawText)
            ToolRun(text = clipped, error = isError)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolRun(
                text = safeErrorDetail(e, "MCP tool call failed."),
                error = true,
            )
        }
    }

    private fun extractToolResultText(
        result: JSONObject,
        remoteToolName: String,
        isError: Boolean,
    ): String {
        val content = result.optJSONArray("content")
        val textParts = ArrayList<String>()
        if (content != null) {
            for (i in 0 until content.length()) {
                val item = content.optJSONObject(i) ?: continue
                val type = item.optString("type").trim()
                if (type == "text" || (type.isEmpty() && item.has("text"))) {
                    textParts.add(item.optString("text"))
                }
            }
        }
        if (textParts.isNotEmpty()) {
            return textParts.joinToString("\n")
        }
        val fallbackText = result.optString("text").trim()
        if (fallbackText.isNotEmpty()) return fallbackText
        if (isError && content?.length() == 0) {
            return "MCP tool '$remoteToolName' returned an error."
        }
        return result.toString()
    }

    private fun parseJsonRpcResult(response: McpHttpResponse, expectedId: Int): JSONObject {
        val payloads = parsePayloads(response.contentType, response.body)
        val matched = selectPayload(payloads, expectedId)
        if (matched != null && matched.has("error") && !matched.isNull("error")) {
            val errObj = matched.optJSONObject("error")
            val message = errObj?.optString("message")?.trim().orEmpty()
            val detail = message.ifEmpty { matched.opt("error")?.toString().orEmpty() }
            throw IOException(detail.ifEmpty { "MCP server returned a JSON-RPC error." })
        }
        if (response.code !in 200..299) {
            throw IOException("MCP server returned HTTP ${response.code}.")
        }
        val payload = matched
            ?: throw IOException("Invalid MCP JSON-RPC response.")
        return payload.optJSONObject("result")
            ?: throw IOException("Invalid MCP JSON-RPC response: missing result.")
    }

    private fun parsePayloads(contentType: String, body: String): List<JSONObject> {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return emptyList()
        val isSse = contentType.lowercase().substringBefore(';').trim() == "text/event-stream" ||
            (!trimmed.startsWith("{") && !trimmed.startsWith("[") && hasSseDataLine(trimmed))
        if (isSse) {
            return parseSsePayloads(body)
        }
        return parseJsonPayloads(trimmed)
    }

    private fun hasSseDataLine(body: String): Boolean =
        body.lineSequence().any { it.startsWith("data:") }

    private fun parseSsePayloads(body: String): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        val dataLines = ArrayList<String>()
        fun flushEvent() {
            if (dataLines.isEmpty()) return
            val raw = dataLines.joinToString("\n").trim()
            dataLines.clear()
            if (raw.isNotEmpty() && raw != "[DONE]") {
                out.addAll(parseJsonPayloads(raw))
            }
        }
        for (rawLine in body.lineSequence()) {
            val line = rawLine.trimEnd('\r')
            if (line.isEmpty()) {
                flushEvent()
            } else if (line.startsWith("data:")) {
                val value = line.removePrefix("data:")
                dataLines.add(if (value.startsWith(" ")) value.substring(1) else value)
            }
        }
        flushEvent()
        return out
    }

    private fun parseJsonPayloads(raw: String): List<JSONObject> {
        if (raw.startsWith("{")) {
            val obj = runCatching { JSONObject(raw) }.getOrNull()
            return if (obj != null) listOf(obj) else emptyList()
        }
        if (raw.startsWith("[")) {
            val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
            val out = ArrayList<JSONObject>(arr.length())
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let(out::add)
            }
            return out
        }
        return emptyList()
    }

    private fun selectPayload(payloads: List<JSONObject>, expectedId: Int): JSONObject? {
        if (payloads.isEmpty()) return null
        val exact = payloads.firstOrNull { obj ->
            val hasOutcome = obj.has("result") || (obj.has("error") && !obj.isNull("error"))
            if (!hasOutcome || !obj.has("id") || obj.isNull("id")) {
                false
            } else {
                val idVal = obj.opt("id")
                (idVal is Number && idVal.toInt() == expectedId) || idVal?.toString() == expectedId.toString()
            }
        }
        if (exact != null) return exact
        return payloads.firstOrNull { it.has("result") || (it.has("error") && !it.isNull("error")) }
    }

    private fun normalizeInputSchema(schema: JSONObject?): String {
        if (schema == null) return DEFAULT_INPUT_SCHEMA
        val copy = JSONObject(schema.toString())
        if (copy.optString("type").isBlank()) {
            copy.put("type", "object")
        }
        if (copy.optString("type") == "object" && !copy.has("properties")) {
            copy.put("properties", JSONObject())
        }
        return copy.toString()
    }

    private fun sessionHeaders(sessionId: String?): Map<String, String> =
        if (sessionId.isNullOrBlank()) emptyMap() else mapOf(HttpMcpTransport.HEADER_SESSION_ID to sessionId)

    private fun safeErrorDetail(error: Exception, fallback: String): String {
        val raw = error.message?.lineSequence()?.firstOrNull()?.trim().orEmpty()
        return raw.ifEmpty { fallback }.take(200)
    }

    private class McpPolicyViolationException(message: String) : IllegalStateException(message)

    companion object {
        const val PROTOCOL_VERSION = "2025-03-26"
        const val MAX_REDIRECTS = 3
        const val MAX_LIST_PAGES = 16
        const val CONNECT_TIMEOUT_MS = 8_000
        const val READ_TIMEOUT_MS = 15_000
        const val MAX_RESPONSE_BYTES = 512 * 1024
        private const val DEFAULT_INPUT_SCHEMA = """{"type":"object","properties":{}}"""
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

        private fun ensureAllowed(url: String, webAccess: Boolean) {
            val check = McpAddressPolicy.validate(url).getOrElse { err ->
                throw McpPolicyViolationException(
                    err.message ?: McpAddressPolicy.PUBLIC_HTTPS_REQUIRED,
                )
            }
            if (check.requiresWebAccess && !webAccess) {
                throw McpPolicyViolationException(McpAddressPolicy.WEB_ACCESS_REQUIRED)
            }
        }

        /**
         * Posts [jsonBody] to [url], validating the initial URL and up to [MAX_REDIRECTS]
         * redirect targets via [McpAddressPolicy] before opening any socket.
         */
        fun postWithRedirects(
            url: String,
            headers: Map<String, String>,
            jsonBody: String,
            webAccess: Boolean,
            transport: McpHttpTransport,
        ): McpHttpResponse {
            var currentUrl = url
            var redirects = 0
            while (true) {
                ensureAllowed(currentUrl, webAccess)
                val response = transport.post(currentUrl, headers, jsonBody)
                if (response.code !in REDIRECT_CODES) {
                    return response
                }
                if (redirects >= MAX_REDIRECTS) {
                    throw IOException("MCP server redirected too many times.")
                }
                val location = response.location?.trim().orEmpty()
                if (location.isEmpty()) {
                    throw IOException("MCP server redirected without a Location header.")
                }
                val nextUrl = runCatching { URI(currentUrl).resolve(location).toString() }.getOrNull()
                    ?: throw IOException("MCP server redirected to an invalid URL.")
                currentUrl = nextUrl
                redirects++
            }
        }
    }
}
