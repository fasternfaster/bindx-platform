package org.bindx.chat.ui.components

/** One installed model as Spoke shows it (pipeline slots and pick lists). */
data class ModelOption(
    val id: String,
    val name: String,
    val modality: String,
    val tier: String,
    val sizeText: String,
    val isCurrent: Boolean = false,
    val isCloud: Boolean = false,
    val note: String = "On-Device • Offline",
    val sizeBytes: Long = 0L,
    val contextWindow: Int = 0,
    val format: String = "",
    val modalitiesCsv: String = "",
    val maxImageEdge: Int = 1024,
    val visionPatchPx: Int = 0,
    val visionMinTokens: Int = 0,
    val visionMaxTokens: Int = 0,
    val visionTokenBudget: Int = 0,
    val visionTokenBudgetImportant: Boolean = false,
    val visionMaxEdgeImportant: Boolean = false,
    val visionVideoTokenBudget: Int = 0,
    /** For STT: streaming | batch | empty (platform). */
    val sttMode: String = "",
    val voices: List<String> = emptyList(),
    /** Resolved active acceleration backend ("GPU", "NPU", "CPU") from the daemon (`AST-05.3.2`). */
    val acceleration: String = "",
    val isAvailable: Boolean = true,
    val classificationError: String? = null,
    val providerName: String = "",
    /** Modalities this model is the stored favorite for. Empty when it is not. */
    val favoriteModalities: String = "",
    /** Known tool-call capability. Null while that fact is still unknown. */
    val canCallTools: Boolean? = null,
    /** Known thinking/reasoning capability for local templates. Null when unknown or cloud-governed. */
    val canThink: Boolean? = null,
    /** Whether Hub tuning currently has thinking enabled (tier != OFF) for this model. */
    val hubThinkingEnabled: Boolean = true,
    /** Whether Hub tuning has thinking set to Off and locked with Important!. */
    val hubThinkingLockedOff: Boolean = false,
    /** Currently loaded context window length reported by the daemon, or 0 when not loaded. */
    val loadedContextWindow: Int = 0,
    /** Whether Grow-To-Ceiling context scaling is active for this model. */
    val growContext: Boolean = false,
    /** Server-declared supported reasoning effort levels (e.g. `low`, `high`, `xhigh`), empty when unconstrained. */
    val supportedReasoningEfforts: List<String> = emptyList(),
)
