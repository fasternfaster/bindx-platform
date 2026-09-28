package org.bindx.runtime.ui.models

import android.content.Context
import android.content.SharedPreferences

/**
 * Per-model tuning SharedPreferences (`ai_hub_model_tuning`).
 * Keys mirror [ModelTuningSheet] — n_ctx / threads plus Edge Gallery–class sampling.
 */
object ModelTuningPrefs {
    const val PREFS_NAME = "ai_hub_model_tuning"

    const val DEFAULT_MAX_TOKENS = 2048
    const val DEFAULT_TOP_K = 40
    const val DEFAULT_TOP_P = 0.95f
    const val DEFAULT_TEMPERATURE = 0.8f
    const val DEFAULT_N_CTX = 4096

    const val MAX_TOKENS_MIN = 256
    const val MAX_TOKENS_MAX = 32768
    const val TOP_K_MIN = 1
    const val TOP_K_MAX = 100
    const val TEMP_MIN = 0f
    const val TEMP_MAX = 2f

    fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun ctxKey(modelId: String) = "ctx_$modelId"
    fun threadsKey(modelId: String) = "threads_$modelId"
    fun maxTokensKey(modelId: String) = "max_tokens_$modelId"
    fun topKKey(modelId: String) = "top_k_$modelId"
    fun topPKey(modelId: String) = "top_p_$modelId"
    fun tempKey(modelId: String) = "temp_$modelId"
    fun accelKey(modelId: String) = "accel_$modelId"

    fun resolveAccelerationPreference(prefs: SharedPreferences, modelId: String?): org.bindx.runtime.engine.AccelerationPreference {
        if (modelId != null && prefs.contains(accelKey(modelId))) {
            val name = prefs.getString(accelKey(modelId), org.bindx.runtime.engine.AccelerationPreference.AUTO.name)
            return try {
                org.bindx.runtime.engine.AccelerationPreference.valueOf(name ?: org.bindx.runtime.engine.AccelerationPreference.AUTO.name)
            } catch (_: IllegalArgumentException) {
                org.bindx.runtime.engine.AccelerationPreference.AUTO
            }
        }
        return org.bindx.runtime.engine.AccelerationPreference.AUTO
    }

    /** Resolved max tokens: Hub prefs if saved for [modelId], else [requestMax] if >0, else default. */
    fun resolveMaxTokens(prefs: SharedPreferences, modelId: String?, requestMax: Int): Int {
        if (modelId != null && prefs.contains(maxTokensKey(modelId))) {
            return prefs.getInt(maxTokensKey(modelId), DEFAULT_MAX_TOKENS)
                .coerceIn(MAX_TOKENS_MIN, MAX_TOKENS_MAX)
        }
        return if (requestMax > 0) requestMax.coerceIn(MAX_TOKENS_MIN, MAX_TOKENS_MAX) else DEFAULT_MAX_TOKENS
    }

    fun resolveTemperature(prefs: SharedPreferences, modelId: String?, requestTemp: Float): Float {
        if (modelId != null && prefs.contains(tempKey(modelId))) {
            return prefs.getFloat(tempKey(modelId), DEFAULT_TEMPERATURE)
                .coerceIn(TEMP_MIN, TEMP_MAX)
        }
        return requestTemp.coerceIn(TEMP_MIN, TEMP_MAX)
    }

    fun resolveTopK(prefs: SharedPreferences, modelId: String?): Int {
        if (modelId != null && prefs.contains(topKKey(modelId))) {
            return prefs.getInt(topKKey(modelId), DEFAULT_TOP_K).coerceIn(TOP_K_MIN, TOP_K_MAX)
        }
        return DEFAULT_TOP_K
    }

    fun resolveTopP(prefs: SharedPreferences, modelId: String?): Float {
        if (modelId != null && prefs.contains(topPKey(modelId))) {
            return prefs.getFloat(topPKey(modelId), DEFAULT_TOP_P).coerceIn(0f, 1f)
        }
        return DEFAULT_TOP_P
    }

