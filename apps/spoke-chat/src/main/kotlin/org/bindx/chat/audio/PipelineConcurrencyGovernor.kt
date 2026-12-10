package org.bindx.chat.audio

import org.bindx.chat.ui.components.ModelOption
import org.bindx.chat.ui.statuschrome.ParkingModality
import org.bindx.core.Modality

enum class PipelineExecutionMode {
    PARALLEL,
    SERIAL,
    INTEGRATED,
    NONE,
}

data class PipelineConcurrencyDecision(
    val mode: PipelineExecutionMode,
    val reasonTitle: String,
    val reasonDetail: String,
    val firstModality: ParkingModality = ParkingModality.TEXT,
    val secondModality: ParkingModality = ParkingModality.TTS,
)

object PipelineConcurrencyGovernor {
    private val HEAVY_LLM_FORMATS = setOf("GGUF", "LITERT_BUNDLE", "QNN_SERIALIZED_BIN")

    fun isHeavyLlm(format: String, modality: String, modalitiesCsv: String): Boolean {
        val fmt = format.trim().uppercase()
        if (fmt in HEAVY_LLM_FORMATS) return true
        if (modality.trim().equals(Modality.TEXT_LLM, ignoreCase = true)) return true
        val tags = modalitiesCsv.split(',', ';', '|').map { it.trim().uppercase() }
        return tags.contains(Modality.TEXT_LLM) || tags.contains("MULTIMODAL")
    }

    fun isHeavyLlm(model: ModelOption): Boolean {
        if (model.isCloud) return false
        return isHeavyLlm(model.format, model.modality, model.modalitiesCsv)
    }

    fun evaluate(
        textModel: ModelOption?,
        ttsModel: ModelOption?,
        availMemBytes: Long,
        totalMemBytes: Long,
        lowMemory: Boolean = false,
    ): PipelineConcurrencyDecision {
        if (textModel == null || ttsModel == null) {
            return PipelineConcurrencyDecision(
                PipelineExecutionMode.NONE,
                "",
                "",
            )
        }

        // Integrated / same model: do not force serial rule (honoring potential mixed generation mode)
        if (textModel.id.equals(ttsModel.id, ignoreCase = true)) {
            return PipelineConcurrencyDecision(
                PipelineExecutionMode.INTEGRATED,
                "Integrated Multimodal Voice",
                "Speech-out is integrated with ${textModel.name}.",
            )
        }

        // Cloud / API models run remotely and never compete for the local LLM engine or device RAM headroom.
        if (textModel.isCloud || ttsModel.isCloud) {
            return PipelineConcurrencyDecision(
                PipelineExecutionMode.PARALLEL,
                "Parallel Execution",
                "Speech-out runs concurrently with text generation: completed sentences synthesize while following tokens stream.",
                firstModality = ParkingModality.TEXT,
                secondModality = ParkingModality.TTS,
            )
        }

        // Rule 1: Engine Exclusivity (two distinct heavy LLMs)
        val textIsHeavy = isHeavyLlm(textModel)
        val ttsIsHeavy = isHeavyLlm(ttsModel)
        if (textIsHeavy && ttsIsHeavy) {
            return PipelineConcurrencyDecision(
                PipelineExecutionMode.SERIAL,
                "Shared Engine Exclusivity",
                "Both '${textModel.name}' and '${ttsModel.name}' require the primary LLM engine. They execute serially: text generation completes before speech-out begins.",
            )
        }

        // Rule 2: Memory Headroom
        if (lowMemory) {
            return PipelineConcurrencyDecision(
                PipelineExecutionMode.SERIAL,
                "Low System Memory",
                "System memory is constrained. Speech-out executes serially after text completion to prevent out-of-memory termination.",
            )
        }

        val targetHeadroom = StreamingTtsBudget.targetHeadroom(totalMemBytes)
        val permissible = availMemBytes - targetHeadroom
        val ttsFootprint = if (ttsModel.sizeBytes > 0) ttsModel.sizeBytes else StreamingTtsBudget.PIPER_FOOTPRINT_BYTES

        if (permissible < ttsFootprint) {
            return PipelineConcurrencyDecision(
                PipelineExecutionMode.SERIAL,
                "Memory Headroom Constrained",
                "Available memory headroom is insufficient to host both models concurrently. Speech-out executes serially after text completion.",
            )
        }

        // Rule 3: Parallel execution allowed
        return PipelineConcurrencyDecision(
            PipelineExecutionMode.PARALLEL,
            "Parallel Execution",
            "Speech-out runs concurrently with text generation: completed sentences synthesize while following tokens stream.",
            firstModality = ParkingModality.TEXT,
            secondModality = ParkingModality.TTS,
        )
    }

