package org.bindx.runtime.engine.worker

/**
 * Holds model releases while an inference job runs in the worker (IMG-01.7).
 *
 * Host memory trims and staging unloads arrive on binder threads and used to free the
 * diffusion model between its load and its first UNet step. A release requested while
 * any job is running is queued and runs, once per kind, when the last job ends.
 */
class WorkerReleaseGate(private val release: (String) -> Unit) {
    private var activeJobs = 0
    private val pending = LinkedHashSet<String>()

    fun jobStarted() {
        synchronized(this) { activeJobs++ }
    }

    fun jobFinished() {
        val toRun: List<String>
        synchronized(this) {
            if (activeJobs > 0) activeJobs--
            if (activeJobs > 0 || pending.isEmpty()) return
            toRun = if ("ALL" in pending) listOf("ALL") else pending.toList()
            pending.clear()
        }
        toRun.forEach(release)
    }

    /** Runs [kind] now when idle; returns false when it was deferred behind a running job. */
    fun request(kind: String): Boolean {
        synchronized(this) {
            if (activeJobs > 0) {
                pending.add(kind)
                return false
            }
        }
        release(kind)
        return true
    }
}
