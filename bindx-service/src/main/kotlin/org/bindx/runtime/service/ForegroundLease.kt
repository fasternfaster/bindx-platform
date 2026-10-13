package org.bindx.runtime.service

/**
 * Heartbeat-driven foreground lease for [BindXService] ([`RT-02`]).
 *
 * A turn holds the lease from start to finish. Every event the turn produces (routing, status, load
 * stage, token, diffusion step, preview) is a heartbeat. The drop deadline only runs from the last
 * heartbeat:
 *  - turns active: drop after [hungTimeoutMs] without a heartbeat (worker dead or hung);
 *  - no turn, model resident: never (the lifecycle idle unload asks for the drop);
 *  - no turn, nothing resident: drop after [idleLingerMs] (covers LLM -> TTS hand-offs and an
 *    elevate request that arrives just before its turn).
 * An outside drop request (lifecycle unload, test harness) is honoured only when no turn is active.
 */
class ForegroundLease(
    private val clock: () -> Long,
    val idleLingerMs: Long = 5_000L,
    val hungTimeoutMs: Long = 120_000L,
) {
    private var active = 0
    private var lastBeat = 0L
    var held = false
        private set

    @Synchronized fun activeTurns(): Int = active

    @Synchronized fun hold() {
        held = true
        lastBeat = clock()
    }

    @Synchronized fun turnStarted() {
        active++
        held = true
        lastBeat = clock()
    }

    @Synchronized fun beat() {
        lastBeat = clock()
    }

    @Synchronized fun turnFinished() {
        active = maxOf(0, active - 1)
        lastBeat = clock()
    }

    /** Time at which the lease expires, or null when it does not expire on its own. */
    @Synchronized fun deadline(modelResident: Boolean): Long? = when {
        !held -> null
        active > 0 -> lastBeat + hungTimeoutMs
        modelResident -> null
        else -> lastBeat + idleLingerMs
    }

    @Synchronized fun expired(now: Long, modelResident: Boolean): Boolean =
        deadline(modelResident)?.let { now >= it } ?: false

    /** An outside drop request: allowed only with no active turn. */
    @Synchronized fun dropAllowed(): Boolean = active == 0

    /** The service dropped foreground; a hung turn no longer holds the count. */
    @Synchronized fun released() {
        held = false
        active = 0
    }
}
