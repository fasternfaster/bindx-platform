package org.bindx.chat.tools.mcp

import android.app.Activity
import android.content.SharedPreferences
import java.io.BufferedInputStream
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.bindx.chat.data.ConversationTree
import org.bindx.chat.tools.ResultCaps
import org.bindx.chat.tools.SpokeSkills
import org.bindx.chat.tools.SpokeToolSettings
import org.bindx.chat.tools.SpokeTools
import org.bindx.chat.tools.ToolAudit
import org.bindx.chat.tools.ToolRoundText
import org.bindx.chat.tools.ToolRun
import org.bindx.chat.tools.ToolSupport
import org.bindx.chat.tools.WebAddress
import org.bindx.chat.ui.components.ModelOption
import org.bindx.chat.viewmodel.InferenceCoordinator
import org.bindx.client.BindXClient
import org.bindx.client.InferenceEvent
import org.bindx.core.IBindXService
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStats
import org.bindx.core.Modality
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class McpConnectionsTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private class InMemorySharedPreferences : SharedPreferences {
        private val map = LinkedHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(map)

        override fun getString(key: String?, defValue: String?): String? =
            (map[key] as? String) ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? MutableSet<String>) ?: defValues

        override fun getInt(key: String?, defValue: Int): Int =
            (map[key] as? Int) ?: defValue

        override fun getLong(key: String?, defValue: Long): Long =
            (map[key] as? Long) ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float =
            (map[key] as? Float) ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            (map[key] as? Boolean) ?: defValue

        override fun contains(key: String?): Boolean = map.containsKey(key)

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private var clearAll = false

            override fun putString(key: String, value: String?): SharedPreferences.Editor = apply {
                pending[key] = value
            }

            override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                pending[key] = values?.toMutableSet()
            }

            override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply {
                pending[key] = value
            }

            override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply {
                pending[key] = value
            }

            override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply {
                pending[key] = value
            }

            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply {
                pending[key] = value
            }

            override fun remove(key: String): SharedPreferences.Editor = apply {
                pending[key] = null
            }

            override fun clear(): SharedPreferences.Editor = apply {
                clearAll = true
                pending.clear()
            }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) map.clear()
                pending.forEach { (key, value) ->
                    if (value == null) map.remove(key) else map[key] = value
                }
                pending.clear()
                clearAll = false
            }
        }

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit
    }

    private data class LocalHttpReply(
        val code: Int,
        val headers: Map<String, String> = emptyMap(),
        val body: ByteArray = ByteArray(0),
    )

    private class LoopbackHttpServer(
        private val handler: (path: String, headers: Map<String, String>, body: String) -> LocalHttpReply,
    ) : AutoCloseable {
        private val socket = ServerSocket().apply {
            bind(InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
        }
        val port: Int get() = socket.localPort

        private val worker = Thread {
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: SocketException) {
                    break
                }
                try {
                    client.use { conn ->
                        val input = BufferedInputStream(conn.getInputStream())
                        val requestLine = readAsciiLine(input) ?: return@use
                        val path = requestLine.split(' ').getOrNull(1).orEmpty()
                        val headers = LinkedHashMap<String, String>()
                        while (true) {
                            val line = readAsciiLine(input) ?: break
                            if (line.isEmpty()) break
                            val colon = line.indexOf(':')
                            if (colon > 0) {
                                headers[line.substring(0, colon).trim().lowercase()] =
                                    line.substring(colon + 1).trim()
                            }
                        }
                        val len = headers["content-length"]?.toIntOrNull() ?: 0
                        val reqBytes = if (len > 0) input.readNBytes(len) else ByteArray(0)
                        val reply = handler(path, headers, String(reqBytes, Charsets.UTF_8))
                        val out = conn.getOutputStream()
                        val headerText = buildString {
                            append("HTTP/1.1 ").append(reply.code).append(" OK\r\n")
                            append("Connection: close\r\n")
                            append("Content-Length: ").append(reply.body.size).append("\r\n")
                            reply.headers.forEach { (k, v) ->
                                append(k).append(": ").append(v).append("\r\n")
                            }
                            append("\r\n")
                        }
                        out.write(headerText.toByteArray(Charsets.US_ASCII))
                        if (reply.body.isNotEmpty()) {
                            out.write(reply.body)
                        }
                        out.flush()
                    }
                } catch (_: Exception) {
                    // Ignore transient socket close during shutdown.
                }
            }
        }.apply {
            isDaemon = true
            start()
        }

        private fun readAsciiLine(input: BufferedInputStream): String? {
            val sb = StringBuilder()
            while (true) {
                val b = input.read()
                if (b < 0) return if (sb.isEmpty()) null else sb.toString()
                if (b == '\n'.code) break
                if (b != '\r'.code) sb.append(b.toChar())
            }
            return sb.toString()
        }

        override fun close() {
            socket.close()
            worker.join(1_000)
        }
    }

    @Test
    fun addressPolicyClassifiesLoopbackLanAndPublicHostsAndRejectsCleartextPublic() {
        assertTrue(WebAddress.isLoopback("localhost"))
        assertTrue(WebAddress.isLoopback("LOCALHOST."))
        assertTrue(WebAddress.isLoopback("127.0.0.1"))
        assertTrue(WebAddress.isLoopback("127.255.0.42"))
        assertTrue(WebAddress.isLoopback("::1"))
        assertTrue(WebAddress.isLoopback("[::1]"))
        assertTrue(WebAddress.isLoopback("[0:0:0:0:0:0:0:1]"))
        assertTrue(WebAddress.isLoopback("[0000:0000:0000:0000:0000:0000:0000:0001]"))
        assertFalse(WebAddress.isLoopback("192.168.1.10"))
        assertFalse(WebAddress.isLoopback("10.0.0.5"))
        assertFalse(WebAddress.isLoopback("172.16.0.1"))
        assertFalse(WebAddress.isLoopback("server.local"))
        assertFalse(WebAddress.isLoopback("100.64.0.1"))
        assertFalse(WebAddress.isLoopback("box.ts.net"))
        assertFalse(WebAddress.isLoopback("mybox"))
        assertFalse(WebAddress.isLoopback("example.com"))

        val loopbackUrls = listOf(
            "http://127.0.0.1:8080/mcp",
            "http://localhost:3000/mcp",
            "http://[::1]:8080/mcp",
        )
        for (url in loopbackUrls) {
            val check = McpAddressPolicy.validate(url).getOrThrow()
            assertTrue("Expected loopback for $url", check.isLoopback)
            assertTrue("Expected local/LAN for $url", check.isLocalOrLan)
            assertFalse("Loopback should not require webAccess for $url", check.requiresWebAccess)
            assertTrue(McpAddressPolicy.isAllowedNow(url, webAccess = false))
            assertTrue(McpAddressPolicy.isAllowedNow(url, webAccess = true))
        }

        val lanUrls = listOf(
            "http://192.168.1.10:8080/mcp",
            "http://10.0.0.5:3000/mcp",
            "http://server.local/mcp",
        )
        for (url in lanUrls) {
            val check = McpAddressPolicy.validate(url).getOrThrow()
            assertFalse("Expected non-loopback for $url", check.isLoopback)
            assertTrue("Expected local/LAN for $url", check.isLocalOrLan)
            assertTrue("LAN should require webAccess for $url", check.requiresWebAccess)
            assertFalse(McpAddressPolicy.isAllowedNow(url, webAccess = false))
            assertTrue(McpAddressPolicy.isAllowedNow(url, webAccess = true))
        }

        val publicHttp = McpAddressPolicy.validate("http://example.com/mcp")
        assertTrue(publicHttp.isFailure)
        assertEquals(McpAddressPolicy.PUBLIC_HTTPS_REQUIRED, publicHttp.exceptionOrNull()?.message)
        assertFalse(McpAddressPolicy.isAllowedNow("http://example.com/mcp", webAccess = false))
        assertFalse(McpAddressPolicy.isAllowedNow("http://example.com/mcp", webAccess = true))

        assertTrue(McpAddressPolicy.validate("http://user@/mcp").isFailure)
        assertTrue(McpAddressPolicy.validate("ftp://127.0.0.1/mcp").isFailure)
        assertTrue(McpAddressPolicy.validate("   ").isFailure)

        val publicHttps = McpAddressPolicy.validate("https://example.com/mcp").getOrThrow()
        assertFalse(publicHttps.isLoopback)
        assertFalse(publicHttps.isLocalOrLan)
        assertTrue(publicHttps.requiresWebAccess)
        assertFalse(McpAddressPolicy.isAllowedNow("https://example.com/mcp", webAccess = false))
        assertTrue(McpAddressPolicy.isAllowedNow("https://example.com/mcp", webAccess = true))
    }

    @Test
    fun redirectValidationBlocksPublicHttpDowngradeAndNonLoopbackRedirects() {
        val visited = mutableListOf<String>()
        val downgradeClient = McpJsonRpcClient { url, _, _ ->
            visited += url
            McpHttpResponse(
                code = 302,
                contentType = "",
                sessionId = null,
                location = "http://example.com/mcp",
                body = "",
            )
        }
        val downgradeResult = downgradeClient.connectAndListTools(
            McpServerConfig(id = "s1", name = "PublicRedirect", url = "https://example.com/mcp"),
            webAccess = true,
        )
        assertTrue(downgradeResult.isFailure)
        assertEquals(listOf("https://example.com/mcp"), visited)
        assertEquals(
            McpAddressPolicy.PUBLIC_HTTPS_REQUIRED,
            downgradeResult.exceptionOrNull()?.message,
        )

        val lanVisited = mutableListOf<String>()
        val lanRedirectClient = McpJsonRpcClient { url, _, _ ->
            lanVisited += url
            McpHttpResponse(
                code = 307,
                contentType = "",
                sessionId = null,
                location = "http://192.168.1.10:8080/mcp",
                body = "",
            )
        }
        val lanRedirectResult = lanRedirectClient.connectAndListTools(
            McpServerConfig(id = "s2", name = "LoopbackRedirect", url = "http://127.0.0.1:8080/mcp"),
            webAccess = false,
        )
        assertTrue(lanRedirectResult.isFailure)
        assertEquals(listOf("http://127.0.0.1:8080/mcp"), lanVisited)
        assertEquals(
            McpAddressPolicy.WEB_ACCESS_REQUIRED,
            lanRedirectResult.exceptionOrNull()?.message,
        )

        val hops = AtomicInteger(0)
        val loopbackRedirectClient = McpJsonRpcClient { url, _, body ->
            val req = JSONObject(body)
            val method = req.getString("method")
            if (url.endsWith("/old")) {
                hops.incrementAndGet()
                McpHttpResponse(308, "", null, "/new", "")
            } else {
                val result = when (method) {
                    "initialize" -> JSONObject().put("protocolVersion", McpJsonRpcClient.PROTOCOL_VERSION)
                    "tools/list" -> JSONObject().put("tools", JSONArray())
                    else -> JSONObject()
                }
                McpHttpResponse(
                    code = 200,
                    contentType = "application/json",
                    sessionId = null,
                    location = null,
                    body = JSONObject()
                        .put("jsonrpc", "2.0")
                        .put("id", req.opt("id"))
                        .put("result", result)
                        .toString(),
                )
            }
        }
        val okRedirect = loopbackRedirectClient.connectAndListTools(
            McpServerConfig(id = "s3", name = "RelRedirect", url = "http://127.0.0.1:8080/old"),
            webAccess = false,
        )
        assertTrue(okRedirect.isSuccess)
        assertTrue(hops.get() >= 1)

        // Real TCP socket verifying HttpMcpTransport sets instanceFollowRedirects=false and blocks unsafe target.
        LoopbackHttpServer { _, _, _ ->
            LocalHttpReply(
                code = 302,
                headers = mapOf("Location" to "http://example.com/mcp"),
            )
        }.use { srv ->
            val realClient = McpJsonRpcClient(HttpMcpTransport())
            val res = realClient.connectAndListTools(
                McpServerConfig(id = "s4", name = "SocketRedirect", url = "http://127.0.0.1:${srv.port}/mcp"),
                webAccess = true,
            )
            assertTrue(res.isFailure)
            assertEquals(McpAddressPolicy.PUBLIC_HTTPS_REQUIRED, res.exceptionOrNull()?.message)
        }
    }

    @Test
    fun loopbackHttpServerConnectsDefaultsToolsOffAndRunsEndToEndThroughInferenceCoordinator() {
        val seenMethods = mutableListOf<String>()
        val seenSessionHeaders = mutableListOf<String?>()
        LoopbackHttpServer { _, headers, reqText ->
            val req = JSONObject(reqText)
            val method = req.getString("method")
            synchronized(seenMethods) {
                seenMethods += method
                seenSessionHeaders += headers["mcp-session-id"]
            }
            if (method == "notifications/initialized") {
                return@LoopbackHttpServer LocalHttpReply(code = 202)
            }
            val id = req.get("id")
            val replyHeaders = LinkedHashMap<String, String>()
            replyHeaders["Content-Type"] = "application/json"
            val result = when (method) {
                "initialize" -> {
                    replyHeaders["Mcp-Session-Id"] = "sess-loop-1"
                    JSONObject()
                        .put("protocolVersion", McpJsonRpcClient.PROTOCOL_VERSION)
                        .put("capabilities", JSONObject())
                }
                "tools/list" -> {
                    val cursor = req.optJSONObject("params")?.optString("cursor", "").orEmpty()
                    if (cursor.isEmpty()) {
                        JSONObject()
                            .put(
                                "tools",
                                JSONArray().put(
                                    JSONObject()
                                        .put("name", "echo_note")
                                        .put("description", "Echoes a message from Termux.")
                                        .put(
                                            "inputSchema",
                                            JSONObject()
                                                .put("type", "object")
                                                .put(
                                                    "properties",
                                                    JSONObject().put(
                                                        "message",
                                                        JSONObject().put("type", "string"),
                                                    ),
                                                )
                                                .put("required", JSONArray().put("message")),
                                        ),
                                ),
                            )
                            .put("nextCursor", "page-2")
                    } else {
                        JSONObject().put(
                            "tools",
                            JSONArray().put(
                                JSONObject()
                                    .put("name", "ping")
                                    .put("description", "Pings loopback."),
                            ),
                        )
                    }
                }
                "tools/call" -> {
                    val params = req.getJSONObject("params")
                    val toolName = params.getString("name")
                    val msg = params.optJSONObject("arguments")?.optString("message", "").orEmpty()
                    JSONObject()
                        .put("isError", false)
                        .put(
                            "content",
                            JSONArray().put(
                                JSONObject()
                                    .put("type", "text")
                                    .put("text", "loopback:$toolName:$msg"),
                            ),
                        )
                }
                else -> JSONObject()
            }
            val respBytes = JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", id)
                .put("result", result)
                .toString()
                .toByteArray(Charsets.UTF_8)
            LocalHttpReply(code = 200, headers = replyHeaders, body = respBytes)
        }.use { server ->
            val url = "http://127.0.0.1:${server.port}/mcp"
            val prefs = InMemorySharedPreferences().apply {
                edit().putBoolean(SpokeTools.KEY_MASTER, true).apply()
            }
            val manager = McpManager(prefs)
            val added = manager.addServer("Termux", url).getOrThrow()
            assertEquals(listOf(added), McpStore.read(prefs))
            assertEquals(McpConnectionStatus.DISCONNECTED, manager.stateOf(added.id).status)

            runBlocking {
                val conn = manager.connect(added.id, webAccess = false)
                assertTrue(conn.isSuccess)
            }
            val state = manager.stateOf(added.id)
            assertEquals(McpConnectionStatus.CONNECTED, state.status)
            assertEquals("sess-loop-1", state.sessionId)
            assertEquals(listOf("echo_note", "ping"), state.tools.map { it.remoteName })
            assertEquals(listOf("mcp_termux_echo_note", "mcp_termux_ping"), state.tools.map { it.functionName })
            assertEquals(
                listOf("initialize", "notifications/initialized", "tools/list", "tools/list"),
                seenMethods,
            )
            assertEquals("sess-loop-1", seenSessionHeaders[1])
            assertEquals("sess-loop-1", seenSessionHeaders[2])

            // Newly discovered tools default OFF.
            assertTrue(manager.offeredTools(masterEnabled = true, webAccess = false).isEmpty())

            // Enable echo_note and run directly + via InferenceCoordinator.
            manager.toggleTool(added.id, "echo_note", enabled = true)
            val offered = manager.offeredTools(masterEnabled = true, webAccess = false)
            assertEquals(1, offered.size)
            assertEquals("mcp_termux_echo_note", offered.single().functionName)
            assertEquals("echo_note · Termux", offered.single().title)
            assertFalse(offered.single().leavesPhone)
            assertTrue(McpStore.read(prefs).single().enabledTools.contains("echo_note"))

            val directRun = runBlocking {
                manager.callTool(
                    functionName = "mcp_termux_echo_note",
                    argumentsJson = """{"message":"hello"}""",
                    webAccess = false,
                    contextTokens = 32_768,
                )
            }
            assertFalse(directRun.first)
            assertFalse(directRun.second.error)
            assertEquals("loopback:echo_note:hello", directRun.second.text)

            // Full InferenceCoordinator tool loop verification.
            val dir = tempFolder.newFolder("mcp-loopback")
            val context = object : Activity() {
                override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
                override fun getCacheDir(): File = dir
                override fun getFilesDir(): File = dir
            }
            val service = java.lang.reflect.Proxy.newProxyInstance(
                IBindXService::class.java.classLoader,
                arrayOf(IBindXService::class.java),
            ) { _, method, _ ->
                when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    java.lang.Float.TYPE -> 0f
                    java.lang.Double.TYPE -> 0.0
                    else -> null
                }
            } as IBindXService
            val client = BindXClient(context, service)
            val requests = mutableListOf<InferenceRequest>()
            val audits = mutableListOf<ToolAudit.Row>()
            val scripts = ArrayDeque<Flow<InferenceEvent>>(
                listOf(
                    flow {
                        emit(
                            InferenceEvent.Complete(
                                finishReason = "STOP",
                                promptTokens = 12,
                                completionTokens = 6,
                                durationMs = 20L,
                                stats = InferenceStats(
                                    toolCallsJson = """[{"id":"m1","name":"mcp_termux_echo_note","arguments":"{\"message\":\"from-loop\"}"}]""",
                                ),
                            ),
                        )
                    },
                    flow {
                        emit(InferenceEvent.Token("Loopback tool replied."))
                        emit(
                            InferenceEvent.Complete(
                                finishReason = "STOP",
                                promptTokens = 32,
                                completionTokens = 5,
                                durationMs = 15L,
                            ),
                        )
                    },
                ),
            )
            val coordinator = object : InferenceCoordinator(context) {
                override fun openStream(client: BindXClient, request: InferenceRequest): Flow<InferenceEvent> {
                    requests += request
                    return scripts.removeFirst()
                }

                override fun recordToolAudit(
                    client: BindXClient,
                    sessionId: String?,
                    parentSessionId: String?,
                    branchId: String?,
                    name: String,
                    arguments: String,
                    outcome: ToolRun,
                    durationMs: Long,
                    timestampMs: Long,
                ) {
                    audits += ToolAudit.row(name, arguments, outcome, durationMs)
                }
            }.apply {
                mcpManager = manager
            }
            val tree = ConversationTree()
            val user = tree.addRootMessage("USER", "Echo via Termux")
            val ai = tree.appendChild(user.id, "AI", "")
            val model = ModelOption(
                id = "litert-gemma",
                name = "Gemma LiteRT",
                modality = Modality.TEXT_LLM,
                tier = "",
                sizeText = "",
                format = "LiteRT",
                contextWindow = 32_768,
                canCallTools = true,
            )

            runBlocking {
                coordinator.streamInference(
                    scope = this,
                    client = client,
                    conversationTree = tree,
                    aiNodeId = ai.id,
                    prompt = "Echo via Termux",
                    currentModelName = model.name,
                    availableModels = listOf(model),
                    customSystemPrompt = "",
                    onDisplayRefresh = {},
                    onVoiceTranscriptUpdated = {},
                    onInferenceCompleted = { _, _ -> },
                    onGenerationStateChanged = {},
                )
            }

            assertEquals(2, requests.size)
            assertTrue(requests[0].toolsJson!!.contains("mcp_termux_echo_note"))
            assertEquals(1, ai.toolRounds.size)
            assertEquals("mcp_termux_echo_note", ai.toolRounds[0].name)
            assertEquals("loopback:echo_note:from-loop", ai.toolRounds[0].result)
            assertFalse(ai.toolRounds[0].error)
            assertFalse("Loopback MCP tool must not mark reply usedWeb=true", ai.usedWeb)
            assertEquals(listOf("Tool / mcp_termux_echo_note"), audits.map { it.routeUsed })
            assertEquals("echo_note · Termux", ToolRoundText.title("mcp_termux_echo_note", manager.toolTitles()))
            assertEquals("MCP tool", ToolRoundText.summary("mcp_termux_ping", "{}", manager.toolTitles()))
            assertEquals("Running ping · Termux", ToolRoundText.stepLine("mcp_termux_ping", "{}", manager.toolTitles()))
            assertEquals("Loopback tool replied.", ai.text)
        }
    }

    @Test
    fun ssePayloadsAndIsErrorResponsesAreHandledCorrectly() {
        val sseClient = McpJsonRpcClient { _, _, body ->
            val req = JSONObject(body)
            val method = req.getString("method")
            if (method == "notifications/initialized") {
                return@McpJsonRpcClient McpHttpResponse(204, "", null, null, "")
            }
            val id = req.getInt("id")
            val result = when (method) {
                "initialize" -> JSONObject().put("protocolVersion", McpJsonRpcClient.PROTOCOL_VERSION)
                "tools/list" -> JSONObject().put(
                    "tools",
                    JSONArray().put(
                        JSONObject()
                            .put("name", "fail_tool")
                            .put("description", "Returns error content"),
                    ),
                )
                "tools/call" -> JSONObject()
                    .put("isError", true)
                    .put(
                        "content",
                        JSONArray()
                            .put(JSONObject().put("type", "text").put("text", "first error line"))
                            .put(JSONObject().put("type", "text").put("text", "second error line")),
                    )
                else -> JSONObject()
            }
            val sseBody = buildString {
                append("event: message\n")
                append("data: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\",\"params\":{}}\n\n")
                append("event: message\n")
                append(
                    "data: ${
                        JSONObject()
                            .put("jsonrpc", "2.0")
                            .put("id", id)
                            .put("result", result)
                    }\n\n",
                )
            }
            McpHttpResponse(
                code = 200,
                contentType = "text/event-stream; charset=utf-8",
                sessionId = "sse-1",
                location = null,
                body = sseBody,
            )
        }
        val server = McpServerConfig(id = "sse", name = "SseSrv", url = "http://127.0.0.1:9001/mcp")
        val connected = sseClient.connectAndListTools(server, webAccess = false).getOrThrow()
        assertEquals("sse-1", connected.sessionId)
        assertEquals(listOf("fail_tool"), connected.tools.map { it.remoteName })

        val errorRun = sseClient.callTool(
            server = server,
            sessionId = connected.sessionId,
            remoteToolName = "fail_tool",
            argumentsJson = "{}",
            webAccess = false,
            contextTokens = 32_768,
        )
        assertTrue(errorRun.error)
        assertEquals("first error line\nsecond error line", errorRun.text)
    }

    @Test
    fun nonLoopbackServerBlockedWhenWebAccessOffAllowedWhenOnAndDisconnectedWhenTurnedOff() {
        val prefs = InMemorySharedPreferences()
        var transportCalls = 0
        val client = McpJsonRpcClient { _, _, body ->
            transportCalls++
            val req = JSONObject(body)
            val method = req.getString("method")
            if (method == "notifications/initialized") {
                return@McpJsonRpcClient McpHttpResponse(204, "", null, null, "")
            }
            val id = req.get("id")
            val result = when (method) {
                "initialize" -> JSONObject().put("protocolVersion", McpJsonRpcClient.PROTOCOL_VERSION)
                "tools/list" -> JSONObject().put(
                    "tools",
                    JSONArray().put(
                        JSONObject()
                            .put("name", "status")
                            .put("description", "Returns status"),
                    ),
                )
                "tools/call" -> JSONObject().put(
                    "content",
                    JSONArray().put(JSONObject().put("type", "text").put("text", "lan-ok")),
                )
                else -> JSONObject()
            }
            McpHttpResponse(
                code = 200,
                contentType = "application/json",
                sessionId = null,
                location = null,
                body = JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result).toString(),
            )
        }
        val manager = McpManager(prefs, client)
        val loopback = manager.addServer("Local", "http://127.0.0.1:8080/mcp").getOrThrow()
        val lan = manager.addServer("LanBox", "http://192.168.1.10:8080/mcp").getOrThrow()

        runBlocking {
            // Non-loopback blocked before opening any socket when webAccess=false.
            val blocked = manager.connect(lan.id, webAccess = false)
            assertTrue(blocked.isFailure)
            assertEquals(0, transportCalls)
            assertEquals(McpConnectionStatus.DISCONNECTED, manager.stateOf(lan.id).status)
            assertEquals(McpAddressPolicy.WEB_ACCESS_REQUIRED, manager.stateOf(lan.id).errorMessage)

            // Connect both while webAccess=true.
            assertTrue(manager.connect(loopback.id, webAccess = true).isSuccess)
            assertTrue(manager.connect(lan.id, webAccess = true).isSuccess)
        }
        manager.toggleTool(loopback.id, "status", enabled = true)
        manager.toggleTool(lan.id, "status", enabled = true)

        val bothOffered = manager.offeredTools(masterEnabled = true, webAccess = true)
        assertEquals(2, bothOffered.size)
        assertFalse(bothOffered.first { it.functionName == "mcp_local_status" }.leavesPhone)
        assertTrue(bothOffered.first { it.functionName == "mcp_lanbox_status" }.leavesPhone)

        // Turning webAccess off immediately disconnects LAN server while keeping loopback connected.
        manager.onWebAccessChanged(false)
        assertEquals(McpConnectionStatus.CONNECTED, manager.stateOf(loopback.id).status)
        assertEquals(McpConnectionStatus.DISCONNECTED, manager.stateOf(lan.id).status)
        assertTrue(manager.stateOf(lan.id).tools.isEmpty())
        assertEquals(
            listOf("mcp_local_status"),
            manager.offeredTools(masterEnabled = true, webAccess = false).map { it.functionName },
        )
        assertFalse(manager.isMcpTool("mcp_lanbox_status"))
        assertTrue(manager.isMcpTool("mcp_local_status"))
    }

    @Test
    fun unreachableOrDisconnectedServerStaysDisconnectedAndOffersZeroTools() {
        val prefs = InMemorySharedPreferences()
        val failingClient = McpJsonRpcClient { _, _, _ ->
            throw java.net.ConnectException("Connection refused")
        }
        val manager = McpManager(prefs, failingClient)
        val srv = manager.addServer("Offline", "http://127.0.0.1:59999/mcp").getOrThrow()

        runBlocking {
            val res = manager.connect(srv.id, webAccess = false)
            assertTrue(res.isFailure)
        }
        val state = manager.stateOf(srv.id)
        assertTrue(state.status != McpConnectionStatus.CONNECTED)
        assertNotNull(state.errorMessage)
        assertTrue(state.tools.isEmpty())
        assertTrue(manager.offeredTools(masterEnabled = true, webAccess = false).isEmpty())

        // Also test explicit disconnect & removal.
        val okClient = McpJsonRpcClient { _, _, body ->
            val req = JSONObject(body)
            val method = req.getString("method")
            if (method == "notifications/initialized") {
                return@McpJsonRpcClient McpHttpResponse(204, "", null, null, "")
            }
            val resObj = when (method) {
                "initialize" -> JSONObject().put("protocolVersion", McpJsonRpcClient.PROTOCOL_VERSION)
                "tools/list" -> JSONObject().put(
                    "tools",
                    JSONArray().put(JSONObject().put("name", "ping").put("description", "Ping")),
                )
                else -> JSONObject()
            }
            McpHttpResponse(
                200,
                "application/json",
                null,
                null,
                JSONObject().put("jsonrpc", "2.0").put("id", req.get("id")).put("result", resObj).toString(),
            )
        }
        val okManager = McpManager(prefs, okClient)
        runBlocking { assertTrue(okManager.connect(srv.id, webAccess = false).isSuccess) }
        okManager.toggleTool(srv.id, "ping", enabled = true)
        assertEquals(1, okManager.offeredTools(masterEnabled = true, webAccess = false).size)

        okManager.disconnect(srv.id)
        assertEquals(McpConnectionStatus.DISCONNECTED, okManager.stateOf(srv.id).status)
        assertTrue(okManager.offeredTools(masterEnabled = true, webAccess = false).isEmpty())

        okManager.removeServer(srv.id)
        assertTrue(okManager.servers().isEmpty())
        assertTrue(McpStore.read(prefs).isEmpty())
    }

    @Test
    fun collisionFreeFunctionNamingAcrossMultipleServersBuiltInsAndSkills() {
        val prefs = InMemorySharedPreferences()
        val client = McpJsonRpcClient { _, _, body ->
            val req = JSONObject(body)
            val method = req.getString("method")
            if (method == "notifications/initialized") {
                return@McpJsonRpcClient McpHttpResponse(204, "", null, null, "")
            }
            val result = when (method) {
                "initialize" -> JSONObject().put("protocolVersion", McpJsonRpcClient.PROTOCOL_VERSION)
                "tools/list" -> JSONObject().put(
                    "tools",
                    JSONArray()
                        .put(JSONObject().put("name", "ping").put("description", "Ping A"))
                        .put(JSONObject().put("name", "ping!").put("description", "Ping B")),
                )
                else -> JSONObject()
            }
            McpHttpResponse(
                200,
                "application/json",
                null,
                null,
                JSONObject().put("jsonrpc", "2.0").put("id", req.get("id")).put("result", result).toString(),
            )
        }
        val manager = McpManager(
            prefs = prefs,
            client = client,
            extraReservedFunctions = { setOf("mcp_box_ping_2") },
        )
        val first = manager.addServer("Box", "http://127.0.0.1:8081/mcp").getOrThrow()
        val second = manager.addServer("Box", "http://127.0.0.1:8082/mcp").getOrThrow()

        runBlocking {
            assertTrue(manager.connect(first.id, webAccess = false).isSuccess)
            assertTrue(manager.connect(second.id, webAccess = false).isSuccess)
        }
        manager.toggleTool(first.id, "ping", enabled = true)
        manager.toggleTool(first.id, "ping!", enabled = true)
        manager.toggleTool(second.id, "ping", enabled = true)
        manager.toggleTool(second.id, "ping!", enabled = true)

        val names = manager.offeredTools(masterEnabled = true, webAccess = false).map { it.functionName }
        assertEquals(4, names.toSet().size)
        assertFalse("mcp_box_ping_2" in names)
        assertTrue(names.none { name -> SpokeTools.CATALOG.any { it.functionName == name } })
        assertTrue(names.none { it == SpokeSkills.GUIDE_FUNCTION_NAME || it == SpokeSkills.SETTINGS_FUNCTION_NAME })

        // Verify ToolSupport.toolsForTurn passes enabled MCP tools only when master=true and model supports tools.
        val model = ModelOption(
            id = "litert",
            name = "LiteRT",
            modality = Modality.TEXT_LLM,
            tier = "",
            sizeText = "",
            format = "LiteRT",
            canCallTools = true,
        )
        val settings = SpokeToolSettings(master = true, clock = false, calculator = false, searchChat = false)
        val offered = ToolSupport.toolsForTurn(
            model = model,
            settings = settings,
            resident = -1,
            extraTools = manager.offeredTools(masterEnabled = true, webAccess = false),
        )
        assertEquals(names, offered.map { it.functionName })
    }

    @Test
    fun lanMcpMarksUsedWebClipsWithResultCapsAndDisconnectsWhenSettingsSkillTurnsWebOff() {
        val prefs = InMemorySharedPreferences().apply {
            edit()
                .putBoolean(SpokeTools.KEY_MASTER, true)
                .putBoolean(SpokeTools.KEY_WEB_ACCESS, true)
                .putBoolean(SpokeTools.KEY_WEB_ACCESS_EXPLAINED, true)
                .apply()
        }
        val seededSkills = SpokeSkills.read(prefs)
        SpokeSkills.write(
            prefs,
            seededSkills.map { if (it.id == SpokeSkills.SETTINGS_SKILL_ID) it.copy(enabled = true) else it },
        )

        var callHits = 0
        val longPayload = "Z".repeat(ResultCaps.forWindow(8_192).textChars + 500)
        val client = McpJsonRpcClient { _, _, body ->
            val req = JSONObject(body)
            val method = req.getString("method")
            if (method == "notifications/initialized") {
                return@McpJsonRpcClient McpHttpResponse(204, "", null, null, "")
            }
            val result = when (method) {
                "initialize" -> JSONObject().put("protocolVersion", McpJsonRpcClient.PROTOCOL_VERSION)
                "tools/list" -> JSONObject().put(
                    "tools",
                    JSONArray().put(
                        JSONObject()
                            .put("name", "fetch")
                            .put("description", "Fetches LAN payload"),
                    ),
                )
                "tools/call" -> {
                    callHits++
                    JSONObject().put(
                        "content",
                        JSONArray().put(JSONObject().put("type", "text").put("text", longPayload)),
                    )
                }
                else -> JSONObject()
            }
            McpHttpResponse(
                200,
                "application/json",
                null,
                null,
                JSONObject().put("jsonrpc", "2.0").put("id", req.get("id")).put("result", result).toString(),
            )
        }
        val manager = McpManager(prefs, client)
        val lan = manager.addServer("Lan", "http://192.168.1.40:8080/mcp").getOrThrow()
        runBlocking { assertTrue(manager.connect(lan.id, webAccess = true).isSuccess) }
        manager.toggleTool(lan.id, "fetch", enabled = true)

        val dir = tempFolder.newFolder("mcp-lan")
        val context = object : Activity() {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
            override fun getCacheDir(): File = dir
            override fun getFilesDir(): File = dir
        }
        val service = java.lang.reflect.Proxy.newProxyInstance(
            IBindXService::class.java.classLoader,
            arrayOf(IBindXService::class.java),
        ) { _, method, _ ->
            when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                java.lang.Float.TYPE -> 0f
                java.lang.Double.TYPE -> 0.0
                else -> null
            }
        } as IBindXService
        val bindxClient = BindXClient(context, service)
        val audits = mutableListOf<ToolAudit.Row>()
        val scripts = ArrayDeque<Flow<InferenceEvent>>(
            listOf(
                flow {
                    emit(
                        InferenceEvent.Complete(
                            finishReason = "STOP",
                            promptTokens = 10,
                            completionTokens = 4,
                            durationMs = 10L,
                            stats = InferenceStats(
                                toolCallsJson = """[{"id":"r1","name":"mcp_lan_fetch","arguments":"{}"}]""",
                            ),
                        ),
                    )
                },
                flow {
                    emit(
                        InferenceEvent.Complete(
                            finishReason = "STOP",
                            promptTokens = 20,
                            completionTokens = 4,
                            durationMs = 10L,
                            stats = InferenceStats(
                                toolCallsJson = """[{"id":"r2","name":"spoke_settings","arguments":"{\"action\":\"write\",\"setting\":\"web_access\",\"value\":false}"}]""",
                            ),
                        ),
                    )
                },
                flow {
                    emit(
                        InferenceEvent.Complete(
                            finishReason = "STOP",
                            promptTokens = 30,
                            completionTokens = 4,
                            durationMs = 10L,
                            stats = InferenceStats(
                                toolCallsJson = """[{"id":"r3","name":"mcp_lan_fetch","arguments":"{}"}]""",
                            ),
                        ),
                    )
                },
                flow {
                    emit(InferenceEvent.Token("Done."))
                    emit(
                        InferenceEvent.Complete(
                            finishReason = "STOP",
                            promptTokens = 40,
                            completionTokens = 2,
                            durationMs = 10L,
                        ),
                    )
                },
            ),
        )
        val coordinator = object : InferenceCoordinator(context) {
            override fun openStream(client: BindXClient, request: InferenceRequest): Flow<InferenceEvent> =
                scripts.removeFirst()

            override fun recordToolAudit(
                client: BindXClient,
                sessionId: String?,
                parentSessionId: String?,
                branchId: String?,
                name: String,
                arguments: String,
                outcome: ToolRun,
                durationMs: Long,
                timestampMs: Long,
            ) {
                audits += ToolAudit.row(name, arguments, outcome, durationMs)
            }
        }.apply {
            mcpManager = manager
        }
        val tree = ConversationTree()
        val user = tree.addRootMessage("USER", "Fetch from LAN then turn web off.")
        val ai = tree.appendChild(user.id, "AI", "")
        val model = ModelOption(
            id = "litert-gemma",
            name = "Gemma LiteRT",
            modality = Modality.TEXT_LLM,
            tier = "",
            sizeText = "",
            format = "LiteRT",
            contextWindow = 8_192,
            canCallTools = true,
        )

        runBlocking {
            coordinator.streamInference(
                scope = this,
                client = bindxClient,
                conversationTree = tree,
                aiNodeId = ai.id,
                prompt = "Fetch from LAN then turn web off.",
                currentModelName = model.name,
                availableModels = listOf(model),
                customSystemPrompt = "",
                onDisplayRefresh = {},
                onVoiceTranscriptUpdated = {},
                onInferenceCompleted = { _, _ -> },
                onGenerationStateChanged = {},
            )
        }

        assertEquals(1, callHits)
        assertTrue(ai.usedWeb)
        assertEquals(3, ai.toolRounds.size)
        assertTrue(ai.toolRounds[0].result.contains("Cut to ${ResultCaps.forWindow(8_192).textChars} characters."))
        assertFalse(ai.toolRounds[1].error)
        assertTrue(ai.toolRounds[2].error)
        assertEquals(McpConnectionStatus.DISCONNECTED, manager.stateOf(lan.id).status)
        assertEquals(
            listOf("Tool / mcp_lan_fetch", "Tool / spoke_settings", "Tool / mcp_lan_fetch"),
            audits.map { it.routeUsed },
        )
    }

    @Test
    fun customHeadersArePersistedRedactedInToStringAndSentOnEveryRequest() {
        val prefs = InMemorySharedPreferences()
        val seenHeaders = mutableListOf<Pair<String, Map<String, String>>>()
        val client = McpJsonRpcClient { _, headers, body ->
            val req = JSONObject(body)
            val method = req.getString("method")
            seenHeaders += method to headers
            if (headers["Authorization"] != "Bearer secret-key-123" || headers["X-Extra-Tag"] != "termux") {
                return@McpJsonRpcClient McpHttpResponse(401, "text/plain", null, null, "missing key")
            }
            if (method == "notifications/initialized") {
                return@McpJsonRpcClient McpHttpResponse(204, "", null, null, "")
            }
            val id = req.get("id")
            val result = when (method) {
                "initialize" -> JSONObject().put("protocolVersion", McpJsonRpcClient.PROTOCOL_VERSION)
                "tools/list" -> JSONObject().put(
                    "tools",
                    JSONArray().put(
                        JSONObject()
                            .put("name", "read_file")
                            .put("description", "Read file"),
                    ),
                )
                "tools/call" -> JSONObject().put(
                    "content",
                    JSONArray().put(JSONObject().put("type", "text").put("text", "ok")),
                )
                else -> JSONObject()
            }
            McpHttpResponse(
                code = 200,
                contentType = "application/json",
                sessionId = "auth-sess",
                location = null,
                body = JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result).toString(),
            )
        }

        val manager = McpManager(prefs, client)
        val missingAuth = manager.addServer("DroidMCP", "http://127.0.0.1:3000/mcp").getOrThrow()
        runBlocking { manager.connect(missingAuth.id, webAccess = false) }
        val errState = manager.stateOf(missingAuth.id)
        assertEquals(McpConnectionStatus.ERROR, errState.status)
        assertTrue(errState.errorMessage.orEmpty().contains("401"))

        val updated = manager.updateServer(
            id = missingAuth.id,
            name = "DroidMCP",
            url = "http://127.0.0.1:3000/mcp",
            headers = mapOf(
                "Authorization" to "Bearer secret-key-123",
                "X-Extra-Tag" to "termux",
            ),
        ).getOrThrow()
        assertEquals("Bearer secret-key-123", updated.headers["Authorization"])
        assertEquals("termux", updated.headers["X-Extra-Tag"])
        assertFalse(updated.toString().contains("secret-key-123"))

        // Reload from SharedPreferences to verify persistence.
        val reloaded = McpManager(prefs, client)
        assertEquals(
            mapOf("Authorization" to "Bearer secret-key-123", "X-Extra-Tag" to "termux"),
            reloaded.servers().single().headers,
        )

        seenHeaders.clear()
        runBlocking { reloaded.connect(updated.id, webAccess = false) }
        assertEquals(McpConnectionStatus.CONNECTED, reloaded.stateOf(updated.id).status)
        assertEquals(listOf("initialize", "notifications/initialized", "tools/list"), seenHeaders.map { it.first })
        assertTrue(
            seenHeaders.all {
                it.second["Authorization"] == "Bearer secret-key-123" && it.second["X-Extra-Tag"] == "termux"
            },
        )

        reloaded.toggleTool(updated.id, "read_file", true)
        val (_, callResult) = runBlocking {
            reloaded.callTool(
                functionName = reloaded.stateOf(updated.id).tools.single().functionName,
                argumentsJson = "{}",
                webAccess = false,
                contextTokens = 32_768,
            )
        }
        assertFalse(callResult.error)
        assertEquals("ok", callResult.text)
        assertEquals("Bearer secret-key-123", seenHeaders.last().second["Authorization"])

        // Changing headers disconnects the active session.
        reloaded.updateServer(
            updated.id,
            "DroidMCP",
            "http://127.0.0.1:3000/mcp",
            mapOf("X-DroidMCP-Key" to "rotated-key"),
        )
        assertEquals(McpConnectionStatus.DISCONNECTED, reloaded.stateOf(updated.id).status)
        assertEquals(mapOf("X-DroidMCP-Key" to "rotated-key"), reloaded.servers().single().headers)
    }

    @Test
    fun crossOriginRedirectStripsAuthorizationHeader() {
        val sent = mutableListOf<Pair<String, Map<String, String>>>()
        val transport = McpHttpTransport { url, headers, _ ->
            sent += url to headers
            if (url.startsWith("https://a.example.com")) {
                McpHttpResponse(307, "", null, "https://b.example.com/mcp", "")
            } else {
                McpHttpResponse(200, "application/json", null, null, """{"jsonrpc":"2.0","id":1,"result":{}}""")
            }
        }
        val resp = McpJsonRpcClient.postWithRedirects(
            url = "https://a.example.com/mcp",
            headers = mapOf("Authorization" to "Bearer top-secret", "X-DroidMCP-Key" to "droid-secret"),
            jsonBody = "{}",
            webAccess = true,
            transport = transport,
        )
        assertEquals(200, resp.code)
        assertEquals(2, sent.size)
        assertEquals("Bearer top-secret", sent[0].second["Authorization"])
        assertEquals("droid-secret", sent[0].second["X-DroidMCP-Key"])
        assertTrue(sent[1].second["Authorization"] == null)
        assertTrue(sent[1].second["X-DroidMCP-Key"] == null)
    }

    @Test
    fun headerValidationAndLegacyAuthMigrationWork() {
        val prefs = InMemorySharedPreferences()
        val manager = McpManager(prefs, McpJsonRpcClient { _, _, _ -> McpHttpResponse(200, "", null, null, "{}") })
        assertTrue(manager.addServer("Bad", "http://127.0.0.1:3000/mcp", mapOf("Bad: Header" to "k")).isFailure)
        assertTrue(manager.addServer("Dup", "http://127.0.0.1:3000/mcp", mapOf("X-Key" to "1", "x-key" to "2")).isFailure)

        prefs.edit().putString(
            McpStore.PREFS_KEY_MCP_SERVERS,
            JSONArray().put(
                JSONObject()
                    .put("id", "legacy-1")
                    .put("name", "Legacy")
                    .put("url", "http://127.0.0.1:3000/mcp")
                    .put("authHeaderName", "X-DroidMCP-Key")
                    .put("authToken", "legacy-secret"),
            ).toString(),
        ).apply()
        val migrated = McpStore.read(prefs).single()
        assertEquals(mapOf("X-DroidMCP-Key" to "legacy-secret"), migrated.headers)
    }

    @Test
    fun selfSignedTlsIsRestrictedToLocalHttpsPersistedAndNotForwardedCrossOrigin() {
        val prefs = InMemorySharedPreferences()
        val manager = McpManager(prefs, McpJsonRpcClient { _, _, _ -> McpHttpResponse(200, "", null, null, "{}") })

        // Rejected for public https:// and plain http://
        assertTrue(manager.addServer("Public", "https://example.com/mcp", allowSelfSignedTls = true).isFailure)
        assertTrue(manager.addServer("PlainHttp", "http://192.168.1.219:8443/mcp", allowSelfSignedTls = true).isFailure)

        // Allowed and persisted for LAN https://
        val lan = manager.addServer(
            name = "DroidMCP App",
            url = "https://192.168.1.219:8443/mcp",
            headers = mapOf("X-DroidMCP-Key" to "k1"),
            allowSelfSignedTls = true,
        ).getOrThrow()
        assertTrue(lan.allowSelfSignedTls)

        val reloaded = McpManager(prefs, McpJsonRpcClient { _, _, _ -> McpHttpResponse(200, "", null, null, "{}") })
        assertTrue(reloaded.servers().single().allowSelfSignedTls)

        // Cross-origin redirect drops allowSelfSignedTls
        val tlsFlags = mutableListOf<Pair<String, Boolean>>()
        val transport = object : McpHttpTransport {
            override fun post(url: String, headers: Map<String, String>, jsonBody: String): McpHttpResponse =
                error("Expected 4-arg post")

            override fun postWithTls(
                url: String,
                headers: Map<String, String>,
                jsonBody: String,
                allowSelfSignedTls: Boolean,
            ): McpHttpResponse {
                tlsFlags += url to allowSelfSignedTls
                return if (url.startsWith("https://192.168.1.219")) {
                    McpHttpResponse(307, "", null, "https://example.com/mcp", "")
                } else {
                    McpHttpResponse(200, "application/json", null, null, """{"jsonrpc":"2.0","id":1,"result":{}}""")
                }
            }
        }
        val resp = McpJsonRpcClient.postWithRedirects(
            url = "https://192.168.1.219:8443/mcp",
            headers = emptyMap(),
            jsonBody = "{}",
            webAccess = true,
            transport = transport,
            allowSelfSignedTls = true,
        )
        assertEquals(200, resp.code)
        assertEquals(listOf("https://192.168.1.219:8443/mcp" to true, "https://example.com/mcp" to false), tlsFlags)
    }

    @Test
    fun toggleAllToolsEnablesAndDisablesAllDiscoveredTools() {
        val prefs = InMemorySharedPreferences()
        val client = McpJsonRpcClient { _, _, jsonBody ->
            val method = JSONObject(jsonBody).getString("method")
            when (method) {
                "initialize" -> """{"protocolVersion":"2025-03-26","capabilities":{"tools":{}}}"""
                "notifications/initialized" -> ""
                "tools/list" -> """{"tools":[
                    {"name":"alpha","description":"A","inputSchema":{"type":"object"}},
                    {"name":"beta","description":"B","inputSchema":{"type":"object"}}
                ]}"""
                else -> error("unexpected method $method")
            }.let { McpHttpResponse(200, "application/json", null, null, """{"jsonrpc":"2.0","id":1,"result":$it}""") }
        }
        val manager = McpManager(prefs, client)
        val server = manager.addServer("Local", "http://127.0.0.1:8080/mcp").getOrThrow()
        runBlocking { manager.connect(server.id, webAccess = false) }
        assertTrue(manager.servers().single().enabledTools.isEmpty())

        manager.toggleAllTools(server.id, enabled = true)
        assertEquals(setOf("alpha", "beta"), manager.servers().single().enabledTools)
        assertEquals(setOf("alpha", "beta"), McpStore.read(prefs).single().enabledTools)

        manager.toggleAllTools(server.id, enabled = false)
        assertTrue(manager.servers().single().enabledTools.isEmpty())
        assertTrue(McpStore.read(prefs).single().enabledTools.isEmpty())
    }

    @Test
    fun previouslyConnectedServersAutoReconnectRespectingWebAccessAndDisconnect() {
        val prefs = InMemorySharedPreferences()
        val client = McpJsonRpcClient { _, _, jsonBody ->
            val method = JSONObject(jsonBody).getString("method")
            when (method) {
                "initialize" -> """{"protocolVersion":"2025-03-26","capabilities":{"tools":{}}}"""
                "notifications/initialized" -> ""
                "tools/list" -> """{"tools":[{"name":"ping","description":"P","inputSchema":{"type":"object"}}]}"""
                else -> error("unexpected method $method")
            }.let { McpHttpResponse(200, "application/json", null, null, """{"jsonrpc":"2.0","id":1,"result":$it}""") }
        }
        val manager = McpManager(prefs, client)
        val local = manager.addServer("Local", "http://127.0.0.1:8080/mcp").getOrThrow()
        val remote = manager.addServer("Remote", "https://example.com/mcp").getOrThrow()
        assertFalse(local.autoConnect)
        assertFalse(remote.autoConnect)

        runBlocking {
            assertTrue(manager.connect(local.id, webAccess = false).isSuccess)
            assertTrue(manager.connect(remote.id, webAccess = true).isSuccess)
        }
        assertTrue(McpStore.read(prefs).first { it.id == local.id }.autoConnect)
        assertTrue(McpStore.read(prefs).first { it.id == remote.id }.autoConnect)

        // Fresh manager simulates app restart.
        val restarted = McpManager(prefs, client)
        assertEquals(listOf(local.id), restarted.autoConnectServerIds(webAccess = false))
        assertEquals(listOf(local.id, remote.id), restarted.autoConnectServerIds(webAccess = true))

        // Explicit disconnect clears autoConnect; web-access-off does not.
        restarted.onWebAccessChanged(webAccess = false)
        assertTrue(McpStore.read(prefs).first { it.id == remote.id }.autoConnect)

        restarted.disconnect(local.id)
        assertFalse(McpStore.read(prefs).first { it.id == local.id }.autoConnect)
        assertEquals(listOf(remote.id), restarted.autoConnectServerIds(webAccess = true))
    }

    @Test
    fun apiScopedMcpToolsPersistAndAreOmittedOnLocalModels() {
        val prefs = InMemorySharedPreferences()
        val client = McpJsonRpcClient { _, _, jsonBody ->
            val method = JSONObject(jsonBody).getString("method")
            when (method) {
                "initialize" -> """{"protocolVersion":"2025-03-26","capabilities":{"tools":{}}}"""
                "notifications/initialized" -> ""
                "tools/list" -> """{"tools":[
                    {"name":"alpha","description":"A","inputSchema":{"type":"object"}},
                    {"name":"beta","description":"B","inputSchema":{"type":"object"}}
                ]}"""
                else -> error("unexpected method $method")
            }.let { McpHttpResponse(200, "application/json", null, null, """{"jsonrpc":"2.0","id":1,"result":$it}""") }
        }
        val manager = McpManager(prefs, client)
        val server = manager.addServer("Local", "http://127.0.0.1:8080/mcp").getOrThrow()
        runBlocking { manager.connect(server.id, webAccess = false) }

        manager.toggleToolMode(server.id, "alpha", org.bindx.chat.tools.ApiScopeToggle.ON)
        manager.toggleToolMode(server.id, "beta", org.bindx.chat.tools.ApiScopeToggle.API)

        val persisted = McpStore.read(prefs).single()
        assertEquals(org.bindx.chat.tools.ApiScopeToggle.ON, persisted.toolMode("alpha"))
        assertEquals(org.bindx.chat.tools.ApiScopeToggle.API, persisted.toolMode("beta"))

        val localOffered = manager.offeredTools(masterEnabled = true, webAccess = false, localModel = true)
        assertEquals(listOf("mcp_local_alpha"), localOffered.map { it.functionName })

        val apiOffered = manager.offeredTools(masterEnabled = true, webAccess = false, localModel = false)
        assertEquals(listOf("mcp_local_alpha", "mcp_local_beta"), apiOffered.map { it.functionName })

        val blockedCall = runBlocking {
            manager.callTool("mcp_local_beta", "{}", webAccess = false, contextTokens = 4096, localModel = true)
        }
        assertTrue(blockedCall.second.error)

        manager.toggleAllToolsMode(server.id, org.bindx.chat.tools.ApiScopeToggle.API)
        assertTrue(manager.offeredTools(masterEnabled = true, webAccess = false, localModel = true).isEmpty())
        assertEquals(2, manager.offeredTools(masterEnabled = true, webAccess = false, localModel = false).size)
    }

    @Test
    fun discoveredToolsAreSortedAlphabeticallyCaseInsensitively() {
        val prefs = InMemorySharedPreferences()
        val client = McpJsonRpcClient { _, _, jsonBody ->
            val method = JSONObject(jsonBody).getString("method")
            when (method) {
                "initialize" -> """{"protocolVersion":"2025-03-26","capabilities":{"tools":{}}}"""
                "notifications/initialized" -> ""
                "tools/list" -> """{"tools":[
                    {"name":"zeta_tool","description":"Zeta","inputSchema":{"type":"object"}},
                    {"name":"Beta_tool","description":"Beta upper","inputSchema":{"type":"object"}},
                    {"name":"alpha_tool","description":"Alpha","inputSchema":{"type":"object"}},
                    {"name":"beta_tool","description":"Beta lower","inputSchema":{"type":"object"}}
                ]}"""
                else -> error("unexpected method $method")
            }.let { McpHttpResponse(200, "application/json", null, null, """{"jsonrpc":"2.0","id":1,"result":$it}""") }
        }
        val manager = McpManager(prefs, client)
        val server = manager.addServer("Zed Server", "http://127.0.0.1:8080/mcp").getOrThrow()
        runBlocking {
            assertTrue(manager.connect(server.id, webAccess = false).isSuccess)
        }

        val expectedOrder = listOf("alpha_tool", "Beta_tool", "beta_tool", "zeta_tool")
        assertEquals(expectedOrder, manager.stateOf(server.id).tools.map { it.remoteName })

        manager.toggleAllTools(server.id, enabled = true)
        assertEquals(
            expectedOrder.map { "$it · Zed Server" },
            manager.offeredTools(masterEnabled = true, webAccess = false).map { it.title },
        )

        val renamed = manager.updateServer(server.id, "Alpha Server", "http://127.0.0.1:8080/mcp").getOrThrow()
        assertEquals(expectedOrder, manager.stateOf(renamed.id).tools.map { it.remoteName })
        assertEquals(
            expectedOrder.map { "$it · Alpha Server" },
            manager.offeredTools(masterEnabled = true, webAccess = false).map { it.title },
        )
    }
}
