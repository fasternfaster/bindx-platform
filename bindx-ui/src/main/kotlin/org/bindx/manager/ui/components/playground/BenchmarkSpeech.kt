package org.bindx.manager.ui.components.playground

import org.bindx.runtime.common.ui.VoiceNames

/** TTS/STT benchmark helpers (Task 8): voices, WAV payloads and speed ratios. */
object BenchmarkSpeech {
    private val LFM3_LOCALES = listOf(
        "US", "UK", "AR", "DA", "DE", "EL", "ES", "FI", "FR", "HE",
        "IT", "JA", "KO", "NL", "PL", "PT", "SV", "TR", "ZH",
    )

    /** Same voice list the TTS Playground offers for a model. */
    fun voiceOptions(modelId: String, declaredVoices: List<String>): List<String> {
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
