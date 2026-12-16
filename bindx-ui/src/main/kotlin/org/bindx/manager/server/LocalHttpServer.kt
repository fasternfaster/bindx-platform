package org.bindx.manager.server

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class HttpRequest(
    val method: String,
    val rawPath: String,
    val path: String,
    val query: String?,
    val headers: Map<String, String>,
    val body: ByteArray,
) {
    fun header(name: String): String? = headers[name.lowercase(Locale.US)]
}

sealed class HttpResult {
    data class Buffered(
        val statusCode: Int,
        val contentType: String = "application/json; charset=utf-8",
        val body: ByteArray = ByteArray(0),
        val extraHeaders: Map<String, String> = emptyMap(),
    ) : HttpResult() {
        companion object {
            fun json(
                statusCode: Int,
                json: String,
                extraHeaders: Map<String, String> = emptyMap(),
            ) = Buffered(
                statusCode = statusCode,
                contentType = "application/json; charset=utf-8",
                body = json.toByteArray(Charsets.UTF_8),
                extraHeaders = extraHeaders,
            )

            fun text(
                statusCode: Int,
                text: String,
                extraHeaders: Map<String, String> = emptyMap(),
            ) = Buffered(
                statusCode = statusCode,
                contentType = "text/plain; charset=utf-8",
                body = text.toByteArray(Charsets.UTF_8),
                extraHeaders = extraHeaders,
            )

            fun openAiError(
                statusCode: Int,
                message: String,
                type: String = "invalid_request_error",
                code: String? = null,
            ): Buffered {
                val escapedMsg = message.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
                val codeJson = if (code != null) "\"$code\"" else "null"
                return json(
                    statusCode = statusCode,
                    json = """{"error":{"message":"$escapedMsg","type":"$type","param":null,"code":$codeJson}}""",
                )
            }
        }
    }

    /**
     * Streams response body directly to the client socket using HTTP/1.1 chunked transfer encoding.
     * Throwing IOException inside [streamBody] indicates client disconnect.
     */
    data class Streaming(
        val statusCode: Int = 200,
        val contentType: String,
        val extraHeaders: Map<String, String> = emptyMap(),
        val streamBody: suspend (ChunkedWriter) -> Unit,
    ) : HttpResult()
}

class ChunkedWriter(private val out: OutputStream) {
    fun write(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        val header = "${Integer.toHexString(bytes.size)}\r\n".toByteArray(Charsets.US_ASCII)
        out.write(header)
        out.write(bytes)
        out.write(CRLF)
        out.flush()
    }

    fun writeUtf8(text: String) {
        write(text.toByteArray(Charsets.UTF_8))
    }

    fun writeSseData(jsonPayload: String) {
        writeUtf8("data: $jsonPayload\n\n")
    }

    fun writeSseEvent(event: String, jsonPayload: String) {
        writeUtf8("event: $event\ndata: $jsonPayload\n\n")
    }

    internal fun finish() {
        out.write(FINAL_CHUNK)
        out.flush()
    }

    companion object {
        private val CRLF = "\r\n".toByteArray(Charsets.US_ASCII)
        private val FINAL_CHUNK = "0\r\n\r\n".toByteArray(Charsets.US_ASCII)
    }
}

fun interface HttpRouter {
    suspend fun route(request: HttpRequest): HttpResult
}

/**
 * Lightweight coroutine-backed HTTP/1.1 + HTTPS/TLS server for BindX Manager (SEC-08.1).
 */
