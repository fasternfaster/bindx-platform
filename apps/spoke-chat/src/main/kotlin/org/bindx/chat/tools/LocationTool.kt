package org.bindx.chat.tools

import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import kotlin.math.max
import kotlin.math.round

/** Whether this call may use a precise fix. */
internal enum class LocationAccess {
    GRANTED,
    COARSE_ONLY,
    DENIED,
}

/** One device fix. [coarse] is true when the coordinates are already rounded. */
internal data class LocationFix(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float,
    val epochMs: Long,
    val coarse: Boolean,
)

/** The device location. Tests pass a fake. The app uses [AndroidLocation]. */
internal interface LocationPort {
    fun access(fine: Boolean): LocationAccess
    fun current(fine: Boolean, cancelled: () -> Boolean): LocationFix?

    companion object {
        val NONE: LocationPort = object : LocationPort {
            override fun access(fine: Boolean): LocationAccess = LocationAccess.DENIED
            override fun current(fine: Boolean, cancelled: () -> Boolean): LocationFix? = null
        }
    }
}

/**
 * One location call. `accuracy` is `coarse` or `fine`. A missing value is coarse.
 * A coarse result is rounded to about a kilometer even when the phone has a precise fix.
 */
internal object LocationTool {
    const val COARSE_RADIUS_M = 1100f
    const val DENIED = "Location permission is not granted."
    const val UNAVAILABLE = "Location is not available."
    const val CANCELLED = "Location was cancelled."
    const val BAD_ACCURACY = "Location accuracy is coarse or fine."
    const val NOT_GRANTED = "Precise location is not granted."
    const val NOT_AVAILABLE = "Precise location is not available."

    /** `coarse`, `fine`, or empty when the argument is something else. A blank argument is coarse. */
    fun accuracyOf(arguments: String): String {
        val field = SpokeToolRunner.stringField(arguments, "accuracy")?.trim()?.lowercase(Locale.US)
        val raw = when {
            !field.isNullOrEmpty() -> field
            arguments.isBlank() || arguments.trim().startsWith("{") -> "coarse"
            else -> arguments.trim().lowercase(Locale.US)
        }
        return if (raw == "coarse" || raw == "fine") raw else ""
    }

    fun coarsen(fix: LocationFix): LocationFix = fix.copy(
        latitude = round2(fix.latitude),
        longitude = round2(fix.longitude),
        accuracyMeters = max(fix.accuracyMeters, COARSE_RADIUS_M),
        coarse = true,
    )

    fun format(fix: LocationFix, zone: ZoneId): String {
        val label = if (fix.coarse) "coarse" else "fine"
        val pattern = if (fix.coarse) "%.2f" else "%.6f"
        val lat = String.format(Locale.US, pattern, fix.latitude)
        val lon = String.format(Locale.US, pattern, fix.longitude)
        val radius = round(fix.accuracyMeters).toInt()
        val time = ClockTool.line(fix.epochMs, zone).removePrefix("Current time: ")
        return "Accuracy: $label\nLatitude: $lat\nLongitude: $lon\nAccuracy radius: $radius m\nTime: $time"
    }

    fun run(
        arguments: String,
        port: LocationPort,
        now: ZonedDateTime,
        cancelled: () -> Boolean = { false },
    ): ToolRun {
        val accuracy = accuracyOf(arguments)
        if (accuracy.isEmpty()) return ToolRun(BAD_ACCURACY, error = true)
        val wantFine = accuracy == "fine"
        val access = port.access(wantFine)
        if (access == LocationAccess.DENIED) return ToolRun(DENIED, error = true)
        if (cancelled()) return ToolRun(CANCELLED, error = true)
        val askFine = wantFine && access == LocationAccess.GRANTED
        val raw = port.current(askFine, cancelled)
        if (cancelled()) return ToolRun(CANCELLED, error = true)
        if (raw == null) return ToolRun(UNAVAILABLE, error = true)
        val shown = if (askFine && !raw.coarse) raw else coarsen(raw)
        val note = when {
            wantFine && access == LocationAccess.COARSE_ONLY -> NOT_GRANTED
            wantFine && shown.coarse -> NOT_AVAILABLE
            else -> ""
        }
        val body = format(shown, now.zone)
        return ToolRun(if (note.isEmpty()) body else "$note\n$body", error = false)
    }

    private fun round2(value: Double): Double = round(value * 100.0) / 100.0
}
