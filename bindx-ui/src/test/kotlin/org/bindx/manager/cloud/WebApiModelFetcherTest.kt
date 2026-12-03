package org.bindx.manager.cloud

import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class WebApiModelFetcherTest {

    private lateinit var serverSocket: ServerSocket
    private lateinit var baseUrl: String
    private val requests = CopyOnWriteArrayList<String>()

    @Volatile
    private var running = true

    @Volatile
    private var propsHandler: ((String?) -> Pair<Int, String>) = { _ ->
        404 to """{"error":"not found"}"""
    }

    @Volatile
    private var modelsResponseBody: String = """
        {
          "data": [
            {"id": "model-a"},
            {"id": "model-b"}
          ]
        }
    """.trimIndent()

    @Before
    fun setUp() {
        requests.clear()
        running = true
        serverSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        baseUrl = "http://127.0.0.1:${serverSocket.localPort}"
        thread(isDaemon = true) {
            while (running) {
                val socket = try {
                    serverSocket.accept()
                } catch (_: Exception) {
                    break
                }
                thread(isDaemon = true) {
                    socket.use { s ->
                        val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                        val requestLine = reader.readLine() ?: return@use
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val target = requestLine.split(" ").getOrNull(1) ?: "/"
                        requests.add(target)

                        val (code, body) = when {
                            target.startsWith("/v1/models") -> 200 to modelsResponseBody
                            target.startsWith("/props") -> {
                                val query = target.substringAfter("?", "")
                                val modelParam = query.split("&")
                                    .firstOrNull { it.startsWith("model=") }
                                    ?.substringAfter("model=")
                                    ?.let { URLDecoder.decode(it, "UTF-8") }
                                propsHandler(modelParam)
                            }
                            else -> 404 to """{"error":"not found"}"""
                        }

                        val bodyBytes = body.toByteArray(Charsets.UTF_8)
                        val statusText = if (code == 200) "OK" else "Error"
                        val header = "HTTP/1.1 $code $statusText\r\n" +
                            "Content-Type: application/json\r\n" +
                            "Content-Length: ${bodyBytes.size}\r\n" +
                            "Connection: close\r\n\r\n"
                        s.getOutputStream().apply {
                            write(header.toByteArray(Charsets.US_ASCII))
                            write(bodyBytes)
                            flush()
                        }
                    }
                }
            }
        }
    }

    @After
    fun tearDown() {
        running = false
        runCatching { serverSocket.close() }
    }

    @Test
    fun fetchModels_neverProbesPropsEvenForMultipleModels() = runBlocking {
        propsHandler = { _ ->
            200 to """{"role":"router","chat_template":"<think>"}"""
        }

        val fetcher = WebApiModelFetcher()
        val result = fetcher.fetchModels(
            baseUrl = baseUrl,
            modelsPath = "/v1/models",
            protocol = ApiProtocol.OPENAI_CHAT,
            author = "Local",
            apiKey = null,
        )

        assertTrue(result is WebApiModelFetcher.FetchResult.Success)
        val models = (result as WebApiModelFetcher.FetchResult.Success).models
        assertEquals(2, models.size)
        assertEquals(listOf("/v1/models"), requests.toList())
        assertTrue(models.all { !it.extraMetadata.containsKey("chat_template") })
    }

    @Test
    fun probeModelProps_singleModelLlamaServer_readsRootPropsWithoutModelQuery() = runBlocking {
        propsHandler = { model ->
            if (model == null) {
                200 to """{"chat_template":"{% if enable_thinking %}<think>{% endif %}","model_alias":"model-a"}"""
            } else {
                500 to """{"error":"unexpected per-model call"}"""
            }
        }

        val fetcher = WebApiModelFetcher()
        val res = fetcher.probeModelProps(baseUrl, apiKey = null, modelId = "model-a")

        assertTrue(res.isLlamaServer)
        assertEquals("{% if enable_thinking %}<think>{% endif %}", res.chatTemplate)
        assertEquals(listOf("/props"), requests.toList())
    }

    @Test
    fun probeModelProps_routerMode_queriesRequestedModelOnly() = runBlocking {
        propsHandler = { model ->
            when (model) {
                null -> 200 to """{"role":"router","models_autoload":true}"""
                "model-b" -> 200 to """{"chat_template":"<|im_start|>{{ content }}"}"""
                else -> 404 to """{"error":"missing"}"""
            }
        }

        val fetcher = WebApiModelFetcher()
        val res = fetcher.probeModelProps(baseUrl, apiKey = null, modelId = "model-b")

        assertTrue(res.isLlamaServer)
        assertEquals("<|im_start|>{{ content }}", res.chatTemplate)
        assertEquals(listOf("/props", "/props?model=model-b"), requests.toList())
    }

    @Test
    fun probeModelProps_nonLlamaServer_returnsIsLlamaServerFalse() = runBlocking {
        propsHandler = { _ -> 404 to """{"error":"Not Found"}""" }

        val fetcher = WebApiModelFetcher()
        val res = fetcher.probeModelProps(baseUrl, apiKey = null, modelId = "model-a")

        assertFalse(res.isLlamaServer)
        assertNull(res.chatTemplate)
        assertEquals(listOf("/props"), requests.toList())
    }

    @Test
    fun probeModelsProps_routerMode_probesAllModelsAndReportsProgress() = runBlocking {
        propsHandler = { model ->
            when (model) {
                null -> 200 to """{"role":"router"}"""
                "model-a" -> 200 to """{"chat_template":"tmpl-a"}"""
                "model-b" -> 200 to """{"chat_template":"tmpl-b"}"""
                else -> 404 to """{}"""
            }
        }

        val progress = mutableListOf<Triple<Int, Int, String>>()
        val fetcher = WebApiModelFetcher()
        val res = fetcher.probeModelsProps(baseUrl, apiKey = null, modelIds = listOf("model-a", "model-b")) { idx, total, id ->
            progress.add(Triple(idx, total, id))
        }

        assertTrue(res.isLlamaServer)
        assertEquals(2, res.probedCount)
        assertEquals(mapOf("model-a" to "tmpl-a", "model-b" to "tmpl-b"), res.templatesById)
        assertEquals(
            listOf(Triple(0, 2, "model-a"), Triple(1, 2, "model-b")),
            progress,
        )
    }

    @Test
    fun probeModelsProps_nonLlamaServer_stopsAfterRootProps() = runBlocking {
        propsHandler = { _ -> 404 to """{"error":"Not Found"}""" }

        val fetcher = WebApiModelFetcher()
        val res = fetcher.probeModelsProps(baseUrl, apiKey = null, modelIds = listOf("model-a", "model-b"))

        assertFalse(res.isLlamaServer)
        assertEquals(0, res.probedCount)
        assertTrue(res.templatesById.isEmpty())
        assertEquals(listOf("/props"), requests.toList())
    }
}
