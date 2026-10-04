package org.bindx.runtime.service

import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import java.io.FileDescriptor
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.bindx.core.TokenPipeHelper
import org.bindx.runtime.engine.DaemonWriteEnd

/**
 * Kernel-Brokered Lane 2 Pipe Supervisor (ENG-15.2, GAP-ENG-01 Phase 2).
 *
 * Bridges the worker's outbound token pipe ([workerReadEnd]) and the client's outbound
 * token pipe ([clientWriteEnd]) using kernel-level zero-copy page splicing (`splice()`).
 *
 * Pages move directly between kernel pipe buffers without copying into the daemon's user-space heap.
 * The supervisor monitors descriptor boundaries, maintains authoritative byte counts for Room audit
 * verification, and cleanly forwards EOF to the client upon worker completion.
 *
 * Automatically falls back to buffered stream transfer on pre-API 28 runtimes or host JVM unit test environments.
 */
class KernelPipeSupervisor(
    val workerReadEnd: ParcelFileDescriptor,
    val clientWriteEnd: ParcelFileDescriptor,
    val workerWriteEnd: ParcelFileDescriptor? = null,
) : AutoCloseable {

    data class BridgeResult(
        val totalBytes: Long,
        val isCleanEof: Boolean,
        val error: Throwable? = null,
    )

    private val totalBytesTransferred = AtomicLong(0L)
    private val isStarted = AtomicBoolean(false)
    private val isClosed = AtomicBoolean(false)
    private val completion = CompletableDeferred<BridgeResult>()

    private val daemonEnd = object : DaemonWriteEnd {
        override fun writeWorkerCrashed() {
            close()
        }

        override fun close() {
            this@KernelPipeSupervisor.close()
        }
    }

    val bytesTransferred: Long
        get() = totalBytesTransferred.get()

    internal fun asDaemonWriteEnd(): DaemonWriteEnd = daemonEnd

    /**
     * Starts the kernel splicing bridge loop on [Dispatchers.IO].
     */
    fun start(scope: CoroutineScope): Job {
        check(isStarted.compareAndSet(false, true)) { "KernelPipeSupervisor is already started." }
        return scope.launch(Dispatchers.IO) {
            runBridge()
        }
    }

    /**
     * Suspends until the pipe bridge terminates (via clean EOF, error, or closure).
     */
    suspend fun awaitCompletion(): BridgeResult = completion.await()

    /**
     * Signals completion of worker writing by closing workerWriteEnd (if managed)
     * and awaiting bridge completion with a timeout fallback.
     */
    suspend fun finish(timeoutMs: Long = 2_000L): BridgeResult {
        try {
            workerWriteEnd?.let { TokenPipeHelper.closePipe(it) }
        } catch (_: Exception) {}

        return withTimeoutOrNull(timeoutMs) {
            awaitCompletion()
        } ?: BridgeResult(
            totalBytes = totalBytesTransferred.get(),
            isCleanEof = false,
            error = IOException("Pipe supervisor timed out awaiting EOF"),
        )
    }

    private fun runBridge() {
        var cleanEof = false
        var failure: Throwable? = null
        try {
            if (canUseKernelSplice()) {
                cleanEof = spliceLoop()
            } else {
                cleanEof = streamFallbackLoop()
            }
        } catch (e: CancellationException) {
            failure = e
            cleanEof = false
        } catch (e: Throwable) {
            failure = e
            cleanEof = false
            Log.w(TAG, "Lane 2 pipe bridge encountered error: ${e.message}")
        } finally {
            try {
                TokenPipeHelper.closePipe(workerReadEnd)
            } catch (_: Exception) {}

            completion.complete(
                BridgeResult(
                    totalBytes = totalBytesTransferred.get(),
                    isCleanEof = cleanEof,
                    error = failure,
                ),
            )
        }
    }

    private fun canUseKernelSplice(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        if (spliceMethod == null) return false
        return try {
            val inFd = workerReadEnd.fileDescriptor
            val outFd = clientWriteEnd.fileDescriptor
            inFd != null && inFd.valid() && outFd != null && outFd.valid()
        } catch (_: Throwable) {
            false
        }
    }

    private fun spliceLoop(): Boolean {
        val method = spliceMethod ?: return streamFallbackLoop()
        val inFd = workerReadEnd.fileDescriptor ?: return streamFallbackLoop()
        val outFd = clientWriteEnd.fileDescriptor ?: return streamFallbackLoop()

        while (!isClosed.get()) {
            val spliced = try {
                val result = method.invoke(null, inFd, null, outFd, null, SPLICE_BUFFER_BYTES, 0)
                (result as? Number)?.toLong() ?: 0L
            } catch (ite: InvocationTargetException) {
                val target = ite.targetException
                if (target is ErrnoException) {
                    if (target.errno == OsConstants.EINTR) {
                        continue
                    }
                    if (target.errno == OsConstants.EPIPE || target.errno == OsConstants.EBADF) {
                        // Client disconnected or pipe closed
                        return false
                    }
                }
                throw target
            } catch (_: Throwable) {
                // JVM test fallback if native Os.splice symbol is absent or inaccessible
                return streamFallbackLoop()
            }

            if (spliced == 0L) {
                // POSIX EOF from worker: close clientWriteEnd so reader sees EOF
                try {
                    clientWriteEnd.close()
                } catch (_: Exception) {}
                return true
            }
            totalBytesTransferred.addAndGet(spliced)
        }
        return false
    }

    private fun streamFallbackLoop(): Boolean {
        return try {
            val input = TokenPipeHelper.openInputStream(workerReadEnd)
            val output = TokenPipeHelper.openOutputStream(clientWriteEnd)
            val buffer = ByteArray(STREAM_BUFFER_BYTES)
            while (!isClosed.get()) {
                val read = input.read(buffer)
                if (read == -1) {
                    output.flush()
                    try {
                        output.close()
                    } catch (_: Exception) {}
                    return true
                }
                output.write(buffer, 0, read)
                output.flush()
                totalBytesTransferred.addAndGet(read.toLong())
            }
            false
        } catch (e: IOException) {
            if (isClosed.get()) false else throw e
        }
    }

    override fun close() {
        if (isClosed.compareAndSet(false, true)) {
            try {
                TokenPipeHelper.closePipe(workerReadEnd)
            } catch (_: Exception) {}
            try {
                TokenPipeHelper.closePipe(workerWriteEnd)
            } catch (_: Exception) {}
            try {
                TokenPipeHelper.closePipe(clientWriteEnd)
            } catch (_: Exception) {}
        }
    }

    companion object {
        private const val TAG = "KernelPipeSupervisor"
        private const val SPLICE_BUFFER_BYTES = 64L * 1024L // 64 KB Linux pipe capacity
        private const val STREAM_BUFFER_BYTES = 8 * 1024

        /**
         * Provisions a new worker pipe pair and constructs a [KernelPipeSupervisor] bridging
         * the new worker pipe's read end into the caller-provided [clientWriteEnd].
         */
        fun create(clientWriteEnd: ParcelFileDescriptor): KernelPipeSupervisor {
            val workerPipe = TokenPipeHelper.createPipe()
            return KernelPipeSupervisor(
                workerReadEnd = workerPipe[0],
                workerWriteEnd = workerPipe[1],
                clientWriteEnd = clientWriteEnd,
            )
        }

        private val spliceMethod: Method? by lazy {
            try {
                val int64RefClass = try {
                    Class.forName("android.system.Int64Ref")
                } catch (_: Throwable) {
                    null
                }
                Os::class.java.getMethod(
                    "splice",
                    FileDescriptor::class.java,
                    int64RefClass,
                    FileDescriptor::class.java,
                    int64RefClass,
                    java.lang.Long.TYPE,
                    java.lang.Integer.TYPE,
                )
            } catch (_: Throwable) {
                null
            }
        }
    }
}
