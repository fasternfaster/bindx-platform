package org.bindx.runtime.engine.worker

import java.io.IOException
import java.io.OutputStream
import org.bindx.core.TokenPipeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class Lane2PipeWriteTest {
    @Test
    fun brokenPipeBecomesLane2PipeClosed() {
        val writer = TokenPipeWriter(failingStream("write failed: EPIPE (Broken pipe)"))
        try {
            writer.writeLane2("hello")
            fail("expected Lane2PipeClosedException")
        } catch (error: Lane2PipeClosedException) {
            assertEquals(LANE2_EPIPE_MESSAGE, error.message)
        }
    }

    @Test
    fun otherIoExceptionStaysIoException() {
        val writer = TokenPipeWriter(failingStream("disk offline"))
        try {
            writer.writeLane2("hello")
            fail("expected IOException")
        } catch (error: Lane2PipeClosedException) {
            fail("generic IO must not be classified as EPIPE")
        } catch (error: IOException) {
            assertEquals("disk offline", error.message)
        }
    }

    @Test
    fun readerGoneMatchesPipeMessagesAndCauses() {
        assertTrue(isLane2ReaderGone(IOException("EPIPE")))
        assertTrue(isLane2ReaderGone(IOException("Broken pipe")))
        assertTrue(isLane2ReaderGone(IOException("Pipe broken")))
        assertTrue(isLane2ReaderGone(IOException("Pipe closed")))
        assertTrue(isLane2ReaderGone(IOException("Read end dead")))
        assertTrue(isLane2ReaderGone(IOException("write failed", IOException("Broken pipe"))))
        assertFalse(isLane2ReaderGone(IOException("timeout")))
        assertFalse(isLane2ReaderGone(IOException("")))
    }

    private fun failingStream(message: String): OutputStream = object : OutputStream() {
        override fun write(b: Int) {
            throw IOException(message)
        }
    }
}
