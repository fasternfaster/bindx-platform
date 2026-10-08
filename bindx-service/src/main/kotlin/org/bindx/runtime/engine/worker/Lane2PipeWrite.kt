package org.bindx.runtime.engine.worker

import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import java.io.IOException
import org.bindx.core.Lane2WriteTimeoutException
import org.bindx.core.TokenPipeWriter

internal const val LANE2_EPIPE_MESSAGE = "Lane 2 pipe closed (EPIPE)"

/**
 * Loads `libbindx_ipc` and re-asserts `signal(SIGPIPE, SIG_IGN)`.
 * JVM unit tests have no native library; install is a no-op there.
 * Zygote already ignores SIGPIPE. This re-asserts it after a native runtime
 * replaces the disposition, so a closed Lane 2 reader returns EPIPE.
 */
internal object WorkerSignalMask {
    private val nativeReady: Boolean = try {
        System.loadLibrary("bindx_ipc")
        true
    } catch (error: UnsatisfiedLinkError) {
        Log.w("BindXIpc", "libbindx_ipc unavailable: ${error.message}")
        false
    }

    fun install() {
        if (!nativeReady) return
        ignoreSigpipe()
    }

    @JvmStatic
    private external fun ignoreSigpipe()
}

internal class Lane2PipeClosedException(cause: IOException) : IOException(LANE2_EPIPE_MESSAGE, cause)

internal fun isLane2ReaderGone(error: IOException): Boolean {
    var current: Throwable? = error
    while (current != null) {
        val message = current.message?.lowercase().orEmpty()
        if (message.contains("epipe") ||
            message.contains("broken pipe") ||
            message.contains("pipe broken") ||
            message.contains("pipe closed") ||
            message.contains("read end dead")
        ) {
            return true
        }
        if (current is ErrnoException && current.errno == OsConstants.EPIPE) return true
        current = current.cause
    }
    return false
}

/**
 * Re-asserts SIGPIPE ignore, then writes.
 * A closed reader throws [Lane2PipeClosedException].
 * A reader that stays open but does not drain throws [Lane2WriteTimeoutException].
 */
internal fun TokenPipeWriter.writeLane2(text: String) {
    WorkerSignalMask.install()
    try {
        writeRaw(text)
    } catch (timeout: Lane2WriteTimeoutException) {
        throw timeout
    } catch (error: IOException) {
        if (isLane2ReaderGone(error)) throw Lane2PipeClosedException(error)
        throw error
    }
}
