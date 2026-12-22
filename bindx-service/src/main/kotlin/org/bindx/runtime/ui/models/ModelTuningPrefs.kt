package org.bindx.runtime.ui.models

import android.app.ActivityManager
import android.content.Context
import android.content.SharedPreferences
import org.bindx.runtime.storage.Lfm3DepthManifest

/**
 * Per-model tuning SharedPreferences (`ai_hub_model_tuning`).
 * Keys mirror [ModelTuningSheet] — n_ctx / threads plus Edge Gallery–class sampling
 * and diffusion dials with per-dial **Important!** Hub-lock flags (IMG-01.2.3).
 *
 * Inference-param precedence (spec): **User → App → Hub**, with Important! as Hub final-say.
 * User-layer prefs are not wired in code yet — resolvers implement **App → Hub** plus Important
 * override; User remains a documented future layer above App.
 */
object ModelTuningPrefs {
    const val PREFS_NAME = "ai_hub_model_tuning"

    const val DEFAULT_MAX_TOKENS = 2048
    const val DEFAULT_TOP_K = 40
    const val DEFAULT_TOP_P = 0.95f
    const val DEFAULT_TEMPERATURE = 0.8f
    const val DEFAULT_N_CTX = 4096

    /**
     * Cap on a context length the GGUF header declares (`<arch>.context_length`, e.g. LFM3 128K / 256K) when there is
     * no sidecar. 8192 keeps the KV cache of a full-attention ~2B model under about 1 GB (LFM3's hybrid conv/attention
     * stack needs far less), leaves room for weights + mmproj on an 8-12 GB phone, and the load planner still shrinks
     * it under memory pressure. Lev can raise it per model in the tuning sheet.
     */
    const val DECLARED_N_CTX_CAP = 8192

    /**
     * n_ctx a model loads with when the hub has no saved value. Without a sidecar it is the context the GGUF
     * declares ([contextWindow]) capped at [DECLARED_N_CTX_CAP]; with a sidecar (or nothing declared) the hub
     * default [DEFAULT_N_CTX] as before.
     */

    /** Where the tuning sheet's recommended context comes from (matches [modelDefaultNCtx]). */
    fun contextSourceLabel(contextWindow: Int, hasSidecar: Boolean): String = when {
        hasSidecar && contextWindow > 0 -> "from sidecar metadata"
        !hasSidecar && contextWindow >= 512 -> "from model"
        else -> "default for modality"
    }

    fun modelDefaultNCtx(contextWindow: Int, hasSidecar: Boolean): Int = if (!hasSidecar && contextWindow >= 512) contextWindow.coerceAtMost(DECLARED_N_CTX_CAP) else DEFAULT_N_CTX

    const val MAX_TOKENS_MIN = 256
    const val MAX_TOKENS_MAX = 32768
    const val CLOUD_MAX_TOKENS_MAX = 131072

    fun maxTokensUpperBound(modelId: String?): Int {
        if (modelId?.startsWith("webapi://") != true) return MAX_TOKENS_MAX
        return maxOf(MAX_TOKENS_MAX, org.bindx.runtime.cloud.CloudGatewayBridge.maxOutputTokensFor(modelId))
            .coerceAtMost(CLOUD_MAX_TOKENS_MAX)
    }
    const val TOP_K_MIN = 1
    const val TOP_K_MAX = 100
    const val TEMP_MIN = 0f
    const val TEMP_MAX = 2f

    const val DEFAULT_MAX_THOUGHT_TOKENS = -1
    const val MAX_THOUGHT_TOKENS_OFF = 0
    const val MAX_THOUGHT_TOKENS_UNLIMITED = -1

    fun prefs(context: Context): SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun ctxKey(modelId: String) = "ctx_$modelId"

    /** Grow-To-Ceiling flag for on-device text/vision models (ENG-16.3.5). Off by default. */
    fun growContextKey(modelId: String) = "ctx_grow_$modelId"

    fun resolveGrowContext(prefs: SharedPreferences, modelId: String): Boolean = prefs.getBoolean(growContextKey(modelId), false)

    fun applyGrowContext(editor: SharedPreferences.Editor, modelId: String, grow: Boolean) {
        editor.putBoolean(growContextKey(modelId), grow)
    }

    fun threadsKey(modelId: String) = "threads_$modelId"

    fun maxTokensKey(modelId: String) = "max_tokens_$modelId"

    fun topKKey(modelId: String) = "top_k_$modelId"

    fun topPKey(modelId: String) = "top_p_$modelId"

    fun tempKey(modelId: String) = "temp_$modelId"

    fun maxThoughtTokensKey(modelId: String) = "max_thought_tokens_$modelId"

    fun thoughtTierKey(modelId: String) = "thought_tier_$modelId"

    fun thoughtCustomKey(modelId: String) = "thought_custom_$modelId"

    fun accelKey(modelId: String) = "accel_$modelId"

    const val DEFAULT_MOE_CACHE_MIB = 2048
    const val MOE_CACHE_MIB_MIN = 512
    const val MOE_CACHE_MIB_MAX = 4096

    fun moeStreamingKey(modelId: String) = "moe_stream_$modelId"
    fun moeCacheMibKey(modelId: String) = "moe_cache_mib_$modelId"

    fun resolveMoeStreaming(prefs: SharedPreferences, modelId: String, defaultEnabled: Boolean = false): Boolean =
        if (prefs.contains(moeStreamingKey(modelId))) {
            prefs.getBoolean(moeStreamingKey(modelId), false)
        } else {
            defaultEnabled
        }

