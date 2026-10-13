package org.bindx.runtime.service

/**
 * Process-wide turn heartbeat ([`RT-02`]). [InferencePipeline] reports turn start and finish,
 * [PipedCallback] reports every event as a heartbeat, and [BindXService] keeps its foreground
 * lease from them. Turns started by the test harness count the same way.
 */
object TurnHeartbeat {
    fun interface Listener {
        fun onTurnChanged(appName: String?)
    }

    /** Monotonic ms (no Android clock, so JVM tests can drive the pipeline). */
    fun now(): Long = System.nanoTime() / 1_000_000

    val lease = ForegroundLease(clock = ::now)

    @Volatile var listener: Listener? = null

    fun turnStarted(appName: String) {
        lease.turnStarted()
        listener?.onTurnChanged(appName)
    }

    fun beat() = lease.beat()

    fun turnFinished() {
        lease.turnFinished()
        listener?.onTurnChanged(null)
    }
}
