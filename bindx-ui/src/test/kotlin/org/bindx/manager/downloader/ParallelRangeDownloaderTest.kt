package org.bindx.manager.downloader

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ParallelRangeDownloaderTest {

    private fun testPayload(size: Int): ByteArray = ByteArray(size) { i -> ((i * 31 + 7) and 0xFF).toByte() }

    private fun parseRange(header: String?, totalLen: Int): Pair<Int, Int> {
        val spec = header!!.removePrefix("bytes=")
        val parts = spec.split('-')
        val start = parts[0].toInt()
        val end = if (parts[1].isEmpty()) totalLen - 1 else parts[1].toInt()
        return start to end
    }

    @Test
    fun parallelChunksWithOutOfOrderDelaysProduceExactOutput(): Unit = runBlocking {
        val payload = testPayload(64 * 1024)
        val out = ByteArrayOutputStream()
        val rangeHeaders = CopyOnWriteArrayList<String>()
        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)

        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val range = chain.request().header("Range")
            rangeHeaders.add(range ?: "none")
            val (start, end) = parseRange(range, payload.size)
            val cur = inFlight.incrementAndGet()
            maxInFlight.updateAndGet { prev -> maxOf(prev, cur) }
            try {
                // Reverse delay: earlier chunks wait longer so later chunks finish first
                val delayMs = ((payload.size - start).toLong() * 80L) / payload.size
                Thread.sleep(delayMs)
            } finally {
                inFlight.decrementAndGet()
            }
            val slice = payload.copyOfRange(start, end + 1)
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(206)
                .message("Partial Content")
                .header("Content-Range", "bytes $start-$end/${payload.size}")
                .body(slice.toResponseBody("application/octet-stream".toMediaType()))
                .build()
        }.build()

        val outcome = ParallelRangeDownloader.downloadFile(
            httpClient = client,
            url = "https://example.com/model.gguf",
            displayLabel = "model.gguf",
            from = 0L,
            expectedFileSize = payload.size.toLong(),
            authToken = null,
            openOutput = { out },
            onProgress = { _, _ -> },
            shouldStop = { false },
            parallelism = 4,
            chunkSizeBytes = 8 * 1024L,
            minParallelBytes = 16 * 1024L,
            writeBufferBytes = 4 * 1024,
        )

        assertTrue(outcome is TransferOutcome.Ok)
        assertEquals(payload.size.toLong(), (outcome as TransferOutcome.Ok).bytesWrittenThisAttempt)
        assertArrayEquals(payload, out.toByteArray())
        assertTrue("Expected multiple parallel chunks, got ${rangeHeaders.size}", rangeHeaders.size >= 8)
        assertTrue("Expected concurrent fetches (maxInFlight=${maxInFlight.get()})", maxInFlight.get() >= 2)
    }

    @Test
    fun resumeFromMidpointAppendsRemainingChunksInParallel(): Unit = runBlocking {
        val payload = testPayload(48 * 1024)
        val midpoint = 16 * 1024
        val out = ByteArrayOutputStream().apply {
            write(payload.copyOfRange(0, midpoint))
        }
        val rangeHeaders = CopyOnWriteArrayList<String>()

        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val range = chain.request().header("Range")
            rangeHeaders.add(range!!)
            val (start, end) = parseRange(range, payload.size)
            val slice = payload.copyOfRange(start, end + 1)
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(206)
                .message("Partial Content")
                .header("Content-Range", "bytes $start-$end/${payload.size}")
                .body(slice.toResponseBody("application/octet-stream".toMediaType()))
                .build()
        }.build()

        val outcome = ParallelRangeDownloader.downloadFile(
            httpClient = client,
            url = "https://example.com/model.gguf",
            displayLabel = "model.gguf",
            from = midpoint.toLong(),
            expectedFileSize = payload.size.toLong(),
            authToken = null,
            openOutput = { out },
            onProgress = { _, _ -> },
            shouldStop = { false },
            parallelism = 4,
            chunkSizeBytes = 8 * 1024L,
            minParallelBytes = 16 * 1024L,
            writeBufferBytes = 4 * 1024,
        )

        assertTrue(outcome is TransferOutcome.Ok)
        assertEquals((payload.size - midpoint).toLong(), (outcome as TransferOutcome.Ok).bytesWrittenThisAttempt)
        assertArrayEquals(payload, out.toByteArray())
        assertEquals("bytes=$midpoint-${midpoint + 8 * 1024 - 1}", rangeHeaders.first())
    }

    @Test
    fun serverReturning200FallsBackToSingleStream(): Unit = runBlocking {
        val payload = testPayload(24 * 1024)
        val out = ByteArrayOutputStream()
        val calls = AtomicInteger(0)

        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(payload.toResponseBody("application/octet-stream".toMediaType()))
                .build()
        }.build()

        val outcome = ParallelRangeDownloader.downloadFile(
            httpClient = client,
            url = "https://example.com/model.gguf",
            displayLabel = "model.gguf",
            from = 0L,
            expectedFileSize = 0L,
            authToken = null,
            openOutput = { out },
            onProgress = { _, _ -> },
            shouldStop = { false },
            parallelism = 4,
            chunkSizeBytes = 8 * 1024L,
            minParallelBytes = 16 * 1024L,
            writeBufferBytes = 4 * 1024,
        )

        assertTrue(outcome is TransferOutcome.Ok)
        assertEquals(1, calls.get())
        assertArrayEquals(payload, out.toByteArray())
    }

    @Test
    fun stopMidTransferLeavesContiguousPrefix(): Unit = runBlocking {
        val payload = testPayload(64 * 1024)
        val out = ByteArrayOutputStream()
        val stopFlag = AtomicBoolean(false)

        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val (start, end) = parseRange(chain.request().header("Range"), payload.size)
            if (start >= 24 * 1024) {
                stopFlag.set(true)
            }
            val slice = payload.copyOfRange(start, end + 1)
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(206)
                .message("Partial Content")
                .header("Content-Range", "bytes $start-$end/${payload.size}")
                .body(slice.toResponseBody("application/octet-stream".toMediaType()))
                .build()
        }.build()

        val outcome = ParallelRangeDownloader.downloadFile(
            httpClient = client,
            url = "https://example.com/model.gguf",
            displayLabel = "model.gguf",
            from = 0L,
            expectedFileSize = payload.size.toLong(),
            authToken = null,
            openOutput = { out },
            onProgress = { _, _ -> },
            shouldStop = { stopFlag.get() },
            parallelism = 3,
            chunkSizeBytes = 8 * 1024L,
            minParallelBytes = 16 * 1024L,
            writeBufferBytes = 4 * 1024,
        )

        assertTrue(outcome is TransferOutcome.Stopped)
        val written = out.toByteArray()
        assertTrue(written.size < payload.size)
        assertArrayEquals(payload.copyOfRange(0, written.size), written)
    }

    @Test
    fun signedCdnRedirectReusedAndReresolvedOn403(): Unit = runBlocking {
        val payload = testPayload(40 * 1024)
        val out = ByteArrayOutputStream()
        val originUrl = "https://huggingface.co/org/repo/resolve/main/model.gguf"
        val cdnUrl1 = "https://cdn.example.net/blob-v1"
        val cdnUrl2 = "https://cdn.example.net/blob-v2"
        val originHits = AtomicInteger(0)
        val expiredOnce = AtomicBoolean(false)
        val cdnSawAuth = AtomicBoolean(false)

        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val url = req.url.toString()
            val (start, end) = parseRange(req.header("Range"), payload.size)

            when (url) {
                originUrl -> {
                    val hit = originHits.incrementAndGet()
                    assertEquals("Bearer hf_secret", req.header("Authorization"))
                    val targetCdn = if (hit == 1) cdnUrl1 else cdnUrl2
                    val redirectedReq = req.newBuilder().url(targetCdn).removeHeader("Authorization").build()
                    val slice = payload.copyOfRange(start, end + 1)
                    Response.Builder()
                        .request(redirectedReq)
                        .protocol(Protocol.HTTP_1_1)
                        .code(206)
                        .message("Partial Content")
                        .header("Content-Range", "bytes $start-$end/${payload.size}")
                        .body(slice.toResponseBody("application/octet-stream".toMediaType()))
                        .build()
                }

                cdnUrl1 -> {
                    if (req.header("Authorization") != null) cdnSawAuth.set(true)
                    if (!expiredOnce.getAndSet(true)) {
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(403)
                            .message("Forbidden")
                            .body("expired".toByteArray().toResponseBody("text/plain".toMediaType()))
                            .build()
                    } else {
                        val slice = payload.copyOfRange(start, end + 1)
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(206)
                            .message("Partial Content")
                            .header("Content-Range", "bytes $start-$end/${payload.size}")
                            .body(slice.toResponseBody("application/octet-stream".toMediaType()))
                            .build()
                    }
                }

                cdnUrl2 -> {
                    if (req.header("Authorization") != null) cdnSawAuth.set(true)
                    val slice = payload.copyOfRange(start, end + 1)
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(206)
                        .message("Partial Content")
                        .header("Content-Range", "bytes $start-$end/${payload.size}")
                        .body(slice.toResponseBody("application/octet-stream".toMediaType()))
                        .build()
                }

                else -> error("Unexpected URL: $url")
            }
        }.build()

        val outcome = ParallelRangeDownloader.downloadFile(
            httpClient = client,
            url = originUrl,
            displayLabel = "model.gguf",
            from = 0L,
            expectedFileSize = payload.size.toLong(),
            authToken = "hf_secret",
            openOutput = { out },
            onProgress = { _, _ -> },
            shouldStop = { false },
            parallelism = 2,
            chunkSizeBytes = 8 * 1024L,
            minParallelBytes = 16 * 1024L,
            writeBufferBytes = 4 * 1024,
        )

        assertTrue(outcome is TransferOutcome.Ok)
        assertArrayEquals(payload, out.toByteArray())
        assertEquals(2, originHits.get())
        assertFalse("Auth header must not be sent to third-party CDN", cdnSawAuth.get())
    }

    @Test
    fun transientChunkFailureRetriesAndCompletes(): Unit = runBlocking {
        val payload = testPayload(32 * 1024)
        val out = ByteArrayOutputStream()
        val failedOnce503 = AtomicBoolean(false)
        val failedOnceIo = AtomicBoolean(false)

        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val (start, end) = parseRange(chain.request().header("Range"), payload.size)
            if (start == 8 * 1024 && !failedOnceIo.getAndSet(true)) {
                throw IOException("Simulated socket reset")
            }
            if (start == 16 * 1024 && !failedOnce503.getAndSet(true)) {
                return@addInterceptor Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(503)
                    .message("Service Unavailable")
                    .body("retry".toByteArray().toResponseBody("text/plain".toMediaType()))
                    .build()
            }
            val slice = payload.copyOfRange(start, end + 1)
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(206)
                .message("Partial Content")
                .header("Content-Range", "bytes $start-$end/${payload.size}")
                .body(slice.toResponseBody("application/octet-stream".toMediaType()))
                .build()
        }.build()

        val outcome = ParallelRangeDownloader.downloadFile(
            httpClient = client,
            url = "https://example.com/model.gguf",
            displayLabel = "model.gguf",
            from = 0L,
            expectedFileSize = payload.size.toLong(),
            authToken = null,
            openOutput = { out },
            onProgress = { _, _ -> },
            shouldStop = { false },
            parallelism = 3,
            chunkSizeBytes = 8 * 1024L,
            minParallelBytes = 16 * 1024L,
            writeBufferBytes = 4 * 1024,
        )

        assertTrue(outcome is TransferOutcome.Ok)
        assertArrayEquals(payload, out.toByteArray())
        assertTrue(failedOnce503.get())
        assertTrue(failedOnceIo.get())
    }

    @Test
    fun pwriteOutOfOrderStragglerDoesNotBlockLaterChunks(): Unit = runBlocking {
        val payload = testPayload(96 * 1024)
        val tmp = File.createTempFile("pwrite-straggler-", ".gguf")
        try {
            val completedOrder = CopyOnWriteArrayList<Int>()
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val (start, end) = parseRange(chain.request().header("Range"), payload.size)
                val chunkIdx = start / (8 * 1024)
                if (chunkIdx == 1) {
                    Thread.sleep(600L)
                }
                completedOrder.add(chunkIdx)
                val slice = payload.copyOfRange(start, end + 1)
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(206)
                    .message("Partial Content")
                    .header("Content-Range", "bytes $start-$end/${payload.size}")
                    .body(slice.toResponseBody("application/octet-stream".toMediaType()))
                    .build()
            }.build()

            val outcome = ParallelRangeDownloader.downloadFile(
                httpClient = client,
                url = "https://example.com/model.gguf",
                displayLabel = "model.gguf",
                from = 0L,
                expectedFileSize = payload.size.toLong(),
                authToken = null,
                openOutput = { error("Should use random-access pwrite path") },
                onProgress = { _, _ -> },
                shouldStop = { false },
                parallelism = 4,
                chunkSizeBytes = 8 * 1024L,
                minParallelBytes = 16 * 1024L,
                openRandomAccess = {
                    val raf = RandomAccessFile(tmp, "rw")
                    RandomAccessSink(raf.channel, raf)
                },
            )

            assertTrue(outcome is TransferOutcome.Ok)
            assertArrayEquals(payload, tmp.readBytes())
            val idx1Pos = completedOrder.indexOf(1)
            val idxLastPos = completedOrder.indexOf(11)
            assertTrue("Chunk 11 should finish before straggler chunk 1 (order=$completedOrder)", idxLastPos in 0 until idx1Pos)
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun pwriteResumeFromMidpointPreservesPrefix(): Unit = runBlocking {
        val payload = testPayload(64 * 1024)
        val midpoint = 16 * 1024
        val tmp = File.createTempFile("pwrite-resume-", ".gguf")
        try {
            tmp.writeBytes(payload.copyOfRange(0, midpoint))
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val (start, end) = parseRange(chain.request().header("Range"), payload.size)
                val slice = payload.copyOfRange(start, end + 1)
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(206)
                    .message("Partial Content")
                    .header("Content-Range", "bytes $start-$end/${payload.size}")
                    .body(slice.toResponseBody("application/octet-stream".toMediaType()))
                    .build()
            }.build()

            val outcome = ParallelRangeDownloader.downloadFile(
                httpClient = client,
                url = "https://example.com/model.gguf",
                displayLabel = "model.gguf",
                from = midpoint.toLong(),
                expectedFileSize = payload.size.toLong(),
                authToken = null,
                openOutput = { error("Should use random-access pwrite path") },
                onProgress = { _, _ -> },
                shouldStop = { false },
                parallelism = 4,
                chunkSizeBytes = 8 * 1024L,
                minParallelBytes = 16 * 1024L,
                openRandomAccess = {
                    val raf = RandomAccessFile(tmp, "rw")
                    RandomAccessSink(raf.channel, raf)
                },
            )

            assertTrue(outcome is TransferOutcome.Ok)
            assertEquals((payload.size - midpoint).toLong(), (outcome as TransferOutcome.Ok).bytesWrittenThisAttempt)
            assertArrayEquals(payload, tmp.readBytes())
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun pwriteStopTruncatesToContiguousPrefix(): Unit = runBlocking {
        val payload = testPayload(80 * 1024)
        val tmp = File.createTempFile("pwrite-stop-", ".gguf")
        try {
            val stopFlag = AtomicBoolean(false)
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val (start, end) = parseRange(chain.request().header("Range"), payload.size)
                val chunkIdx = start / (8 * 1024)
                if (chunkIdx == 2) {
                    // Delay chunk 2 so chunk 3 finishes first, then trigger stop
                    Thread.sleep(250L)
                    stopFlag.set(true)
                }
                val slice = payload.copyOfRange(start, end + 1)
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(206)
                    .message("Partial Content")
                    .header("Content-Range", "bytes $start-$end/${payload.size}")
                    .body(slice.toResponseBody("application/octet-stream".toMediaType()))
                    .build()
            }.build()

            val outcome = ParallelRangeDownloader.downloadFile(
                httpClient = client,
                url = "https://example.com/model.gguf",
                displayLabel = "model.gguf",
                from = 0L,
                expectedFileSize = payload.size.toLong(),
                authToken = null,
                openOutput = { error("Should use random-access pwrite path") },
                onProgress = { _, _ -> },
                shouldStop = { stopFlag.get() },
                parallelism = 3,
                chunkSizeBytes = 8 * 1024L,
                minParallelBytes = 16 * 1024L,
                openRandomAccess = {
                    val raf = RandomAccessFile(tmp, "rw")
                    RandomAccessSink(raf.channel, raf)
                },
            )

            assertTrue(outcome is TransferOutcome.Stopped)
            val onDisk = tmp.readBytes()
            assertTrue("Stopped file should be smaller than total", onDisk.size < payload.size)
            assertArrayEquals(payload.copyOfRange(0, onDisk.size), onDisk)
        } finally {
            tmp.delete()
        }
    }
}
