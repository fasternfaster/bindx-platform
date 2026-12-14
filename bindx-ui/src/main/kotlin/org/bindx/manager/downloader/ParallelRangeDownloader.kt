package org.bindx.manager.downloader

import android.util.Log
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response

class RandomAccessSink(
    val channel: FileChannel,
    private val owner: Closeable? = null,
) : Closeable {
    override fun close() {
        var firstErr: Throwable? = null
        try {
            channel.close()
        } catch (t: Throwable) {
            firstErr = t
        }
        try {
            owner?.close()
        } catch (t: Throwable) {
            if (firstErr == null) firstErr = t
        }
        if (firstErr != null) throw firstErr
    }
}

internal sealed class TransferOutcome {
    data class Ok(
        val bytesWrittenThisAttempt: Long,
        val observedTotal: Long,
    ) : TransferOutcome()

    object Restart : TransferOutcome()
    object Stopped : TransferOutcome()
    object Keep : TransferOutcome()
    data class Unsatisfied(val contentRange: String?) : TransferOutcome()
    data class Fail(val message: String) : TransferOutcome()
}

/**
 * High-throughput file transfer using HTTP/1.1 parallel `Range` requests.
 * Prefers positional `FileChannel.write(buf, pos)` (`pwrite`) when [openRandomAccess] is available
 * so out-of-order CDN chunks never head-of-line block each other, while truncating to the
 * contiguous completed prefix on stop/pause. Falls back to an ordered sliding-window
 * [BufferedOutputStream] when random access is unavailable.
 */
internal object ParallelRangeDownloader {
    const val DEFAULT_PARALLELISM = 8
    const val DEFAULT_CHUNK_SIZE_BYTES = 4L * 1024L * 1024L
    const val DEFAULT_MIN_PARALLEL_BYTES = 16L * 1024L * 1024L
    const val DEFAULT_WRITE_BUFFER_BYTES = 1024 * 1024
    const val STREAM_READ_BUFFER_BYTES = 256 * 1024
    const val MAX_CHUNK_RETRIES = 2
    private const val PROGRESS_REPORT_STEP_BYTES = 1024L * 1024L

