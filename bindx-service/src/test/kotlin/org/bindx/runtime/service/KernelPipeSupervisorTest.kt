package org.bindx.runtime.service

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.bindx.core.TokenPipeHelper
import org.bindx.core.TokenPipeWriter
import org.junit.Assert.assertEquals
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
}
