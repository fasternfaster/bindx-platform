package org.bindx.runtime.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

const val PENDING_APPROVAL_CERT_HASH = "PENDING_APPROVAL"
const val WEB_API_CLIENT_CERT_HASH = "WEB_API_CLIENT"
const val WEB_API_CLIENT_PACKAGE_PREFIX = "webapi:"

/**
 * Third-party spoke application authorized to bind to BindX.
 */
@Entity(tableName = "authorized_apps", primaryKeys = ["packageName", "certHash"])
data class AuthorizedApp(
    val packageName: String,
    val certHash: String,
    val appName: String,
    val allowedModalities: String, // Comma-delimited: "TEXT_LLM,STT,TTS,VISION"
    val allowWebApi: Boolean = true, // SEC-04.7: Web API Access, allowed by default
    val dailyTokenQuota: Long = 0, // 0 = unlimited / quota disabled by default
    val tokensUsedToday: Long = 0,
    val lastResetTimestamp: Long = System.currentTimeMillis(),
    val expiresAt: Long = 0, // 0 = permanent; > 0 = epoch millis expiration
    val isBlocked: Boolean = false,
) {
    fun isThrottled(): Boolean {
        if (dailyTokenQuota <= 0L) return false
        if (packageName.startsWith("org.bindx.")) return false
        val now = System.currentTimeMillis()
        val oneDayMillis = 24 * 60 * 60 * 1000L
        return if (now - lastResetTimestamp > oneDayMillis) {
            false
        } else {
            tokensUsedToday >= dailyTokenQuota
        }
    }

    fun isExpired(): Boolean = expiresAt > 0 && System.currentTimeMillis() > expiresAt

    fun allowsModality(modality: String): Boolean = allowedModalities.split(",").map { it.trim() }.contains(modality)

    /** `0` is no daily cap. */
    fun dailyQuotaLabel(): String = if (dailyTokenQuota <= 0L) "Unlimited" else "$dailyTokenQuota tokens"

    fun isPendingApproval(): Boolean = certHash == PENDING_APPROVAL_CERT_HASH

    fun isWebApiClient(): Boolean = certHash == WEB_API_CLIENT_CERT_HASH || packageName.startsWith(WEB_API_CLIENT_PACKAGE_PREFIX)
}

/**
 * Local AI model discovered from the user's SAF document folder.
 */
@Entity(tableName = "local_models")
data class LocalModelEntity(
    @PrimaryKey val modelId: String,
    val displayName: String,
    val modality: String, // Primary routing capability: TEXT_LLM, STT, TTS, VISION, â€¦
    val tier: String, // NANO, SMALL, MEDIUM, LARGE
    val contextWindow: Int,
    val fileUriString: String,
    val sizeBytes: Long,
    val isAvailable: Boolean = true,
    val pairedProjectorUriString: String? = null,
    val hasSidecar: Boolean = false,
    /** Optional comma-separated modalities from sidecar for multi-chip UI (Any â†” Any / extras). Primary [modality] still routes. */
    val modalitiesCsv: String = "",
    /** Sibling MTP speculative decoding draft model (e.g. mtp-gemma-*.gguf). */
    val pairedDraftModelUriString: String? = null,
    /** Why the scan could not make this model usable (e.g. a folder with two mmproj files); null when it can load. */
    val classificationError: String? = null,
    /** The model's own sampling defaults from its GGUF header (`general.sampling.temp` / `.top_k`); null when absent. */
    val defaultTemperature: Float? = null,
    val defaultTopK: Int? = null,
    /** Whether this model routes across external Web API / Cloud endpoints (AST-05.10.4). */
    val isCloud: Boolean = false,
    /** External Web API provider / author name (e.g. OpenAI, Anthropic, OpenRouter, LM Studio). */
    val providerName: String = "",
    /** Web API protocol name (OPENAI_CHAT, OPENAI_RESPONSES, ANTHROPIC_MESSAGES, GEMINI); blank for local models. */
    val apiProtocol: String = "",
    /** Whether the Web API model supports a reasoning/thinking budget. */
    val supportsReasoning: Boolean = false,
    /** Multi-tier source that resolved this model's modality (API_SCHEMA, HF_HUB, KNOWN_REGISTRY, DEFAULT_TEXT, USER_OVERRIDE). */
    val modalitySource: String = "",
    /** Provider model list reported llama.cpp streaming audio (`architecture.audio_stream`). */
    val liveSpeechIn: Boolean = false,
    /** Tri-state thinking/reasoning capability from template or API metadata; null when unknown. */
    val canThink: Boolean? = null,
    /** Model family / architecture parsed from weight headers (e.g. gemma4, qwen2, lfm3); not duplicated in bindx.json. */
    val family: String = "",
)

