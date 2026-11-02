package org.bindx.manager.ui.components.playground

import androidx.compose.ui.graphics.Color
import java.util.Locale
import org.bindx.runtime.common.ui.VoiceNames

/** TTS/STT benchmark helpers (Task 8): voices, WAV payloads and speed ratios. */
object BenchmarkSpeech {
    private val LFM3_LOCALES = listOf(
        "US", "UK", "AR", "DA", "DE", "EL", "ES", "FI", "FR", "HE",
        "IT", "JA", "KO", "NL", "PL", "PT", "SV", "TR", "ZH",
    )

    /** Same voice list the TTS Playground offers for a model. */
    fun voiceOptions(modelId: String, declaredVoices: List<String>): List<String> {
        // The OS engine is not a runtime voice; its own voices are listed live by the Voice Sampler.
        if (PlatformTts.isPlatform(modelId)) return listOf(PlatformTts.DEFAULT_VOICE)
        // Sprint 23: LFM3-Audio / LFM3-Omni speak with two voices; the Hub takes "female" / "male".
        if (modelId.contains("lfm3", ignoreCase = true)) {
            return LFM3_LOCALES.flatMap { listOf("Female ($it)", "Male ($it)") }
        }
        val onlyDefault = declaredVoices.isEmpty() ||
            (declaredVoices.size == 1 && declaredVoices[0].equals("Default (US)", ignoreCase = true))
        val raw = if (onlyDefault) {
            VoiceNames.findLocalVoices(modelId).ifEmpty { declaredVoices.ifEmpty { listOf("Default (US)") } }
        } else {
            declaredVoices
        }
        return VoiceNames.normalizeAndGroup(raw.ifEmpty { listOf("Default (US)") })
    }

    /** Base64 TTS stream -> playable WAV (adds a 22.05 kHz mono header to raw PCM); null when no audio. */
    fun wavFromPayload(rawPayload: String): ByteArray? {
        val bytes = TtsAudioHelper.parseTtsPayload(rawPayload)?.let(TtsAudioHelper::withConcreteWavSizes)
        if (bytes == null || bytes.isEmpty()) return null
        return if (isRiff(bytes)) bytes else TtsAudioHelper.createWavHeader(bytes.size, 22050, 1, 16) + bytes
    }

    fun isRiff(b: ByteArray): Boolean =
        b.size >= 44 && b[0] == 'R'.code.toByte() && b[1] == 'I'.code.toByte() &&
            b[2] == 'F'.code.toByte() && b[3] == 'F'.code.toByte()

    /** Processing time / audio time; below 1.0 is faster than real time. 0 when unknown. */
    fun realTimeFactor(processingMs: Long, audioMs: Long): Double =
        if (processingMs > 0 && audioMs > 0) processingMs.toDouble() / audioMs else 0.0

    const val RTF_DEFINITION =
        "RTF = generation time \u00F7 audio duration (model load and prompt read excluded; Total is separate; " +
            "lower is better; below 1.0 is faster than real time). * = Android platform engine run in the Manager: " +
            "TTS = synthesizeToFile request to onDone over the written file's length (renders faster than playback); " +
            "STT = first byte to final result with the clip fed in real time through the API 33 audio-source pipe " +
            "(no mic), so about 1.0 by construction. n/a = the runtime did not report generation time."

    /** How the platform STT turn feeds the clip into the recognizer's pipe (labelled in RTF_DEFINITION). */
    // Real time: fed as fast as read, the on-device recognizer dropped audio on a 19.9 s clip (emulator WER 0.389 vs 0.000).
    val PLATFORM_STT_FEED = org.bindx.runtime.common.audio.PlatformFileSpeechRecognizer.Feed.REAL_TIME

    /** Marks a platform-engine RTF (TTS synth-to-file, STT real-time fed) in cells. */
    const val WALL_CLOCK_MARK = "*"

    val RTF_FAST_COLOR = Color(0xFF00E676)
    val RTF_SLOW_COLOR = Color(0xFFFFA726)
    val RTF_TOO_SLOW_COLOR = Color(0xFFFF5252)
    val RTF_UNKNOWN_COLOR = Color(0xFF9E9E9E)

    /** Green below 1.0 (faster than real time), amber up to 1.5, red above; grey when unknown. */
    fun rtfColor(rtf: Double?): Color = when {
        rtf == null || rtf <= 0.0 -> RTF_UNKNOWN_COLOR
        rtf < 1.0 -> RTF_FAST_COLOR
        rtf <= 1.5 -> RTF_SLOW_COLOR
        else -> RTF_TOO_SLOW_COLOR
    }

    /** "n/a" when the generation time was not reported (never the total time). */
    fun rtfText(rtf: Double?): String =
        if (rtf == null || rtf <= 0.0) "n/a" else String.format(Locale.US, "%.2f", rtf)

    /** Matrix cell: [rtfText], with [WALL_CLOCK_MARK] for a platform-engine RTF (see RTF_DEFINITION). */
    fun rtfCell(rtf: Double?, wallClock: Boolean): String =
        rtfText(rtf) + if (wallClock && rtf != null && rtf > 0.0) WALL_CLOCK_MARK else ""

    /**
     * Results-page line for one speech turn, e.g. "RTF 0.42 = 1.20s generation / 2.86s audio";
     * null when there is no audio length.
     */
    fun turnRtfLine(generationMs: Long, audioMs: Long, wallClock: Boolean = false, stt: Boolean = false): String? {
        if (audioMs <= 0L) return null
        val rtf = realTimeFactor(generationMs, audioMs)
        if (rtf <= 0.0) return "RTF n/a (generation time not reported)"
        val what = when {
            wallClock && stt -> "recognition, clip fed in real time"
            wallClock -> "synth-to-file"
            else -> "generation"
        }
        return String.format(Locale.US, "RTF %.2f = %.2fs %s / %.2fs audio", rtf, generationMs / 1000.0, what, audioMs / 1000.0)
    }

    /** RTF pill label: platform engines say how they were timed. */
    fun rtfLabel(wallClock: Boolean, stt: Boolean): String = when {
        wallClock && stt -> "RTF (real-time fed)"
        wallClock -> "RTF (synth-to-file)"
        else -> "RTF (gen)"
    }

    /** Next voice not yet benchmarked for this model, or null when all are used. */
    fun nextUnusedVoice(options: List<String>, used: Collection<String?>): String? =
        options.firstOrNull { it !in used }

    /**
     * Keeps candidate voices consistent with the task: TTS candidates get a voice (first option when unset);
     * other tasks drop voices and collapse duplicates of the same model.
     */
    fun normalizeVoices(
        selected: List<BenchmarkCandidate>,
        task: BenchmarkTask,
        voicesOf: (BenchmarkCandidate) -> List<String>,
    ): List<BenchmarkCandidate> =
        if (task == BenchmarkTask.TTS) {
            selected.map { c ->
                if (c.voiceId != null || !c.isModelAvailable) c else c.copy(voiceId = voicesOf(c).firstOrNull())
            }.distinctBy { it.uniqueKey }
        } else {
            selected.map { if (it.isModelAvailable && it.voiceId != null) it.copy(voiceId = null) else it }
                .distinctBy { it.uniqueKey }
        }
}
