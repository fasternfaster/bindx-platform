package org.bindx.manager.cloud

import java.util.Locale
import org.bindx.core.ModelTier

/**
 * Resolves an approximate [ModelTier] for Web API / LAN models from metadata or model ID (AST-05.1).
 *
 * Returns `""` (unspecified) when parameter scale cannot be determined; never hardcodes `LARGE`.
 */
object ApiModelTierResolver {

    private val PARAM_BILLIONS_REGEX = Regex(
        """(?:^|[-_/:@])(?:e)?(\d+(?:\.\d+)?)b(?=$|[-_/:@.\s])""",
        RegexOption.IGNORE_CASE,
    )

    private val PARAM_MILLIONS_REGEX = Regex(
        """(?:^|[-_/:@])(\d+(?:\.\d+)?)m(?=$|[-_/:@.\s])""",
        RegexOption.IGNORE_CASE,
    )

    fun inferTierFromModelId(
        modelId: String,
        extraMetadata: Map<String, String> = emptyMap(),
        hfParamCount: Long? = null,
    ): String {
        val billions = hfParamCount?.takeIf { it > 0L }?.let { it / 1_000_000_000.0 }
            ?: parseBillionsFromMetadata(extraMetadata["parameters"])
            ?: parseBillionsFromName(modelId)

        if (billions != null) {
            return tierForBillions(billions)
        }

        val lower = modelId.lowercase(Locale.US)
        return when {
            lower.contains("nano") || lower.contains("flash-lite") -> ModelTier.NANO
            lower.contains("mini") || lower.contains("haiku") || lower.contains("flash") -> ModelTier.SMALL
            else -> ""
        }
    }

    internal fun tierForBillions(billions: Double): String = when {
        billions < 1.0 -> ModelTier.NANO
        billions <= 2.5 -> ModelTier.SMALL
        billions <= 6.0 -> ModelTier.MEDIUM
        else -> ModelTier.LARGE
    }

    private fun parseBillionsFromMetadata(raw: String?): Double? {
        val clean = raw?.trim()?.lowercase(Locale.US) ?: return null
        if (clean.isEmpty()) return null
        clean.toDoubleOrNull()?.let { count ->
            return if (count > 1000.0) count / 1_000_000_000.0 else count
        }
        PARAM_BILLIONS_REGEX.find(clean)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let { return it }
        PARAM_MILLIONS_REGEX.find(clean)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let { return it / 1000.0 }
        return null
    }

    private fun parseBillionsFromName(modelId: String): Double? {
        val clean = modelId.substringAfterLast('/')
        PARAM_BILLIONS_REGEX.find(clean)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let { return it }
        PARAM_MILLIONS_REGEX.find(clean)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let { return it / 1000.0 }
        return null
    }
}
