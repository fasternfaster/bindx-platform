package org.bindx.manager.ui

import org.bindx.manager.ui.components.playground.BenchmarkCandidate
import org.bindx.manager.ui.components.playground.BenchmarkResultCodec
import org.bindx.manager.ui.components.playground.BenchmarkThermalPoint
import org.bindx.manager.ui.components.playground.BenchmarkThermalSeries
import org.bindx.manager.ui.components.playground.SavedBenchmarkConfig
import org.bindx.manager.ui.components.playground.SavedCandidateResultData
import org.bindx.manager.ui.components.playground.formatBenchmarkTtft
import org.bindx.manager.ui.model.PlaygroundModel
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkThermalSeriesTest {
    private fun point(
        t: Long,
        key: String? = null,
        cool: Boolean = false,
        label: String? = null,
        status: Int? = null,
    ) = BenchmarkThermalPoint(
        timestampMs = t,
        tempCelsius = 40f + t / 1000f,
        batteryTempCelsius = 30f,
        eventLabel = label,
        isCooldown = cool,
        thermalStatus = status,
        modelKey = key,
    )

    @Test
    fun modelSeriesDropsCooldownAndOtherModels() {
        val pts = listOf(
            point(0, cool = true, label = "1 Cooldown Start"),
            point(1000, cool = true, label = "1 Cooldown End"),
            point(2000, key = "a", label = "1 Start: A"),
            point(3000, key = "a"),
            point(4000, key = "a", label = "1 End: A"),
            point(5000),
            point(6000, key = "b", label = "2 Start: B"),
            point(7000, key = "b", label = "2 End: B"),
        )
        assertEquals(listOf(2000L, 3000L, 4000L), BenchmarkThermalSeries.forModel(pts, "a").map { it.timestampMs })
    }

    @Test
    fun runningModelUsesTheLiveSlice() {
        val saved = listOf(point(1, key = "a"), point(2, key = "a"))
        val live = listOf(point(9, key = "a"))
        assertEquals(listOf(9L), BenchmarkThermalSeries.modelGraph("a", live, saved, running = true).map { it.timestampMs })
        assertEquals(listOf(1L, 2L), BenchmarkThermalSeries.modelGraph("a", live, saved, running = false).map { it.timestampMs })
        assertEquals(listOf(9L), BenchmarkThermalSeries.modelGraph("a", live, emptyList(), running = false).map { it.timestampMs })
    }

    @Test
    fun storageKeepsEventsStatusChangesAndThinsRoutineSamples() {
        val pts = (0..10).map { i ->
            point(i * 250L, status = if (i == 8) 2 else null, label = if (i == 4) "Start" else null)
        }
        val kept = BenchmarkThermalSeries.forStorage(pts).map { it.timestampMs }
        assertEquals(0L, kept.first())
        assertEquals(2500L, kept.last())
        assertTrue(1000L in kept)
        assertTrue(2000L in kept)
        assertFalse(250L in kept)
        assertFalse(2250L in kept)
    }

    @Test
    fun savedBenchmarkKeepsTheRecentRunAndEachModel() {
        val model = listOf(
            point(1000, key = "a", label = "1 Start: A"),
            point(2500, key = "a"),
            point(4000, key = "a", label = "1 End: A"),
        )
        val recent = listOf(point(0, cool = true, label = "1 Cooldown Start")) + model
        val cfg = SavedBenchmarkConfig(
            name = "Q",
            savedResults = listOf(SavedCandidateResultData(candidateKey = "a", displayLabel = "A", thermalPoints = model)),
            recentThermal = recent,
            recentThermalBaseline = 39f,
        )
        val back = SavedBenchmarkConfig.fromJson(cfg.toJson())
        assertEquals(39f, back.recentThermalBaseline, 0.01f)
        assertTrue(back.recentThermal.any { it.isCooldown })
        assertTrue(back.savedResults.single().thermalPoints.none { it.isCooldown })
        assertEquals(listOf(1000L, 2500L, 4000L), back.savedResults.single().thermalPoints.map { it.timestampMs })
        val restored = BenchmarkResultCodec.toResult(
            BenchmarkCandidate(PlaygroundModel(id = "a", displayName = "A", modality = "TEXT_LLM")),
            back.savedResults.single(),
        )
        assertEquals(3, restored.thermalPoints.size)
        assertEquals("a", restored.thermalPoints.first().modelKey)
    }

    @Test
    fun olderSaveHasNoThermalSeries() {
        val cfg = SavedBenchmarkConfig.fromJson(JSONObject("""{"name":"Old","prompts":["p"]}"""))
        assertTrue(cfg.recentThermal.isEmpty())
        assertEquals(0f, cfg.recentThermalBaseline, 0f)
        val result = SavedCandidateResultData.fromJson(JSONObject("""{"candidateKey":"a","displayLabel":"A"}"""))
        assertTrue(result.thermalPoints.isEmpty())
    }

    @Test
    fun ttftIsShownInSeconds() {
        assertEquals("0.20s", formatBenchmarkTtft(200))
        assertEquals("1.50s", formatBenchmarkTtft(1500))
        assertEquals("---", formatBenchmarkTtft(0))
    }
}
