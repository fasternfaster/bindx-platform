package org.bindx.manager.ui.components.playground

import androidx.compose.ui.graphics.Color
import org.bindx.core.Acceleration
import org.bindx.manager.ui.model.PlaygroundModel

/**
 * Sprint 25 Task 10: one benchmark entry per (model, acceleration profile).
 * null = the model's Hub setting (no override); AUTO / GPU / NPU / CPU go to the daemon as
 * InferenceRequest.acceleration, which refuses an unsupported profile instead of falling back.
 */
object BenchmarkAcceleration {
    const val KEY_SEP = "|accel="
    const val HUB_LABEL = "Hub"

    /** Picker order; null = Hub setting. */
    val PROFILES: List<String?> = listOf(null) + Acceleration.ALL

    fun label(profile: String?): String = profile ?: HUB_LABEL

    /**
     * Why [profile] cannot be picked for [model] on [task], or null when it can.
     * Only what is knowable here is gated; GGUF GPU depends on the device's OpenCL driver, which the daemon checks.
     */
    fun disabledReason(model: PlaygroundModel, task: BenchmarkTask, profile: String?): String? {
        if (profile == null) return null
        if (task != BenchmarkTask.TEXT) return "Profiles apply to text models only"
        return when (model.format.uppercase()) {
            "LITERT" -> null
            "GGUF" -> if (profile == Acceleration.NPU) "No Hexagon NPU backend in llama.cpp" else null
            else -> "No profiles for ${model.format.ifBlank { "this format" }}"
        }
    }

    /** True when [model] has more than the Hub entry to offer on [task]. */
    fun hasProfiles(model: PlaygroundModel, task: BenchmarkTask): Boolean =
        PROFILES.any { it != null && disabledReason(model, task, it) == null }

    /** Next selectable profile not yet used by [model], or null. */
    fun nextUnused(model: PlaygroundModel, task: BenchmarkTask, used: Collection<String?>): String? =
        PROFILES.firstOrNull { it !in used && disabledReason(model, task, it) == null }

    /** Unsupported profiles revert to Hub; duplicate entries of a model then collapse. Deleted models keep theirs. */
    fun normalize(selected: List<BenchmarkCandidate>, task: BenchmarkTask): List<BenchmarkCandidate> =
        selected.map { c ->
            if (c.isModelAvailable && disabledReason(c.model, task, c.acceleration) != null) c.copy(acceleration = null) else c
        }.distinctBy { it.uniqueKey }

    /** "model::voice|accel=GPU" -> ("model::voice", "GPU"). */
    fun splitKey(key: String): Pair<String, String?> {
        val at = key.indexOf(KEY_SEP)
        return if (at < 0) key to null else key.substring(0, at) to key.substring(at + KEY_SEP.length).ifBlank { null }
    }

    /** GPU / NPU / CPU for a backend label such as "Qualcomm Adreno GPU (OpenCL)", or "" when unknown. */
    fun tierOf(backend: String): String {
        val b = backend.uppercase()
        return when {
            b.contains("NPU") -> Acceleration.NPU
            b.contains("GPU") -> Acceleration.GPU
            b.startsWith("CPU") -> Acceleration.CPU
            else -> ""
        }
    }

    /** Matrix cell: "GPU → GPU" (requested → actual), or just the request before any turn reports a backend. */
    fun cellText(r: BenchmarkCandidateResult): String {
        val actual = actualTier(r)
        return if (actual.isEmpty()) label(r.candidate.acceleration) else "${label(r.candidate.acceleration)} \u2192 $actual"
    }

    fun actualTier(r: BenchmarkCandidateResult): String =
        r.turns.map { tierOf(it.backend) }.filter { it.isNotEmpty() }.distinct().joinToString("/")

    /** True when an explicit GPU / NPU / CPU request ran elsewhere (the daemon should have refused it). */
    fun isMismatch(r: BenchmarkCandidateResult): Boolean {
        val req = r.candidate.acceleration?.takeIf { it != Acceleration.AUTO } ?: return false
        val actual = actualTier(r)
        return actual.isNotEmpty() && actual != req
    }

    val NPU_COLOR = Color(0xFFB388FF)
    val GPU_COLOR = Color(0xFF00E5FF)
    val CPU_COLOR = Color(0xFFB0BEC5)
    val MISMATCH_COLOR = Color(0xFFFF5252)

    fun cellColor(r: BenchmarkCandidateResult): Color = when {
        isMismatch(r) -> MISMATCH_COLOR
        actualTier(r) == Acceleration.NPU -> NPU_COLOR
        actualTier(r) == Acceleration.CPU -> CPU_COLOR
        else -> GPU_COLOR
    }
}