    fun resolveMoeCacheMib(prefs: SharedPreferences, modelId: String): Int =
        prefs.getInt(moeCacheMibKey(modelId), DEFAULT_MOE_CACHE_MIB).coerceIn(MOE_CACHE_MIB_MIN, MOE_CACHE_MIB_MAX)

    fun applyMoeStreaming(editor: SharedPreferences.Editor, modelId: String, enabled: Boolean, cacheMib: Int) {
        editor.putBoolean(moeStreamingKey(modelId), enabled)
        editor.putInt(moeCacheMibKey(modelId), cacheMib.coerceIn(MOE_CACHE_MIB_MIN, MOE_CACHE_MIB_MAX))
    }

    fun tfFastModeKey(modelId: String) = "tf_fast_mode_$modelId"

    fun tfExpBitsKey(modelId: String) = "tf_exp_bits_$modelId"

    fun tfMtpKey(modelId: String) = "tf_mtp_$modelId"

    fun tfPrefillChunkKey(modelId: String) = "tf_prefill_chunk_$modelId"

    fun tfIoThreadsKey(modelId: String) = "tf_io_threads_$modelId"

    fun tfIoModeKey(modelId: String) = "tf_io_mode_$modelId"

    fun tfIoChunksKey(modelId: String) = "tf_io_chunks_$modelId"

    fun tfQ2PackKey(modelId: String) = "tf_q2_pack_$modelId"

    fun loopGuardKey(modelId: String) = "loop_guard_$modelId"

    fun resolveLoopGuard(prefs: SharedPreferences, modelId: String): org.bindx.runtime.common.LoopGuardMode =
        org.bindx.runtime.common.LoopGuardMode.fromStored(
            prefs.getString(loopGuardKey(modelId), org.bindx.runtime.common.LoopGuardMode.BALANCED.name),
        )

    fun resolveTfFastMode(prefs: SharedPreferences, modelId: String): Boolean =
        prefs.getBoolean(tfFastModeKey(modelId), true)

    fun resolveTfExpBits(prefs: SharedPreferences, modelId: String): Int =
        prefs.getInt(tfExpBitsKey(modelId), 4).let { if (it in 2..4) it else 4 }

    fun resolveTfMtp(prefs: SharedPreferences, modelId: String): Boolean =
        prefs.getBoolean(tfMtpKey(modelId), true)

    private const val TF_PREFILL_CHUNK_HIGH_RAM_THRESHOLD_BYTES = 10L * 1024L * 1024L * 1024L

    fun defaultTfPrefillChunk(totalRamBytes: Long): Int =
        if (totalRamBytes >= TF_PREFILL_CHUNK_HIGH_RAM_THRESHOLD_BYTES) 1024 else 512

    fun defaultTfPrefillChunk(context: Context): Int {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return 512
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return defaultTfPrefillChunk(info.totalMem)
    }

    fun resolveTfPrefillChunk(prefs: SharedPreferences, modelId: String, totalRamBytes: Long = 0L): Int =
        prefs.getInt(tfPrefillChunkKey(modelId), defaultTfPrefillChunk(totalRamBytes)).coerceIn(0, 1024)

    fun resolveTfPrefillChunk(context: Context, prefs: SharedPreferences, modelId: String): Int =
        prefs.getInt(tfPrefillChunkKey(modelId), defaultTfPrefillChunk(context)).coerceIn(0, 1024)

    fun resolveTfIoThreads(prefs: SharedPreferences, modelId: String): Int =
        prefs.getInt(tfIoThreadsKey(modelId), 12).coerceIn(0, 16)

    fun resolveTfIoMode(prefs: SharedPreferences, modelId: String): String =
        prefs.getString(tfIoModeKey(modelId), "").orEmpty().trim()

    fun resolveTfIoChunks(prefs: SharedPreferences, modelId: String): Int =
        prefs.getInt(tfIoChunksKey(modelId), 1).let { if (it == 1 || it == 2) it else 1 }

    fun resolveTfQ2Pack(prefs: SharedPreferences, modelId: String): Boolean =
        prefs.getBoolean(tfQ2PackKey(modelId), false)

    fun applyTensorFoldTuning(
        editor: SharedPreferences.Editor,
        modelId: String,
        fastMode: Boolean,
        expBits: Int,
        mtpEnabled: Boolean,
        prefillChunk: Int,
        q2Pack: Boolean = false,
    ) {
        editor
            .putBoolean(tfFastModeKey(modelId), fastMode)
            .putInt(tfExpBitsKey(modelId), expBits.coerceIn(2, 4))
            .putBoolean(tfMtpKey(modelId), mtpEnabled)
            .putInt(tfPrefillChunkKey(modelId), prefillChunk.coerceIn(0, 1024))
            .putBoolean(tfQ2PackKey(modelId), q2Pack)
    }

    fun visionAccelKey(modelId: String) = "vision_accel_$modelId"

    /** `npu` or `gguf`. Absent means the model manifest's tts_backend (`npu` when this device's graph is declared). */
    fun ttsBackendKey(modelId: String) = "tts_backend_$modelId"

    fun canCallToolsKey(modelId: String) = "can_call_tools_$modelId"

    fun canCallToolsOverride(prefs: SharedPreferences, modelId: String): Boolean? =
        if (prefs.contains(canCallToolsKey(modelId))) prefs.getBoolean(canCallToolsKey(modelId), false) else null

    fun ttsBackendOverride(prefs: SharedPreferences, modelId: String): String? {
        val raw = when {
            prefs.contains(ttsBackendKey(modelId)) -> prefs.getString(ttsBackendKey(modelId), null)
            prefs.contains("depthformer_$modelId") -> prefs.getString("depthformer_$modelId", null)
            else -> null
        }
        return Lfm3DepthManifest.normalizeBackend(raw)
    }