class LocalHttpServer(
    private val bindAddress: String,
    private val port: Int,
    private val sslContext: SSLContext?,
    private val serverInstanceId: String,
    private val router: HttpRouter = HttpRouter {
        HttpResult.Buffered.openAiError(404, "Not found: ${it.path}", type = "not_found_error")
    },
    private val onActiveConnectionsChanged: (Int) -> Unit = {},
    private val onRequestStarted: (method: String, path: String, bodyBytes: Int) -> Long = { _, _, _ -> 0L },
    private val onRequestCompleted: (requestLogId: Long, method: String, path: String, statusCode: Int, durationMs: Long, detail: String?) -> Unit =
        { _, _, _, _, _, _ -> },
) {
    private var serverSocket: ServerSocket? = null
    private var scope: CoroutineScope? = null
    private var acceptJob: Job? = null
    private val activeConnections = AtomicInteger(0)

    val actualPort: Int
        get() = serverSocket?.localPort ?: port

    val isRunning: Boolean
        get() = serverSocket?.let { !it.isClosed } == true

    fun start() {
        if (isRunning) return
        val addr = InetAddress.getByName(bindAddress)
        val socket = if (sslContext != null) {
            (sslContext.serverSocketFactory.createServerSocket(port, 50, addr) as SSLServerSocket).apply {
                reuseAddress = true
                enabledProtocols = supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }
                    .ifEmpty { supportedProtocols.toList() }
                    .toTypedArray()
            }
        } else {
            ServerSocket(port, 50, addr).apply {
                reuseAddress = true
            }
        }
        serverSocket = socket
        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = serverScope
        acceptJob = serverScope.launch {
            while (isActive && !socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: SocketException) {
                    break
                } catch (_: IOException) {
                    if (socket.isClosed) break
                    continue
                }
                serverScope.launch {
                    handleClient(client)
                }
            }
        }
    }

    fun stop() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptJob?.cancel()
        acceptJob = null
        scope?.cancel()
        scope = null
        activeConnections.set(0)
        onActiveConnectionsChanged(0)
    }

    private suspend fun handleClient(socket: Socket) {
        val count = activeConnections.incrementAndGet()
        onActiveConnectionsChanged(count)
        try {
            socket.soTimeout = SOCKET_READ_TIMEOUT_MS
            val input = BufferedInputStream(socket.getInputStream())
            val output = BufferedOutputStream(socket.getOutputStream())
            val request = readHttpRequest(input) ?: return

            val startedMs = System.currentTimeMillis()
            val reqLogId = onRequestStarted(request.method, request.path, request.body.size)
            val result = try {
                handleBuiltInOrRoute(request)
            } catch (t: Throwable) {
                HttpResult.Buffered.openAiError(
                    statusCode = 500,
                    message = t.message ?: t.javaClass.simpleName,
                    type = "server_error",
                )
            }
            val statusCode = when (result) {
                is HttpResult.Buffered -> result.statusCode
                is HttpResult.Streaming -> result.statusCode
            }
            val detail = when (result) {
                is HttpResult.Buffered -> if (result.statusCode >= 400) {
                    result.body.toString(Charsets.UTF_8).take(180)
                } else {
                    null
                }
                is HttpResult.Streaming -> "stream"
            }
            var streamErr: String? = null
            try {
                writeHttpResult(output, request, result)
            } catch (io: IOException) {
                streamErr = io.message
                throw io
            } catch (t: Throwable) {
                streamErr = t.message ?: t.javaClass.simpleName
            } finally {
                val elapsed = (System.currentTimeMillis() - startedMs).coerceAtLeast(0L)
                val finalStatus = if (streamErr != null && statusCode < 400) 500 else statusCode
                onRequestCompleted(reqLogId, request.method, request.path, finalStatus, elapsed, streamErr ?: detail)
            }
        } catch (_: IOException) {
            // Client disconnected or socket closed during read/write
        } catch (_: Throwable) {
            // Never crash the server process on a malformed request or handler exception
        } finally {
            runCatching { socket.close() }
            val remaining = activeConnections.decrementAndGet().coerceAtLeast(0)
            onActiveConnectionsChanged(remaining)
        }
    }

    private suspend fun handleBuiltInOrRoute(request: HttpRequest): HttpResult {
        val instanceHeaders = buildMap {
            put(HEADER_INSTANCE_ID, serverInstanceId)
            request.header(HEADER_PROBE_NONCE)?.let { nonce ->
                if (nonce.isNotBlank() && nonce.length <= 128) {
                    put(HEADER_PROBE_NONCE, nonce)
                }
            }
        }

        if (request.method == "OPTIONS") {
            return HttpResult.Buffered(
                statusCode = 204,
                contentType = "text/plain; charset=utf-8",
                body = ByteArray(0),
                extraHeaders = instanceHeaders,
            )
        }

        if (request.method == "GET" && request.path == "/health") {
            return HttpResult.Buffered.json(
                statusCode = 200,
                json = """{"status":"ok","service":"bindx-local-api"}""",
                extraHeaders = instanceHeaders,
            )
        }

        val originInstance = request.header(HEADER_ORIGIN_INSTANCE)
        if (!originInstance.isNullOrBlank() && originInstance == serverInstanceId) {
            return HttpResult.Buffered.openAiError(
                statusCode = 400,
                message = "Self-loopback blocked: request originated from this BindX instance.",
                type = "invalid_request_error",
                code = "self_loopback_detected",
            ).copy(extraHeaders = instanceHeaders)
        }

        val routed = router.route(request)
        return when (routed) {
            is HttpResult.Buffered -> routed.copy(extraHeaders = instanceHeaders + routed.extraHeaders)
            is HttpResult.Streaming -> routed.copy(extraHeaders = instanceHeaders + routed.extraHeaders)
        }
    }

    private suspend fun writeHttpResult(
        out: OutputStream,
        request: HttpRequest,
        result: HttpResult,
    ) {
        val corsHeaders = mapOf(
            "Access-Control-Allow-Origin" to (request.header("origin") ?: "*"),
            "Access-Control-Allow-Headers" to "Authorization, Content-Type, X-BindX-Probe-Nonce, X-BindX-Origin-Instance",
            "Access-Control-Allow-Methods" to "GET, POST, OPTIONS",
            "Connection" to "close",
        )

        when (result) {
            is HttpResult.Buffered -> {
                val sb = StringBuilder()
                sb.append("HTTP/1.1 ").append(result.statusCode).append(' ')
                    .append(reasonPhrase(result.statusCode)).append("\r\n")
                sb.append("Content-Type: ").append(result.contentType).append("\r\n")
                sb.append("Content-Length: ").append(result.body.size).append("\r\n")
                for ((k, v) in corsHeaders + result.extraHeaders) {
                    sb.append(k).append(": ").append(v).append("\r\n")
                }
                sb.append("\r\n")
                out.write(sb.toString().toByteArray(Charsets.US_ASCII))
                if (result.body.isNotEmpty() && request.method != "HEAD") {
                    out.write(result.body)
                }
                out.flush()
            }

            is HttpResult.Streaming -> {
                val sb = StringBuilder()
                sb.append("HTTP/1.1 ").append(result.statusCode).append(' ')
                    .append(reasonPhrase(result.statusCode)).append("\r\n")
                sb.append("Content-Type: ").append(result.contentType).append("\r\n")
                sb.append("Transfer-Encoding: chunked\r\n")
                sb.append("Cache-Control: no-cache\r\n")
                for ((k, v) in corsHeaders + result.extraHeaders) {
                    sb.append(k).append(": ").append(v).append("\r\n")
                }
                sb.append("\r\n")
                out.write(sb.toString().toByteArray(Charsets.US_ASCII))
                out.flush()
                val writer = ChunkedWriter(out)
                result.streamBody(writer)
                writer.finish()
            }
        }
    }

    private fun readHttpRequest(input: InputStream): HttpRequest? {
        val requestLine = readLine(input) ?: return null
        if (requestLine.isBlank()) return null
        val parts = requestLine.split(' ')
        if (parts.size < 2) return null
        val method = parts[0].uppercase(Locale.US)
        val rawPath = parts[1]
        val qIdx = rawPath.indexOf('?')
        val path = if (qIdx >= 0) rawPath.substring(0, qIdx) else rawPath
        val query = if (qIdx >= 0) rawPath.substring(qIdx + 1) else null

        val headers = linkedMapOf<String, String>()
        var headerCount = 0
        while (headerCount < MAX_HEADERS) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) {
                val key = line.substring(0, colon).trim().lowercase(Locale.US)
                val value = line.substring(colon + 1).trim()
                headers[key] = value
                headerCount++
            }
        }

        val body = when {
            headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true -> {
                readChunkedBody(input)
            }

            headers["content-length"] != null -> {
                val len = headers["content-length"]?.toIntOrNull()?.coerceIn(0, MAX_BODY_BYTES) ?: 0
                readFixedBytes(input, len)
            }

            else -> ByteArray(0)
        }

        return HttpRequest(
            method = method,
            rawPath = rawPath,
            path = path,
            query = query,
            headers = headers,
            body = body,
        )
    }

    private fun readLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (buf.size() == 0) null else buf.toString("ISO-8859-1")
            }
            if (b == '\n'.code) {
                val bytes = buf.toByteArray()
                val end = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                return String(bytes, 0, end, Charsets.ISO_8859_1)
            }
            if (buf.size() < MAX_HEADER_LINE_BYTES) {
                buf.write(b)
            }
            prev = b
        }
    }

    private fun readFixedBytes(input: InputStream, length: Int): ByteArray {
        val result = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(result, offset, length - offset)
            if (read == -1) break
            offset += read
        }
        return if (offset == length) result else result.copyOf(offset)
    }

    private fun readChunkedBody(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readLine(input) ?: break
            val sizeHex = sizeLine.substringBefore(';').trim()
            val chunkSize = sizeHex.toIntOrNull(16) ?: break
            if (chunkSize <= 0) {
                // Consume trailing empty line after 0 chunk
                readLine(input)
                break
            }
            val remainingAllowed = MAX_BODY_BYTES - out.size()
            if (remainingAllowed <= 0) break
            val chunk = readFixedBytes(input, minOf(chunkSize, remainingAllowed))
            out.write(chunk)
            readLine(input) // consume trailing CRLF after chunk
        }
        return out.toByteArray()
    }

    companion object {
        const val HEADER_INSTANCE_ID = "X-BindX-Instance-Id"
        const val HEADER_PROBE_NONCE = "X-BindX-Probe-Nonce"
        const val HEADER_ORIGIN_INSTANCE = "X-BindX-Origin-Instance"

        private const val SOCKET_READ_TIMEOUT_MS = 60_000
        private const val MAX_HEADERS = 100
        private const val MAX_HEADER_LINE_BYTES = 16 * 1024
        private const val MAX_BODY_BYTES = 32 * 1024 * 1024 // 32 MB for audio/vision payloads

        private fun reasonPhrase(code: Int): String = when (code) {
            200 -> "OK"
            204 -> "No Content"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            413 -> "Payload Too Large"
            429 -> "Too Many Requests"
            500 -> "Internal Server Error"
            502 -> "Bad Gateway"
            503 -> "Service Unavailable"
            else -> "Status $code"
        }
    }
}
