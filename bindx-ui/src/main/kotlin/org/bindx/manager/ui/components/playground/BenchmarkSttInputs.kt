package org.bindx.manager.ui.components.playground

import android.content.Context
import android.net.Uri
import java.io.File
import java.util.Locale
import java.util.UUID
import org.bindx.runtime.common.audio.AudioDecoder
import org.json.JSONArray
import org.json.JSONObject

/** One shared STT test clip (decoded 16-bit WAV kept in app files) and its optional expected transcript. */
data class BenchmarkClip(
    val name: String,
    val path: String,
    val durationMs: Long,
    val expectedTranscript: String = "",
) {
    val label: String get() = String.format(Locale.US, "%s (%.1fs)", name, durationMs / 1000.0)
}

/** STT benchmark inputs (Task 8): clip import, persistence and word error rate. */
object BenchmarkSttInputs {
    /** (i) text for the clips card: no model or vendor names (the app ships with no models). */
    val CLIPS_INFO: String
        get() = "\u2022 Each clip is one turn, up to ${MAX_CLIP_MS / 1000} s.\n" +
            "\u2022 Speech-in LLMs take up to ${org.bindx.core.AudioMemoryHelper.MAX_CLIP_SECONDS} s per chunk; longer clips are cut near silence and the transcripts joined.\n" +
            "\u2022 WER is scored against each clip's expected transcript."

    /**
     * Longest clip a benchmark turn takes: one speech-in request's budget ([SpeechInTranscription.MAX_REQUEST_SECONDS],
     * 10 chunks of 30 s for an LLM). A longer file is refused, never cut short.
     */
    const val MAX_CLIP_MS = org.bindx.core.SpeechInTranscription.MAX_REQUEST_SECONDS * 1000L
    const val SAMPLE_ASSET = "sample_speech.wav"

    /**
     * What the bundled clip says: a real human recording (LibriSpeech test-clean 1089-134686-0001, 16 kHz mono, 6.6 s).
     * Verified with Whisper small.en and base.en, which both return exactly these words.
     */
    const val SAMPLE_TRANSCRIPT =
        "After early nightfall the yellow lamps would light up here and there the squalid quarter of the brothels."

    /**
     * Decodes a picked audio file into a stored WAV clip. Throws when it cannot be decoded or runs past
     * [MAX_CLIP_MS] (never truncated).
     */
    fun importClip(context: Context, uri: Uri): BenchmarkClip {
        val decoded = AudioDecoder.decodeAudioUri(context, uri, maxDurationMs = MAX_CLIP_MS + 1_000L)
        require(decoded != null && decoded.wavBytes.isNotEmpty()) { "Could not decode audio ${uri.lastPathSegment}" }
        require(decoded.durationMs <= MAX_CLIP_MS) { tooLong(uri.lastPathSegment ?: "clip") }
        val file = store(context, decoded.wavBytes)
        return BenchmarkClip(uri.lastPathSegment?.substringAfterLast('/') ?: "clip", file.absolutePath, decoded.durationMs)
    }

    /** Why a picked file is refused for running past [MAX_CLIP_MS]. */
    fun tooLong(name: String): String = "$name is longer than ${MAX_CLIP_MS / 1000} s, the most one STT benchmark turn takes " +
        "(speech-in LLMs: ${org.bindx.core.AudioMemoryHelper.MAX_CLIPS} chunks of ${org.bindx.core.AudioMemoryHelper.MAX_CLIP_SECONDS} s). " +
        "Trim it first; clips are never cut short."

    /** The bundled STT Playground sample. */
    fun importSample(context: Context): BenchmarkClip {
        val bytes = context.assets.open(SAMPLE_ASSET).use { it.readBytes() }
        val decoded = requireNotNull(AudioDecoder.decodeWav(bytes)) { "Bundled $SAMPLE_ASSET is not a readable WAV" }
        return sampleClip(store(context, bytes).absolutePath, decoded.durationMs)
    }

    const val PLATFORM_STT_ID = "platform-speech-recognizer"