    // Important! Hub-lock flags (per dial)
    fun maxTokensImportantKey(modelId: String) = "max_tokens_important_$modelId"

    fun maxThoughtTokensImportantKey(modelId: String) = "max_thought_tokens_important_$modelId"

    fun tempImportantKey(modelId: String) = "temp_important_$modelId"

    fun topKImportantKey(modelId: String) = "top_k_important_$modelId"

    fun topPImportantKey(modelId: String) = "top_p_important_$modelId"

    fun diffusionStepsImportantKey(modelId: String) = "diff_steps_important_$modelId"

    fun diffusionCfgImportantKey(modelId: String) = "diff_cfg_important_$modelId"

    fun diffusionSeedImportantKey(modelId: String) = "diff_seed_important_$modelId"

    fun negativePromptImportantKey(modelId: String) = "diff_neg_important_$modelId"

    fun inspectAllStepsKey(modelId: String) = "diff_inspect_all_steps_$modelId"

    const val DEFAULT_VISION_MAX_EDGE = 1024
    val VISION_EDGE_PRESETS = listOf(512, 1024, 2048, 4096)

    const val DEFAULT_VISION_TOKEN_BUDGET = 1024
    const val MAX_LOCAL_VISION_TOKEN_BUDGET = 1024
    const val DEFAULT_VISION_VIDEO_TOKEN_BUDGET = 768
    val VISION_TOKEN_BUDGET_PRESETS = listOf(280, 512, 1024)

    const val KEY_GLOBAL_VISION_MAX_EDGE = "global_vision_max_edge"
    const val KEY_GLOBAL_VISION_TOKEN_BUDGET = "global_vision_token_budget"
    const val KEY_GLOBAL_VISION_VIDEO_TOKEN_BUDGET = "global_vision_video_token_budget"

    fun visionTokenBudgetKey(modelId: String) = "vision_token_budget_$modelId"

    fun visionTokenBudgetImportantKey(modelId: String) = "vision_token_budget_important_$modelId"

    fun mtpDraftKey(modelId: String) = "mtp_draft_$modelId"

    private val DFLASH_DRAFT_REGEX = Regex("""(?i)(^|[-_.])dflash2?([-_.]|$)""")

    fun isDflashDraft(draftUri: String?): Boolean =
        !draftUri.isNullOrBlank() && DFLASH_DRAFT_REGEX.containsMatchIn(draftUri)

    /**
     * Unset switch: DFlash / DFlash2 drafts default on for NPU (dedicated Hexagon HTP engine,
     * Sprint 45) and off for CPU / GPU / Auto; Gemma 4 MTP drafts default off for GPU and on
     * for CPU or Auto.
     */
    fun mtpDraftDefault(
        acceleration: org.bindx.runtime.engine.AccelerationPreference,
        draftUri: String? = null,
    ): Boolean =
        if (isDflashDraft(draftUri)) {
            acceleration == org.bindx.runtime.engine.AccelerationPreference.PREFER_NPU
        } else {
            acceleration != org.bindx.runtime.engine.AccelerationPreference.PREFER_GPU
        }

    /**
     * Whether a paired draft model is loaded with this text model.
     * A saved switch wins. With no saved value, [mtpDraftDefault] follows the draft family and accelerator.
     */
    fun resolveMtpDraft(
        prefs: SharedPreferences,
        modelId: String?,
        acceleration: org.bindx.runtime.engine.AccelerationPreference,
        draftUri: String? = null,
    ): Boolean {
        val def = mtpDraftDefault(acceleration, draftUri)
        if (modelId != null && prefs.contains(mtpDraftKey(modelId))) {
            return prefs.getBoolean(mtpDraftKey(modelId), def)
        }
        return def
    }

    fun visionMaxEdgeKey(modelId: String) = "vision_max_edge_$modelId"

    fun visionMaxEdgeImportantKey(modelId: String) = "vision_max_edge_important_$modelId"

    fun resolveAccelerationPreference(
        prefs: SharedPreferences,
        modelId: String?,
        format: String? = null,
        ggufGpuAvailable: Boolean = false,
    ): org.bindx.runtime.engine.AccelerationPreference {
        val pref = if (modelId != null && prefs.contains(accelKey(modelId))) {
            val name = prefs.getString(accelKey(modelId), org.bindx.runtime.engine.AccelerationPreference.AUTO.name)
            try {
                org.bindx.runtime.engine.AccelerationPreference
                    .valueOf(name ?: org.bindx.runtime.engine.AccelerationPreference.AUTO.name)
            } catch (_: IllegalArgumentException) {
                org.bindx.runtime.engine.AccelerationPreference.AUTO
            }
        } else {
            org.bindx.runtime.engine.AccelerationPreference.AUTO
        }
        return if (format != null) {
            clampAccelerationForFormat(pref, format, ggufGpuAvailable)
        } else {
            pref
        }
    }