/**
 * Historical audit log of all inference requests and responses.
 * User-configurable retention allows full text or metadata-only.
 */
@Entity(tableName = "inference_audit_logs")
data class InferenceAuditLog(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val requestId: String,
    val sessionId: String = "",
    val packageName: String,
    val appName: String,
    val modality: String,
    val promptText: String?, // Null if user opted for privacy-first metadata-only logging
    val responseText: String?, // Null if metadata-only
    val systemPrompt: String? = null,
    val promptTokens: Int,
    val completionTokens: Int,
    val routeUsed: String, // LOCAL_NPU, LOCAL_CPU, CLOUD_GATEWAY
    val durationMs: Long,
    val timestamp: Long = System.currentTimeMillis(),
    /**
     * JSON bag of applied (resolved) inference settings for Inspector disclosure.
     * Image turns: [AppliedImageGenSettings] (INSP-06). Null for non-image rows.
     */
    val appliedParamsJson: String? = null,
    /**
     * Optional file:// URI to daemon-cached request attachment (e.g. Lane 3 SharedMemory frame).
     * Stored in attachment_cache/req_<requestId>.jpg under 14-day retention (INSP-02.2, INSP-02.2.1).
     */
    val attachmentUri: String? = null,
    /**
     * `file://` URI of the WAV this row produced or consumed: synthesized output for TTS,
     * retained mic input for STT (only when Keep user voice is on). Null when no audio is kept.
     * Inspector replay and audit deletion read this column, never `responseText`/`promptText`.
     */
    val audioUri: String? = null,
    /** Size in bytes of the WAV behind [audioUri]. Null when [audioUri] is null. */
    val audioBytes: Long? = null,
    /**
     * `file://` URI of the generated image PNG for image-output turns (`TEXT_TO_IMAGE` / `IMAGE_EDIT`).
     * Inspector rendering and audit deletion read this column instead of scanning `responseText` for `file://`.
     */
    val imageUri: String? = null,
    /** Canonical id of the session this turn forked from. Null on a trunk. */
    val parentSessionId: String? = null,
    /** Client branch token, stored trimmed and not namespaced. Null on a trunk. */
    val branchId: String? = null,
    /** OpenAI-style JSON array of tool/skill definitions offered to the model for this turn. */
    val toolsJson: String? = null,
)

/** Lifecycle status for [RecipeWishlistEntity] rows (AST-04.2). */
object WishlistStatus {
    const val UNMET = "UNMET"
    const val MET = "MET"
    const val WISHLISTED = "WISHLISTED"
    const val DISMISSED = "DISMISSED"
}

/**
 * Persistent BindX Service Recipe Wishlist entry (AST-04.2).
 * Keyed by `(packageName, groupId)` so repeated batched recipe registrations update cleanly
 * while preserving user `WISHLISTED` / `DISMISSED` decisions.
 */
@Entity(
    tableName = "recipe_wishlist",
    primaryKeys = ["packageName", "groupId"],
)
data class RecipeWishlistEntity(
    val packageName: String,
    val callingAppName: String,
    val groupId: String,
    val requiredModality: String,
    val minTier: String = "NANO",
    val minContext: Int = 0,
    val maxSizeBytes: Long = 0L,
    val family: String = "",
    val testedModelIdsCsv: String = "",
    val purpose: String = "",
    val status: String = WishlistStatus.UNMET,
    val matchedModelId: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
)