    suspend fun downloadFile(
        httpClient: OkHttpClient,
        url: String,
        displayLabel: String,
        from: Long,
        expectedFileSize: Long,
        authToken: String?,
        openOutput: () -> OutputStream?,
        onProgress: suspend (carriedBytes: Long, observedTotal: Long) -> Unit,
        shouldStop: () -> Boolean,
        activeCalls: MutableSet<Call> = ConcurrentHashMap.newKeySet(),
        parallelism: Int = DEFAULT_PARALLELISM,
        chunkSizeBytes: Long = DEFAULT_CHUNK_SIZE_BYTES,
        minParallelBytes: Long = DEFAULT_MIN_PARALLEL_BYTES,
        writeBufferBytes: Int = DEFAULT_WRITE_BUFFER_BYTES,
        openRandomAccess: (() -> RandomAccessSink?)? = null,
    ): TransferOutcome = withContext(Dispatchers.IO) {
        val startedNs = System.nanoTime()
        val transferClient = httpClient.newBuilder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .build()
        val capture = DownloadSizeCapture()
        val captureClient = transferClient.newBuilder()
            .addNetworkInterceptor(capture)
            .build()

        val useRangeProbe = expectedFileSize <= 0L || expectedFileSize >= from + minParallelBytes
        val initialRangeHeader = when {
            useRangeProbe -> "bytes=$from-${from + chunkSizeBytes - 1}"
            from > 0L -> "bytes=$from-"
            else -> null
        }

        val initialCall = captureClient.newCall(
            buildRequest(url, initialRangeHeader, authToken),
        )
        activeCalls.add(initialCall)

        var transferMode = "stream"
        val outcome: TransferOutcome = try {
            initialCall.execute().use { response ->
                activeCalls.remove(initialCall)
                val bodyLength = response.body?.contentLength() ?: -1L
                when {
                    from > 0L && response.code == 200 && !rangeWasIgnored(from, response.code, bodyLength) ->
                        TransferOutcome.Restart

                    shouldStop() ->
                        TransferOutcome.Stopped

                    response.code == 416 && from > 0L ->
                        TransferOutcome.Unsatisfied(response.header("Content-Range"))

                    !response.isSuccessful ->
                        TransferOutcome.Fail("Download failed HTTP ${response.code} for $displayLabel")

                    else -> {
                        val body = response.body
                            ?: return@use TransferOutcome.Fail("Empty response body for $displayLabel")
                        val httpTotal = httpDownloadTotal(
                            from = from,
                            code = response.code,
                            contentLength = bodyLength,
                            contentRange = response.header("Content-Range"),
                        )
                        val observedTotal = bestObservedTotal(httpTotal, capture.best())

                        val sink = if (response.code == 206 && useRangeProbe && openRandomAccess != null) {
                            try {
                                openRandomAccess.invoke()
                            } catch (_: Exception) {
                                null
                            }
                        } else {
                            null
                        }

                        if (sink != null) {
                            transferMode = "pwrite"
                            sink.use { ra ->
                                transferWithRandomAccess(
                                    client = transferClient,
                                    originalUrl = url,
                                    resolvedUrl = response.request.url.toString(),
                                    displayLabel = displayLabel,
                                    from = from,
                                    expectedFileSize = expectedFileSize,
                                    observedTotal = observedTotal,
                                    chunk0Stream = body.byteStream(),
                                    authToken = authToken,
                                    channel = ra.channel,
                                    shouldStop = shouldStop,
                                    activeCalls = activeCalls,
                                    parallelism = parallelism,
                                    chunkSizeBytes = chunkSizeBytes,
                                    onProgress = onProgress,
                                )
                            }
                        } else {
                            val rawOut = openOutput()
                                ?: return@use TransferOutcome.Fail("Failed to open output stream for $displayLabel")

                            BufferedOutputStream(rawOut, writeBufferBytes).use { bos ->
                                if (response.code != 206 || !useRangeProbe) {
                                    streamSingleResponse(
                                        inputStream = body.byteStream(),
                                        bos = bos,
                                        from = from,
                                        skipInitial = if (rangeWasIgnored(from, response.code, bodyLength)) from else 0L,
                                        observedTotal = observedTotal,
                                        shouldStop = shouldStop,
                                        onProgress = onProgress,
                                    )
                                } else {
                                    val resolvedUrl = response.request.url.toString()
                                    val chunk0Result = streamSingleResponse(
                                        inputStream = body.byteStream(),
                                        bos = bos,
                                        from = from,
                                        skipInitial = 0L,
                                        observedTotal = observedTotal,
                                        shouldStop = shouldStop,
                                        onProgress = onProgress,
                                    )
                                    if (chunk0Result !is TransferOutcome.Ok) {
                                        return@use chunk0Result
                                    }
                                    val writtenSoFar = chunk0Result.bytesWrittenThisAttempt
                                    val nextByte = from + writtenSoFar
                                    val knownTotal = when {
                                        observedTotal > 0L -> observedTotal
                                        expectedFileSize > 0L -> expectedFileSize
                                        else -> -1L
                                    }

                                    if (knownTotal > 0L && nextByte >= knownTotal) {
                                        bos.flush()
                                        TransferOutcome.Ok(writtenSoFar, knownTotal)
                                    } else if (knownTotal <= 0L || (knownTotal - nextByte) < chunkSizeBytes) {
                                        streamTailSequential(
                                            client = transferClient,
                                            url = resolvedUrl,
                                            originalUrl = url,
                                            displayLabel = displayLabel,
                                            from = nextByte,
                                            initialWritten = writtenSoFar,
                                            knownTotal = knownTotal,
                                            authToken = authToken,
                                            bos = bos,
                                            shouldStop = shouldStop,
                                            activeCalls = activeCalls,
                                            onProgress = onProgress,
                                        )
                                    } else {
                                        runParallelChunks(
                                            client = transferClient,
                                            originalUrl = url,
                                            initialResolvedUrl = resolvedUrl,
                                            displayLabel = displayLabel,
                                            startByte = nextByte,
                                            totalBytes = knownTotal,
                                            initialWritten = writtenSoFar,
                                            authToken = authToken,
                                            bos = bos,
                                            shouldStop = shouldStop,
                                            activeCalls = activeCalls,
                                            parallelism = parallelism,
                                            chunkSizeBytes = chunkSizeBytes,
                                            onProgress = onProgress,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (shouldStop()) {
                TransferOutcome.Stopped
            } else {
                TransferOutcome.Fail(
                    "Download error for $displayLabel: ${e.message ?: e.javaClass.simpleName}",
                )
            }
        } finally {
            activeCalls.remove(initialCall)
        }

        if (outcome is TransferOutcome.Ok) {
            val elapsedSec = ((System.nanoTime() - startedNs) / 1_000_000_000.0).coerceAtLeast(0.001)
            val mbPerSec = (outcome.bytesWrittenThisAttempt / 1_000_000.0) / elapsedSec
            logInfo(
                "Transfer complete mode=$transferMode parallelism=$parallelism file=$displayLabel " +
                    "bytes=${outcome.bytesWrittenThisAttempt} rate=${"%.1f".format(mbPerSec)}MB/s",
            )
        }
        outcome
    }

    private suspend fun transferWithRandomAccess(
        client: OkHttpClient,
        originalUrl: String,
        resolvedUrl: String,
        displayLabel: String,
        from: Long,
        expectedFileSize: Long,
        observedTotal: Long,
        chunk0Stream: InputStream,
        authToken: String?,
        channel: FileChannel,
        shouldStop: () -> Boolean,
        activeCalls: MutableSet<Call>,
        parallelism: Int,
        chunkSizeBytes: Long,
        onProgress: suspend (carriedBytes: Long, observedTotal: Long) -> Unit,
    ): TransferOutcome {
        if (from == 0L) {
            channel.truncate(0L)
        }
        val chunk0Buf = ByteArray(STREAM_READ_BUFFER_BYTES)
        var chunk0Written = 0L
        var writePos = from
        var readCount: Int
        while (chunk0Stream.read(chunk0Buf).also { readCount = it } != -1) {
            if (shouldStop()) {
                channel.truncate(writePos)
                return TransferOutcome.Stopped
            }
            if (readCount <= 0) continue
            writeChannelFully(channel, chunk0Buf, readCount, writePos)
            writePos += readCount
            chunk0Written += readCount
            onProgress(writePos, observedTotal)
        }

        val nextByte = from + chunk0Written
        val knownTotal = when {
            observedTotal > 0L -> observedTotal
            expectedFileSize > 0L -> expectedFileSize
            else -> -1L
        }

        if (knownTotal > 0L && nextByte >= knownTotal) {
            return TransferOutcome.Ok(chunk0Written, knownTotal)
        }

        if (knownTotal <= 0L || (knownTotal - nextByte) < chunkSizeBytes) {
            val targetUrl = if (resolvedUrl != originalUrl) resolvedUrl else originalUrl
            val call = client.newCall(buildRequest(targetUrl, "bytes=$nextByte-", authToken))
            activeCalls.add(call)
            return try {
                call.execute().use { resp ->
                    activeCalls.remove(call)
                    val finalResp = if ((resp.code == 401 || resp.code == 403) && targetUrl != originalUrl) {
                        resp.close()
                        val retryCall = client.newCall(buildRequest(originalUrl, "bytes=$nextByte-", authToken))
                        activeCalls.add(retryCall)
                        retryCall.execute()
                    } else {
                        resp
                    }
                    finalResp.use { r ->
                        if (shouldStop()) {
                            channel.truncate(nextByte)
                            return@use TransferOutcome.Stopped
                        }
                        if (!r.isSuccessful) {
                            channel.truncate(nextByte)
                            return@use TransferOutcome.Fail("Download failed HTTP ${r.code} for $displayLabel")
                        }
                        val tailBody = r.body ?: run {
                            channel.truncate(nextByte)
                            return@use TransferOutcome.Fail("Empty response body for $displayLabel")
                        }
                        val bodyLen = tailBody.contentLength()
                        val total = if (knownTotal > 0L) {
                            knownTotal
                        } else {
                            httpDownloadTotal(nextByte, r.code, bodyLen, r.header("Content-Range"))
                        }
                        var skip = if (rangeWasIgnored(nextByte, r.code, bodyLen)) nextByte else 0L
                        var tailPos = nextByte
                        var tailWritten = 0L
                        val buf = ByteArray(STREAM_READ_BUFFER_BYTES)
                        val stream = tailBody.byteStream()
                        while (stream.read(buf).also { readCount = it } != -1) {
                            if (shouldStop()) {
                                channel.truncate(tailPos)
                                return@use TransferOutcome.Stopped
                            }
                            var off = 0
                            var cnt = readCount
                            if (skip > 0L) {
                                val drop = minOf(skip, cnt.toLong()).toInt()
                                skip -= drop
                                off += drop
                                cnt -= drop
                            }
                            if (cnt <= 0) continue
                            writeChannelFully(channel, buf, cnt, tailPos, off)
                            tailPos += cnt
                            tailWritten += cnt
                            onProgress(tailPos, total)
                        }
                        if (skip > 0L) {
                            channel.truncate(nextByte)
                            TransferOutcome.Keep
                        } else {
                            TransferOutcome.Ok(chunk0Written + tailWritten, total)
                        }
                    }
                }
            } finally {
                activeCalls.remove(call)
            }
        }

        return runParallelChunksRandomAccess(
            client = client,
            originalUrl = originalUrl,
            initialResolvedUrl = resolvedUrl,
            displayLabel = displayLabel,
            startByte = nextByte,
            totalBytes = knownTotal,
            initialWritten = chunk0Written,
            authToken = authToken,
            channel = channel,
            shouldStop = shouldStop,
            activeCalls = activeCalls,
            parallelism = parallelism,
            chunkSizeBytes = chunkSizeBytes,
            onProgress = onProgress,
        )
    }

    private suspend fun runParallelChunksRandomAccess(
        client: OkHttpClient,
        originalUrl: String,
        initialResolvedUrl: String,
        displayLabel: String,
        startByte: Long,
        totalBytes: Long,
        initialWritten: Long,
        authToken: String?,
        channel: FileChannel,
        shouldStop: () -> Boolean,
        activeCalls: MutableSet<Call>,
        parallelism: Int,
        chunkSizeBytes: Long,
        onProgress: suspend (carriedBytes: Long, observedTotal: Long) -> Unit,
    ): TransferOutcome = coroutineScope {
        val remainingBytes = totalBytes - startByte
        val numChunks = ((remainingBytes + chunkSizeBytes - 1L) / chunkSizeBytes).toInt()
        val workerCount = minOf(parallelism.coerceAtLeast(1), numChunks)

        val resolvedUrl = AtomicReference(initialResolvedUrl)
        val nextChunkToFetch = AtomicInteger(0)
        val completedChunks = ConcurrentHashMap.newKeySet<Int>()
        val liveBytes = AtomicLong(startByte)
        val aborted = AtomicBoolean(false)
        val failure = AtomicReference<String?>(null)

        fun abort(errorMsg: String? = null) {
            aborted.set(true)
            if (errorMsg != null) {
                failure.compareAndSet(null, errorMsg)
            }
            for (c in activeCalls.toList()) {
                c.cancel()
            }
        }

        val workers = List(workerCount) {
            launch(Dispatchers.IO) {
                val buf = ByteArray(STREAM_READ_BUFFER_BYTES)
                while (!aborted.get() && !shouldStop()) {
                    val idx = nextChunkToFetch.getAndIncrement()
                    if (idx >= numChunks) break

                    val chunkStart = startByte + idx.toLong() * chunkSizeBytes
                    val chunkEnd = minOf(totalBytes - 1L, chunkStart + chunkSizeBytes - 1L)
                    val expectedLen = (chunkEnd - chunkStart + 1L).toInt()

                    try {
                        streamChunkToChannelWithRetries(
                            client = client,
                            originalUrl = originalUrl,
                            resolvedUrl = resolvedUrl,
                            displayLabel = displayLabel,
                            chunkStart = chunkStart,
                            chunkEnd = chunkEnd,
                            expectedLen = expectedLen,
                            authToken = authToken,
                            channel = channel,
                            buf = buf,
                            shouldStop = { aborted.get() || shouldStop() },
                            activeCalls = activeCalls,
                            onBytesDelta = { delta ->
                                val totalNow = liveBytes.addAndGet(delta)
                                onProgress(totalNow.coerceAtMost(totalBytes), totalBytes)
                            },
                        )
                        if (aborted.get() || shouldStop()) {
                            break
                        }
                        completedChunks.add(idx)
                    } catch (e: CancellationException) {
                        abort(null)
                        throw e
                    } catch (e: Exception) {
                        if (!shouldStop()) {
                            abort(e.message ?: "Download error for $displayLabel")
                        } else {
                            abort(null)
                        }
                    }
                }
            }
        }

        for (w in workers) {
            w.join()
        }

        val err = failure.get()
        if (!shouldStop() && err == null && completedChunks.size == numChunks) {
            return@coroutineScope TransferOutcome.Ok(initialWritten + remainingBytes, totalBytes)
        }

        var contiguousCount = 0
        while (contiguousCount < numChunks && completedChunks.contains(contiguousCount)) {
            contiguousCount++
        }
        val contiguousEnd = minOf(totalBytes, startByte + contiguousCount.toLong() * chunkSizeBytes)
        try {
            channel.truncate(contiguousEnd)
        } catch (_: Exception) {
        }

        when {
            shouldStop() -> TransferOutcome.Stopped
            err != null -> TransferOutcome.Fail(err)
            else -> TransferOutcome.Stopped
        }
    }

    private suspend fun streamChunkToChannelWithRetries(
        client: OkHttpClient,
        originalUrl: String,
        resolvedUrl: AtomicReference<String>,
        displayLabel: String,
        chunkStart: Long,
        chunkEnd: Long,
        expectedLen: Int,
        authToken: String?,
        channel: FileChannel,
        buf: ByteArray,
        shouldStop: () -> Boolean,
        activeCalls: MutableSet<Call>,
        onBytesDelta: suspend (Long) -> Unit,
    ) {
        val rangeHeader = "bytes=$chunkStart-$chunkEnd"
        var lastException: Exception? = null
        var forceOriginal = false

        for (attempt in 0..MAX_CHUNK_RETRIES) {
            if (shouldStop()) throw IOException("Stopped")
            val targetUrl = if (forceOriginal) originalUrl else resolvedUrl.get()
            forceOriginal = false
            val call = client.newCall(buildRequest(targetUrl, rangeHeader, authToken))
            activeCalls.add(call)
            var writtenThisAttempt = 0
            try {
                call.execute().use { response ->
                    activeCalls.remove(call)
                    if ((response.code == 401 || response.code == 403) && targetUrl != originalUrl) {
                        forceOriginal = true
                        return@use
                    }
                    if (response.code >= 500 && attempt < MAX_CHUNK_RETRIES) {
                        lastException = IOException("HTTP ${response.code} for $displayLabel")
                        return@use
                    }
                    if (response.code != 206) {
                        throw IOException("Unexpected HTTP ${response.code} for $displayLabel ($rangeHeader)")
                    }
                    val finalUrl = response.request.url.toString()
                    if (targetUrl == originalUrl && finalUrl != originalUrl) {
                        resolvedUrl.set(finalUrl)
                    }
                    val body = response.body ?: throw IOException("Empty chunk body for $displayLabel")
                    val stream = body.byteStream()
                    var writePos = chunkStart
                    var unreported = 0L
                    var readCount: Int
                    while (stream.read(buf).also { readCount = it } != -1) {
                        if (shouldStop()) throw IOException("Stopped")
                        if (readCount <= 0) continue
                        writeChannelFully(channel, buf, readCount, writePos)
                        writePos += readCount
                        writtenThisAttempt += readCount
                        unreported += readCount
                        if (unreported >= PROGRESS_REPORT_STEP_BYTES) {
                            onBytesDelta(unreported)
                            unreported = 0L
                        }
                    }
                    if (unreported > 0L) {
                        onBytesDelta(unreported)
                    }
                    if (writtenThisAttempt != expectedLen) {
                        throw IOException("Short chunk $writtenThisAttempt != $expectedLen for $displayLabel ($rangeHeader)")
                    }
                    return
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (writtenThisAttempt > 0) {
                    onBytesDelta(-writtenThisAttempt.toLong())
                }
                lastException = e
                if (shouldStop() || attempt >= MAX_CHUNK_RETRIES) {
                    throw e
                }
            } finally {
                activeCalls.remove(call)
            }

            if (!shouldStop() && attempt < MAX_CHUNK_RETRIES) {
                delay(if (attempt == 0) 300L else 1000L)
            }
        }
        throw lastException ?: IOException("Failed chunk $rangeHeader for $displayLabel")
    }

    private fun writeChannelFully(
        channel: FileChannel,
        buf: ByteArray,
        length: Int,
        position: Long,
        offset: Int = 0,
    ) {
        val bb = ByteBuffer.wrap(buf, offset, length)
        var pos = position
        while (bb.hasRemaining()) {
            val wrote = channel.write(bb, pos)
            if (wrote <= 0) throw IOException("FileChannel.write wrote 0 bytes at $pos")
            pos += wrote
        }
    }

    private suspend fun streamSingleResponse(
        inputStream: InputStream,
        bos: BufferedOutputStream,
        from: Long,
        skipInitial: Long,
        observedTotal: Long,
        shouldStop: () -> Boolean,
        onProgress: suspend (carriedBytes: Long, observedTotal: Long) -> Unit,
    ): TransferOutcome {
        val buffer = ByteArray(STREAM_READ_BUFFER_BYTES)
        var bytesRead: Int
        var written = 0L
        var skipLeft = skipInitial
        var halted = false

        while (inputStream.read(buffer).also { bytesRead = it } != -1) {
            if (shouldStop()) {
                halted = true
                break
            }
            var offset = 0
            var count = bytesRead
            if (skipLeft > 0L) {
                val drop = minOf(skipLeft, count.toLong()).toInt()
                skipLeft -= drop
                offset += drop
                count -= drop
            }
            if (count <= 0) continue
            bos.write(buffer, offset, count)
            written += count
            onProgress(from + written, observedTotal)
        }
        bos.flush()

        return when {
            halted || shouldStop() -> TransferOutcome.Stopped
            skipLeft > 0L -> TransferOutcome.Keep
            else -> TransferOutcome.Ok(written, observedTotal)
        }
    }

    private suspend fun streamTailSequential(
        client: OkHttpClient,
        url: String,
        originalUrl: String,
        displayLabel: String,
        from: Long,
        initialWritten: Long,
        knownTotal: Long,
        authToken: String?,
        bos: BufferedOutputStream,
        shouldStop: () -> Boolean,
        activeCalls: MutableSet<Call>,
        onProgress: suspend (carriedBytes: Long, observedTotal: Long) -> Unit,
    ): TransferOutcome {
        val targetUrl = if (url != originalUrl) url else originalUrl
        val call = client.newCall(buildRequest(targetUrl, "bytes=$from-", authToken))
        activeCalls.add(call)
        return try {
            call.execute().use { response ->
                activeCalls.remove(call)
                if ((response.code == 401 || response.code == 403) && targetUrl != originalUrl) {
                    val retryCall = client.newCall(buildRequest(originalUrl, "bytes=$from-", authToken))
                    activeCalls.add(retryCall)
                    return@use try {
                        retryCall.execute().use { retryResp ->
                            activeCalls.remove(retryCall)
                            consumeTailResponse(
                                response = retryResp,
                                displayLabel = displayLabel,
                                from = from,
                                initialWritten = initialWritten,
                                knownTotal = knownTotal,
                                bos = bos,
                                shouldStop = shouldStop,
                                onProgress = onProgress,
                            )
                        }
                    } finally {
                        activeCalls.remove(retryCall)
                    }
                }
                consumeTailResponse(
                    response = response,
                    displayLabel = displayLabel,
                    from = from,
                    initialWritten = initialWritten,
                    knownTotal = knownTotal,
                    bos = bos,
                    shouldStop = shouldStop,
                    onProgress = onProgress,
                )
            }
        } finally {
            activeCalls.remove(call)
        }
    }

    private suspend fun consumeTailResponse(
        response: Response,
        displayLabel: String,
        from: Long,
        initialWritten: Long,
        knownTotal: Long,
        bos: BufferedOutputStream,
        shouldStop: () -> Boolean,
        onProgress: suspend (carriedBytes: Long, observedTotal: Long) -> Unit,
    ): TransferOutcome {
        if (shouldStop()) return TransferOutcome.Stopped
        if (!response.isSuccessful) {
            return TransferOutcome.Fail("Download failed HTTP ${response.code} for $displayLabel")
        }
        val body = response.body ?: return TransferOutcome.Fail("Empty response body for $displayLabel")
        val bodyLen = body.contentLength()
        val skip = if (rangeWasIgnored(from, response.code, bodyLen)) from else 0L
        val total = if (knownTotal > 0L) knownTotal else httpDownloadTotal(from, response.code, bodyLen, response.header("Content-Range"))
        return when (val res = streamSingleResponse(body.byteStream(), bos, from, skip, total, shouldStop, onProgress)) {
            is TransferOutcome.Ok -> TransferOutcome.Ok(initialWritten + res.bytesWrittenThisAttempt, total)
            else -> res
        }
    }

    private suspend fun runParallelChunks(
        client: OkHttpClient,
        originalUrl: String,
        initialResolvedUrl: String,
        displayLabel: String,
        startByte: Long,
        totalBytes: Long,
        initialWritten: Long,
        authToken: String?,
        bos: BufferedOutputStream,
        shouldStop: () -> Boolean,
        activeCalls: MutableSet<Call>,
        parallelism: Int,
        chunkSizeBytes: Long,
        onProgress: suspend (carriedBytes: Long, observedTotal: Long) -> Unit,
    ): TransferOutcome = coroutineScope {
        val remainingBytes = totalBytes - startByte
        val numChunks = ((remainingBytes + chunkSizeBytes - 1L) / chunkSizeBytes).toInt()
        val workerCount = minOf(parallelism.coerceAtLeast(1), numChunks)

        val resolvedUrl = AtomicReference(initialResolvedUrl)
        val nextChunkToFetch = AtomicInteger(0)
        val semaphore = Semaphore(permits = workerCount * 3)
        val completed = ConcurrentHashMap<Int, ByteArray>()
        val readySignal = Channel<Unit>(Channel.CONFLATED)
        val aborted = AtomicBoolean(false)
        val failure = AtomicReference<String?>(null)

        fun cancelAllActive() {
            for (c in activeCalls.toList()) {
                c.cancel()
            }
        }

        fun abort(errorMsg: String? = null) {
            aborted.set(true)
            if (errorMsg != null) {
                failure.compareAndSet(null, errorMsg)
            }
            cancelAllActive()
            readySignal.trySend(Unit)
        }

        val workers = List(workerCount) {
            launch(Dispatchers.IO) {
                while (!aborted.get() && !shouldStop()) {
                    val idx = nextChunkToFetch.getAndIncrement()
                    if (idx >= numChunks) break

                    semaphore.acquire()
                    var stored = false
                    try {
                        if (aborted.get() || shouldStop()) {
                            break
                        }
                        val chunkStart = startByte + idx.toLong() * chunkSizeBytes
                        val chunkEnd = minOf(totalBytes - 1L, chunkStart + chunkSizeBytes - 1L)
                        val expectedLen = (chunkEnd - chunkStart + 1L).toInt()

                        val bytes = fetchChunkWithRetries(
                            client = client,
                            originalUrl = originalUrl,
                            resolvedUrl = resolvedUrl,
                            displayLabel = displayLabel,
                            chunkStart = chunkStart,
                            chunkEnd = chunkEnd,
                            expectedLen = expectedLen,
                            authToken = authToken,
                            shouldStop = { aborted.get() || shouldStop() },
                            activeCalls = activeCalls,
                        )
                        if (aborted.get() || shouldStop()) {
                            break
                        }
                        completed[idx] = bytes
                        stored = true
                        readySignal.trySend(Unit)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (!shouldStop()) {
                            abort(e.message ?: "Download error for $displayLabel")
                        } else {
                            abort(null)
                        }
                    } finally {
                        if (!stored) {
                            semaphore.release()
                        }
                    }
                }
            }
        }

        var writtenThisAttempt = initialWritten
        var nextToWrite = 0
        try {
            while (nextToWrite < numChunks) {
                if (shouldStop()) {
                    abort(null)
                    break
                }
                if (aborted.get()) break

                val bytes = completed.remove(nextToWrite)
                if (bytes != null) {
                    bos.write(bytes)
                    semaphore.release()
                    writtenThisAttempt += bytes.size
                    nextToWrite++
                    onProgress(startByte - initialWritten + writtenThisAttempt, totalBytes)
                } else {
                    withTimeoutOrNull(250L) {
                        readySignal.receive()
                    }
                }
            }
            bos.flush()
        } catch (e: CancellationException) {
            abort(null)
            throw e
        } catch (e: Exception) {
            abort("Write error for $displayLabel: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            if (nextToWrite < numChunks && !aborted.get()) {
                abort(null)
            }
            for (w in workers) {
                w.join()
            }
            readySignal.close()
        }

        val err = failure.get()
        when {
            shouldStop() -> TransferOutcome.Stopped
            err != null -> TransferOutcome.Fail(err)
            nextToWrite == numChunks -> TransferOutcome.Ok(writtenThisAttempt, totalBytes)
            else -> TransferOutcome.Stopped
        }
    }

    private suspend fun fetchChunkWithRetries(
        client: OkHttpClient,
        originalUrl: String,
        resolvedUrl: AtomicReference<String>,
        displayLabel: String,
        chunkStart: Long,
        chunkEnd: Long,
        expectedLen: Int,
        authToken: String?,
        shouldStop: () -> Boolean,
        activeCalls: MutableSet<Call>,
    ): ByteArray {
        val rangeHeader = "bytes=$chunkStart-$chunkEnd"
        var lastException: Exception? = null
        var forceOriginal = false

        for (attempt in 0..MAX_CHUNK_RETRIES) {
            if (shouldStop()) throw IOException("Stopped")
            val targetUrl = if (forceOriginal) originalUrl else resolvedUrl.get()
            forceOriginal = false
            val call = client.newCall(buildRequest(targetUrl, rangeHeader, authToken))
            activeCalls.add(call)
            try {
                call.execute().use { response ->
                    activeCalls.remove(call)
                    if ((response.code == 401 || response.code == 403) && targetUrl != originalUrl) {
                        forceOriginal = true
                        return@use
                    }
                    if (response.code >= 500 && attempt < MAX_CHUNK_RETRIES) {
                        lastException = IOException("HTTP ${response.code} for $displayLabel")
                        return@use
                    }
                    if (response.code != 206) {
                        throw IOException("Unexpected HTTP ${response.code} for $displayLabel ($rangeHeader)")
                    }
                    val finalUrl = response.request.url.toString()
                    if (targetUrl == originalUrl && finalUrl != originalUrl) {
                        resolvedUrl.set(finalUrl)
                    }
                    val body = response.body ?: throw IOException("Empty chunk body for $displayLabel")
                    val bytes = body.bytes()
                    if (bytes.size != expectedLen) {
                        throw IOException("Short chunk ${bytes.size} != $expectedLen for $displayLabel ($rangeHeader)")
                    }
                    return bytes
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastException = e
                if (shouldStop() || attempt >= MAX_CHUNK_RETRIES) {
                    throw e
                }
            } finally {
                activeCalls.remove(call)
            }

            if (!shouldStop() && attempt < MAX_CHUNK_RETRIES) {
                delay(if (attempt == 0) 300L else 1000L)
            }
        }
        throw lastException ?: IOException("Failed chunk $rangeHeader for $displayLabel")
    }

    private fun buildRequest(
        url: String,
        rangeHeader: String?,
        authToken: String?,
    ): Request {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", "BindX-Model-Manager/1.0")
            .header("Accept-Encoding", "identity")
        if (!authToken.isNullOrBlank() && url.contains("huggingface.co")) {
            builder.header("Authorization", "Bearer $authToken")
        }
        if (rangeHeader != null) {
            builder.header("Range", rangeHeader)
        }
        return builder.build()
    }

    private fun logInfo(msg: String) {
        try {
            Log.i("ModelDownload", msg)
        } catch (_: Throwable) {
            // Unit tests run on JVM without mocked android.util.Log
        }
    }
}