    /**
     * Per-model vision encoder acceleration preference.
     * GGUF defaults to CPU (UI-safe, avoids OpenCL monopolization while Text LLM runs on GPU);
     * non-GGUF (LiteRT-LM) defaults to AUTO (follows the Text backend).
     */
    fun resolveVisionAccelerationPreference(
        prefs: SharedPreferences,
        modelId: String?,
        format: String? = null,
        ggufGpuAvailable: Boolean = false,
    ): org.bindx.runtime.engine.AccelerationPreference {
        val isGguf = format.equals("GGUF", ignoreCase = true)
        val defaultPref = org.bindx.runtime.engine.AccelerationPreference.AUTO
        val pref = if (modelId != null && prefs.contains(visionAccelKey(modelId))) {
            val name = prefs.getString(visionAccelKey(modelId), defaultPref.name)
            try {
                org.bindx.runtime.engine.AccelerationPreference.valueOf(name ?: defaultPref.name)
            } catch (_: IllegalArgumentException) {
                defaultPref
            }
        } else {
            defaultPref
        }
        return if (isGguf) {
            when (pref) {
                org.bindx.runtime.engine.AccelerationPreference.PREFER_GPU ->
                    if (ggufGpuAvailable) {
                        org.bindx.runtime.engine.AccelerationPreference.PREFER_GPU
                    } else {
                        org.bindx.runtime.engine.AccelerationPreference.AUTO
                    }
                org.bindx.runtime.engine.AccelerationPreference.CPU_ONLY ->
                    org.bindx.runtime.engine.AccelerationPreference.CPU_ONLY
                else -> org.bindx.runtime.engine.AccelerationPreference.AUTO
            }
        } else {
            pref
        }
    }

    /**
     * Single dial resolution outcome for ack emission.
     * [asked] is the app-requested value before clamp (null if unset).
     */
    data class ResolvedScalar<T>(
        val value: T,
        val asked: T? = null,
        val important: Boolean = false,
        val clamped: Boolean = false,
        val importantOverride: Boolean = false,
    ) {
        val differsFromAsked: Boolean
            get() = asked != null && asked != value
    }

    /**
     * Pure App→Hub + Important! resolution for comparable dials (JVM-testable).
     * [asked] null = unset. When [important], Hub [hubValue] always wins.
     */
    fun <T : Comparable<T>> resolveComparableDial(
        hubValue: T,
        asked: T?,
        important: Boolean,
        clamp: ((T) -> T)? = null,
    ): ResolvedScalar<T> {
        if (important) {
            val override = asked != null && (clamp?.invoke(asked) ?: asked) != hubValue
            return ResolvedScalar(hubValue, asked, important = true, importantOverride = override)
        }
        if (asked != null) {
            val provided = clamp?.invoke(asked) ?: asked
            return ResolvedScalar(provided, asked, clamped = provided != asked)
        }
        return ResolvedScalar(hubValue)
    }

    fun resolveIntDial(
        hubValue: Int,
        asked: Int?,
        important: Boolean,
        min: Int,
        max: Int,
    ): ResolvedScalar<Int> = resolveComparableDial(hubValue, asked, important) { it.coerceIn(min, max) }

    fun resolveFloatDial(
        hubValue: Float,
        asked: Float?,
        important: Boolean,
        min: Float,
        max: Float,
    ): ResolvedScalar<Float> = resolveComparableDial(hubValue, asked, important) { it.coerceIn(min, max) }

    fun resolveStringDial(
        hubValue: String,
        asked: String?,
        important: Boolean,
    ): ResolvedScalar<String> = resolveComparableDial(hubValue, asked, important, clamp = null)

    fun resolveLongDial(
        hubValue: Long,
        asked: Long?,
        important: Boolean,
    ): ResolvedScalar<Long> = resolveComparableDial(hubValue, asked, important, clamp = null)

    private fun hubMaxTokens(
        prefs: SharedPreferences,
        modelId: String?,
    ): Int {
        val upper = if (modelId?.startsWith("webapi://") == true) CLOUD_MAX_TOKENS_MAX else MAX_TOKENS_MAX
        if (modelId != null && prefs.contains(maxTokensKey(modelId))) {
            return prefs
                .getInt(maxTokensKey(modelId), DEFAULT_MAX_TOKENS)
                .coerceIn(MAX_TOKENS_MIN, upper)
        }
        return DEFAULT_MAX_TOKENS
    }

    private fun hubTemperature(
        prefs: SharedPreferences,
        modelId: String?,
        modelDefault: Float? = null,
    ): Float {
        if (modelId != null && prefs.contains(tempKey(modelId))) {
            return prefs
                .getFloat(tempKey(modelId), DEFAULT_TEMPERATURE)
                .coerceIn(TEMP_MIN, TEMP_MAX)
        }
        return modelDefault?.coerceIn(TEMP_MIN, TEMP_MAX) ?: DEFAULT_TEMPERATURE
    }

    /**
     * Saved tier, or the old thought-token int when the tier has never been saved.
     * No saved value is Medium. A saved 0 is Off. A saved -1 is Custom unlimited.
     * Any other saved count is Custom.
     */
    internal fun loadThinkingChoice(prefs: SharedPreferences, modelId: String?): ThinkingChoice {
        if (modelId != null && prefs.contains(thoughtTierKey(modelId))) {
            val tier = ThinkingTier.fromStored(prefs.getString(thoughtTierKey(modelId), null)) ?: ThinkingTier.MEDIUM
            val custom = prefs.getInt(thoughtCustomKey(modelId), 0)
            return ThinkingChoice(tier, if (custom < 0) MAX_THOUGHT_TOKENS_UNLIMITED else custom)
        }
        if (modelId != null && prefs.contains(maxThoughtTokensKey(modelId))) {
            val raw = prefs.getInt(maxThoughtTokensKey(modelId), DEFAULT_MAX_THOUGHT_TOKENS)
            return when {
                raw == MAX_THOUGHT_TOKENS_OFF -> ThinkingChoice(ThinkingTier.OFF, 0)
                raw < 0 -> ThinkingChoice(ThinkingTier.CUSTOM, MAX_THOUGHT_TOKENS_UNLIMITED)
                else -> ThinkingChoice(ThinkingTier.CUSTOM, raw)
            }
        }
        return ThinkingChoice(ThinkingTier.MEDIUM, 0)
    }

