package org.bindx.manager.ui

import org.bindx.core.Modality
import org.bindx.manager.ui.components.BenchmarkAboutAssets
import org.bindx.manager.ui.components.playground.BenchmarkCandidate
import org.bindx.manager.ui.components.playground.BenchmarkCandidateResult
import org.bindx.manager.ui.components.playground.BenchmarkResultCodec
import org.bindx.manager.ui.components.playground.BenchmarkThermalPoint
import org.bindx.manager.ui.components.playground.BenchmarkThrottle
import org.bindx.manager.ui.components.playground.TurnResult
import org.bindx.manager.ui.components.playground.TurnThermalTracker
import org.bindx.manager.ui.components.playground.matrixColumnsFor
import org.bindx.manager.ui.components.playground.sortMatrixRows
import org.bindx.manager.ui.model.PlaygroundModel
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkThrottleTest {
    private fun run(id: String, vararg turns: TurnResult) = BenchmarkCandidateResult(
        BenchmarkCandidate(PlaygroundModel(id = id, displayName = id, modality = Modality.TEXT_LLM, format = "GGUF")),
        turns = turns.toList(),
        isFinished = true,
    )

    private fun turn(
        status: Int?,
        ratio: Double? = null,
        peak: Double? = null,
        headroom: Float? = null,
        lowestOnly: Boolean = false,
    ) = TurnResult(
        prompt = "p",
        response = "r",
        maxThermalStatus = status,
        tpsDropRatio = ratio,
        peakTokPerSec = peak,
        minThermalHeadroom = headroom,
        maxThermalHeadroom = if (lowestOnly) null else headroom,
    )

    /** n token arrival times, [msPerToken] apart for the first [split] tokens and [slowMs] after. */
    private fun times(n: Int, msPerToken: Long, split: Int = n, slowMs: Long = msPerToken): List<Long> {
        var t = 0L
        return (0 until n).map { i -> t.also { t += (if (i < split) msPerToken else slowMs) * 1_000_000L } }
    }

    @Test
    fun throttledFromModerateUpAndLightIsSofter() {
        assertFalse(BenchmarkThrottle.isThrottled(null))
        assertFalse(BenchmarkThrottle.isThrottled(1))
        assertTrue(BenchmarkThrottle.isThrottled(2))
        assertEquals("Throttled (SEVERE)", BenchmarkThrottle.statusText(3))
        assertEquals("LIGHT", BenchmarkThrottle.statusText(1))
        assertEquals("NONE", BenchmarkThrottle.statusText(0))
        assertEquals("---", BenchmarkThrottle.statusText(null))
        assertEquals(BenchmarkThrottle.THROTTLED_COLOR, BenchmarkThrottle.statusColor(2))
        assertEquals(BenchmarkThrottle.LIGHT_COLOR, BenchmarkThrottle.statusColor(1))
        assertEquals(BenchmarkThrottle.UNKNOWN_COLOR, BenchmarkThrottle.statusColor(null))
    }

    @Test
    fun trackerKeepsMaxStatusFromStartAndMinFiniteHeadroom() {
        val t = TurnThermalTracker(startStatus = 1)
        t.onStatus(0)
        assertEquals(1, t.maxStatus)
        t.onStatus(3)
        t.onStatus(2)
        assertEquals(3, t.maxStatus)
        t.onHeadroom(Float.NaN)
        assertNull(t.minHeadroom)
        t.onHeadroom(0.9f)
        t.onHeadroom(1.05f)
        t.onHeadroom(null)
        assertEquals(0.9f, t.minHeadroom!!, 0f)
        assertEquals(1.05f, t.maxHeadroom!!, 0f)
        assertNull(TurnThermalTracker(startStatus = null).maxStatus)
    }

    @Test
    fun tpsDropComparesLastSliceToFirstAndPeakIsFastestSlice() {
        assertNull(BenchmarkThrottle.tpsDropRatio(times(32, 20)))
        assertEquals(1.0, BenchmarkThrottle.tpsDropRatio(times(33, 20))!!, 1e-9)
        // 20 ms/token then 40 ms/token: last slice half as fast.
        val slowed = times(64, 20, split = 32, slowMs = 40)
        assertEquals(0.5, BenchmarkThrottle.tpsDropRatio(slowed)!!, 1e-9)
        assertTrue(BenchmarkThrottle.isTpsDrop(0.74))
        assertFalse(BenchmarkThrottle.isTpsDrop(0.75))
        assertEquals(50.0, BenchmarkThrottle.peakSliceTps(slowed)!!, 1e-6)
        assertNull(BenchmarkThrottle.peakSliceTps(times(16, 20)))
    }

    @Test
    fun runSummaryAndMatrixColumnsSortWithUnknownLast() {
        val hot = run("hot", turn(1), turn(3, ratio = 0.6, peak = 40.0))
        val cool = run("cool", turn(0, ratio = 0.95, peak = 55.0))
        val old = run("old", turn(null))
        assertEquals(3, BenchmarkThrottle.maxStatus(hot))
        assertNull(BenchmarkThrottle.maxStatus(old))
        val cols = matrixColumnsFor(listOf(hot, cool, old), 1, false, false)
        val thermal = cols.first { it.id == "thermal" }
        assertEquals("Throttled (SEVERE)", thermal.text(hot))
        assertEquals("---", thermal.text(old))
        assertEquals(BenchmarkThrottle.THROTTLED_COLOR, thermal.cellColor(hot))
        assertEquals(listOf("hot", "cool", "old"), sortMatrixRows(listOf(old, cool, hot), false, thermal.sortValue).map { it.candidate.model.id })
        val drop = cols.first { it.id == "tpsdrop" }
        assertEquals("0.60\u00D7", drop.text(hot))
        assertEquals(BenchmarkThrottle.LIGHT_COLOR, drop.cellColor(hot))
        assertEquals("---", drop.text(old))
    }

    @Test
    fun resultsPageLinesLabelThermalAndDecodeSeparately() {
        assertEquals("Thermal: Throttled (max MODERATE) \u00B7 headroom 0.97", BenchmarkThrottle.turnThermalLine(turn(2, headroom = 0.97f)))
        assertEquals(
            "Thermal: Throttled (max MODERATE) \u00B7 headroom 0.97 (lowest)",
            BenchmarkThrottle.turnThermalLine(turn(2, headroom = 0.97f, lowestOnly = true)),
        )
        assertEquals("Thermal: max LIGHT", BenchmarkThrottle.turnThermalLine(turn(1)))
        assertEquals("Thermal: unknown (not recorded)", BenchmarkThrottle.turnThermalLine(turn(null)))
        assertEquals("Decode: peak 41.2 t/s \u00B7 last/first TPS drop 0.62\u00D7", BenchmarkThrottle.turnDecodeLine(turn(0, ratio = 0.62, peak = 41.2)))
        assertNull(BenchmarkThrottle.turnDecodeLine(turn(0)))
    }

    @Test
    fun savedTurnsRoundTripAndOlderSavesLoadUnknown() {
        val t = turn(2, ratio = 0.7, peak = 33.3, headroom = 0.8f)
        val back = BenchmarkResultCodec.toTurn(TurnResult.fromJson(BenchmarkResultCodec.toSaved(t).toJson()))
        assertEquals(2, back.maxThermalStatus)
        assertEquals(0.7, back.tpsDropRatio!!, 1e-9)
        assertEquals(33.3, back.peakTokPerSec!!, 1e-9)
        assertEquals(0.8f, back.minThermalHeadroom!!, 1e-6f)
        assertEquals(0.8f, back.maxThermalHeadroom!!, 1e-6f)
        val legacy = TurnResult.fromJson(JSONObject("""{"prompt":"p","response":"r","tokens":5}"""))
        assertNull(legacy.maxThermalStatus)
        assertNull(legacy.tpsDropRatio)
        assertNull(legacy.peakTokPerSec)
        assertNull(legacy.minThermalHeadroom)
        assertNull(legacy.maxThermalHeadroom)
        // NaN headroom is never written. A save that only has the coolest sample omits the hottest.
        val nan = BenchmarkResultCodec.toSaved(turn(0, headroom = Float.NaN)).toJson()
        assertFalse(nan.has("minThermalHeadroom"))
        assertFalse(nan.has("maxThermalHeadroom"))
        val coolest = BenchmarkResultCodec.toSaved(turn(2, headroom = 0.4f, lowestOnly = true)).toJson()
        assertFalse(coolest.has("maxThermalHeadroom"))
        val about = java.io.File("src/main/assets/" + BenchmarkAboutAssets.THERMAL).readText()
        assertTrue(about.contains("hottest"))
        assertTrue(about.contains("not a temperature"))
        assertTrue(about.contains("(lowest)"))
        assertTrue(about.contains("close other apps"))
    }

    @Test
    fun statusChangeMarkersAndLogLine() {
        val pts = listOf(null, 0, 0, 1, 1, null, 2, 0).mapIndexed { i, s ->
            BenchmarkThermalPoint(timestampMs = i * 1000L, tempCelsius = 90f, thermalStatus = s)
        }
        assertEquals(listOf(0, 1, 2, 0), BenchmarkThrottle.statusChanges(pts).map { it.thermalStatus })
        assertEquals(
            "BENCH_THERMAL soc=105.0 bat=38.2 status=MODERATE(2) headroom=0.981 event=\"1 Start: Q\"",
            BenchmarkThrottle.logLine(105f, 38.2f, 2, 0.981f, "1 Start: Q"),
        )
        assertEquals("BENCH_THERMAL soc=50.0 bat=30.0 status=unknown(-) headroom=-", BenchmarkThrottle.logLine(50f, 30f, null, null, null))
    }
}
