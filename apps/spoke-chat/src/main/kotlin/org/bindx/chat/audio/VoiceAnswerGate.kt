package org.bindx.chat.audio

/**
 * Filters streaming sentences for voice TTS.
 *
 * Prefer explicit `<think>` markers (handled upstream in [org.bindx.chat.viewmodel.InferenceCoordinator]).
 * When a model dumps unmarked preamble, optionally skip clearly "thinking-like" leading
 * sentences until the first clear answer sentence — conservative; when unsure, speak.
 */
class VoiceAnswerGate {
    /** True after we have accepted at least one answer sentence for TTS. */
    var answerStarted: Boolean = false
        private set

    /**
     * When true, upstream already stripped CoT via markers — pass sentences through.
     * Set from [onThinkingActiveChanged] / after `</think>`.
     */
    var markersHandledThinking: Boolean = false

    fun reset() {
        answerStarted = false
        markersHandledThinking = false
    }

    /**
     * @return sentences that should be spoken now (may be empty while still in preamble).
     */
    fun accept(sentence: String): List<String> {
        val s = sentence.trim()
        if (s.isEmpty()) return emptyList()
        if (markersHandledThinking || answerStarted) {
            answerStarted = true
            return listOf(s)
        }
        return if (looksLikeThinkingPreamble(s)) {
            emptyList()
        } else {
            answerStarted = true
            listOf(s)
        }
    }

    companion object {
        private val thinkingLead =
            Regex(
                """^(?i)(""" +
                    """let me think|let's think|i('m| am) thinking|okay[,.]?\s*so|hmm+|huh+|wait[,.]|""" +
                    """actually[,.]|first[,.]?\s*i|the user (asked|wants|said)|looking at (this|the)|""" +
                    """i need to (figure|consider|analyze|reason)|step[- ]by[- ]step|reasoning:|""" +
                    """my thoughts:|internal (monologue|reasoning)|chain of thought""" +
                    """)\b.*""",
            )

        /** Conservative: only skip when the whole sentence is short meta-commentary. */
        fun looksLikeThinkingPreamble(sentence: String): Boolean {
            val s = sentence.trim()
            if (s.length > 180) return false // long prose is likely the answer
            if (thinkingLead.containsMatchIn(s)) return true
            // Bare filler without substance
            if (s.matches(Regex("""(?i)^(okay|ok|hmm+|uh+|um+|well)[.!?]*$"""))) return true
            return false
        }
    }
}