    /**
     * When a Web API model declares a constrained list of supported reasoning efforts (e.g. `low`, `high`, `xhigh`)
     * and the currently saved or default Hub tier is not in that list, updates the saved tier to the first
     * supported effort (e.g. `low`). Returns true if the stored preference was updated.
     */
    fun reconcileSupportedReasoningEfforts(
        prefs: SharedPreferences,
        modelId: String,
        supportedEfforts: List<String>,
    ): Boolean {
        if (supportedEfforts.isEmpty()) return false
        val current = loadThinkingChoice(prefs, modelId).tier.stored()
        if (current in supportedEfforts) return false
        prefs.edit().putString(thoughtTierKey(modelId), supportedEfforts.first()).apply()
        return true
    }

    private fun choiceFromRequest(request: Int): ThinkingChoice = when {
        request == MAX_THOUGHT_TOKENS_OFF -> ThinkingChoice(ThinkingTier.OFF, 0)
        request == MAX_THOUGHT_TOKENS_UNLIMITED -> ThinkingChoice(ThinkingTier.CUSTOM, MAX_THOUGHT_TOKENS_UNLIMITED)
        request < 0 -> ThinkingChoice(ThinkingTier.OFF, 0)
        else -> ThinkingChoice(ThinkingTier.CUSTOM, request)
    }

    private fun choiceFromTierOrTokens(requestTier: String?, requestTokens: Int?): ThinkingChoice? {
        val tier = ThinkingTier.fromStored(requestTier)
        if (tier != null) {
            return ThinkingChoice(tier, requestTokens ?: 0)
        }
        if (requestTokens != null) {
            return choiceFromRequest(requestTokens)
        }
        return null
    }

    private fun winningThinkingChoice(
        prefs: SharedPreferences,
        modelId: String?,
        requestThoughtTokens: Int?,
        requestThoughtTier: String? = null,
    ): ThinkingChoice {
        val hub = loadThinkingChoice(prefs, modelId)
        val important = modelId != null && prefs.getBoolean(maxThoughtTokensImportantKey(modelId), false)
        val appChoice = choiceFromTierOrTokens(requestThoughtTier, requestThoughtTokens)
        if (important || appChoice == null) return hub
        return appChoice
    }

    /**
     * App → Hub unless Important! (Hub final-say).
     * [requestMax] null or <=0 = unset.
     */
    fun resolveMaxTokens(
        prefs: SharedPreferences,
        modelId: String?,
        requestMax: Int?,
    ): ResolvedScalar<Int> {
        val important = modelId != null && prefs.getBoolean(maxTokensImportantKey(modelId), false)
        val hub = hubMaxTokens(prefs, modelId)
        val asked = requestMax?.takeIf { it > 0 }
        val upper = if (modelId?.startsWith("webapi://") == true) CLOUD_MAX_TOKENS_MAX else MAX_TOKENS_MAX
        return resolveIntDial(hub, asked, important, MAX_TOKENS_MIN, upper)
    }

    /** [modelDefault] is the model's own recommendation (GGUF `general.sampling.temp`); it replaces the hub default only. */
    fun resolveTemperature(
        prefs: SharedPreferences,
        modelId: String?,
        requestTemp: Float?,
        modelDefault: Float? = null,
    ): ResolvedScalar<Float> {
        val important = modelId != null && prefs.getBoolean(tempImportantKey(modelId), false)
        val hub = hubTemperature(prefs, modelId, modelDefault)
        return resolveFloatDial(hub, requestTemp, important, TEMP_MIN, TEMP_MAX)
    }

    /**
     * Thinking budget for this context (ENG-01.3.6).
     * Null request uses the hub tier. 0 is off. -1 is unlimited and is not capped like High.
     * A positive request is a custom budget. If [requestThoughtTier] is provided, it maps to that tier.
     * The result is the effective limit at [promptTokens].
     */
    fun resolveMaxThoughtTokens(
        prefs: SharedPreferences,
        modelId: String?,
        requestThoughtTokens: Int?,
        contextTokens: Int,
        promptTokens: Int = 0,
        requestThoughtTier: String? = null,
    ): ResolvedScalar<Int> {
        val important = modelId != null && prefs.getBoolean(maxThoughtTokensImportantKey(modelId), false)
        val hub = loadThinkingChoice(prefs, modelId)
        val hubValue = ThinkingBudget.effective(hub.tier, contextTokens, promptTokens, hub.customTokens)
        val appChoice = choiceFromTierOrTokens(requestThoughtTier, requestThoughtTokens)
        if (important) {
            val askedValue = appChoice?.let { choice ->
                ThinkingBudget.effective(choice.tier, contextTokens, promptTokens, choice.customTokens)
            }
            val override = appChoice != null && askedValue != hubValue
            return ResolvedScalar(hubValue, requestThoughtTokens, important = true, importantOverride = override)
        }
        if (appChoice != null) {
            val value = ThinkingBudget.effective(appChoice.tier, contextTokens, promptTokens, appChoice.customTokens)
            return ResolvedScalar(value, requestThoughtTokens, clamped = requestThoughtTokens != null && value != requestThoughtTokens)
        }
        return ResolvedScalar(hubValue)
    }

    /** Tokens held back from the thinking budget so the answer and a headroom remain. */
    fun thoughtContextReserve(
        prefs: SharedPreferences,
        modelId: String?,
        requestThoughtTokens: Int?,
        contextTokens: Int,
        requestThoughtTier: String? = null,
    ): Int {
        val choice = winningThinkingChoice(prefs, modelId, requestThoughtTokens, requestThoughtTier)
        return ThinkingBudget.contextReserve(choice.tier, contextTokens, choice.customTokens)
    }

