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

    enum class Sensor { SOC, BATTERY }

    /** Sensors still above their resume threshold (empty = ready). SoC listed first. */
    fun blockers(reading: Reading, batteryResumeCelsius: Float): List<Sensor> = buildList {
        if (reading.socCelsius > SOC_RESUME_CELSIUS) add(Sensor.SOC)
        if (reading.batteryCelsius > batteryResumeCelsius) add(Sensor.BATTERY)
    }

    /**
     * Status line; the sensor(s) holding the run come first so the line still says
     * what we are waiting on when it is ellipsized, e.g.
     * "Cooling: waiting on Bat 37.3→36.0°C · SoC 48.2°C ✓ (95s)".
     */
    fun statusText(reading: Reading, batteryResumeCelsius: Float, elapsedMs: Long): String {
        val waiting = blockers(reading, batteryResumeCelsius)
        val soc = "SoC %.1f".format(reading.socCelsius)
        val bat = "Bat %.1f".format(reading.batteryCelsius)
        val holding = waiting.joinToString(" + ") {
            when (it) {
                Sensor.SOC -> "$soc\u2192%.0f\u00B0C".format(SOC_RESUME_CELSIUS)
                Sensor.BATTERY -> "$bat\u2192%.1f\u00B0C".format(batteryResumeCelsius)
            }
        }
        val okParts = buildList {
            if (Sensor.SOC !in waiting) add("$soc\u00B0C \u2713")
            if (Sensor.BATTERY !in waiting) add("$bat\u00B0C \u2713")
        }
        val ok = if (okParts.isEmpty()) "" else " \u00B7 " + okParts.joinToString(" \u00B7 ")
        return "Cooling: waiting on $holding$ok (${elapsedMs / 1000}s)"
    }
}
