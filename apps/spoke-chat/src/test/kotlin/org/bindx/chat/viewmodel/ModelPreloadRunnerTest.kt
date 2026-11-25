package org.bindx.chat.viewmodel

import android.content.ContextWrapper
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.bindx.chat.ui.components.ModelOption
import org.bindx.client.BindXClient
import org.bindx.core.IBindXService
import org.bindx.core.InferenceStatus
import org.bindx.core.Modality
import org.bindx.runtime.common.ui.TtsRuleOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelPreloadRunnerTest {

    @Test
    fun forceStartWithSameInFlightKeyDoesNotCancelOrRestart() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val loadCalls = AtomicInteger(0)
        val started = CountDownLatch(1)
        val gate = CountDownLatch(1)
        val statuses = mutableListOf<Int>()
        try {
            val proxyService = Proxy.newProxyInstance(
                IBindXService::class.java.classLoader,
                arrayOf(IBindXService::class.java),
            ) { _, method, _ ->
                when (method.name) {
                    "loadModel" -> {
                        loadCalls.incrementAndGet()
                        started.countDown()
                        gate.await(5, TimeUnit.SECONDS)
                        null
                    }
                    "getServiceVersion" -> 1
                    else -> null
                }
            } as IBindXService

            val client = BindXClient(ContextWrapper(null), proxyService)
            val runner = ModelPreloadRunner(
                scope = { scope },
                client = { client },
                busy = { false },
                onStatus = { code, _ -> statuses.add(code) },
            )
            val model = ModelOption(
                id = "gemma-4-e4b",
                name = "Gemma 4 E4B",
                modality = Modality.TEXT_LLM,
                tier = "MEDIUM",
                sizeText = "2.5 GB",
            )
            val steps = ModelPreload.plan(model, TtsRuleOptions.AUTO_SPEAK_OFF, null)

            runner.start(steps, voicePrompt = null, autoSpeak = TtsRuleOptions.AUTO_SPEAK_OFF, force = true)
            assertTrue("First preload should reach loadModel", started.await(3, TimeUnit.SECONDS))
            assertEquals(1, loadCalls.get())

            // Second force=true with identical in-flight key must not cancel (no IDLE) or restart (loadCalls stays 1)
            runner.start(steps, voicePrompt = null, autoSpeak = TtsRuleOptions.AUTO_SPEAK_OFF, force = true)
            Thread.sleep(50)
            assertEquals(1, loadCalls.get())
            assertFalse("Must not emit IDLE by cancelling identical in-flight preload", statuses.contains(InferenceStatus.IDLE))
        } finally {
            gate.countDown()
            scope.cancel()
        }
    }
}
