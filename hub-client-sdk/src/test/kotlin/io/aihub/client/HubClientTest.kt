package io.aihub.client

import android.content.Context
import app.cash.turbine.test
import com.aihub.core.IHubAiService
import com.aihub.core.IInferenceCallback
import com.aihub.core.InferenceRequest
import com.aihub.core.Modality
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HubClientTest {

    private val mockContext = mockk<Context>(relaxed = true)
    private val mockService = mockk<IHubAiService>(relaxed = true)

    @Test
    fun `prompt receives tokens and finishes normally`() = runTest {
        val callbackSlot = slot<IInferenceCallback>()
        val requestSlot = slot<InferenceRequest>()

        every {
            mockService.streamInference(capture(requestSlot), capture(callbackSlot))
        } answers {
            val cb = callbackSlot.captured
            cb.onRoutingDecided("LOCAL_CPU")
            cb.onToken("Hello")
            cb.onToken(" world")
            cb.onComplete("STOP", 2, 2)
        }

        val clientConstructor = HubClient::class.java.getDeclaredConstructor(Context::class.java, IHubAiService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)

        client.prompt("Hi").test {
            assertEquals("Hello", awaitItem())
            assertEquals(" world", awaitItem())
            awaitComplete()
        }
    }

    @Test
    fun `prompt propagates error correctly`() = runTest {
        val callbackSlot = slot<IInferenceCallback>()

        every {
            mockService.streamInference(any(), capture(callbackSlot))
        } answers {
            callbackSlot.captured.onError(403, "Modality disabled")
        }

        val clientConstructor = HubClient::class.java.getDeclaredConstructor(Context::class.java, IHubAiService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)

        client.prompt("Hi").test {
            val error = awaitError()
            assertTrue(error is AiHubException)
            assertEquals(403, (error as AiHubException).errorCode)
        }
    }

    @Test
    fun `cancellation triggers cancelInference on service`() = runTest {
        val requestSlot = slot<InferenceRequest>()
        every {
            mockService.streamInference(capture(requestSlot), any())
        } answers {
            // Keep running without completing
        }

        val clientConstructor = HubClient::class.java.getDeclaredConstructor(Context::class.java, IHubAiService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)

        client.prompt("Hi").test {
            cancelAndIgnoreRemainingEvents()
        }

        verify { mockService.cancelInference(requestSlot.captured.requestId) }
    }

    @Test
    fun `prompt passes STT modality and sessionId`() = runTest {
        val requestSlot = slot<InferenceRequest>()
        val callbackSlot = slot<IInferenceCallback>()
        every {
            mockService.streamInference(capture(requestSlot), capture(callbackSlot))
        } answers {
            callbackSlot.captured.onToken("hello from ai hub")
            callbackSlot.captured.onComplete("STOP", 1, 4)
        }

        val clientConstructor = HubClient::class.java.getDeclaredConstructor(Context::class.java, IHubAiService::class.java)
        clientConstructor.isAccessible = true
        val client = clientConstructor.newInstance(mockContext, mockService)

        client.prompt(
            "data:audio/wav;base64,AAAA",
            modality = Modality.STT,
            sessionId = "chat-session-1"
        ).test {
            assertEquals("hello from ai hub", awaitItem())
            awaitComplete()
        }

        assertEquals(Modality.STT, requestSlot.captured.modality)
        assertEquals("chat-session-1", requestSlot.captured.sessionId)
        assertEquals("data:audio/wav;base64,AAAA", requestSlot.captured.prompt)
    }
}