    /** The bundled sample always carries its ground-truth transcript, so WER works out of the box. */
    fun sampleClip(path: String, durationMs: Long) = BenchmarkClip(SAMPLE_ASSET, path, durationMs, expectedTranscript = SAMPLE_TRANSCRIPT)

    private fun store(context: Context, wav: ByteArray): File {
        val dir = File(context.filesDir, "benchmark_audio").apply { mkdirs() }
        return File(dir, "clip_${UUID.randomUUID()}.wav").apply { writeBytes(wav) }
    }

    fun toJson(clips: List<BenchmarkClip>): JSONArray = JSONArray().apply {
        clips.forEach { c ->
            put(
                JSONObject()
                    .put("name", c.name)
                    .put("path", c.path)
                    .put("durationMs", c.durationMs)
                    .put("expectedTranscript", c.expectedTranscript),
            )
        }
    }

    fun fromJson(arr: JSONArray?): List<BenchmarkClip> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            BenchmarkClip(
                name = o.optString("name"),
                path = o.optString("path"),
                durationMs = o.optLong("durationMs", 0L),
                expectedTranscript = o.optString("expectedTranscript", ""),
            )
        }
    }

    /** Words compared case-insensitively, ignoring punctuation. */
    fun normalizeWords(text: String): List<String> = text.lowercase(Locale.ROOT)
        .replace(Regex("[^\\p{L}\\p{N}' ]+"), " ")
        .split(Regex("\\s+"))
        .filter { it.isNotBlank() }

    /** Word error rate = word edit distance / expected word count; null when no expected transcript. */
    fun wordErrorRate(expected: String, actual: String): Double? {
        val ref = normalizeWords(expected)
        if (ref.isEmpty()) return null
        return alignWords(expected, actual).count { it.op != WordOp.MATCH }.toDouble() / ref.size
    }

    /**
     * Word-level alignment behind [wordErrorRate] (same normalisation, same edit-distance DP, traced back),
     * so the diff view shows exactly the errors the WER counts.
     */
    fun alignWords(expected: String, actual: String): List<WordEdit> {
        val ref = normalizeWords(expected)
        val hyp = normalizeWords(actual)
        val d = Array(ref.size + 1) { i ->
            IntArray(hyp.size + 1) { j ->
                if (i == 0) {
                    j
                } else if (j == 0) {
                    i
                } else {
                    0
                }
            }
        }
        for (i in 1..ref.size) {
            for (j in 1..hyp.size) {
                val cost = if (ref[i - 1] == hyp[j - 1]) 0 else 1
                d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + cost)
            }
        }
        val out = ArrayList<WordEdit>(maxOf(ref.size, hyp.size))
        var i = ref.size
        var j = hyp.size
        // Among equally short paths prefer match, then missing/extra, then wrong word ("over over the dog" reads
        // as +over / -lazy, not two substitutions); the error count is the same either way.
        while (i > 0 || j > 0) {
            if (i > 0 && j > 0 && ref[i - 1] == hyp[j - 1] && d[i][j] == d[i - 1][j - 1]) {
                out += WordEdit(WordOp.MATCH, ref[i - 1], hyp[j - 1])
                i--
                j--
            } else if (i > 0 && d[i][j] == d[i - 1][j] + 1) {
                out += WordEdit(WordOp.DELETION, ref[i - 1], null)
                i--
            } else if (j > 0 && d[i][j] == d[i][j - 1] + 1) {
                out += WordEdit(WordOp.INSERTION, null, hyp[j - 1])
                j--
            } else {
                out += WordEdit(WordOp.SUBSTITUTION, ref[i - 1], hyp[j - 1])
                i--
                j--
            }
        }
        return out.asReversed()
    }
}

/** MATCH; SUBSTITUTION = wrong word; DELETION = expected word missing; INSERTION = extra word. */
enum class WordOp { MATCH, SUBSTITUTION, DELETION, INSERTION }

/** One aligned position: [expected] is null for an insertion, [actual] null for a deletion. */
data class WordEdit(val op: WordOp, val expected: String?, val actual: String?)
