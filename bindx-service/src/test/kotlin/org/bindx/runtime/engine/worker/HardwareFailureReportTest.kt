package org.bindx.runtime.engine.worker

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.bindx.core.BindXError
import org.bindx.core.InferenceStatus
import org.bindx.core.TokenFrame
import org.bindx.core.TokenPipeHelper
import org.bindx.core.TokenPipeWriter
import org.bindx.runtime.engine.AcceleratorTier
import org.bindx.runtime.engine.HardwareDelegateFault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HardwareFailureReportTest {
    @Test
    fun reportWritesLane2ErrorAndIdle() {
        val output = ByteArrayOutputStream()
        val writer = TokenPipeWriter(output)
        var status = -1
        var error = -1
        var message = ""
        val events = object : WorkerTurnEvents {
            override fun onStatus(code: Int, detail: String, elapsedMs: Long) {
                status = code
            }

            override fun onError(code: Int, errorMessage: String) {
                error = code
                message = errorMessage
            }

            override fun onFinished(
                chunksWritten: Int,
                promptTokens: Int,
                durationMs: Long,
                auditJson: String,
            ) = Unit
        }
        reportHardwareDelegateFailure(
            writer,
            events,
            HardwareDelegateFault(AcceleratorTier.GPU, "Adreno GPU delegate failed"),
            "",
            0L,
        )
        val frame = TokenPipeHelper.readNextFrame(ByteArrayInputStream(output.toByteArray()))
        assertTrue(frame is TokenFrame.Error)
        val pipeError = frame as TokenFrame.Error
        assertEquals(BindXError.ERROR_WORKER_CRASHED, pipeError.errorCode)
        assertEquals("Adreno GPU delegate failed", pipeError.errorMessage)
        assertEquals(InferenceStatus.IDLE, status)
        assertEquals(BindXError.ERROR_WORKER_CRASHED, error)
        assertEquals("Adreno GPU delegate failed", message)
    }
}
