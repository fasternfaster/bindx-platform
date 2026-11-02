package org.bindx.manager.ui.components.playground

import androidx.compose.ui.graphics.Color
import org.bindx.core.Acceleration
import org.bindx.manager.ui.model.PlaygroundModel

/**
 * Sprint 25 Task 10: one benchmark entry per (model, acceleration profile).
 * A text entry starts on the model's saved setting resolved to a concrete profile (PlaygroundModel.acceleration);
 * AUTO / GPU / NPU / CPU go to the daemon as InferenceRequest.acceleration, which refuses an unsupported
 * profile instead of falling back. Speech entries carry no profile (null).
 */
object BenchmarkAcceleration {
    const val KEY_SEP = "|accel="

    /** Shown when an entry has no profile and has not run yet (speech, or a model whose setting is unknown). */
    const val UNKNOWN_LABEL = "\u2014"

    /** Picker order. */
    val PROFILES: List<String> = Acceleration.ALL

    fun label(profile: String?): String = profile ?: UNKNOWN_LABEL

    /** Profile a new [model] entry starts on for [task]: the Hub's concrete backend when selectable, else null (never AUTO). */
    fun defaultFor(model: PlaygroundModel, task: BenchmarkTask): String? =
        model.acceleration.trim().uppercase()
            .takeIf { task == BenchmarkTask.TEXT && it != Acceleration.AUTO && it in Acceleration.ALL && disabledReason(model, task, it) == null }

    /** New entry for [model] on [task], starting on [defaultFor]. */
    fun newCandidate(model: PlaygroundModel, task: BenchmarkTask, voiceId: String? = null): BenchmarkCandidate =
        BenchmarkCandidate(model, voiceId, acceleration = defaultFor(model, task))

    /**
     * Saved text entries without a profile (the old "Hub" entry) or on AUTO become the backend they ran on when it was
     * one tier, else the model's saved concrete setting. AUTO stays when neither is known, or when the new key is
     * [taken] by another saved entry. Other tasks and entries on GPU / NPU / CPU are unchanged.
     */
    fun migrate(
        c: BenchmarkCandidate,
        task: BenchmarkTask,
        savedBackends: List<String> = emptyList(),
        taken: Set<String> = emptySet(),
    ): BenchmarkCandidate {
        if (task != BenchmarkTask.TEXT || (c.acceleration != null && c.acceleration != Acceleration.AUTO)) return c
        val ran = savedBackends.map(::tierOf).filter { it in Acceleration.ALL }.distinct().singleOrNull()
        val target = ran ?: defaultFor(c.model, task) ?: return c
        val migrated = c.copy(acceleration = target)
        return if (c.acceleration == Acceleration.AUTO && migrated.uniqueKey in taken) c else migrated
    }

    /**
     * Why [profile] cannot be picked for [model] on [task], or null when it can.
     * Only what is knowable here is gated; GGUF GPU depends on the device's OpenCL driver, which the daemon checks.
     */
    fun disabledReason(model: PlaygroundModel, task: BenchmarkTask, profile: String?): String? {
        if (profile == null) return null
        if (task != BenchmarkTask.TEXT) return "Profiles apply to text models only"
        return when (model.format.uppercase()) {
            "LITERT" -> null
            "GGUF" -> if (profile == Acceleration.NPU) "No NPU backend for GGUF" else null
            else -> "No profiles for ${model.format.ifBlank { "this format" }}"
        }
    }

    /** True when [model] has a selectable profile on [task] (text models only). */
    fun hasProfiles(model: PlaygroundModel, task: BenchmarkTask): Boolean =
        PROFILES.any { disabledReason(model, task, it) == null }

    /** Next selectable profile not yet used by [model], or null. */
    fun nextUnused(model: PlaygroundModel, task: BenchmarkTask, used: Collection<String?>): String? =
        PROFILES.firstOrNull { it !in used && disabledReason(model, task, it) == null }

    /**
     * Unsupported profiles (and every profile off the text task) revert to [defaultFor]; text entries without one get
     * it; duplicate entries of a model then collapse. Deleted models keep theirs.
     */
    fun normalize(selected: List<BenchmarkCandidate>, task: BenchmarkTask): List<BenchmarkCandidate> =
        selected.map { c ->
            when {
                !c.isModelAvailable -> c
                c.acceleration == null || disabledReason(c.model, task, c.acceleration) != null ->
                    c.copy(acceleration = defaultFor(c.model, task))
                else -> c
            }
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
            b == PlatformTts.BACKEND.uppercase() -> PlatformTts.BACKEND
            b.contains("NPU") -> Acceleration.NPU
            b.contains("GPU") -> Acceleration.GPU
            b.startsWith("CPU") -> Acceleration.CPU
            else -> ""
        }
    }

    /**
     * Matrix cell / results page: the backend the turns ran on ("GPU"), "requested → actual" only on a mismatch,
     * or the requested profile before any turn reports a backend.
     */
    fun cellText(r: BenchmarkCandidateResult): String {
        val actual = actualTier(r)
        return when {
            actual.isEmpty() -> label(r.candidate.acceleration)
            isMismatch(r) -> "${r.candidate.acceleration} \u2192 $actual"
            else -> actual
        }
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
        actualTier(r) == PlatformTts.BACKEND -> CPU_COLOR
        actualTier(r) == Acceleration.NPU -> NPU_COLOR
        actualTier(r) == Acceleration.CPU -> CPU_COLOR
        else -> GPU_COLOR
    }
}
