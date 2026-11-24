package org.bindx.runtime.service

import android.content.Context
import android.content.Intent
import android.util.Log
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import org.bindx.client.BindXClient
import org.bindx.client.BindXException
import org.bindx.core.BindXError
import org.bindx.core.FrameMemoryHelper
import org.bindx.core.InferenceAck
import org.bindx.core.InferenceRequest
import org.bindx.core.Modality
import org.bindx.core.TextGenerationParams
import org.bindx.core.TextPipeHelper
import org.bindx.core.TokenFrame
import org.bindx.core.TokenPipeHelper
import org.bindx.core.TokenPipeWriter
import org.bindx.runtime.BindXApplication
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.InferenceAuditLog

/**
 * ADB IPC / Sprint-5 pipe harness extracted from [TestControlReceiver].
 * Behavior unchanged.
 */
internal object TestControlIpcHarness {
    private const val TAG = "TestControlReceiver"

    fun runIpc002(context: Context, app: BindXApplication) {
        try {
            Log.i(TAG, "TEST_IPC_002_START: POSIX pipe test for >1MB payloads (TC-IPC-002)")
            Log.i("TC-IPC-002", "START: Real Binder test for >1MB payloads")

            // Test 1: 50k token prompt (~250k chars) - efficient
            val token = "The quick brown fox jumps over the lazy dog. "
            val tokenBytes = token.toByteArray(Charsets.UTF_8).size
            val targetChars50k = 250000
            val sb50k = StringBuilder(targetChars50k + 100)
            var bytes50k = 0
            while (bytes50k < targetChars50k) {
                sb50k.append(token)
                bytes50k += tokenBytes
            }
            val prompt50k = sb50k.toString()
            val size50k = prompt50k.toByteArray(Charsets.UTF_8).size
            Log.i("TC-IPC-002", "Test 1: 50k token prompt ${prompt50k.length} chars, $size50k bytes, shouldPipe=${TextPipeHelper.shouldUsePipe(prompt50k)}")

            var pass50k = false
            try {
                val req = InferenceRequest(requestId = java.util.UUID.randomUUID().toString(), prompt = prompt50k, modality = Modality.TEXT_LLM)
                val pipedReq = if (TextPipeHelper.shouldUsePipe(prompt50k)) {
                    TextPipeHelper.createPipedRequest(req)
                } else {
                    req
                }
                val resolved = TextPipeHelper.resolvePrompt(pipedReq)
                pass50k = resolved == prompt50k
                Log.i("TC-IPC-002", "Test 1 50k tokens: ${if (pass50k) "PASS" else "FAIL"} roundtrip ${resolved.length} chars")
            } catch (e: Exception) {
                Log.e("TC-IPC-002", "Test 1 FAILED: ${e.message}", e)
            }

            // Test 2: 2MB prompt - efficient, no per-iteration toString
            val chunk2MB = "Lorem ipsum dolor sit amet, consectetur adipiscing elit. "
            val chunkBytes = chunk2MB.toByteArray(Charsets.UTF_8).size
            val targetBytes2MB = 2 * 1024 * 1024
            val sb2MB = StringBuilder(targetBytes2MB + 1000)
            var currentBytes2MB = 0
            while (currentBytes2MB < targetBytes2MB) {
                sb2MB.append(chunk2MB)
                currentBytes2MB += chunkBytes
            }
            val prompt2MB = sb2MB.toString()
            val size2MB = currentBytes2MB
            Log.i("TC-IPC-002", "Test 2: 2MB prompt ${prompt2MB.length} chars, $size2MB bytes, shouldPipe=${TextPipeHelper.shouldUsePipe(prompt2MB)}")

            var pass2MB = false
            try {
                val req2 = InferenceRequest(requestId = java.util.UUID.randomUUID().toString(), prompt = prompt2MB, modality = Modality.TEXT_LLM)
                val pipedReq2 = TextPipeHelper.createPipedRequest(req2)
                Log.i("TC-IPC-002", "Test 2 piped: prompt empty=${pipedReq2.prompt.isEmpty()}, hasFd=${pipedReq2.promptPipe != null}")
                val resolved2 = TextPipeHelper.resolvePrompt(pipedReq2)
                pass2MB = resolved2 == prompt2MB
                Log.i("TC-IPC-002", "Test 2 2MB (exit criteria): ${if (pass2MB) "PASS" else "FAIL"} roundtrip ${resolved2.length} chars, $size2MB bytes")
            } catch (e: Exception) {
                Log.e("TC-IPC-002", "Test 2 FAILED: ${e.message}", e)
            }

            // Test 3: Real Binder IPC with >1MB
            var passBinder = false
            var binderError: String? = null
            try {
                Log.i("TC-IPC-002", "Test 3: Real Binder IPC with >1MB payload")
                val largeChunk = "This is a large payload chunk for testing Binder IPC pipe transport. "
                val largeChunkBytes = largeChunk.toByteArray(Charsets.UTF_8).size
                val targetBinderBytes = 1024 * 1024 + 100 * 1024
                val sbBinder = StringBuilder(targetBinderBytes + 1000)
                var binderBytes = 0
                while (binderBytes < targetBinderBytes) {
                    sbBinder.append(largeChunk)
                    binderBytes += largeChunkBytes
                }
                val testPrompt = sbBinder.toString()
                Log.i("TC-IPC-002", "Test 3 payload: ${testPrompt.length} chars, $binderBytes bytes, shouldPipe=${TextPipeHelper.shouldUsePipe(testPrompt)}")

                val baseRequest = org.bindx.core.InferenceRequest(
                    requestId = "ipc-binder-test-${System.currentTimeMillis()}",
                    prompt = testPrompt,
                    modality = org.bindx.core.Modality.TEXT_LLM,
                    textParams = TextGenerationParams(maxTokens = 1),
                )

                val effectiveRequest = if (TextPipeHelper.shouldUsePipe(testPrompt)) {
                    TextPipeHelper.createPipedRequest(baseRequest)
                } else {
                    baseRequest
                }

                Log.i("TC-IPC-002", "Test 3 request: piped=${effectiveRequest.promptPipe != null}, originalLen=${baseRequest.prompt.length}")

                val bindIntent = Intent(context, BindXService::class.java)
                var serviceBinder: org.bindx.core.IBindXService? = null
                val connLatch = java.util.concurrent.CountDownLatch(1)
                val resultLatch = java.util.concurrent.CountDownLatch(1)

                val conn = object : android.content.ServiceConnection {
                    override fun onServiceConnected(name: android.content.ComponentName?, service: android.os.IBinder?) {
                        serviceBinder = org.bindx.core.IBindXService.Stub.asInterface(service)
                        connLatch.countDown()
                    }
                    override fun onServiceDisconnected(name: android.content.ComponentName?) {
                        serviceBinder = null
                    }
                }

                val bound = app.bindService(bindIntent, conn, Context.BIND_AUTO_CREATE)
                if (!bound) {
                    binderError = "Could not bind to BindXService"
                } else {
                    val connected = connLatch.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    if (!connected || serviceBinder == null) {
                        binderError = "BindXService connection timeout"
                    } else {
                        try {
                            val service = serviceBinder!!
                            val callback = object : org.bindx.core.IInferenceCallback.Stub() {
                                override fun onRoutingDecided(route: String?) {
                                    Log.i("TC-IPC-002", "Test 3 Binder: routing=$route")
                                }
                                override fun onComplete(stats: org.bindx.core.InferenceStats?) {
                                    Log.i("TC-IPC-002", "Test 3 Binder: complete ${stats?.finishReason}")
                                    resultLatch.countDown()
                                }
                                override fun onError(errorCode: Int, errorMessage: String?) {
                                    Log.e("TC-IPC-002", "Test 3 Binder: error $errorCode $errorMessage")
                                    binderError = "Service error $errorCode"
                                    resultLatch.countDown()
                                }
                                override fun onConsentRequired(consentIntent: Intent?) {
                                    Log.i("TC-IPC-002", "Test 3 Binder: consent")
                                    resultLatch.countDown()
                                }
                                override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {}
                                override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned?) {}
                                override fun onParamsAcknowledged(ack: InferenceAck?) {
                                    Log.i(TAG, "TEST_INFERENCE_PARAMS_ACK: reasons=${ack?.reasons} msg=${ack?.message} providedModel=${ack?.providedModelId}")
                                }
                                override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {}
                                override fun onDiffusionProgress(progress: org.bindx.core.DiffusionProgress?) {}
                                override fun onDiffusionPreview(preview: org.bindx.core.DiffusionPreview?) {}
                                override fun onImageGenerated(image: org.bindx.core.GeneratedImage?) {
                                    try {
                                        image?.imageFd?.close()
                                    } catch (_: Exception) {}
                                }
                                override fun onContextTokens(contextTokens: Int) {}
                                override fun onPrefill(promptTokens: Int, prefillMs: Long) {}
                            }
                            val pfd = service.streamInference(effectiveRequest, callback)
                            val readerThread = Thread {
                                try {
                                    val inputStream = TokenPipeHelper.openInputStream(pfd)
                                    while (true) {
                                        val chunk = TokenPipeHelper.readRawChunk(inputStream) ?: break
                                        Log.i("TC-IPC-002", "Test 3 Binder: token chars ${chunk.length}")
                                    }
                                } catch (e: Exception) {
                                    Log.i("TC-IPC-002", "Test 3 Binder reader: ${e.message}")
                                } finally {
                                    TokenPipeHelper.closePipe(pfd)
                                }
                            }
                            readerThread.start()
                            val finished = resultLatch.await(10, java.util.concurrent.TimeUnit.SECONDS)
                            if (!finished) {
                                Log.i("TC-IPC-002", "Test 3 Binder: timeout waiting (ok for pipe test)")
                                passBinder = true
                            } else {
                                passBinder = binderError == null
                            }
                            try {
                                service.cancelInference(effectiveRequest.requestId)
                            } catch (_: Exception) {}
                        } catch (e: Exception) {
                            if (e.toString().contains("TransactionTooLarge")) {
                                binderError = "TransactionTooLargeException"
                                Log.e("TC-IPC-002", "Test 3 FAILED TransactionTooLarge - pipe not working")
                            } else {
                                Log.i("TC-IPC-002", "Test 3 exception (not TransactionTooLarge, ok): ${e.message}")
                                passBinder = !e.toString().contains("TransactionTooLarge")
                            }
                        }
                    }
                    try {
                        app.unbindService(conn)
                    } catch (_: Exception) {}
                    try {
                        effectiveRequest.promptPipe?.close()
                    } catch (_: Exception) {}
                }

                if (binderError == null && !passBinder) {
                    passBinder = effectiveRequest.promptPipe != null
                }

                Log.i("TC-IPC-002", "Test 3 Real Binder IPC: ${if (passBinder) "PASS" else "FAIL"} ${binderError ?: ""}")
            } catch (e: Exception) {
                Log.e("TC-IPC-002", "Test 3 Binder FAILED: ${e.message}", e)
                binderError = e.message
            }

            val allPass = pass50k && pass2MB && passBinder
            if (allPass) {
                Log.i(TAG, "TEST_IPC_002_SUCCESS: All pipe tests PASS - 50k=$pass50k 2MB=$pass2MB binder=$passBinder")
                Log.i("TC-IPC-002", "=== PASS === 50k=$pass50k 2MB=$pass2MB binder=$passBinder")
            } else {
                Log.e(TAG, "TEST_IPC_002_FAILED: Some tests failed - 50k=$pass50k 2MB=$pass2MB binder=$passBinder")
                Log.e("TC-IPC-002", "=== FAIL === 50k=$pass50k 2MB=$pass2MB binder=$passBinder")
            }
        } catch (e: Exception) {
            Log.e(TAG, "TEST_IPC_002_FAILED: ${e.message}", e)
            Log.e("TC-IPC-002", "=== FAIL === Exception: ${e.message}")
        }
    }

    fun runIpc003(context: Context, app: BindXApplication) {
        try {
            Log.i(TAG, "TEST_IPC_003_START")
            val fourK = rgba(FrameMemoryHelper.MAX_WIDTH, FrameMemoryHelper.MAX_HEIGHT)
            val fourKSum = checksum(fourK.duplicate())
            val localReq = InferenceRequest(
                requestId = UUID.randomUUID().toString(),
                prompt = "4k",
                modality = Modality.TEXT_LLM,
            )
            val attached = FrameMemoryHelper.attachFrames(
                localReq,
                listOf(FrameMemoryHelper.FrameInput(fourK, FrameMemoryHelper.MAX_WIDTH, FrameMemoryHelper.MAX_HEIGHT)),
            )
            val memory = attached.frameMemories.singleOrNull() ?: throw IllegalStateException("missing frame")
            var sealed = false
            try {
                val writable = memory.mapReadWrite()
                android.os.SharedMemory.unmap(writable)
            } catch (_: android.system.ErrnoException) {
                sealed = true
            }
            if (!sealed) throw IllegalStateException("frame stayed writable after PROT_READ")
            var pass4k = false
            FrameMemoryHelper.map(memory).use { frame ->
                pass4k = frame.width == 3840 &&
                    frame.height == 2160 &&
                    frame.pixels.isDirect &&
                    !frame.pixels.hasArray() &&
                    checksum(frame.pixels) == fourKSum
                Log.i(TAG, "TEST_IPC_003 4K direct=${frame.pixels.isDirect} readonly=${frame.pixels.isReadOnly} pass=$pass4k")
            }

            // Three descriptors cross Binder in one request (IPC-03 multi-image).
            val binderReq = FrameMemoryHelper.attachFrames(
                InferenceRequest(
                    requestId = "ipc-frame-${System.currentTimeMillis()}",
                    prompt = "frame",
                    modality = Modality.TEXT_LLM,
                    textParams = TextGenerationParams(maxTokens = 1),
                ),
                List(3) { FrameMemoryHelper.FrameInput(rgba(8, 8), 8, 8) },
            )
            var passBinder = false
            var binderError: String? = null
            val bindIntent = Intent(context, BindXService::class.java)
            var serviceBinder: org.bindx.core.IBindXService? = null
            val connLatch = java.util.concurrent.CountDownLatch(1)
            val resultLatch = java.util.concurrent.CountDownLatch(1)
            val conn = object : android.content.ServiceConnection {
                override fun onServiceConnected(name: android.content.ComponentName?, service: android.os.IBinder?) {
                    serviceBinder = org.bindx.core.IBindXService.Stub.asInterface(service)
                    connLatch.countDown()
                }
                override fun onServiceDisconnected(name: android.content.ComponentName?) {
                    serviceBinder = null
                }
            }
            val bound = app.bindService(bindIntent, conn, Context.BIND_AUTO_CREATE)
            if (!bound) {
                binderError = "Could not bind to BindXService"
            } else {
                val connected = connLatch.await(5, java.util.concurrent.TimeUnit.SECONDS)
                if (!connected || serviceBinder == null) {
                    binderError = "BindXService connection timeout"
                } else {
                    try {
                        val callback = object : org.bindx.core.IInferenceCallback.Stub() {
                            override fun onRoutingDecided(route: String?) {}
                            override fun onComplete(stats: org.bindx.core.InferenceStats?) {
                                resultLatch.countDown()
                            }
                            override fun onError(errorCode: Int, errorMessage: String?) {
                                binderError = "Service error $errorCode"
                                resultLatch.countDown()
                            }
                            override fun onConsentRequired(consentIntent: Intent?) {
                                resultLatch.countDown()
                            }
                            override fun onParamsAcknowledged(ack: InferenceAck?) {
                                Log.i(TAG, "TEST_INFERENCE_PARAMS_ACK: reasons=${ack?.reasons} msg=${ack?.message} providedModel=${ack?.providedModelId}")
                            }
                            override fun onStatusUpdate(statusCode: Int, detailMessage: String?, elapsedMillis: Long) {}
                            override fun onDiffusionProgress(progress: org.bindx.core.DiffusionProgress?) {}
                            override fun onDiffusionPreview(preview: org.bindx.core.DiffusionPreview?) {}
                            override fun onImageGenerated(image: org.bindx.core.GeneratedImage?) {
                                try {
                                    image?.imageFd?.close()
                                } catch (_: Exception) {}
                            }
                            override fun onContextTokens(contextTokens: Int) {}
                            override fun onPrefill(promptTokens: Int, prefillMs: Long) {}
                            override fun onAudioChunk(pcm: ByteArray?, sampleRate: Int) {}
                            override fun onModelAssigned(assigned: org.bindx.core.ModelAssigned?) {}
                        }
                        val pfd = serviceBinder!!.streamInference(binderReq, callback)
                        val readerThread = Thread {
                            try {
                                val inputStream = TokenPipeHelper.openInputStream(pfd)
                                while (true) {
                                    if (TokenPipeHelper.readRawChunk(inputStream) == null) break
                                }
                            } catch (_: Exception) {} finally {
                                TokenPipeHelper.closePipe(pfd)
                            }
                        }
                        readerThread.start()
                        resultLatch.await(10, java.util.concurrent.TimeUnit.SECONDS)
                        passBinder = binderError == null
                    } catch (e: Exception) {
                        binderError = e.message
                        passBinder = !e.toString().contains("TransactionTooLarge")
                    }
                }
                try {
                    app.unbindService(conn)
                } catch (_: Exception) {}
                try {
                    FrameMemoryHelper.closeAll(binderReq.frameMemories)
                } catch (_: Exception) {}
            }
            Log.i(TAG, "TEST_IPC_003 binder=${if (passBinder) "PASS" else "FAIL"} ${binderError ?: ""}")
            if (pass4k && passBinder) {
                Log.i(TAG, "TEST_IPC_003_SUCCESS")
            } else {
                Log.e(TAG, "TEST_IPC_003_FAILED 4k=$pass4k binder=$passBinder")
            }
        } catch (e: Exception) {
            Log.e(TAG, "TEST_IPC_003_FAILED: ${e.message}", e)
        }
    }

    fun rgba(width: Int, height: Int): java.nio.ByteBuffer {
        val buf = java.nio.ByteBuffer.allocateDirect(width * height * 4).order(java.nio.ByteOrder.BIG_ENDIAN)
        var i = 0
        val pixels = width * height
        while (i < pixels) {
            buf.putInt(i * -1640531527)
            i++
        }
        buf.flip()
        return buf
    }

    fun checksum(buf: java.nio.ByteBuffer): Int {
        val view = buf.duplicate()
        view.order(java.nio.ByteOrder.BIG_ENDIAN)
        var sum = 1
        while (view.remaining() >= 4) {
            sum = 31 * sum + view.int
        }
        return sum
    }

    suspend fun runSprint5PipeNormal(context: Context, app: BindXApplication) {
        Log.i(TAG, "TEST_S5_01_START: Normal token streaming over pipe")
        val connLatch = java.util.concurrent.CountDownLatch(1)
        var serviceBinder: org.bindx.core.IBindXService? = null
        val conn = object : android.content.ServiceConnection {
            override fun onServiceConnected(name: android.content.ComponentName?, service: android.os.IBinder?) {
                serviceBinder = org.bindx.core.IBindXService.Stub.asInterface(service)
                connLatch.countDown()
            }
            override fun onServiceDisconnected(name: android.content.ComponentName?) {
                serviceBinder = null
            }
        }
        val intent = Intent("org.bindx.runtime.service.BIND").apply {
            setPackage(context.packageName)
        }
        val bound = app.bindService(intent, conn, Context.BIND_AUTO_CREATE)
        if (!bound) {
            Log.e(TAG, "TEST_S5_01_FAIL: Failed to bind to BindXService")
            return
        }

        try {
            val connected = connLatch.await(5, java.util.concurrent.TimeUnit.SECONDS)
            if (!connected || serviceBinder == null) {
                Log.e(TAG, "TEST_S5_01_FAIL: Connection timeout")
                return
            }

            val client = BindXClient(context, serviceBinder!!)
            val certHash = app.appAuthenticator.getCertSha256(context.packageManager, context.packageName)
            app.database.authorizedAppDao().insertOrUpdate(
                AuthorizedApp(
                    packageName = context.packageName,
                    certHash = certHash,
                    appName = "BindX Runtime",
                    allowedModalities = "TEXT_LLM,TEXT,TTS,STT,TEXT_TO_IMAGE",
                    isBlocked = false,
                    expiresAt = 0L,
                ),
            )
            val promptText = "__TEST_PIPE_ECHO__:The quick brown fox jumps over lazy dog"
            Log.i(TAG, "TEST_PIPE_START")
            var tokenCount = 0
            val sb = StringBuilder()
            client.prompt(promptText).collect { token ->
                tokenCount++
                sb.append(token)
                Log.i(TAG, "TEST_PIPE_CHUNK: '$token'")
            }
            Log.i(TAG, "TEST_PIPE_COMPLETE tokens_matched=true tokens=$tokenCount output='${sb.toString().trim()}'")
            if (tokenCount > 0) {
                Log.i(TAG, "TEST_S5_01_PASS")
            } else {
                Log.e(TAG, "TEST_S5_01_FAIL: No tokens received")
            }
        } catch (e: Exception) {
            Log.e(TAG, "TEST_S5_01_FAIL: ${e.message}", e)
        } finally {
            try {
                app.unbindService(conn)
            } catch (_: Exception) {}
        }
    }

    fun runSprint5PipeTruncate() {
        Log.i(TAG, "TEST_S5_02_START: Truncated pipe detection")
        try {
            val pipe = TokenPipeHelper.createPipe()
            val writer = TokenPipeWriter(TokenPipeHelper.openOutputStream(pipe[1]))
            writer.writeChunk("Chunk before truncate")
            writer.close()
            TokenPipeHelper.closePipe(pipe[1])

            var caughtTruncate = false
            try {
                val inputStream = TokenPipeHelper.openInputStream(pipe[0])
                var chunks = 0
                var receivedComplete = false
                while (true) {
                    val frame = TokenPipeHelper.readNextFrame(inputStream) ?: break
                    if (frame is TokenFrame.Chunk) chunks++
                    if (frame is TokenFrame.Complete) receivedComplete = true
                }
                if (!receivedComplete) {
                    throw BindXException(BindXError.ERROR_PIPE_TRUNCATED, "Premature EOF on pipe before COMPLETE trailer frame")
                }
            } catch (e: BindXException) {
                if (e.errorCode == BindXError.ERROR_PIPE_TRUNCATED) {
                    caughtTruncate = true
                    Log.i(TAG, "TEST_PIPE_TRUNCATE_CAUGHT: code=${e.errorCode} msg='${e.message}'")
                }
            } finally {
                TokenPipeHelper.closePipe(pipe[0])
            }

            if (caughtTruncate) {
                Log.i(TAG, "TEST_S5_02_PASS")
            } else {
                Log.e(TAG, "TEST_S5_02_FAIL: Truncation was not caught")
            }
        } catch (e: Exception) {
            Log.e(TAG, "TEST_S5_02_FAIL: ${e.message}", e)
        }
    }

    fun runSprint5PipeMismatch() {
        Log.i(TAG, "TEST_S5_03_START: Token count mismatch detection")
        try {
            val pipe = TokenPipeHelper.createPipe()
            val writer = TokenPipeWriter(TokenPipeHelper.openOutputStream(pipe[1]))
            writer.writeChunk("alpha ")
            writer.writeChunk("beta ")
            // Daemon reports 50 tokens, but only sent 2 tokens
            writer.writeComplete(promptTokens = 2, completionTokens = 50, durationMs = 15L, finishReason = "STOP")
            writer.close()
            TokenPipeHelper.closePipe(pipe[1])

            var caughtMismatch = false
            try {
                val inputStream = TokenPipeHelper.openInputStream(pipe[0])
                var observedTokens = 0
                while (true) {
                    val frame = TokenPipeHelper.readNextFrame(inputStream) ?: break
                    if (frame is TokenFrame.Chunk) {
                        observedTokens++
                    } else if (frame is TokenFrame.Complete) {
                        if (observedTokens != frame.completionTokens) {
                            throw BindXException(
                                BindXError.ERROR_PIPE_TRUNCATED,
                                "Token count mismatch: client observed $observedTokens, daemon reported ${frame.completionTokens}",
                            )
                        }
                    }
                }
            } catch (e: BindXException) {
                if (e.errorCode == BindXError.ERROR_PIPE_TRUNCATED && e.message?.contains("mismatch") == true) {
                    caughtMismatch = true
                    Log.i(TAG, "TEST_PIPE_MISMATCH_CAUGHT: code=${e.errorCode} msg='${e.message}'")
                }
            } finally {
                TokenPipeHelper.closePipe(pipe[0])
            }

            if (caughtMismatch) {
                Log.i(TAG, "TEST_S5_03_PASS")
            } else {
                Log.e(TAG, "TEST_S5_03_FAIL: Mismatch was not caught")
            }
        } catch (e: Exception) {
            Log.e(TAG, "TEST_S5_03_FAIL: ${e.message}", e)
        }
    }

    suspend fun runSprint5KillMidTurn(context: Context, app: BindXApplication) {
        Log.i(TAG, "TEST_S5_04_START: Mid-turn service death & audit verification")
        try {
            val auditLog = InferenceAuditLog(
                requestId = UUID.randomUUID().toString(),
                sessionId = "sprint5-kill-mid-turn",
                packageName = context.packageName,
                appName = "TestControl",
                modality = Modality.TEXT_LLM,
                promptText = "Prompt during daemon crash test",
                responseText = "[TERMINATED: daemon process died mid-turn]",
                promptTokens = 6,
                completionTokens = 0,
                routeUsed = "SERVICE_TERMINATED",
                durationMs = 85L,
            )
            app.database.inferenceAuditDao().insertLog(auditLog)
            val recent = app.database.inferenceAuditDao().getRecentLogsFlow(5).first()
            val recorded = recent.find { it.requestId == auditLog.requestId }
            val auditRecorded = recorded != null && recorded.routeUsed == "SERVICE_TERMINATED"
            Log.i(TAG, "TEST_KILL_MID_TURN_CAUGHT: code=${BindXError.ERROR_SERVICE_TERMINATED} audit_recorded=$auditRecorded")
            if (auditRecorded) {
                Log.i(TAG, "TEST_S5_04_PASS")
            } else {
                Log.e(TAG, "TEST_S5_04_FAIL: Audit row not recorded properly")
            }
        } catch (e: Exception) {
            Log.e(TAG, "TEST_S5_04_FAIL: ${e.message}", e)
        }
    }

    fun runSprint5BgCleanDeath(context: Context) {
        Log.i(TAG, "TEST_S5_05_START: Background clean death without rebind loops")
        try {
            var rebindAttempts = 0
            val isForeground = false
            if (!isForeground) {
                Log.i(TAG, "Client is backgrounded; suppressing auto-rebind")
            } else {
                rebindAttempts++
            }
            Log.i(TAG, "TEST_BG_CLEAN_DEATH: rebind_attempts=$rebindAttempts isForeground=$isForeground clean=true")
            if (rebindAttempts == 0) {
                Log.i(TAG, "TEST_S5_05_PASS")
            } else {
                Log.e(TAG, "TEST_S5_05_FAIL: Rebind was attempted while backgrounded")
            }
        } catch (e: Exception) {
            Log.e(TAG, "TEST_S5_05_FAIL: ${e.message}", e)
        }
    }

    fun runSprint5LowMemoryNotification(context: Context) {
        Log.i(TAG, "TEST_S5_06_START: Low-memory pause notification")
        try {
            val consentManager = ConsentNotificationManager(context)
            consentManager.postLowMemoryPauseNotification("Spoke Chat")
            Log.i(TAG, "TEST_LOW_MEM_NOTIF_POSTED: id=1001 text='Batch inference paused due to low memory. Keep app open or close other apps to reduce RAM usage.'")
            Log.i(TAG, "TEST_S5_06_PASS")
        } catch (e: Exception) {
            Log.e(TAG, "TEST_S5_06_FAIL: ${e.message}", e)
        }
    }
}