    /**
     * [modelDefault] is the model's own recommendation (GGUF `general.sampling.top_k`); a hub setting wins over it.
     * [requestTopK] is the app ask. Null or <= 0 means unset. Important still wins over the ask.
     */
    fun resolveTopK(
        prefs: SharedPreferences,
        modelId: String?,
        modelDefault: Int? = null,
        requestTopK: Int? = null,
    ): Int {
        val hub = if (modelId != null && prefs.contains(topKKey(modelId))) {
            prefs.getInt(topKKey(modelId), DEFAULT_TOP_K).coerceIn(TOP_K_MIN, TOP_K_MAX)
        } else {
            modelDefault?.coerceIn(TOP_K_MIN, TOP_K_MAX) ?: DEFAULT_TOP_K
        }
        val important = modelId != null && prefs.getBoolean(topKImportantKey(modelId), false)
        return resolveIntDial(hub, requestTopK?.takeIf { it > 0 }, important, TOP_K_MIN, TOP_K_MAX).value
    }

    /** [requestTopP] null means unset. 0 is a real ask. Important still wins over the ask. */
    fun resolveTopP(
        prefs: SharedPreferences,
        modelId: String?,
        requestTopP: Float? = null,
    ): Float {
        val hub = if (modelId != null && prefs.contains(topPKey(modelId))) {
            prefs.getFloat(topPKey(modelId), DEFAULT_TOP_P).coerceIn(0f, 1f)
        } else {
            DEFAULT_TOP_P
        }
        val important = modelId != null && prefs.getBoolean(topPImportantKey(modelId), false)
        return resolveFloatDial(hub, requestTopP, important, 0f, 1f).value
    }

    fun resolveNCtx(
        prefs: SharedPreferences,
        modelId: String?,
        fallback: Int = DEFAULT_N_CTX,
    ): Int {
        val maxCtx = if (modelId?.startsWith("webapi://") == true) CLOUD_CONTEXT_MAX else TEXT_CONTEXT_TYPED_MAX
        if (modelId != null && prefs.contains(ctxKey(modelId))) {
            return prefs.getInt(ctxKey(modelId), fallback).coerceIn(TEXT_CONTEXT_TYPED_MIN, maxCtx)
        }
        return fallback.coerceIn(TEXT_CONTEXT_TYPED_MIN, maxCtx)
    }

    /** Set after a pre-token LMKD backoff loaded a smaller context (ENG-07.5.3). */
    fun lmkdFlagKey(modelId: String) = "ctx_lmkd_$modelId"

    /** The saved context that was too high and caused the LMKD deaths. */
    fun lmkdRejectedKey(modelId: String) = "ctx_lmkd_rejected_$modelId"

    data class LmkdContextRecord(val rejected: Int, val loaded: Int)

    fun lmkdContext(prefs: SharedPreferences, modelId: String): LmkdContextRecord? {
        if (!prefs.getBoolean(lmkdFlagKey(modelId), false)) return null
        if (!prefs.contains(lmkdRejectedKey(modelId))) return null
        return LmkdContextRecord(
            rejected = prefs.getInt(lmkdRejectedKey(modelId), 0),
            loaded = prefs.getInt(ctxKey(modelId), 0),
        )
    }

    /** Stores the context that loaded and keeps the rejected value that caused lmkd. */
    fun recordLmkdBackoff(prefs: SharedPreferences, modelId: String, loaded: Int, rejected: Int) {
        prefs.edit()
            .putInt(ctxKey(modelId), loaded.coerceIn(TEXT_CONTEXT_TYPED_MIN, TEXT_CONTEXT_TYPED_MAX))
            .putInt(lmkdRejectedKey(modelId), rejected)
            .putBoolean(lmkdFlagKey(modelId), true)
            .apply()
    }

    /**
     * User save of `n_ctx`. Saving a different context clears the LMKD flag.
     * Saving the loaded context leaves the flag set.
     */
    fun applyContextSave(
        editor: SharedPreferences.Editor,
        modelId: String,
        contextSize: Int,
        previousLoaded: Int,
        flagSet: Boolean,
    ) {
        editor.putInt(ctxKey(modelId), contextSize)
        if (flagSet && contextSize != previousLoaded) {
            editor.putBoolean(lmkdFlagKey(modelId), false)
            editor.remove(lmkdRejectedKey(modelId))
        }
    }

