package org.bindx.manager.ui.components.playground

import androidx.compose.ui.graphics.Color

/**
 * Throttle signals for benchmark turns.
 * Primary: Android thermal status (device-wide). A turn is "Throttled" when its max status is MODERATE (2) or higher;
 * LIGHT (1) is shown as a softer state. Secondary, labelled separately: "TPS drop" when the last 16-token decode slice
 * runs below 0.75x the first.
 */
object BenchmarkThrottle {
    const val LIGHT = 1
    const val MODERATE = 2
    const val SLICE_TOKENS = 16
    const val TPS_DROP_RATIO = 0.75

    private val NAMES = listOf("NONE", "LIGHT", "MODERATE", "SEVERE", "CRITICAL", "EMERGENCY", "SHUTDOWN")

    fun statusName(status: Int?): String = when {
        status == null -> "unknown"
        status in NAMES.indices -> NAMES[status]
        else -> "STATUS_$status"
    }

    fun isThrottled(status: Int?): Boolean = status != null && status >= MODERATE

    /**
     * Last-slice tok/s divided by first-slice tok/s from per-token arrival times, or null when the turn has fewer
     * than two full slices. Slices do not overlap.
     */
    fun tpsDropRatio(tokenTimesNs: List<Long>, slice: Int = SLICE_TOKENS): Double? {
        if (tokenTimesNs.size < 2 * slice + 1) return null
        val first = tokenTimesNs[slice] - tokenTimesNs[0]
        val last = tokenTimesNs.last() - tokenTimesNs[tokenTimesNs.size - 1 - slice]
        if (first <= 0L || last <= 0L) return null
        return first.toDouble() / last.toDouble()
    }

    /** Fastest non-overlapping [slice]-token window in tok/s, or null when there is no full slice. */
    fun peakSliceTps(tokenTimesNs: List<Long>, slice: Int = SLICE_TOKENS): Double? {
        var best: Double? = null
        var i = 0
        while (i + slice < tokenTimesNs.size) {
            val dt = tokenTimesNs[i + slice] - tokenTimesNs[i]
            if (dt > 0L) {
                val tps = slice * 1e9 / dt
                if (best == null || tps > best) best = tps
            }
            i += slice
        }
        return best
    }

    /**
     * Fastest non-overlapping window of at least [slice] engine-reported vocabulary tokens
     * from (contextTokens, timestampNs) beats, or null when fewer than [slice] tokens elapsed.
     */
    fun peakContextSliceTps(beats: List<Pair<Int, Long>>, slice: Int = SLICE_TOKENS): Double? {
        if (beats.size < 2) return null
        var best: Double? = null
        var i = 0
        while (i < beats.size - 1) {
            val (c0, t0) = beats[i]
            var j = i + 1
            while (j < beats.size && beats[j].first - c0 < slice) j++
            if (j >= beats.size) break
            val dTok = beats[j].first - c0
            val dt = beats[j].second - t0
            if (dTok >= slice && dt > 0L) {
                val tps = dTok * 1e9 / dt
                if (best == null || tps > best) best = tps
            }
            i = j
        }
        return best
    }

    fun peakTps(r: BenchmarkCandidateResult): Double? = r.turns.mapNotNull { it.peakTokPerSec }.maxOrNull()

    fun isTpsDrop(ratio: Double?): Boolean = ratio != null && ratio < TPS_DROP_RATIO

    /** Max thermal status over the run's turns; null when no turn recorded one. */
    fun maxStatus(r: BenchmarkCandidateResult): Int? = r.turns.mapNotNull { it.maxThermalStatus }.maxOrNull()

    fun minHeadroom(r: BenchmarkCandidateResult): Float? = r.turns.mapNotNull { it.minThermalHeadroom }.minOrNull()

    /** Hottest headroom across the run's turns (closest the phone came to throttling). */
    fun maxHeadroom(r: BenchmarkCandidateResult): Float? = r.turns.mapNotNull { it.maxThermalHeadroom }.maxOrNull()

    /** Matrix cell: status, then the hottest headroom on the next line when a turn recorded one. */
    fun thermalCell(r: BenchmarkCandidateResult): String {
        val status = statusText(maxStatus(r))
        val hot = maxHeadroom(r) ?: return status
        return "$status\n${headroomText(hot)}"
    }

    fun minTpsRatio(r: BenchmarkCandidateResult): Double? = r.turns.mapNotNull { it.tpsDropRatio }.minOrNull()

    /** Matrix / results text: "Throttled (SEVERE)", "LIGHT", "NONE", or "---" when unknown. */
    fun statusText(status: Int?): String = when {
        status == null -> "---"
        isThrottled(status) -> "Throttled (${statusName(status)})"
        else -> statusName(status)
    }

