package org.bindx.manager.ui.components.playground

import kotlinx.coroutines.delay

/**
 * SPRINT_25 Task 4: thermal gate that runs before every benchmark candidate.
 *
 * - Every run waits until SoC <= [SOC_RESUME_CELSIUS] and battery <= the battery resume
 *   target (Settings `cooldownTargetCelsius`, default [DEFAULT_BAT_RESUME_CELSIUS]).
 * - No time cap: the gate holds until temps are back at resume, or the user taps Skip / Stop.
 * - Pause lines ([SOC_PAUSE_CELSIUS], [BAT_PAUSE_CELSIUS]) are graph references only.
 * - Missing sensor readings (<= 0 C) fail fast instead of passing the gate.
 */
object BenchmarkCooldownPolicy {
    const val SOC_PAUSE_CELSIUS = 75.0f
    const val SOC_RESUME_CELSIUS = 50.0f
    const val BAT_PAUSE_CELSIUS = 42.0f
    const val DEFAULT_BAT_RESUME_CELSIUS = 36.0f
    const val POLL_INTERVAL_MS = 1000L

    data class Reading(val socCelsius: Float, val batteryCelsius: Float)

    enum class Outcome { READY, COOLED, SKIPPED, CANCELLED }

    class SensorUnavailableException(message: String) : IllegalStateException(message)

    fun isAtOrBelowResume(reading: Reading, batteryResumeCelsius: Float): Boolean =
        reading.socCelsius <= SOC_RESUME_CELSIUS && reading.batteryCelsius <= batteryResumeCelsius

    /**
     * Holds until temps are at/below resume. Calls [onWaiting] once per poll while hot
     * (first call has elapsedMs = 0). Returns READY when no wait was needed.
     */
    suspend fun awaitResume(
        batteryResumeCelsius: Float,
        read: () -> Reading,
        isCancelled: () -> Boolean,
        isSkipped: () -> Boolean,
        onWaiting: (reading: Reading, elapsedMs: Long) -> Unit,
        sleep: suspend (Long) -> Unit = { delay(it) },
        pollIntervalMs: Long = POLL_INTERVAL_MS,
    ): Outcome {
        var elapsed = 0L
        while (true) {
            if (isCancelled()) return Outcome.CANCELLED
            val r = read()
            if (r.socCelsius <= 0f || r.batteryCelsius <= 0f) {
                throw SensorUnavailableException(
                    "Thermal sensor unavailable (SoC ${r.socCelsius}C, Bat ${r.batteryCelsius}C). " +
                        "Turn off thermal cooldown in Benchmark Settings to run without it."
                )
            }
            if (isAtOrBelowResume(r, batteryResumeCelsius)) {
                return if (elapsed == 0L) Outcome.READY else Outcome.COOLED
            }
            if (isSkipped()) return Outcome.SKIPPED
            onWaiting(r, elapsed)
            sleep(pollIntervalMs)
            elapsed += pollIntervalMs
        }
    }

    fun statusText(reading: Reading, batteryResumeCelsius: Float, elapsedMs: Long): String =
        "Cooling down: SoC %.1f\u00B0C \u2192 %.0f\u00B0C | Bat %.1f\u00B0C \u2192 %.1f\u00B0C (%ds)".format(
            reading.socCelsius, SOC_RESUME_CELSIUS, reading.batteryCelsius, batteryResumeCelsius, elapsedMs / 1000,
        )
}
