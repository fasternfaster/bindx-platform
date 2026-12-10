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
    val ttsFootprintBytes: Long = 80L * 1024 * 1024,
    val ttsIsHeavyLlm: Boolean = false,
    val textIsCloud: Boolean = false,
    /** "auto" | "overlap" | "serial" | "degraded" | null */
    val override: String? = null,
)

data class StreamingTtsDecision(
    val mode: StreamingTtsMode,
    val reason: String,
)

object StreamingTtsBudget {
    const val TAG = "StreamingTtsBudget"

    const val TARGET_HEADROOM_RATIO: Double = 0.20
    const val MIN_TARGET_HEADROOM_BYTES: Long = 600L * 1024 * 1024

    /** Piper ONNX + ORT workspace heuristic. */
    const val PIPER_FOOTPRINT_BYTES: Long = 80L * 1024 * 1024

    fun targetHeadroom(totalMemBytes: Long): Long = maxOf((totalMemBytes * TARGET_HEADROOM_RATIO).toLong(), MIN_TARGET_HEADROOM_BYTES)

    fun permissibleFootprint(availMemBytes: Long, totalMemBytes: Long): Long = availMemBytes - targetHeadroom(totalMemBytes)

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
        if (snap.textIsCloud) {
            return StreamingTtsDecision(
                StreamingTtsMode.OVERLAP,
                "textIsCloud=true: remote text model has no local LLM engine or RAM contention",
            )
        }
        if (snap.ttsIsHeavyLlm) {
            return StreamingTtsDecision(
                StreamingTtsMode.SERIAL,
                "ttsIsHeavyLlm=true: primary LLM engine is mutually exclusive with active text generation",
            )
        }
        if (snap.lowMemory) {
            return StreamingTtsDecision(StreamingTtsMode.SERIAL, "lowMemory=true")
        }
        val targetHeadroom = targetHeadroom(snap.totalMemBytes)
        val permissibleFootprint = snap.availMemBytes - targetHeadroom
        if (snap.availMemBytes < targetHeadroom) {
            return StreamingTtsDecision(
                StreamingTtsMode.DEGRADED,
                "availMem ${snap.availMemBytes} below target headroom $targetHeadroom",
            )
        }
        val requiredFootprint = if (snap.ttsFootprintBytes > 0) snap.ttsFootprintBytes else PIPER_FOOTPRINT_BYTES
        if (permissibleFootprint >= requiredFootprint) {
            return StreamingTtsDecision(
                StreamingTtsMode.OVERLAP,
                "permissibleFootprint=$permissibleFootprint >= tts footprint $requiredFootprint (targetHeadroom=$targetHeadroom)",
            )
        }
        return StreamingTtsDecision(
            StreamingTtsMode.SERIAL,
            "conservative default: permissibleFootprint=$permissibleFootprint < tts footprint $requiredFootprint (avail=${snap.availMemBytes} targetHeadroom=$targetHeadroom)",
        )
    }
}