    fun headroomText(h: Float?): String = h?.let { "headroom ${String.format(java.util.Locale.US, "%.2f", it)}" } ?: ""

    fun tpsText(ratio: Double?): String = ratio?.let {
        val x = String.format(java.util.Locale.US, "%.2f\u00D7", it)
        if (isTpsDrop(it)) "TPS drop $x" else x
    } ?: "---"

    /** Results page, per turn: "Thermal: Throttled (MODERATE) · headroom 0.97", or "Thermal: unknown (not recorded)". */
    fun turnThermalLine(t: TurnResult): String {
        if (t.maxThermalStatus == null) return "Thermal: unknown (not recorded)"
        val head = if (isThrottled(t.maxThermalStatus)) "Throttled (max ${statusName(t.maxThermalStatus)})" else "max ${statusName(t.maxThermalStatus)}"
        // Hottest reading is the one that matters. A save from before that field shows the coolest sample, labelled.
        val headroomPart = when {
            t.maxThermalHeadroom != null -> headroomText(t.maxThermalHeadroom)
            t.minThermalHeadroom != null -> headroomText(t.minThermalHeadroom) + " (lowest)"
            else -> ""
        }
        return listOf("Thermal: $head", headroomPart).filter { it.isNotEmpty() }.joinToString(" \u00B7 ")
    }

    /** Results page, per text turn: "Decode: peak 41.2 t/s · last/first 0.62× TPS drop"; null when not measured. */
    fun turnDecodeLine(t: TurnResult): String? {
        val parts = listOfNotNull(
            t.peakTokPerSec?.let { "peak ${String.format(java.util.Locale.US, "%.1f", it)} t/s" },
            t.tpsDropRatio?.let { "last/first ${tpsText(it)}" },
        )
        return if (parts.isEmpty()) null else "Decode: " + parts.joinToString(" \u00B7 ")
    }

    val THROTTLED_COLOR = BenchmarkErrors.ERROR_COLOR
    val LIGHT_COLOR = Color(0xFFFFA726)
    val OK_COLOR = Color(0xFF00E676)
    val UNKNOWN_COLOR = Color(0xFF9E9E9E)

    fun statusColor(status: Int?): Color = when {
        status == null -> UNKNOWN_COLOR
        isThrottled(status) -> THROTTLED_COLOR
        status >= LIGHT -> LIGHT_COLOR
        else -> OK_COLOR
    }

    fun tpsColor(ratio: Double?): Color = when {
        ratio == null -> UNKNOWN_COLOR
        isTpsDrop(ratio) -> LIGHT_COLOR
        else -> OK_COLOR
    }

    /** Points where the thermal status differs from the previous known status (graph markers). The first known one counts. */
    fun statusChanges(points: List<BenchmarkThermalPoint>): List<BenchmarkThermalPoint> {
        var last: Int? = null
        return points.filter { p ->
            val s = p.thermalStatus ?: return@filter false
            (s != last).also { last = s }
        }
    }

    /** One log line per thermal sample, so the SoC plateau can be lined up with the thermal status afterwards. */
    fun logLine(socC: Float, batC: Float, status: Int?, headroom: Float?, label: String?): String = "BENCH_THERMAL soc=${String.format(java.util.Locale.US, "%.1f", socC)} bat=${String.format(java.util.Locale.US, "%.1f", batC)} " +
        "status=${statusName(status)}(${status ?: "-"}) headroom=${headroom?.let { String.format(java.util.Locale.US, "%.3f", it) } ?: "-"}" +
        (label?.let { " event=\"$it\"" } ?: "")
}

/**
 * Collects one turn's thermal signals.
 * Status keeps the hottest Android status. Headroom keeps both ends: [maxHeadroom] is the hottest
 * (closest to throttling, the number the result shows) and [minHeadroom] is the coolest.
 */
class TurnThermalTracker(startStatus: Int?) {
    @Volatile var maxStatus: Int? = startStatus
        private set

    @Volatile var minHeadroom: Float? = null
        private set

    @Volatile var maxHeadroom: Float? = null
        private set

    @Synchronized fun onStatus(status: Int) {
        val m = maxStatus
        if (m == null || status > m) maxStatus = status
    }

    /** NaN (no data or called too often) is ignored. Higher headroom is hotter. */
    @Synchronized fun onHeadroom(h: Float?) {
        if (h == null || !h.isFinite()) return
        val lo = minHeadroom
        if (lo == null || h < lo) minHeadroom = h
        val hi = maxHeadroom
        if (hi == null || h > hi) maxHeadroom = h
    }
}