    fun resolveThreads(
        prefs: SharedPreferences,
        modelId: String?,
        fallback: Int = defaultCpuThreads(),
    ): Int {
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
    const val DIFFUSION_STEPS_MAX = 100
    const val DIFFUSION_CFG_MIN = 1.0f
    const val DIFFUSION_CFG_MAX = 15.0f

    fun diffusionStepsKey(modelId: String) = "diff_steps_$modelId"

    fun diffusionCfgKey(modelId: String) = "diff_cfg_$modelId"

    fun diffusionSeedKey(modelId: String) = "diff_seed_$modelId"

    fun negativePromptKey(modelId: String) = "diff_neg_$modelId"

    fun defaultStepsForModel(modelId: String?): Int {
        if (modelId != null && isLcmModel(modelId)) return LCM_DIFFUSION_STEPS
        if (modelId != null && isSingleStepModel(modelId)) return 1
        return DEFAULT_DIFFUSION_STEPS
    }

    fun defaultCfgForModel(modelId: String?): Float {
        if (modelId != null && (isSingleStepModel(modelId) || isLcmModel(modelId))) return 1.0f
        return DEFAULT_DIFFUSION_CFG
    }

    fun isSingleStepModel(modelId: String): Boolean {
        val lower = modelId.lowercase()
        return lower.contains("sdxs") || lower.contains("turbo")
    }

    /** LCM distilled models sample in 4 steps at guidance 1 (IMG-01.7). */
    fun isLcmModel(modelId: String): Boolean = modelId.lowercase().contains("lcm")

    const val LCM_DIFFUSION_STEPS = 4

    private fun hubDiffusionSteps(
        prefs: SharedPreferences,
        modelId: String?,
    ): Int {
        val defaultSteps = defaultStepsForModel(modelId)
        if (modelId != null && prefs.contains(diffusionStepsKey(modelId))) {
            return prefs
                .getInt(diffusionStepsKey(modelId), defaultSteps)
                .coerceIn(DIFFUSION_STEPS_MIN, DIFFUSION_STEPS_MAX)
        }
        return defaultSteps
    }

    private fun hubDiffusionCfg(
        prefs: SharedPreferences,
        modelId: String?,
    ): Float {
        val defaultCfg = defaultCfgForModel(modelId)
        if (modelId != null && prefs.contains(diffusionCfgKey(modelId))) {
            return prefs
                .getFloat(diffusionCfgKey(modelId), defaultCfg)
                .coerceIn(DIFFUSION_CFG_MIN, DIFFUSION_CFG_MAX)
        }
        return defaultCfg
    }

    private fun hubDiffusionSeed(
        prefs: SharedPreferences,
        modelId: String?,
    ): Long {
        if (modelId != null && prefs.contains(diffusionSeedKey(modelId))) {
            return prefs.getLong(diffusionSeedKey(modelId), DEFAULT_DIFFUSION_SEED)
        }
        return DEFAULT_DIFFUSION_SEED
    }

    private fun hubNegativePrompt(
        prefs: SharedPreferences,
        modelId: String?,
    ): String {
        if (modelId != null && prefs.contains(negativePromptKey(modelId))) {
            return prefs.getString(negativePromptKey(modelId), DEFAULT_NEGATIVE_PROMPT) ?: DEFAULT_NEGATIVE_PROMPT
        }
        return DEFAULT_NEGATIVE_PROMPT
    }

    /**
     * App request → Hub prefs unless Important! checked (Hub always wins).
     * [requestSteps] 0 / unset = fall through to Hub.
     * Future: User layer sits above App when system user prefs exist.
     */
    fun resolveDiffusionStepsDetailed(
        prefs: SharedPreferences,
        modelId: String?,
        requestSteps: Int = 0,
    ): ResolvedScalar<Int> {
        val important = modelId != null && prefs.getBoolean(diffusionStepsImportantKey(modelId), false)
        val hub = hubDiffusionSteps(prefs, modelId)
        val asked = requestSteps.takeIf { it > 0 }
        return resolveIntDial(hub, asked, important, DIFFUSION_STEPS_MIN, DIFFUSION_STEPS_MAX)
    }

    fun resolveDiffusionSteps(
        prefs: SharedPreferences,
        modelId: String?,
        requestSteps: Int = 0,
    ): Int = resolveDiffusionStepsDetailed(prefs, modelId, requestSteps).value

    fun resolveDiffusionCfgDetailed(
        prefs: SharedPreferences,
        modelId: String?,
        requestCfg: Float = 0f,
    ): ResolvedScalar<Float> {
        val important = modelId != null && prefs.getBoolean(diffusionCfgImportantKey(modelId), false)
        val hub = hubDiffusionCfg(prefs, modelId)
        val asked = requestCfg.takeIf { it > 0f }
        return resolveFloatDial(hub, asked, important, DIFFUSION_CFG_MIN, DIFFUSION_CFG_MAX)
    }

    fun resolveDiffusionCfg(
        prefs: SharedPreferences,
        modelId: String?,
        requestCfg: Float = 0f,
    ): Float = resolveDiffusionCfgDetailed(prefs, modelId, requestCfg).value

    fun resolveDiffusionSeedDetailed(
        prefs: SharedPreferences,
        modelId: String?,
        requestSeed: Long = 0L,
    ): ResolvedScalar<Long> {
        val important = modelId != null && prefs.getBoolean(diffusionSeedImportantKey(modelId), false)
        val hub = hubDiffusionSeed(prefs, modelId)
        val asked = requestSeed.takeIf { it != 0L }
        return resolveLongDial(hub, asked, important)
    }

    fun resolveDiffusionSeed(
        prefs: SharedPreferences,
        modelId: String?,
        requestSeed: Long = 0L,
    ): Long = resolveDiffusionSeedDetailed(prefs, modelId, requestSeed).value

    fun resolveNegativePromptDetailed(
        prefs: SharedPreferences,
        modelId: String?,
        requestNeg: String? = null,
    ): ResolvedScalar<String> {
        val important = modelId != null && prefs.getBoolean(negativePromptImportantKey(modelId), false)
        val hub = hubNegativePrompt(prefs, modelId)
        val asked = requestNeg
        return resolveStringDial(hub, asked, important)
    }

    fun resolveNegativePrompt(
        prefs: SharedPreferences,
        modelId: String?,
        requestNeg: String? = null,
    ): String = resolveNegativePromptDetailed(prefs, modelId, requestNeg).value

    /**
     * IMG-01.2.1: opt-in every-step previews for Inspector/debug.
     * Enabled when Hub Model Tuning toggle is on **or** the request bag sets [requestInspect].
     * Default off (sparse ~20% milestones only). No Important! — either side may enable.
     */
    fun resolveInspectAllSteps(
        prefs: SharedPreferences,
        modelId: String?,
        requestInspect: Boolean = false,
    ): Boolean {
        val hub = modelId != null && prefs.getBoolean(inspectAllStepsKey(modelId), false)
        return hub || requestInspect
    }

    fun resolveGlobalVisionMaxEdge(prefs: SharedPreferences): Int =
        prefs.getInt(KEY_GLOBAL_VISION_MAX_EDGE, DEFAULT_VISION_MAX_EDGE).takeIf { it > 0 } ?: DEFAULT_VISION_MAX_EDGE

    fun saveGlobalVisionMaxEdge(prefs: SharedPreferences, maxEdge: Int) {
        prefs.edit().putInt(KEY_GLOBAL_VISION_MAX_EDGE, maxEdge.coerceAtLeast(256)).apply()
    }

    fun resolveGlobalVisionTokenBudget(prefs: SharedPreferences): Int =
        prefs.getInt(KEY_GLOBAL_VISION_TOKEN_BUDGET, DEFAULT_VISION_TOKEN_BUDGET)
            .takeIf { it > 0 }
            ?.coerceAtMost(MAX_LOCAL_VISION_TOKEN_BUDGET)
            ?: DEFAULT_VISION_TOKEN_BUDGET

    fun saveGlobalVisionTokenBudget(prefs: SharedPreferences, budget: Int) {
        prefs.edit().putInt(KEY_GLOBAL_VISION_TOKEN_BUDGET, budget.coerceIn(1, MAX_LOCAL_VISION_TOKEN_BUDGET)).apply()
    }

    fun resolveGlobalVisionVideoTokenBudget(prefs: SharedPreferences): Int =
        prefs.getInt(KEY_GLOBAL_VISION_VIDEO_TOKEN_BUDGET, DEFAULT_VISION_VIDEO_TOKEN_BUDGET).takeIf { it > 0 }
            ?: DEFAULT_VISION_VIDEO_TOKEN_BUDGET

    fun isVisionMaxEdgeImportant(prefs: SharedPreferences, modelId: String?): Boolean =
        modelId != null && prefs.getBoolean(visionMaxEdgeImportantKey(modelId), false)

    fun isVisionTokenBudgetImportant(prefs: SharedPreferences, modelId: String?): Boolean =
        modelId != null && prefs.getBoolean(visionTokenBudgetImportantKey(modelId), false)

    fun resolveVisionMaxEdge(
        prefs: SharedPreferences,
        modelId: String?,
        defaultEdge: Int = resolveGlobalVisionMaxEdge(prefs),
        appOverride: Int? = null,
    ): Int {
        if (modelId == null) return appOverride ?: defaultEdge
        val hubImportant = prefs.getBoolean(visionMaxEdgeImportantKey(modelId), false)
        val hubValue = if (prefs.contains(visionMaxEdgeKey(modelId))) {
            prefs.getInt(visionMaxEdgeKey(modelId), defaultEdge)
        } else {
            null
        }
        if (hubImportant && hubValue != null) return hubValue
        if (appOverride != null && appOverride > 0) return appOverride
        return hubValue ?: defaultEdge
    }

    fun resolveVisionTokenBudget(
        prefs: SharedPreferences,
        modelId: String?,
        minTokens: Int,
        maxTokens: Int,
        appOverride: Int? = null,
    ): Int {
        val minT = minTokens.coerceAtLeast(1)
        val maxT = minOf(maxTokens, MAX_LOCAL_VISION_TOKEN_BUDGET).coerceAtLeast(minT)
        val globalDefault = resolveGlobalVisionTokenBudget(prefs).coerceIn(minT, maxT)
        if (modelId == null) return (appOverride ?: globalDefault).coerceIn(minT, maxT)
        val hubImportant = isVisionTokenBudgetImportant(prefs, modelId)
        val hubValue = if (prefs.contains(visionTokenBudgetKey(modelId))) {
            prefs.getInt(visionTokenBudgetKey(modelId), globalDefault).coerceIn(minT, maxT)
        } else {
            null
        }
        if (hubImportant && hubValue != null) return hubValue
        if (appOverride != null && appOverride > 0) return appOverride.coerceIn(minT, maxT)
        return hubValue ?: globalDefault
    }

    enum class SystemPromptOverrideMode {
        PREPEND,
        REPLACE,
    }

    data class GlobalSystemPromptPolicy(
        val prompt: String = "",
        val mode: SystemPromptOverrideMode = SystemPromptOverrideMode.PREPEND,
        val important: Boolean = false,
    )

    const val KEY_GLOBAL_SYSTEM_PROMPT = "global_system_prompt"
    const val KEY_GLOBAL_SYSTEM_PROMPT_MODE = "global_system_prompt_mode"
    const val KEY_GLOBAL_SYSTEM_PROMPT_IMPORTANT = "global_system_prompt_important"

    fun loadGlobalSystemPromptPolicy(prefs: SharedPreferences): GlobalSystemPromptPolicy {
        val prompt = prefs.getString(KEY_GLOBAL_SYSTEM_PROMPT, "").orEmpty()
        val modeName = prefs.getString(KEY_GLOBAL_SYSTEM_PROMPT_MODE, null).orEmpty()
        val mode = runCatching { SystemPromptOverrideMode.valueOf(modeName) }
            .getOrDefault(SystemPromptOverrideMode.PREPEND)
        val important = prefs.getBoolean(KEY_GLOBAL_SYSTEM_PROMPT_IMPORTANT, false)
        return GlobalSystemPromptPolicy(prompt = prompt, mode = mode, important = important)
    }

    fun saveGlobalSystemPromptPolicy(
        prefs: SharedPreferences,
        policy: GlobalSystemPromptPolicy,
    ) {
        prefs.edit()
            .putString(KEY_GLOBAL_SYSTEM_PROMPT, policy.prompt)
            .putString(KEY_GLOBAL_SYSTEM_PROMPT_MODE, policy.mode.name)
            .putBoolean(KEY_GLOBAL_SYSTEM_PROMPT_IMPORTANT, policy.important)
            .apply()
    }
}
