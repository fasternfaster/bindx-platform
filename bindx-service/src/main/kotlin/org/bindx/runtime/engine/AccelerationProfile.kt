package org.bindx.runtime.engine

import org.bindx.core.Acceleration
import org.bindx.runtime.ui.models.allowedAccelerationPreferences
import org.bindx.runtime.ui.models.unavailableAccelerationReason

/**
 * Per-request acceleration profile ([org.bindx.core.InferenceRequest.acceleration]).
 * Explicit GPU / NPU / CPU never fall back: unsupported is refused before load,
 * and a turn that lands on other hardware is refused after load.
 */
internal object AccelerationProfile {
    /** Hub preference a request profile maps to, or null when [profile] is unknown. */
    fun preferenceOf(profile: String): AccelerationPreference? = when (profile) {
        Acceleration.AUTO -> AccelerationPreference.AUTO
        Acceleration.GPU -> AccelerationPreference.PREFER_GPU
        Acceleration.NPU -> AccelerationPreference.PREFER_NPU
        Acceleration.CPU -> AccelerationPreference.CPU_ONLY
        else -> null
    }

    /** Request profile for a Hub preference: the model's saved setting as AUTO / GPU / NPU / CPU. */
    fun profileOf(pref: AccelerationPreference): String = when (pref) {
        AccelerationPreference.AUTO -> Acceleration.AUTO
        AccelerationPreference.PREFER_GPU -> Acceleration.GPU
        AccelerationPreference.PREFER_NPU -> Acceleration.NPU
        AccelerationPreference.CPU_ONLY -> Acceleration.CPU
    }

    /** Why [profile] cannot run [modelName], or null when it can. */
    fun problem(
        profile: String,
        modelName: String,
        format: String,
        qnnBin: Boolean,
        ggufGpuAvailable: Boolean,
    ): String? {
        val pref = preferenceOf(profile)
            ?: return "Unknown acceleration profile '$profile'. Use one of ${Acceleration.ALL.joinToString()}."
        if (qnnBin && pref != AccelerationPreference.AUTO && pref != AccelerationPreference.PREFER_NPU) {
            return "$profile is not available for '$modelName': QNN models run on the Hexagon NPU only."
        }
        if (pref in allowedAccelerationPreferences(format, ggufGpuAvailable)) return null
        return (unavailableAccelerationReason(pref, format, ggufGpuAvailable) ?: "Unsupported for $format.")
            .let { "$profile is not available for '$modelName'. $it" }
    }

    /** Hardware tier the turn must run on, or "" when any tier is fine (AUTO / no profile). */
    fun requiredTier(profile: String?): String = when (profile) {
        Acceleration.GPU,
        Acceleration.NPU,
        Acceleration.CPU,
        -> profile

        else -> ""
    }

    /** Tier of an engine backend label such as "Qualcomm Adreno GPU (OpenCL)": GPU, NPU or CPU; "" if unknown. */
    fun tierOf(backend: String): String {
        val b = backend.uppercase()
        return when {
            b.contains("NPU") -> Acceleration.NPU
            b.contains("GPU") -> Acceleration.GPU
            b.startsWith("CPU") -> Acceleration.CPU
            else -> ""
        }
    }

    /** Refusal for a profile on a non-text request; profiles apply to text models only. */
    fun nonTextProblem(acceleration: String?, modality: String): String? = acceleration?.let {
        "Acceleration profile '$it' applies to text models only; a $modality request must not set it."
    }
}
