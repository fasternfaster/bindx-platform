package org.bindx.manager.ui.components.playground

/** Pure state for the Playground Voice Sampler (one model, many voices, same text). */
internal object VoiceSamplerLogic {
    /** Case-insensitive substring match on the voice label; blank query keeps all. */
    fun filter(voices: List<String>, query: String): List<String> {
        val q = query.trim()
        return if (q.isEmpty()) voices else voices.filter { it.contains(q, ignoreCase = true) }
    }

    fun toggle(selected: Set<String>, voice: String): Set<String> = if (voice in selected) selected - voice else selected + voice

    /** "Select all" over the visible (filtered) voices: selects them all, or clears them when all are already selected. */
    fun toggleAll(selected: Set<String>, visible: List<String>): Set<String> =
        if (visible.isNotEmpty() && selected.containsAll(visible)) selected - visible.toSet() else selected + visible

    /** Run order follows the model's voice list, not tap order; voices no longer offered are dropped. */
    fun runOrder(voices: List<String>, selected: Set<String>): List<String> = voices.filter { it in selected }

    /** Run is possible with text, at least one voice, and nothing running. */
    fun canRun(text: String, selected: Collection<String>, running: Boolean): Boolean =
        !running && text.isNotBlank() && selected.isNotEmpty()

    fun failureMessage(e: Throwable): String = e.message?.takeIf { it.isNotBlank() } ?: e::class.java.simpleName
}

/** One voice's row in the sampler. */
internal sealed class VoiceSample {
    abstract val voice: String
    data class Pending(override val voice: String) : VoiceSample()
    data class Running(override val voice: String) : VoiceSample()
    /** [speech] carries the generation-time RTF and the total time (wall clock for Platform TTS). */
    data class Done(override val voice: String, val audioPath: String, val firstAudioMs: Long, val speech: SpeechRtf) : VoiceSample() {
        val rtf: Double? get() = speech.rtf
    }
    data class Failed(override val voice: String, val message: String) : VoiceSample()
    data class Cancelled(override val voice: String) : VoiceSample()
}

internal fun List<VoiceSample>.replace(voice: String, with: VoiceSample): List<VoiceSample> = map { if (it.voice == voice) with else it }

/** After Cancel: anything not finished becomes Cancelled; finished cards stay. */
internal fun List<VoiceSample>.cancelUnfinished(): List<VoiceSample> =
    map { if (it is VoiceSample.Pending || it is VoiceSample.Running) VoiceSample.Cancelled(it.voice) else it }
