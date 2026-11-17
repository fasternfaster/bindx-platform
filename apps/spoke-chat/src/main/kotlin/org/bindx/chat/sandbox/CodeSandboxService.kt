package org.bindx.chat.sandbox

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Process
import android.os.RemoteException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.bindx.chat.tools.CodeEngines
import org.bindx.chat.tools.CodeJob
import org.bindx.chat.tools.CodeLimits
import org.bindx.chat.tools.CodeResult
import org.bindx.chat.tools.CodeSandbox

/**
 * The interpreter process. `isolatedProcess` drops Spoke's permissions, including
 * internet and the SAF grant. The app process sends source and copied file text.
 * It never sends a URI. Unbinding kills this process, so a Stop or a timeout ends the run.
 */
class CodeSandboxService : Service() {
    private val binder = object : ICodeSandbox.Stub() {
        override fun execute(jobJson: String): String = CodeSandboxHost.execute(jobJson)
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onUnbind(intent: Intent): Boolean {
        Process.killProcess(Process.myPid())
        return false
    }
}

internal object CodeSandboxHost {
    fun execute(jobJson: String): String {
        val job = CodeJob.decode(jobJson)
            ?: return CodeResult("The sandbox request was not valid.", error = true).encode()
        val failed = runCatching { CodeEngines.loadInterpreter(job.language) }.exceptionOrNull()
        if (failed != null) {
            val detail = failed.message?.lineSequence()?.firstOrNull().orEmpty()
            return CodeResult(
                CodeLimits.cap(detail.ifBlank { "The program could not be run." }),
                error = true,
            ).encode()
        }
        val start = System.currentTimeMillis()
        val baseline = CodeLimits.liveRssKb()
        val result = AtomicReference<CodeResult?>(null)
        val worker = Thread({ result.set(CodeEngines.run(job)) }, "code-sandbox")
        worker.start()
        while (worker.isAlive) {
            val elapsed = System.currentTimeMillis() - start
            if (CodeLimits.shouldStop(elapsed, baseline, CodeLimits.liveRssKb())) {
                Process.killProcess(Process.myPid())
                return CodeResult(CodeLimits.TIMED_OUT, error = true).encode()
            }
            worker.join(50)
        }
        return (result.get() ?: CodeResult(CodeLimits.TIMED_OUT, error = true)).encode()
    }
}

/**
 * Binds the isolated interpreter. Call this off the main thread: the connection
 * callback runs there, and [ICodeSandbox.execute] blocks until the program ends.
 * The payload is [CodeJob.encode], which has no URI.
 */
internal class IsolatedCodeSandbox(private val context: Context) : CodeSandbox {
    override fun run(job: CodeJob): CodeResult {
        val connected = CountDownLatch(1)
        val stub = AtomicReference<ICodeSandbox?>(null)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                stub.set(ICodeSandbox.Stub.asInterface(service))
                connected.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName) {
                connected.countDown()
            }
        }
        val intent = Intent(context, CodeSandboxService::class.java)
        val bound = runCatching {
            context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (!bound) return CodeResult(CodeLimits.UNAVAILABLE, error = true)
        try {
            if (!connected.await(5, TimeUnit.SECONDS)) return CodeResult(CodeLimits.UNAVAILABLE, error = true)
            val service = stub.get() ?: return CodeResult(CodeLimits.UNAVAILABLE, error = true)
            val raw = try {
                service.execute(job.encode())
            } catch (_: RemoteException) {
                return CodeResult(CodeLimits.TIMED_OUT, error = true)
            }
            return CodeResult.decode(raw)
        } finally {
            runCatching { context.unbindService(connection) }
        }
    }
}
