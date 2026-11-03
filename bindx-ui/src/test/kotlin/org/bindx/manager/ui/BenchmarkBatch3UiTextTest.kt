package org.bindx.manager.ui

import org.bindx.manager.ui.components.fitFontSizeSp
import org.bindx.manager.ui.components.playground.BenchmarkAboutResults
import org.bindx.manager.ui.components.BenchmarkAboutAssets
import org.bindx.manager.ui.components.FeatureTutorials
import org.bindx.manager.ui.components.playground.BenchmarkSttInputs
import org.bindx.manager.ui.components.playground.BenchmarkTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkBatch3UiTextTest {
    private val modelNames = Regex(
        "gemma|lfm|whisper|piper|qwen|llama|sherpa|phonon|bonsai|kokoro|smollm|moonshine|parakeet|hexagon|qualcomm",
        RegexOption.IGNORE_CASE,
    )

    @Test
    fun aboutResultsHasOneBulletPerShownColumnAndTheSttFeedFact() {
        val stt = BenchmarkAboutResults.text(setOf("model", "rtf", "wer", "thermal"), setOf(BenchmarkTask.STT))
        assertTrue(stt.contains("RTF = processing time"))
        assertTrue(stt.contains("fed each clip in real time"))
        assertTrue(stt.contains("WER ="))
        assertTrue(stt.contains("Throttled"))
        assertFalse(stt.contains("Eval ="))
        val tts = BenchmarkAboutResults.text(setOf("rtf"), setOf(BenchmarkTask.TTS))
        assertTrue(tts.contains("RTF ="))
        assertFalse("TTS gets no platform note", tts.contains("real time (no mic)"))
        val text = BenchmarkAboutResults.text(setOf("gen0", "eval"), setOf(BenchmarkTask.TEXT))
        assertTrue(text.contains("Gen t/s") && text.contains("Eval ="))
        assertFalse(text.contains("RTF"))
    }

    @Test
    fun explanationTextNamesNoModelOrVendor() {
        val all = listOf(
            BenchmarkAboutResults.text(setOf("rtf", "ttfa", "wer", "gen0", "ttft0", "tpsdrop", "accel", "peakram", "dtemp", "thermal", "eval"), BenchmarkTask.values().toSet()),
            BenchmarkSttInputs.CLIPS_INFO,
        ) + (FeatureTutorials.ALL.map { it.asset } + BenchmarkAboutAssets.ALL).map { java.io.File("src/main/assets/$it").readText() }
        all.forEach { assertFalse(it, modelNames.containsMatchIn(it)) }
    }

    @Test
    fun guidanceCoversThermalCooldownSetupAndIncrementalRuns() {
        val g = java.io.File("src/main/assets/" + FeatureTutorials.BENCHMARK.asset).readText()
        listOf("100 \u00B0C", "Throttled", "cooldown", "case", "not charging", "out of the sun", "add models to a saved benchmark", "Run Selected", "Close other apps", "screen on", "Battery")
            .forEach { assertTrue(it, g.contains(it)) }
    }

    @Test
    fun fitFontSizeStepsDownUntilTheLabelFits() {
        // 10 px per sp: 13 sp = 130 px.
        assertEquals(13f, fitFontSizeSp(13f, 9f, 0.5f, 200) { (it * 10).toInt() }, 0f)
        assertEquals(10f, fitFontSizeSp(13f, 9f, 0.5f, 100) { (it * 10).toInt() }, 0f)
        // Never below the minimum, even when nothing fits.
        assertEquals(9f, fitFontSizeSp(13f, 9f, 0.5f, 10) { (it * 10).toInt() }, 0f)
    }
}
