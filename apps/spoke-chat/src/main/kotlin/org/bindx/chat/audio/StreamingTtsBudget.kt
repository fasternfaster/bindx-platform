package org.bindx.chat.audio

/**
 * Memory-budget gate for mid-generation TTS.
 *
 * Conservative default is SERIAL (post-complete sentence TTS). OVERLAP is only
 * chosen when availMem and loaded LLM size both look safe, or when an explicit
 * override forces it for device experiments.
 *
 * Thresholds are documented in docs/STREAMING_TTS.md — tune here.
 */
enum class StreamingTtsMode {
    /** Synth completed sentences while TEXT_LLM is still generating. */
    OVERLAP,

    /** Wait for the full reply, then sentence-sequential TTS (safe default). */
    SERIAL,

    /** Same timing as SERIAL; skip any attempt to coexist with a live LLM. */
    DEGRADED,
}

data class StreamingTtsSnapshot(
    val availMemBytes: Long,
    val totalMemBytes: Long = 0L,
    val lowMemory: Boolean = false,
    val loadedLlmSizeBytes: Long = 0L,
    /** "auto" | "overlap" | "serial" | "degraded" | null */
    val override: String? = null,
)

data class StreamingTtsDecision(
    val mode: StreamingTtsMode,
    val reason: String,
)

object StreamingTtsBudget {
    const val TAG = "StreamingTtsBudget"

    /** availMem must be above this AND LLM ≤ max to auto-overlap. */
    const val OVERLAP_MIN_AVAIL_BYTES: Long = 1200L * 1024 * 1024

    /** Gemma-class ~3 GB GGUFs always miss this → SERIAL. */
    const val OVERLAP_MAX_LLM_BYTES: Long = 800L * 1024 * 1024

    /** Below this, DEGRADED (no overlap attempt). */
    const val SERIAL_MIN_AVAIL_BYTES: Long = 400L * 1024 * 1024

    /** Piper ONNX + ORT workspace heuristic. */
    const val PIPER_FOOTPRINT_BYTES: Long = 80L * 1024 * 1024

    fun decide(snap: StreamingTtsSnapshot): StreamingTtsDecision {
        when (snap.override?.trim()?.lowercase()) {
            "overlap" -> return StreamingTtsDecision(
                StreamingTtsMode.OVERLAP,
                "override=overlap",
            )

            "serial" -> return StreamingTtsDecision(
                StreamingTtsMode.SERIAL,
                "override=serial",
            )

            "degraded" -> return StreamingTtsDecision(
                StreamingTtsMode.DEGRADED,
                "override=degraded",
            )
        }
        if (snap.lowMemory) {
            return StreamingTtsDecision(StreamingTtsMode.SERIAL, "lowMemory=true")
        }
        if (snap.availMemBytes in 1 until SERIAL_MIN_AVAIL_BYTES) {
            return StreamingTtsDecision(
                StreamingTtsMode.DEGRADED,
                "availMem ${snap.availMemBytes} below serial floor $SERIAL_MIN_AVAIL_BYTES",
            )
        }
        val llmOk = snap.loadedLlmSizeBytes in 1..OVERLAP_MAX_LLM_BYTES
        val memOk = snap.availMemBytes >= OVERLAP_MIN_AVAIL_BYTES
        if (llmOk && memOk) {
            return StreamingTtsDecision(
                StreamingTtsMode.OVERLAP,
                "availMem=${snap.availMemBytes} llm=${snap.loadedLlmSizeBytes} under overlap thresholds",
            )
        }
        return StreamingTtsDecision(
            StreamingTtsMode.SERIAL,
            "conservative default (avail=${snap.availMemBytes} llm=${snap.loadedLlmSizeBytes} " +
                "need avail>=$OVERLAP_MIN_AVAIL_BYTES and 0<llm<=$OVERLAP_MAX_LLM_BYTES)",
        )
    }
}
