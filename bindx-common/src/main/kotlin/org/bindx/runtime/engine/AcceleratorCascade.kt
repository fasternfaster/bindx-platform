package org.bindx.runtime.engine

enum class AcceleratorTier {
    NPU,
    GPU,
    CPU,
}

enum class AcceleratorStep {
    SUCCESS,
    SKIPPED,
    FAULT,
}

/**
 * A GPU or NPU delegate threw during initialize or generation.
 * The worker process is recycled. CPU is not started in that same turn.
 */
class HardwareDelegateFault(
    val tier: AcceleratorTier,
    message: String,
    cause: Throwable? = null,
) : InferenceException(message, cause)

object AcceleratorCascade {
    fun order(
        preference: AccelerationPreference,
        flagship: Boolean,
        hasAuxNpu: Boolean,
    ): List<AcceleratorTier> = when (preference) {
        AccelerationPreference.CPU_ONLY -> listOf(AcceleratorTier.CPU)

        AccelerationPreference.PREFER_GPU -> listOf(AcceleratorTier.GPU, AcceleratorTier.CPU)

        AccelerationPreference.PREFER_NPU -> listOf(
            AcceleratorTier.NPU,
            AcceleratorTier.GPU,
            AcceleratorTier.CPU,
        )

        AccelerationPreference.AUTO -> when {
            flagship && hasAuxNpu -> listOf(AcceleratorTier.NPU, AcceleratorTier.GPU, AcceleratorTier.CPU)
            flagship -> listOf(AcceleratorTier.GPU, AcceleratorTier.NPU, AcceleratorTier.CPU)
            else -> listOf(AcceleratorTier.GPU, AcceleratorTier.CPU)
        }
    }

    /**
     * Runs [attempt] in order. [AcceleratorStep.SKIPPED] continues.
     * A GPU or NPU [AcceleratorStep.FAULT] throws [HardwareDelegateFault] and does not call later tiers.
     * A CPU fault returns null.
     */
    fun run(
        order: List<AcceleratorTier>,
        attempt: (AcceleratorTier) -> AcceleratorStep,
    ): AcceleratorTier? {
        for (tier in order) {
            when (attempt(tier)) {
                AcceleratorStep.SUCCESS -> return tier

                AcceleratorStep.SKIPPED -> Unit

                AcceleratorStep.FAULT -> {
                    if (tier == AcceleratorTier.CPU) return null
                    throw HardwareDelegateFault(tier, faultMessage(tier))
                }
            }
        }
        return null
    }

    fun faultMessage(tier: AcceleratorTier): String = when (tier) {
        AcceleratorTier.NPU -> "Hexagon NPU delegate failed"
        AcceleratorTier.GPU -> "Adreno GPU delegate failed"
        AcceleratorTier.CPU -> "CPU delegate failed"
    }
}