    fun evaluateStt(
        textModel: ModelOption?,
        sttModel: ModelOption?,
    ): PipelineConcurrencyDecision {
        if (textModel == null || sttModel == null) {
            return PipelineConcurrencyDecision(
                PipelineExecutionMode.NONE,
                "",
                "",
                firstModality = ParkingModality.STT,
                secondModality = ParkingModality.TEXT,
            )
        }

        if (textModel.id.equals(sttModel.id, ignoreCase = true) || textModel.name.equals(sttModel.name, ignoreCase = true)) {
            return PipelineConcurrencyDecision(
                PipelineExecutionMode.INTEGRATED,
                "Integrated Speech-In",
                "Speech-in is integrated with ${textModel.name}.",
                firstModality = ParkingModality.STT,
                secondModality = ParkingModality.TEXT,
            )
        }

        val textIsHeavy = isHeavyLlm(textModel)
        val sttIsHeavy = isHeavyLlm(sttModel)
        if (textIsHeavy && sttIsHeavy) {
            return PipelineConcurrencyDecision(
                PipelineExecutionMode.SERIAL,
                "Shared Engine Exclusivity",
                "Both '${sttModel.name}' (speech-in) and '${textModel.name}' (text engine) require the primary LLM engine. Speech-in will cause '${textModel.name}' to be unloaded and reloaded for each turn, causing a slowdown.",
                firstModality = ParkingModality.STT,
                secondModality = ParkingModality.TEXT,
            )
        }

        return PipelineConcurrencyDecision(
            PipelineExecutionMode.NONE,
            "",
            "",
            firstModality = ParkingModality.STT,
            secondModality = ParkingModality.TEXT,
        )
    }

    fun evaluateVision(
        textModel: ModelOption?,
        visionModel: ModelOption?,
    ): PipelineConcurrencyDecision {
        if (textModel == null || visionModel == null) {
            return PipelineConcurrencyDecision(
                PipelineExecutionMode.NONE,
                "",
                "",
                firstModality = ParkingModality.VISION,
                secondModality = ParkingModality.TEXT,
            )
        }

        if (textModel.id.equals(visionModel.id, ignoreCase = true) || textModel.name.equals(visionModel.name, ignoreCase = true)) {
            return PipelineConcurrencyDecision(
                PipelineExecutionMode.INTEGRATED,
                "Integrated Vision",
                "Vision is integrated with ${textModel.name}.",
                firstModality = ParkingModality.VISION,
                secondModality = ParkingModality.TEXT,
            )
        }

        val textIsHeavy = isHeavyLlm(textModel)
        val visionIsHeavy = isHeavyLlm(visionModel)
        if (textIsHeavy && visionIsHeavy) {
            return PipelineConcurrencyDecision(
                PipelineExecutionMode.SERIAL,
                "Shared Engine Exclusivity",
                "Both '${visionModel.name}' (vision) and '${textModel.name}' (text engine) require the primary LLM engine. Processing images will cause '${visionModel.name}' to describe the photo, then unload so '${textModel.name}' can reload to answer, causing a slowdown.",
                firstModality = ParkingModality.VISION,
                secondModality = ParkingModality.TEXT,
            )
        }

        return PipelineConcurrencyDecision(
            PipelineExecutionMode.NONE,
            "",
            "",
            firstModality = ParkingModality.VISION,
            secondModality = ParkingModality.TEXT,
        )
    }
}
