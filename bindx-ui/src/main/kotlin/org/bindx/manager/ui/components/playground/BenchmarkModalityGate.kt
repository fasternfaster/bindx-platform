package org.bindx.manager.ui.components.playground

import org.bindx.runtime.common.ui.ModalityFilter

/** What a benchmark run asks of every candidate model. */
enum class BenchmarkTask(val label: String) {
    TEXT("Text"),
    TTS("TTS"),
    STT("STT"),
    IMAGE("Image"),
    ;

    companion object {
        fun fromName(name: String?): BenchmarkTask = entries.firstOrNull { it.name == name } ?: TEXT
    }
}

/** One modality a candidate must have: satisfied by any tag in [anyOf]. */
data class ModalityRequirement(val label: String, val anyOf: Set<String>)

/**
 * Sprint 25 Task 8: models that lack a required modality cannot be selected (disabled with a reason),
 * and already-selected ones are unselected when the requirements change. Nothing fails at run time.
 */
object BenchmarkModalityGate {
    val TEXT_GENERATION = ModalityRequirement("text generation", setOf("TEXT_LLM", "VISION", "VIDEO"))
    val VISION_INPUT = ModalityRequirement("vision input", setOf("VISION"))
    val VIDEO_INPUT = ModalityRequirement("video input", setOf("VIDEO"))
    val SPEECH_OUTPUT = ModalityRequirement("speech output (TTS)", setOf("TTS"))
    val SPEECH_INPUT = ModalityRequirement("speech input (STT)", setOf("STT"))
    val IMAGE_OUTPUT = ModalityRequirement("image generation", setOf("TEXT_TO_IMAGE", "IMAGE_GENERATION", "IMAGE"))

    fun requirements(task: BenchmarkTask, imageCount: Int, hasVideo: Boolean = false): List<ModalityRequirement> = when (task) {
        BenchmarkTask.TEXT -> buildList {
            add(TEXT_GENERATION)
            if (imageCount > 0) add(VISION_INPUT)
            if (hasVideo) add(VIDEO_INPUT)
        }
        BenchmarkTask.TTS -> listOf(SPEECH_OUTPUT)
        BenchmarkTask.STT -> listOf(SPEECH_INPUT)
        BenchmarkTask.IMAGE -> listOf(IMAGE_OUTPUT)
    }

    /** Filter chips locked on in the candidate picker for [task]. Text adds Vision or Video when that input is set. */
    fun requiredFilters(task: BenchmarkTask, imageCount: Int, hasVideo: Boolean = false): Set<ModalityFilter> = when (task) {
        BenchmarkTask.TEXT -> buildSet {
            add(ModalityFilter.TEXT)
            if (imageCount > 0) add(ModalityFilter.VISION)
            if (hasVideo) add(ModalityFilter.VIDEO)
        }
        BenchmarkTask.TTS -> setOf(ModalityFilter.TTS)
        BenchmarkTask.STT -> setOf(ModalityFilter.STT)
        BenchmarkTask.IMAGE -> setOf(ModalityFilter.IMAGE_GEN)
    }

    /** Models that meet every requirement; the picker lists only these. */
    fun <T> capable(models: List<T>, tagsOf: (T) -> List<String>, required: List<ModalityRequirement>): List<T> =
        models.filter { missing(tagsOf(it), required).isEmpty() }

    fun missing(tags: List<String>, required: List<ModalityRequirement>): List<ModalityRequirement> =
        required.filter { req -> tags.none { it in req.anyOf } }

    /** Short picker reason ("No vision input"), or null when the model qualifies. */
    fun disabledReason(tags: List<String>, required: List<ModalityRequirement>): String? =
        missing(tags, required).takeIf { it.isNotEmpty() }?.let { m -> "No " + m.joinToString(" / ") { it.label } }

    /** Splits [selected] into (kept, removed) against [required]. */
    fun <T> prune(selected: Collection<T>, tagsOf: (T) -> List<String>, required: List<ModalityRequirement>): Pair<List<T>, List<T>> =
        selected.partition { missing(tagsOf(it), required).isEmpty() }

    fun pruneNotice(removedNames: List<String>, missingLabels: List<String>): String =
        "Unselected ${removedNames.size} model(s) without ${missingLabels.distinct().joinToString(" / ")}: ${removedNames.joinToString(", ")}"
}
