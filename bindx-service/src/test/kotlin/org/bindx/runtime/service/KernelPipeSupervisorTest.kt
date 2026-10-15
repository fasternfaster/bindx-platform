package org.bindx.runtime.service

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.bindx.core.Lane2WriteTimeoutException
import org.bindx.core.TokenPipeHelper
import org.bindx.core.TokenPipeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KernelPipeSupervisorTest {

    @Test
    fun bridgesPayloadAndTracksExactBytesUntilCleanEof() = runBlocking {
        val workerPipe = TokenPipeHelper.createPipe()
        val clientPipe = TokenPipeHelper.createPipe()

        val supervisor = KernelPipeSupervisor(
            workerReadEnd = workerPipe[0],
            clientWriteEnd = clientPipe[1],
        )

        supervisor.start(this)

        val payload = "Hello from inference worker via kernel pipe supervisor!"
        val expectedBytes = payload.toByteArray(Charsets.UTF_8).size.toLong()

        // Worker writes payload then closes its write end
        launch(Dispatchers.IO) {
            val writer = TokenPipeWriter(TokenPipeHelper.openOutputStream(workerPipe[1]))
            writer.writeRaw(payload)
            writer.close()
        }

        // Client reads all content until EOF
        val clientIn = TokenPipeHelper.openInputStream(clientPipe[0])
        val sb = StringBuilder()
        while (true) {
            val chunk = TokenPipeHelper.readRawChunk(clientIn) ?: break
            sb.append(chunk)
        }
        clientIn.close()

        val result = supervisor.awaitCompletion()

        assertEquals(payload, sb.toString())
        assertTrue(result.isCleanEof)
        assertEquals(expectedBytes, result.totalBytes)
        assertEquals(expectedBytes, supervisor.bytesTransferred)
    }

    @Test
    fun handlesMultipleChunksAndAccuratelyAccumulatesBytes() = runBlocking {
        val workerPipe = TokenPipeHelper.createPipe()
        val clientPipe = TokenPipeHelper.createPipe()

        val supervisor = KernelPipeSupervisor(
            workerReadEnd = workerPipe[0],
            clientWriteEnd = clientPipe[1],
        )

        supervisor.start(this)

        val chunks = listOf("First token ", "second token ", "final token.")
        val expectedPayload = chunks.joinToString("")
        val expectedBytes = expectedPayload.toByteArray(Charsets.UTF_8).size.toLong()

        launch(Dispatchers.IO) {
            val writer = TokenPipeWriter(TokenPipeHelper.openOutputStream(workerPipe[1]))
            for (chunk in chunks) {
                writer.writeRaw(chunk)
            }
            writer.close()
        }

        val clientIn = TokenPipeHelper.openInputStream(clientPipe[0])
        val sb = StringBuilder()
        while (true) {
            val chunk = TokenPipeHelper.readRawChunk(clientIn) ?: break
            sb.append(chunk)
        }
        clientIn.close()

        val result = supervisor.awaitCompletion()

        assertEquals(expectedPayload, sb.toString())
        assertTrue(result.isCleanEof)
        assertEquals(expectedBytes, result.totalBytes)
    }

    @Test
    fun closingSupervisorExplicitlyTerminatesBridge() = runBlocking {
        val workerPipe = TokenPipeHelper.createPipe()
        val clientPipe = TokenPipeHelper.createPipe()

        val supervisor = KernelPipeSupervisor(
            workerReadEnd = workerPipe[0],
            clientWriteEnd = clientPipe[1],
        )

        supervisor.start(this)

        // Close supervisor explicitly before EOF
        supervisor.close()

        val result = supervisor.awaitCompletion()
        // Bridges terminates after close
        assertTrue(result.totalBytes >= 0)
    }

    @Test
    fun emptyWorkerDeathKeepsTheClientPipeOpen() = runBlocking {
        val workerPipe = TokenPipeHelper.createPipe()
        val clientPipe = TokenPipeHelper.createPipe()
        val supervisor = KernelPipeSupervisor(
            workerReadEnd = workerPipe[0],
            clientWriteEnd = clientPipe[1],
        )
        supervisor.holdClientForLoadRetry()
        supervisor.start(this)
        TokenPipeHelper.closePipe(workerPipe[1])
        withTimeout(2_000) { supervisor.awaitCompletion() }
        assertEquals(0L, supervisor.bytesTransferred)
        val out = TokenPipeHelper.openOutputStream(clientPipe[1])
        out.write(0x5A)
        out.flush()
        val input = TokenPipeHelper.openInputStream(clientPipe[0])
        assertEquals(0x5A, input.read())
    }

    @Test
    fun releasingTheHoldClosesTheClientPipe() = runBlocking {
        val workerPipe = TokenPipeHelper.createPipe()
        val clientPipe = TokenPipeHelper.createPipe()
        val supervisor = KernelPipeSupervisor(
            workerReadEnd = workerPipe[0],
            clientWriteEnd = clientPipe[1],
        )
        supervisor.holdClientForLoadRetry()
        supervisor.start(this)
        TokenPipeHelper.closePipe(workerPipe[1])
        withTimeout(2_000) { supervisor.awaitCompletion() }
        supervisor.close()
        val stillOpen = TokenPipeHelper.openOutputStream(clientPipe[1])
        stillOpen.write(0x11)
        stillOpen.flush()
        supervisor.releaseClientHold()
        supervisor.close()
        val input = TokenPipeHelper.openInputStream(clientPipe[0])
        assertEquals(0x11, input.read())
        assertEquals(-1, input.read())
    }

    @Test
    fun stalledClientAbortsTheBridge() = runBlocking {
        withTimeout(3_000) {
            val workerPipe = TokenPipeHelper.createPipe()
            val clientPipe = TokenPipeHelper.createPipe()
            val supervisor = KernelPipeSupervisor(
                workerReadEnd = workerPipe[0],
                clientWriteEnd = clientPipe[1],
                writeTimeoutMs = 200,
            )
            supervisor.start(this)
            val writer = TokenPipeHelper.openWriter(workerPipe[1], writeTimeoutMs = 200)
            try {
                writer.writeRaw(ByteArray(256 * 1024))
            } catch (_: Lane2WriteTimeoutException) {
            }
            val result = supervisor.awaitCompletion()
            assertFalse(result.isCleanEof)
            assertTrue(result.error is Lane2WriteTimeoutException)
        }
    }
}
