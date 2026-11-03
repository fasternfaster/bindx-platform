package org.bindx.manager.ui.components.playground

import org.json.JSONArray
import org.json.JSONObject

/**
 * Thermal samples for a benchmark.
 * A model graph is that model's own run. Cooldown and the gap between models stay on the recent-run graph only.
 * Saved samples keep every event and status change, and at most one routine reading per second.
 */
internal object BenchmarkThermalSeries {
    private const val STORE_GAP_MS = 1000L

    fun forModel(points: List<BenchmarkThermalPoint>, modelKey: String): List<BenchmarkThermalPoint> =
        points.filter { it.modelKey == modelKey }

    /**
     * While [running], the live slice is this attempt. Otherwise the saved run, or the live slice when nothing was saved.
     */
    fun modelGraph(
        modelKey: String,
        live: List<BenchmarkThermalPoint>,
        saved: List<BenchmarkThermalPoint>,
        running: Boolean,
    ): List<BenchmarkThermalPoint> {
        val slice = forModel(live, modelKey)
        return if (running) slice else saved.ifEmpty { slice }
    }

    fun forStorage(points: List<BenchmarkThermalPoint>, minGapMs: Long = STORE_GAP_MS): List<BenchmarkThermalPoint> {
        if (points.size <= 2) return points
        val out = ArrayList<BenchmarkThermalPoint>(points.size)
        var lastKept = Long.MIN_VALUE
        var lastStatus: Int? = null
        points.forEachIndexed { i, p ->
            val statusChanged = p.thermalStatus != null && p.thermalStatus != lastStatus
            if (p.thermalStatus != null) lastStatus = p.thermalStatus
            val keep = i == 0 || i == points.lastIndex || p.eventLabel != null || statusChanged || p.timestampMs - lastKept >= minGapMs
            if (keep) {
                out += p
                lastKept = p.timestampMs
            }
        }
        return out
    }

    fun toJsonArray(points: List<BenchmarkThermalPoint>): JSONArray {
        val arr = JSONArray()
        forStorage(points).forEach { arr.put(toJson(it)) }
        return arr
    }

    fun fromJsonArray(arr: JSONArray?): List<BenchmarkThermalPoint> {
        if (arr == null) return emptyList()
        return List(arr.length()) { i -> arr.optJSONObject(i)?.let(::fromJson) }.filterNotNull()
    }

    fun toJson(p: BenchmarkThermalPoint): JSONObject {
        val o = JSONObject()
        o.put("t", p.timestampMs)
        o.put("soc", p.tempCelsius.toDouble())
        o.put("bat", p.batteryTempCelsius.toDouble())
        p.eventLabel?.let { o.put("event", it) }
        if (p.isCooldown) o.put("cool", true)
        p.thermalStatus?.let { o.put("status", it) }
        p.modelKey?.let { o.put("model", it) }
        return o
    }

    fun fromJson(o: JSONObject): BenchmarkThermalPoint = BenchmarkThermalPoint(
        timestampMs = o.optLong("t", 0L),
        tempCelsius = o.optDouble("soc", 0.0).toFloat(),
        batteryTempCelsius = o.optDouble("bat", o.optDouble("soc", 0.0)).toFloat(),
        eventLabel = if (o.has("event")) o.optString("event") else null,
        isCooldown = o.optBoolean("cool", false),
        thermalStatus = if (o.has("status")) o.getInt("status") else null,
        modelKey = if (o.has("model")) o.optString("model") else null,
    )
}

/** Benchmark TTFT, in seconds. Zero is not measured. */
internal fun formatBenchmarkTtft(ms: Long): String =
    if (ms > 0L) org.bindx.runtime.common.stats.TurnPhases.seconds(ms) else "---"
