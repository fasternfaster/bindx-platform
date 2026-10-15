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
import org.bindx.core.LANE2_WRITE_TIMEOUT_MS
import org.bindx.core.Lane2Poll
import org.bindx.core.Lane2WriteTimeoutException
import org.bindx.core.TokenPipeHelper
import org.bindx.core.pollFd
import org.bindx.core.writeFdFully
import org.bindx.core.writeStreamFully
import org.bindx.runtime.engine.DaemonWriteEnd

/**
 * Kernel-Brokered Lane 2 Pipe Supervisor (RT-04.2).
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
    private val writeTimeoutMs: Int = LANE2_WRITE_TIMEOUT_MS,
) : AutoCloseable {

    data class BridgeResult(
        val totalBytes: Long,
        val isCleanEof: Boolean,
        val error: Throwable? = null,
    )

    private val totalBytesTransferred = AtomicLong(0L)
    private val isStarted = AtomicBoolean(false)
    private val isClosed = AtomicBoolean(false)
    private val keepWorkerReadOpen = AtomicBoolean(false)
    private val holdClient = AtomicBoolean(false)
    private val clientClosed = AtomicBoolean(false)
    private val completion = CompletableDeferred<BridgeResult>()

    /**
     * A load that dies before any spliced token may be retried on this same client pipe.
     * [close] and worker EOF then leave [clientWriteEnd] open.
     */
    internal fun holdClientForLoadRetry() {
        holdClient.set(true)
    }

    /** The turn is finished, so the next [close] may close the client pipe. */
    internal fun releaseClientHold() {
        holdClient.set(false)
    }

    private fun keepClientOpen(): Boolean = holdClient.get() && totalBytesTransferred.get() == 0L

    /**
     * Closes the client write end once the hold is clear.
     * A later [close] after [releaseClientHold] still closes it.
     * The output stream is closed, not [TokenPipeHelper.closePipe], so the read end sees EOF.
     */
    private fun closeClientPipe() {
        if (keepClientOpen()) return
        if (!clientClosed.compareAndSet(false, true)) return
        try {
            TokenPipeHelper.openOutputStream(clientWriteEnd).close()
        } catch (_: Exception) {
        }
    }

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
        } catch (e: Lane2WriteTimeoutException) {
            failure = e
            cleanEof = false
            // The worker's own poll must observe the stall and report 408.
            // Closing the read end here would turn that into EPIPE / 508.
            keepWorkerReadOpen.set(true)
            Log.w(TAG, "Lane 2 client stalled: ${e.message}")
        } catch (e: Throwable) {
            failure = e
            cleanEof = false
            Log.w(TAG, "Lane 2 pipe bridge encountered error: ${e.message}")
        } finally {
            if (!keepWorkerReadOpen.get()) {
                try {
                    TokenPipeHelper.closePipe(workerReadEnd)
                } catch (_: Exception) {}
            }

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
            when (pollFd(inFd, OsConstants.POLLIN, -1)) {
                Lane2Poll.READY -> Unit
                Lane2Poll.TIMEOUT -> if (isClosed.get()) return false else continue
                Lane2Poll.CLOSED -> return if (isClosed.get()) false else closeClientAndReportEof()
            }
            if (isClosed.get()) return false
            when (pollFd(outFd, OsConstants.POLLOUT, writeTimeoutMs)) {
                Lane2Poll.READY -> Unit
                Lane2Poll.CLOSED -> throw IOException("EPIPE")
                Lane2Poll.TIMEOUT -> throw Lane2WriteTimeoutException(writeTimeoutMs)
            }
            if (isClosed.get()) return false
            val spliced = try {
                val result = method.invoke(
                    null,
                    inFd,
                    null,
                    outFd,
                    null,
                    SPLICE_BUFFER_BYTES,
                    SPLICE_F_NONBLOCK,
                )
                (result as? Number)?.toLong() ?: 0L
            } catch (ite: InvocationTargetException) {
                val target = ite.targetException
                if (target is ErrnoException) {
                    if (target.errno == OsConstants.EINTR || target.errno == OsConstants.EAGAIN) {
                        continue
                    }
                    if (target.errno == OsConstants.EPIPE || target.errno == OsConstants.EBADF) {
                        throw IOException("EPIPE", target)
                    }
                }
                throw target
            } catch (error: IOException) {
                throw error
            } catch (_: Throwable) {
                // JVM test fallback if native Os.splice is absent.
                return streamFallbackLoop()
            }

            if (spliced == 0L) return closeClientAndReportEof()
            if (spliced > 0L) totalBytesTransferred.addAndGet(spliced)
        }
        return false
    }

    private fun closeClientAndReportEof(): Boolean {
        if (keepClientOpen()) return false
        closeClientPipe()
        return true
    }

    private fun streamFallbackLoop(): Boolean {
        val fd = try {
            val candidate = clientWriteEnd.fileDescriptor
            if (candidate != null && candidate.valid()) candidate else null
        } catch (_: Throwable) {
            null
        }
        return if (fd != null) streamPolled(fd) else streamBuffered()
    }

    private fun streamPolled(outFd: FileDescriptor): Boolean {
        val input = TokenPipeHelper.openInputStream(workerReadEnd)
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        while (!isClosed.get()) {
            val read = input.read(buffer)
            if (read == -1) return closeClientAndReportEof()
            writeFdFully(outFd, buffer, 0, read, writeTimeoutMs)
            totalBytesTransferred.addAndGet(read.toLong())
        }
        return false
    }

    private fun streamBuffered(): Boolean {
        return try {
            val input = TokenPipeHelper.openInputStream(workerReadEnd)
            val output = TokenPipeHelper.openOutputStream(clientWriteEnd)
            val buffer = ByteArray(STREAM_BUFFER_BYTES)
            while (!isClosed.get()) {
                val read = input.read(buffer)
                if (read == -1) {
                    if (keepClientOpen()) return false
                    try {
                        output.close()
                    } catch (_: Exception) {
                    }
                    clientClosed.set(true)
                    return true
                }
                writeStreamFully(output, buffer, 0, read, writeTimeoutMs)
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
        }
        closeClientPipe()
    }

    companion object {
        private const val TAG = "KernelPipeSupervisor"
        private const val SPLICE_BUFFER_BYTES = 64L * 1024L // 64 KB Linux pipe capacity
        private const val SPLICE_F_NONBLOCK = 2
        private const val STREAM_BUFFER_BYTES = 8 * 1024
        private const val F_SETPIPE_SZ = 1031

        /**
         * Provisions a new worker pipe pair and constructs a [KernelPipeSupervisor] bridging
         * the new worker pipe's read end into the caller-provided [clientWriteEnd].
         */
        fun create(clientWriteEnd: ParcelFileDescriptor): KernelPipeSupervisor {
            val workerPipe = TokenPipeHelper.createPipe()
            val cap = Lane2PipeTestHooks.capacityBytes
            if (cap > 0) {
                try {
                    val fd = workerPipe[0].fileDescriptor
                    if (fd != null) Os.fcntlInt(fd, F_SETPIPE_SZ, cap)
                } catch (_: Exception) {
                }
            }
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

/** Device probes set this so a short turn can fill the worker pipe. Production stays 0. */
internal object Lane2PipeTestHooks {
    @Volatile var capacityBytes: Int = 0
}
