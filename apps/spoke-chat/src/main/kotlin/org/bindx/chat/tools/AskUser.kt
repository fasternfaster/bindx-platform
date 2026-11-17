package org.bindx.chat.tools

import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive
import org.json.JSONArray
import org.json.JSONObject

/** What the composer Send button does while Ask the user may be waiting. */
internal sealed class ComposerDuringAsk {
    data class Answer(val text: String) : ComposerDuringAsk()
    data object Ignore : ComposerDuringAsk()
    data object NotAsking : ComposerDuringAsk()
}

/** One question waiting on the card above the composer. */
internal data class AskUserPrompt(
    val question: String,
    val choices: List<String>,
)

internal sealed class AskUserPlan {
    data class Ready(val prompt: AskUserPrompt) : AskUserPlan()
    data class Failed(val run: ToolRun) : AskUserPlan()
}

/**
 * A question and two to five choices. [propose] does not show the card.
 * The chosen label is the tool result. Text sent from the composer is the result
 * when none of the choices fits. The card does not add a second text field.
 * Showing the card ends the assistant turn. Stop cancels the wait.
 * The call stays on the phone.
 */
internal object AskUser {
    const val DECLINED = "The user declined to answer."
    const val NEEDS_ANSWER = "This question needs an answer."

    const val QUESTION_CAP = 240
    const val CHOICE_CAP = 80
    const val MIN_CHOICES = 2
    const val MAX_CHOICES = 5

    /** The composer's text while a question is waiting, or null when it is blank. */
    fun ownAnswer(text: String): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        return trimmed
    }

    /**
     * What Send does while a question card is up.
     * [NotAsking] is a normal chat send. [Ignore] is a blank composer during a question.
     */
    fun composerSend(waiting: Boolean, text: String): ComposerDuringAsk {
        if (!waiting) return ComposerDuringAsk.NotAsking
        val answer = ownAnswer(text) ?: return ComposerDuringAsk.Ignore
        return ComposerDuringAsk.Answer(answer)
    }

    fun propose(arguments: String): AskUserPlan {
        val question = SpokeToolRunner.stringField(arguments, "question")?.trim().orEmpty()
        if (question.isEmpty()) return fail("Say the question.")
        if (question.length > QUESTION_CAP) {
            return fail("The question is longer than $QUESTION_CAP characters.")
        }
        val choices = choicesOf(arguments) ?: return fail("Give two to five choices.")
        if (choices.size !in MIN_CHOICES..MAX_CHOICES) return fail("Give two to five choices.")
        if (choices.any { it.isEmpty() }) return fail("Each choice needs a label.")
        if (choices.any { it.length > CHOICE_CAP }) {
            return fail("A choice is longer than $CHOICE_CAP characters.")
        }
        if (choices.size != choices.toSet().size) return fail("Each choice must be different.")
        return AskUserPlan.Ready(AskUserPrompt(question, choices))
    }

    /**
     * Waits for one label, or null when the user declines.
     * A cancel while waiting, or after a late tap, is Stop and is not a decline.
     */
    suspend fun answer(prompt: AskUserPrompt, ask: suspend (AskUserPrompt) -> String?): ToolRun {
        if (!coroutineContext.isActive) throw CancellationException()
        val chosen = ask(prompt)
        if (!coroutineContext.isActive) throw CancellationException()
        if (chosen == null) return ToolRun(DECLINED, error = true)
        return ToolRun(chosen, error = false)
    }

    private fun choicesOf(arguments: String): List<String>? {
        val trimmed = arguments.trim()
        if (!trimmed.startsWith("{")) return null
        val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
        val raw = when {
            obj.has("choices") && !obj.isNull("choices") -> obj.opt("choices")
            obj.has("options") && !obj.isNull("options") -> obj.opt("options")
            else -> return null
        }
        val array = when (raw) {
            is JSONArray -> raw
            is String -> {
                val text = raw.trim()
                if (!text.startsWith("[")) return null
                runCatching { JSONArray(text) }.getOrNull() ?: return null
            }
            else -> return null
        }
        val labels = ArrayList<String>(array.length())
        for (index in 0 until array.length()) {
            val item = array.opt(index)
            if (item !is String) return null
            labels.add(item.trim())
        }
        return labels
    }

    private fun fail(message: String): AskUserPlan = AskUserPlan.Failed(ToolRun(message, error = true))
}