    fun resolveNCtx(prefs: SharedPreferences, modelId: String?, fallback: Int = DEFAULT_N_CTX): Int {
        if (modelId != null && prefs.contains(ctxKey(modelId))) {
            return prefs.getInt(ctxKey(modelId), fallback).coerceIn(512, 131072)
        }
        return fallback.coerceIn(512, 131072)
    }

    fun resolveThreads(prefs: SharedPreferences, modelId: String?, fallback: Int = defaultCpuThreads()): Int {
        val max = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        if (modelId != null && prefs.contains(threadsKey(modelId))) {
            return prefs.getInt(threadsKey(modelId), fallback).coerceIn(1, max)
        }
        return fallback.coerceIn(1, max)
    }

    // --- Stable Diffusion Dials & Knobs ---
    const val DEFAULT_DIFFUSION_STEPS = 15
    const val DEFAULT_DIFFUSION_CFG = 7.5f
    const val DEFAULT_DIFFUSION_SEED = 42L
    const val DEFAULT_NEGATIVE_PROMPT = "blurry, low quality, distorted, bad anatomy"

    const val DIFFUSION_STEPS_MIN = 1
    const val DIFFUSION_STEPS_MAX = 50
    const val DIFFUSION_CFG_MIN = 1.0f
    const val DIFFUSION_CFG_MAX = 15.0f

    fun diffusionStepsKey(modelId: String) = "diff_steps_$modelId"
    fun diffusionCfgKey(modelId: String) = "diff_cfg_$modelId"
    fun diffusionSeedKey(modelId: String) = "diff_seed_$modelId"
    fun negativePromptKey(modelId: String) = "diff_neg_$modelId"

    fun resolveDiffusionSteps(prefs: SharedPreferences, modelId: String?, requestSteps: Int = 0): Int {
        if (requestSteps > 0) return requestSteps.coerceIn(DIFFUSION_STEPS_MIN, DIFFUSION_STEPS_MAX)
        if (modelId != null && prefs.contains(diffusionStepsKey(modelId))) {
            return prefs.getInt(diffusionStepsKey(modelId), DEFAULT_DIFFUSION_STEPS)
                .coerceIn(DIFFUSION_STEPS_MIN, DIFFUSION_STEPS_MAX)
        }
        return DEFAULT_DIFFUSION_STEPS
    }

    fun resolveDiffusionCfg(prefs: SharedPreferences, modelId: String?, requestCfg: Float = 0f): Float {
        if (requestCfg > 0f) return requestCfg.coerceIn(DIFFUSION_CFG_MIN, DIFFUSION_CFG_MAX)
        if (modelId != null && prefs.contains(diffusionCfgKey(modelId))) {
            return prefs.getFloat(diffusionCfgKey(modelId), DEFAULT_DIFFUSION_CFG)
                .coerceIn(DIFFUSION_CFG_MIN, DIFFUSION_CFG_MAX)
        }
        return DEFAULT_DIFFUSION_CFG
    }

    fun resolveDiffusionSeed(prefs: SharedPreferences, modelId: String?, requestSeed: Long = 0L): Long {
        if (requestSeed > 0L) return requestSeed
        if (modelId != null && prefs.contains(diffusionSeedKey(modelId))) {
            return prefs.getLong(diffusionSeedKey(modelId), DEFAULT_DIFFUSION_SEED)
        }
        return DEFAULT_DIFFUSION_SEED
    }

    fun resolveNegativePrompt(prefs: SharedPreferences, modelId: String?, requestNeg: String? = null): String {
        if (!requestNeg.isNullOrBlank()) return requestNeg
        if (modelId != null && prefs.contains(negativePromptKey(modelId))) {
            return prefs.getString(negativePromptKey(modelId), DEFAULT_NEGATIVE_PROMPT) ?: DEFAULT_NEGATIVE_PROMPT
        }
        return DEFAULT_NEGATIVE_PROMPT
    }
}
