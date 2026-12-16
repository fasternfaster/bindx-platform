package org.bindx.runtime.common.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.common.R

/** White: the multimodal colour (badge, outline, parking border), never a single modality's colour. */
val MultimodalWhite = Color(0xFFF5F5F5)

/** Canonical modality tags shared by Hub, Manager and Spoke lists (EPIC_MULTIMODAL_UX). */
object ModalityTags {
    val ORDER = listOf("TEXT_LLM", "VISION", "VIDEO", "STT", "TTS", "TEXT_TO_IMAGE", "IMAGE_EDIT", "EMBEDDINGS")

    enum class ModalityStatus {
        CONFIRMED,
        UNCONFIRMED,
        FAILED,
    }

    fun statusOf(raw: String): ModalityStatus {
        val trimmed = raw.trim()
        return when {
            trimmed.endsWith("?") || trimmed.contains(":UNCONFIRMED", ignoreCase = true) -> ModalityStatus.UNCONFIRMED
            trimmed.endsWith("✗") || trimmed.endsWith("!") || trimmed.contains(":FAILED", ignoreCase = true) -> ModalityStatus.FAILED
            else -> ModalityStatus.CONFIRMED
        }
    }

    fun statuses(primary: String, modalitiesCsv: String = ""): Map<String, ModalityStatus> {
        val result = mutableMapOf<String, ModalityStatus>()
        (listOf(primary) + modalitiesCsv.split(',', ';', '|')).forEach { token ->
            val clean = token.trim()
            if (clean.isNotBlank()) {
                val canon = canonical(clean)
                if (canon != null) {
                    val status = statusOf(clean)
                    val existing = result[canon]
                    if (existing == null || existing == ModalityStatus.CONFIRMED) {
                        result[canon] = status
                    } else if (existing == ModalityStatus.UNCONFIRMED && status == ModalityStatus.FAILED) {
                        result[canon] = status
                    }
                }
            }
        }
        return result
    }

    fun canonical(raw: String): String? {
        val clean = raw.trim().removeSuffix("?").removeSuffix("✗").removeSuffix("!").substringBefore(":")
        return when (clean.uppercase().replace('-', '_').replace(' ', '_')) {
            "TEXT_LLM", "TEXT", "LLM", "TEXT_GENERATION" -> "TEXT_LLM"
            "VISION", "IMAGE_TEXT_TO_TEXT", "IMAGE_TO_TEXT", "VISUAL_QUESTION_ANSWERING", "IMAGE" -> "VISION"
            "VIDEO" -> "VIDEO"
            "STT", "AUTOMATIC_SPEECH_RECOGNITION", "SPEECH_TO_TEXT", "ASR", "AUDIO", "SPEECH" -> "STT"
            "TTS", "TEXT_TO_SPEECH", "TEXT_TO_AUDIO" -> "TTS"
            "TEXT_TO_IMAGE", "IMAGE_GENERATION", "IMAGE_GEN", "SD", "DIFFUSION" -> "TEXT_TO_IMAGE"
            "IMAGE_EDIT", "INPAINT", "IMAGE_INPAINT", "IMG_EDIT" -> "IMAGE_EDIT"
            "EMBEDDINGS", "FEATURE_EXTRACTION" -> "EMBEDDINGS"
            else -> null
        }
    }

    /**
     * Every modality of a model, in [ORDER].
     * A bare MULTIMODAL tag means text + vision. Beside real modalities it does not add vision.
     */
    fun of(primary: String, modalitiesCsv: String = ""): List<String> {
        val parts = (listOf(primary) + modalitiesCsv.split(',', ';', '|'))
            .map { it.trim() }
            .filter { it.isNotBlank() }
        val expanded = if (parts.isNotEmpty() && parts.all { it.equals("MULTIMODAL", ignoreCase = true) }) {
            listOf("TEXT_LLM", "VISION")
        } else {
            parts.filterNot { it.equals("MULTIMODAL", ignoreCase = true) }
        }
        return expanded.mapNotNull { canonical(it) }.distinct().sortedBy { ORDER.indexOf(it) }
    }

    fun isMultimodal(primary: String, modalitiesCsv: String = ""): Boolean = of(primary, modalitiesCsv).size > 1
}

/** One filter chip. A multimodal model matches every one of its modalities and [MULTIMODAL]. */
enum class ModalityFilter(val label: String, val tag: String?, val color: Color) {
    ALL("All", null, Color(0xFFB0BEC5)),
    MULTIMODAL("Multimodal", null, MultimodalWhite),
    TEXT("Text", "TEXT_LLM", Color(0xFFFFB74D)),
    VISION("Vision", "VISION", Color(0xFFB39DDB)),
    VIDEO("Video", "VIDEO", Color(0xFFF97316)),
    STT("STT", "STT", Color(0xFF64B5F6)),
    TTS("TTS", "TTS", Color(0xFF4DD0A7)),
    IMAGE_GEN("Image Gen", "TEXT_TO_IMAGE", Color(0xFFF06292)),
    IMAGE_EDIT("Img Edit", "IMAGE_EDIT", Color(0xFFFF8A65)),
    EMBEDDINGS("Embed", "EMBEDDINGS", Color(0xFF06B6D4)),

    /** Filter only. Not a pipeline modality and not a parking slot (AST-05.4.3). */
    TOOLS("Tools", null, Color(0xFF80D8FF)),
    ;

    fun matches(tags: List<String>): Boolean = when (this) {
        ALL -> true
        MULTIMODAL -> tags.size > 1
        TOOLS -> false
        else -> tag in tags
    }

    /** Tools keeps a row only when its tool capability is known and true. */
    fun matchesKeys(keys: ModelListKeys): Boolean = when (this) {
        TOOLS -> keys.canCallTools == true
        else -> matches(keys.tags)
    }
}

enum class ModelSort(val label: String) {
    NAME("A-Z"),
    MODALITY("Modality"),
    SIZE("Size"),
    FORMAT("Format"),
    TIER("Tier"),
    ;

    fun next(): ModelSort = when (this) {
        MODALITY -> NAME
        NAME -> SIZE
        SIZE -> FORMAT
        FORMAT -> MODALITY
        TIER -> MODALITY
    }
}

/** Hardware backend filter chip on the Models tab and Manager Catalog (`AST-05.3.2`). */
enum class HardwareBackendFilter(val label: String, val color: Color) {
    ALL("All HW", Color(0xFFB0BEC5)),
    NPU_READY("NPU Ready", Color(0xFFB388FF)),
    GPU("GPU", Color(0xFF00E5FF)),
    CPU("CPU", Color(0xFF81C784)),
    ;

    fun matches(backendTags: Set<HardwareBackendFilter>): Boolean = when (this) {
        ALL -> true
        else -> this in backendTags
    }
}

/** Hierarchical filter categories in the "Show: All" / "Showing: ..." menu (`AST-05.3.2`). */
enum class FilterCategory(val title: String) {
    MODALITY("Modality"),
    TIER("Tier"),
    FORMAT("Format"),
    ACCEL_CAPABILITY("Accel Capability"),
    CURRENT_ACCEL("Current Accel"),
}

/** A single selectable filter value inside a [FilterCategory]. */
data class ModelFilterChip(
    val category: FilterCategory,
    val id: String,
    val label: String,
    val color: Color,
) {
    fun serializedKey(): String = "${category.name}:$id"

    companion object {
        fun fromModality(f: ModalityFilter): ModelFilterChip = ModelFilterChip(
            category = FilterCategory.MODALITY,
            id = f.name,
            label = f.label,
            color = f.color,
        )

        fun fromHardware(hw: HardwareBackendFilter): ModelFilterChip = ModelFilterChip(
            category = FilterCategory.ACCEL_CAPABILITY,
            id = hw.name,
            label = hw.label,
            color = hw.color,
        )
    }
}

val TIER_ORDER = listOf("Nano", "Small", "Medium", "Large", "System")
val FORMAT_ORDER = listOf("GGUF", "LiteRT", "ONNX", "GGML", "QNN", "Safetensors", "BIN", "Platform")
val CURRENT_ACCEL_ORDER = listOf("NPU", "GPU", "CPU")

fun normalizeTierFilterLabel(raw: String): String = when (raw.trim().lowercase()) {
    "nano", "tiny", "micro", "t1", "tier 1" -> "Nano"
    "small", "standard", "t2", "tier 2" -> "Small"
    "medium", "t3", "tier 3" -> "Medium"
    "large", "xlarge", "flagship", "t4", "tier 4" -> "Large"
    "system", "platform" -> "System"
    else -> raw.trim().replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
}

fun normalizeFormatFilterLabel(raw: String): String = when (raw.trim().uppercase()) {
    "GGUF" -> "GGUF"
    "LITERT", "TFLITE" -> "LiteRT"
    "ONNX" -> "ONNX"
    "GGML" -> "GGML"
    "QNN" -> "QNN"
    "SAFETENSORS" -> "Safetensors"
    "PLATFORM" -> "Platform"
    "BIN" -> "BIN"
    else -> raw.trim()
}

fun normalizeCurrentAccelLabel(raw: String): String {
    val u = raw.trim().uppercase()
    return when {
        u.contains("NPU") || u.contains("HTP") || u.contains("QNN") -> "NPU"
        u.contains("GPU") || u.contains("VULKAN") || u.contains("OPENCL") -> "GPU"
        u.contains("CPU") || u.contains("XNNPACK") -> "CPU"
        else -> ""
    }
}

/** Resolves a default active backend ("NPU", "GPU", or "CPU") when no daemon override is present. */
fun resolveDefaultCurrentAccel(
    uriOrPath: String,
    modality: String? = null,
    format: String? = null,
    explicitAccel: String? = null,
): String {
    val explicit = normalizeCurrentAccelLabel(explicitAccel.orEmpty())
    if (explicit.isNotEmpty()) return explicit
    val backendTags = detectHardwareBackendTags(uriOrPath, modality, format, explicitAccel)
    val clean = uriOrPath.lowercase().substringBefore('?').substringBefore('#').trimEnd('/')
    val fmt = format?.trim()?.uppercase().orEmpty()
    val isQnnOrLiteRt = fmt in setOf("QNN", "LITERT", "TFLITE") ||
        clean.endsWith(".litertlm") || clean.endsWith(".tflite") ||
        clean.endsWith(".serialized.bin") || clean.contains("qnn") || clean.contains("htp")
    return when {
        HardwareBackendFilter.NPU_READY in backendTags && isQnnOrLiteRt -> "NPU"
        HardwareBackendFilter.GPU in backendTags -> "GPU"
        else -> "CPU"
    }
}

/**
 * Hardware backends a model asset can run on or is currently targeting (`AST-05.3.2`).
 * - NPU Ready: `.litertlm` / `.tflite`, QNN `.serialized.bin` / `genie_config.json`, NPU-dedicated diffusion,
 *   or an active/configured NPU target.
 * - GPU: LiteRT or GGUF text/vision models, or an active/configured GPU target.
 * - CPU: any non-NPU-dedicated model (GGUF, LiteRT, ONNX, GGML), or an active/configured CPU target.
 */
fun detectHardwareBackendTags(
    uriOrPath: String,
    modality: String? = null,
    format: String? = null,
    activeOrPreferredBackend: String? = null,
): Set<HardwareBackendFilter> {
    val clean = uriOrPath.lowercase().substringBefore('?').substringBefore('#').trimEnd('/')
    val fmt = format?.trim()?.uppercase().orEmpty()
    val mod = modality?.trim()?.uppercase().orEmpty()
    val backend = activeOrPreferredBackend?.trim()?.uppercase().orEmpty()

    val isNpuDedicatedImage = mod in setOf("TEXT_TO_IMAGE", "IMAGE_GENERATION", "IMAGE_DIFFUSION", "IMAGE_EDIT") &&
        (clean.contains("qnn") || clean.contains("htp") || clean.contains("sm8") || clean.endsWith(".bin") || fmt == "QNN")

    val isLiteRt = fmt == "LITERT" || fmt == "TFLITE" || clean.endsWith(".litertlm") || clean.endsWith(".tflite")
    val isQnnBin = fmt == "QNN" ||
        clean.endsWith(".serialized.bin") ||
        clean.endsWith("genie_config.json") ||
        clean.contains("geniex") ||
        clean.contains("qairt")
    val isGguf = fmt == "GGUF" || clean.endsWith(".gguf")
    val isLlmOrVision = mod.isEmpty() || mod in setOf("TEXT_LLM", "TEXT", "LLM", "VISION", "MULTIMODAL")

    return buildSet {
        if (isLiteRt || isQnnBin || isNpuDedicatedImage || backend.contains("NPU")) {
            add(HardwareBackendFilter.NPU_READY)
        }
        if ((isLlmOrVision && (isGguf || isLiteRt)) || backend.contains("GPU")) {
            add(HardwareBackendFilter.GPU)
        }
        if ((!isNpuDedicatedImage && !isQnnBin) || backend.contains("CPU")) {
            add(HardwareBackendFilter.CPU)
        }
    }
}

/** Non-ALL hardware backend chips that match at least one model in the list (`AST-05.3.2`). */
fun availableHardwareBackendFilters(backendTagSets: List<Set<HardwareBackendFilter>>): List<HardwareBackendFilter> = HardwareBackendFilter.entries.filter { f -> f != HardwareBackendFilter.ALL && backendTagSets.any { f.matches(it) } }

/** What a list row exposes for filtering and sorting. */
data class ModelListKeys(
    val tags: List<String>,
    val name: String,
    val sizeBytes: Long = 0L,
    val format: String = "",
    val backendTags: Set<HardwareBackendFilter> = emptySet(),
    val tier: String = "",
    val currentAccel: String = "",
    /** Extra text the name field matches, such as a raw model id. Blank uses [name] only. */
    val searchText: String = "",
    /** Web API row. Local files stay false, so the origin button stays hidden. */
    val isWebApi: Boolean = false,
    /** Latest liveness check succeeded with no error. Ignored unless [isWebApi]. */
    val webApiConnected: Boolean = false,
    /** Known tool-call capability. Null is still unknown and does not match Tools. */
    val canCallTools: Boolean? = null,
) {
    fun nameHaystack(): String = searchText.ifBlank { name }
}

/** Origin cycle beside the filter summary (`AST-05.3.5`). [label] is the button text. */
enum class ModelOriginCycle(val label: String) {
    ALL("Local/API"),
    LOCAL("Local"),
    API("API"),
    API_UP("API up"),
    ;

    fun next(apiOnly: Boolean = false): ModelOriginCycle = if (apiOnly) {
        if (this == API) API_UP else API
    } else {
        when (this) {
            ALL -> LOCAL
            LOCAL -> API
            API -> API_UP
            API_UP -> ALL
        }
    }
}

/**
 * Latest liveness check succeeded with no error.
 * A blank error is no error. A check still running, or a missing check, is not success.
 */
fun webApiLivenessSucceeded(isAvailable: Boolean, error: String?): Boolean =
    isAvailable && error.isNullOrBlank()

/** `All` keeps every row. `Local` drops Web API rows. `API` keeps Web API rows. `API up` keeps connected ones. */
fun matchesOriginCycle(cycle: ModelOriginCycle, isWebApi: Boolean, connected: Boolean): Boolean = when (cycle) {
    ModelOriginCycle.ALL -> true
    ModelOriginCycle.LOCAL -> !isWebApi
    ModelOriginCycle.API -> isWebApi
    ModelOriginCycle.API_UP -> isWebApi && connected
}

/**
 * The origin button is shown when the list contains a Web API row or when the origin cycle is
 * currently narrowed (so the user can always cycle back to the default if Web API rows disappear).
 */
fun showsOriginCycleButton(
    webApiFlags: Iterable<Boolean>,
    originNarrowed: Boolean = false,
): Boolean = originNarrowed || webApiFlags.any { it }

/** Blank query matches every row. Otherwise [haystack] must contain the trimmed query, ignoring case. */
fun matchesNameQuery(haystack: String, query: String): Boolean {
    val needle = query.trim()
    if (needle.isEmpty()) return true
    return haystack.contains(needle, ignoreCase = true)
}

/** Whether [keys] satisfies a single [ModelFilterChip]. */
fun matchesFilterChip(keys: ModelListKeys, chip: ModelFilterChip): Boolean = when (chip.category) {
    FilterCategory.MODALITY -> runCatching { ModalityFilter.valueOf(chip.id) }.getOrNull()?.matchesKeys(keys) ?: false
    FilterCategory.TIER -> normalizeTierFilterLabel(keys.tier).equals(chip.id, ignoreCase = true)
    FilterCategory.FORMAT -> normalizeFormatFilterLabel(keys.format).equals(chip.id, ignoreCase = true)
    FilterCategory.ACCEL_CAPABILITY -> runCatching { HardwareBackendFilter.valueOf(chip.id) }.getOrNull()?.matches(keys.backendTags) ?: false
    FilterCategory.CURRENT_ACCEL -> normalizeCurrentAccelLabel(keys.currentAccel).equals(chip.id, ignoreCase = true)
}

/** Builds the hierarchical map of available [ModelFilterChip] options per [FilterCategory] for [keyedItems]. */
fun availableHierarchicalFilters(
    keyedItems: List<ModelListKeys>,
    allowedModalities: List<ModalityFilter>? = null,
): Map<FilterCategory, List<ModelFilterChip>> {
    val modalityChips = ModalityFilter.entries
        .filter { f ->
            f != ModalityFilter.ALL &&
                (allowedModalities == null || f in allowedModalities) &&
                keyedItems.any { f.matchesKeys(it) }
        }
        .map { ModelFilterChip.fromModality(it) }

    val presentTiers = keyedItems.map { normalizeTierFilterLabel(it.tier) }.filter { it.isNotBlank() }.toSet()
    val tierChips = (TIER_ORDER.filter { it in presentTiers } + (presentTiers - TIER_ORDER.toSet()).sorted())
        .map { t -> ModelFilterChip(FilterCategory.TIER, t, t, Color(0xFF90A4AE)) }

    val presentFormats = keyedItems.map { normalizeFormatFilterLabel(it.format) }.filter { it.isNotBlank() }.toSet()
    val formatChips = (FORMAT_ORDER.filter { it in presentFormats } + (presentFormats - FORMAT_ORDER.toSet()).sorted())
        .map { fmt -> ModelFilterChip(FilterCategory.FORMAT, fmt, fmt, Color(0xFF78909C)) }

    val accelCapChips = availableHardwareBackendFilters(keyedItems.map { it.backendTags })
        .map { ModelFilterChip.fromHardware(it) }

    val presentCurrentAccels = keyedItems.map { normalizeCurrentAccelLabel(it.currentAccel) }.filter { it.isNotBlank() }.toSet()
    val currentAccelChips = CURRENT_ACCEL_ORDER.filter { it in presentCurrentAccels }.map { acc ->
        val color = when (acc) {
            "NPU" -> Color(0xFFB388FF)
            "GPU" -> Color(0xFF00E5FF)
            else -> Color(0xFF81C784)
        }
        ModelFilterChip(FilterCategory.CURRENT_ACCEL, acc, acc, color)
    }

    return buildMap {
        if (modalityChips.isNotEmpty()) put(FilterCategory.MODALITY, modalityChips)
        if (tierChips.isNotEmpty()) put(FilterCategory.TIER, tierChips)
        if (formatChips.isNotEmpty()) put(FilterCategory.FORMAT, formatChips)
        if (accelCapChips.isNotEmpty()) put(FilterCategory.ACCEL_CAPABILITY, accelCapChips)
        if (currentAccelChips.isNotEmpty()) put(FilterCategory.CURRENT_ACCEL, currentAccelChips)
    }
}

/**
 * Filter then sort. MODALITY: multimodal models first, then by first modality in [ModalityTags.ORDER],
 * then file size descending (`AST-05.3.1`), then name.
 * NAME: case-insensitive. SIZE: smallest first, then name. FORMAT: case-insensitive format, then size descending, then name.
 * TIER: tier level ascending, then size descending, then name.
 * When [sortAscending] is false, the sort order is reversed.
 */
fun <T> filterAndSortModels(
    items: List<T>,
    filter: ModalityFilter,
    sort: ModelSort,
    keys: (T) -> ModelListKeys,
    hardwareFilter: HardwareBackendFilter = HardwareBackendFilter.ALL,
    sortAscending: Boolean = true,
): List<T> {
    val keyed = items
        .map { it to keys(it) }
        .filter { (_, k) -> filter.matchesKeys(k) && hardwareFilter.matches(k.backendTags) }
    val byName = compareBy<Pair<T, ModelListKeys>> { it.second.name.lowercase() }
    val bySizeDesc = compareByDescending<Pair<T, ModelListKeys>> { it.second.sizeBytes }
    val comparator: Comparator<Pair<T, ModelListKeys>> = when (sort) {
        ModelSort.MODALITY -> compareBy<Pair<T, ModelListKeys>>(
            { if (it.second.tags.size > 1) 0 else 1 },
            { it.second.tags.firstOrNull()?.let { t -> ModalityTags.ORDER.indexOf(t) } ?: Int.MAX_VALUE },
        ).then(bySizeDesc).then(byName)

        ModelSort.NAME -> byName

        ModelSort.SIZE -> compareBy<Pair<T, ModelListKeys>> { it.second.sizeBytes }.then(byName)

        ModelSort.FORMAT -> compareBy<Pair<T, ModelListKeys>> { it.second.format.lowercase().ifEmpty { "\uFFFF" } }
            .then(bySizeDesc)
            .then(byName)

        ModelSort.TIER -> compareBy<Pair<T, ModelListKeys>> { modelTierLevel(it.second.tier.ifBlank { "small" }) }
            .then(bySizeDesc)
            .then(byName)
    }
    val effectiveComparator = if (sortAscending) comparator else comparator.reversed()
    return keyed.sortedWith(effectiveComparator).map { it.first }
}

/** Models that match every filter in [filters] (AND), then sorted as above. An empty set keeps every model. */
fun <T> filterAndSortModels(
    items: List<T>,
    filters: Set<ModalityFilter>,
    sort: ModelSort,
    keys: (T) -> ModelListKeys,
    hardwareFilter: HardwareBackendFilter = HardwareBackendFilter.ALL,
    sortAscending: Boolean = true,
): List<T> {
    val matching = items.filter { item ->
        val k = keys(item)
        filters.all { it.matchesKeys(k) } && hardwareFilter.matches(k.backendTags)
    }
    return filterAndSortModels(matching, ModalityFilter.ALL, sort, keys, HardwareBackendFilter.ALL, sortAscending)
}

/**
 * Filters [items] using the full hierarchical [state] (all active category chips + legacy modality/hardware fields)
 * and sorts according to [ModalityListState.sort] and [ModalityListState.sortAscending].
 */
fun <T> filterAndSortModels(
    items: List<T>,
    state: ModalityListState,
    keys: (T) -> ModelListKeys,
    availableModalities: List<ModalityFilter>? = null,
    requiredModalities: Set<ModalityFilter> = emptySet(),
): List<T> {
    val keyedAll = items.map { keys(it) }
    val catalogMap = availableHierarchicalFilters(keyedAll, availableModalities)
    val validChipKeys = catalogMap.values.flatten().map { it.serializedKey() }.toSet()
    val activeChips = state.activeChips.filter { it.serializedKey() in validChipKeys }

    val matching = items.filter { item ->
        val k = keys(item)
        if (!matchesNameQuery(k.nameHaystack(), state.nameQuery)) return@filter false
        if (!matchesOriginCycle(state.origin, k.isWebApi, k.webApiConnected)) return@filter false
        val modalityMatch = if (requiredModalities.isEmpty()) {
            val f = if (availableModalities != null) state.filterIn(availableModalities) else state.filter
            f.matchesKeys(k) && state.extra.all { it.matchesKeys(k) }
        } else {
            val extras = if (availableModalities != null) state.extraIn(availableModalities, requiredModalities) else state.extra
            extras.all { it.matchesKeys(k) }
        }
        val hwMatch = state.hardwareFilter.matches(k.backendTags)
        val chipsMatch = activeChips.all { chip -> matchesFilterChip(k, chip) }
        modalityMatch && hwMatch && chipsMatch
    }
    return filterAndSortModels(
        items = matching,
        filter = ModalityFilter.ALL,
        sort = state.sort,
        keys = keys,
        hardwareFilter = HardwareBackendFilter.ALL,
        sortAscending = state.sortAscending,
    )
}

/** "1.2 GB" / "500 MB" / "60MB" -> bytes, for catalogs that only carry display text. Unparseable -> 0. */
fun sizeTextToBytes(text: String): Long {
    val m = Regex("([0-9]+(?:\\.[0-9]+)?)\\s*([KMGT]?)B", RegexOption.IGNORE_CASE).find(text) ?: return 0L
    val n = m.groupValues[1].toDoubleOrNull() ?: return 0L
    val mult = when (m.groupValues[2].uppercase()) {
        "K" -> 1L shl 10
        "M" -> 1L shl 20
        "G" -> 1L shl 30
        "T" -> 1L shl 40
        else -> 1L
    }
    return (n * mult).toLong()
}

/** ALL plus every filter that matches at least one model, so the bar never offers an empty filter. */
fun availableModalityFilters(tags: List<List<String>>): List<ModalityFilter> = ModalityFilter.entries.filter { f -> f == ModalityFilter.ALL || tags.any { f.matches(it) } }

/** Same bar, plus Tools when a row is known able to call tools. */
fun availableModalityFiltersOf(keys: List<ModelListKeys>): List<ModalityFilter> {
    val base = availableModalityFilters(keys.map { it.tags })
    return if (keys.any { it.canCallTools == true }) base + ModalityFilter.TOOLS else base
}

/** Name, user chip, or origin cycle. A blank or whitespace name is not a narrow (`AST-05.3.4`). */
fun modelListIsNarrowed(
    nameQuery: String,
    chipSelected: Boolean,
    originNarrowed: Boolean = false,
): Boolean = nameQuery.isNotBlank() || chipSelected || originNarrowed

/**
 * `Title(M)` when nothing narrows the list, otherwise `Title(N of M)`.
 * No space before `(`. [total] is the row count before the name field, the chips, and the origin cycle.
 * [shown] is the rows still shown. [originNarrowed] is the origin cycle when it is not `All`.
 */
fun formatModelListCount(
    title: String,
    total: Int,
    shown: Int,
    nameQuery: String = "",
    chipSelected: Boolean = false,
    originNarrowed: Boolean = false,
): String {
    val suffix = if (modelListIsNarrowed(nameQuery, chipSelected, originNarrowed)) "($shown of $total)" else "($total)"
    return title + suffix
}

/** Closed filter summary (`AST-05.3.4`): `"Show: All"`, or `"N of M"` while a name, chip, or origin narrows the list. */
fun formatFilterButtonSummary(
    total: Int,
    shown: Int,
    nameQuery: String = "",
    chipSelected: Boolean = false,
    originNarrowed: Boolean = false,
): String = if (modelListIsNarrowed(nameQuery, chipSelected, originNarrowed)) "$shown of $total" else "Show: All"

/** Formats the sort button label with direction arrow (`↑` ascending, `↓` descending). */
fun formatSortButtonLabel(sort: ModelSort, ascending: Boolean = true): String {
    val arrow = if (ascending) "\u2191" else "\u2193"
    val keyLabel = if (sort == ModelSort.NAME && !ascending) "Z-A" else sort.label
    return "Sort: $keyLabel $arrow"
}

/** Hoisted filter + sort selection, saved across configuration changes. */
class ModalityListState(
    filter: ModalityFilter = ModalityFilter.ALL,
    sort: ModelSort = ModelSort.MODALITY,
    extra: Set<ModalityFilter> = emptySet(),
    hardwareFilter: HardwareBackendFilter = HardwareBackendFilter.ALL,
    sortAscending: Boolean = true,
    activeChips: List<ModelFilterChip> = emptyList(),
    nameQuery: String = "",
    val apiOnly: Boolean = false,
    origin: ModelOriginCycle = if (apiOnly) ModelOriginCycle.API else ModelOriginCycle.ALL,
) {
    var filter by mutableStateOf(filter)
    var sort by mutableStateOf(sort)

    /** Substring matched against each row's name. Blank keeps every name. */
    var nameQuery by mutableStateOf(nameQuery)

    /** `All`, `Local`, `API`, or `API up`. [resetFilters] does not change this. */
    var origin by mutableStateOf(origin)

    /** True when the cycle is narrowed beyond its default (`API` when [apiOnly], otherwise `All`). */
    fun isOriginNarrowed(): Boolean = if (apiOnly) origin != ModelOriginCycle.API else origin != ModelOriginCycle.ALL

    fun cycleOrigin() {
        origin = origin.next(apiOnly)
    }

    /** Chips the user added on top of locked ([ModalityFilterBar] `required`) chips; AND-ed together. */
    var extra by mutableStateOf(extra)

    /** Selected hardware backend chip (`NPU Ready`, `GPU`, `CPU`), or `ALL` when none is active (`AST-05.3.2`). */
    var hardwareFilter by mutableStateOf(hardwareFilter)

    /** Ascending (`true`, `↑`) vs descending (`false`, `↓`) sort order. */
    var sortAscending by mutableStateOf(sortAscending)

    /** Hierarchical filter chips selected across Modality, Tier, Format, Accel Capability, and Current Accel. */
    var activeChips by mutableStateOf(activeChips)

    /** A user chip is on. Locked required chips are not stored here, and a blank name is not a chip. */
    fun hasNarrowingChip(): Boolean =
        activeChips.isNotEmpty() ||
            filter != ModalityFilter.ALL ||
            extra.isNotEmpty() ||
            hardwareFilter != HardwareBackendFilter.ALL

    /** The selected filter, or ALL when the list no longer has a model for it. */
    fun filterIn(available: List<ModalityFilter>): ModalityFilter = if (filter in available) filter else ModalityFilter.ALL

    /** The selected hardware filter, or ALL when the list no longer has a model for it. */
    fun hardwareFilterIn(availableHardware: List<HardwareBackendFilter>): HardwareBackendFilter = if (hardwareFilter in availableHardware) hardwareFilter else HardwareBackendFilter.ALL

    /** Toggles a hardware backend filter chip on or back to [HardwareBackendFilter.ALL]. */
    fun toggleHardwareFilter(hw: HardwareBackendFilter) {
        hardwareFilter = if (hardwareFilter == hw) HardwareBackendFilter.ALL else hw
        val chip = ModelFilterChip.fromHardware(hw)
        activeChips = if (activeChips.any { it.serializedKey() == chip.serializedKey() }) {
            activeChips.filterNot { it.serializedKey() == chip.serializedKey() }
        } else {
            activeChips.filterNot { it.category == FilterCategory.ACCEL_CAPABILITY } + chip
        }
    }

    /** Added chips still offered by [available] (never ALL, never a locked chip). */
    fun extraIn(available: List<ModalityFilter>, required: Set<ModalityFilter>): Set<ModalityFilter> = extra.filter { it != ModalityFilter.ALL && it in available && it !in required }.toSet()

    /** Locked chips cannot be toggled; others are added to / removed from [extra]. */
    fun toggleExtra(f: ModalityFilter, required: Set<ModalityFilter>) {
        if (f == ModalityFilter.ALL || f in required) return
        extra = if (f in extra) extra - f else extra + f
    }

    /** Toggles a [ModelFilterChip] in the hierarchical filter menu and syncs legacy fields. */
    fun toggleChip(chip: ModelFilterChip, required: Set<ModalityFilter> = emptySet()) {
        if (chip.category == FilterCategory.MODALITY) {
            val mod = runCatching { ModalityFilter.valueOf(chip.id) }.getOrNull()
            if (mod != null && mod in required) return
        }
        val exists = activeChips.any { it.serializedKey() == chip.serializedKey() }
        activeChips = if (exists) {
            activeChips.filterNot { it.serializedKey() == chip.serializedKey() }
        } else {
            activeChips + chip
        }
        syncLegacyFieldsFromChips(required)
    }

    /** Clears user-selected chips. Does not clear the name query or the origin cycle. */
    fun resetFilters() {
        filter = ModalityFilter.ALL
        extra = emptySet()
        hardwareFilter = HardwareBackendFilter.ALL
        activeChips = emptyList()
    }

    /** All active chips for UI rendering, combining [activeChips] and any legacy-set [filter]/[extra]/[hardwareFilter]. */
    fun resolvedActiveChips(
        availableMap: Map<FilterCategory, List<ModelFilterChip>>,
        required: Set<ModalityFilter> = emptySet(),
    ): List<ModelFilterChip> {
        val validByKey = availableMap.values.flatten().associateBy { it.serializedKey() }
        val result = mutableListOf<ModelFilterChip>()
        activeChips.forEach { chip ->
            val valid = validByKey[chip.serializedKey()]
            if (valid != null && result.none { it.serializedKey() == valid.serializedKey() }) {
                result.add(valid)
            }
        }
        if (required.isEmpty() && filter != ModalityFilter.ALL) {
            val modChip = ModelFilterChip.fromModality(filter)
            if (validByKey.containsKey(modChip.serializedKey()) && result.none { it.serializedKey() == modChip.serializedKey() }) {
                result.add(modChip)
            }
        }
        extra.filter { it != ModalityFilter.ALL && it !in required }.forEach { f ->
            val modChip = ModelFilterChip.fromModality(f)
            if (validByKey.containsKey(modChip.serializedKey()) && result.none { it.serializedKey() == modChip.serializedKey() }) {
                result.add(modChip)
            }
        }
        if (hardwareFilter != HardwareBackendFilter.ALL) {
            val hwChip = ModelFilterChip.fromHardware(hardwareFilter)
            if (validByKey.containsKey(hwChip.serializedKey()) && result.none { it.serializedKey() == hwChip.serializedKey() }) {
                result.add(hwChip)
            }
        }
        return result
    }

    private fun syncLegacyFieldsFromChips(required: Set<ModalityFilter>) {
        val modChips = activeChips.filter { it.category == FilterCategory.MODALITY }
            .mapNotNull { runCatching { ModalityFilter.valueOf(it.id) }.getOrNull() }
        if (required.isEmpty()) {
            filter = modChips.firstOrNull() ?: ModalityFilter.ALL
            extra = modChips.drop(1).toSet()
        } else {
            filter = ModalityFilter.ALL
            extra = modChips.filterNot { it in required }.toSet()
        }
        val hwChips = activeChips.filter { it.category == FilterCategory.ACCEL_CAPABILITY }
            .mapNotNull { runCatching { HardwareBackendFilter.valueOf(it.id) }.getOrNull() }
        hardwareFilter = hwChips.firstOrNull() ?: HardwareBackendFilter.ALL
    }

    companion object {
        val Saver = listSaver<ModalityListState, String>(
            save = { state ->
                listOf(
                    state.filter.name,
                    state.sort.name,
                    state.extra.joinToString(",") { f -> f.name },
                    state.hardwareFilter.name,
                    state.sortAscending.toString(),
                    state.activeChips.joinToString(";") { c -> "${c.category.name}|${c.id}|${c.label}|${c.color.value}" },
                    state.nameQuery,
                    state.origin.name,
                    state.apiOnly.toString(),
                )
            },
            restore = { saved ->
                val restoredChips = saved.getOrNull(5).orEmpty()
                    .split(';')
                    .filter { it.isNotBlank() }
                    .mapNotNull { token ->
                        val parts = token.split('|')
                        if (parts.size >= 3) {
                            val cat = runCatching { FilterCategory.valueOf(parts[0]) }.getOrNull() ?: return@mapNotNull null
                            ModelFilterChip(cat, parts[1], parts[2], Color(0xFFB0BEC5))
                        } else {
                            null
                        }
                    }
                val restoredApiOnly = saved.getOrNull(8)?.toBooleanStrictOrNull() ?: false
                val restoredOrigin = saved.getOrNull(7)?.let { name ->
                    runCatching { ModelOriginCycle.valueOf(name) }.getOrNull()
                }
                val normalizedOrigin = if (restoredApiOnly) {
                    if (restoredOrigin == ModelOriginCycle.API_UP) ModelOriginCycle.API_UP else ModelOriginCycle.API
                } else {
                    restoredOrigin ?: ModelOriginCycle.ALL
                }
                ModalityListState(
                    filter = ModalityFilter.valueOf(saved[0]),
                    sort = ModelSort.valueOf(saved[1]),
                    extra = saved.getOrNull(2).orEmpty().split(',').filter { n -> n.isNotBlank() }.map { n -> ModalityFilter.valueOf(n) }.toSet(),
                    hardwareFilter = saved.getOrNull(3)?.takeIf { n -> n.isNotBlank() }?.let { n ->
                        runCatching { HardwareBackendFilter.valueOf(n) }.getOrDefault(HardwareBackendFilter.ALL)
                    } ?: HardwareBackendFilter.ALL,
                    sortAscending = saved.getOrNull(4)?.toBooleanStrictOrNull() ?: true,
                    activeChips = restoredChips,
                    nameQuery = saved.getOrNull(6).orEmpty(),
                    apiOnly = restoredApiOnly,
                    origin = normalizedOrigin,
                )
            },
        )
    }
}

/**
 * Chips the bar shows when some are [required]: no ALL (it would include incapable models), the locked chips
 * (even if no model has them), then every other available chip, in enum order.
 */
fun lockedBarChips(available: List<ModalityFilter>, required: Set<ModalityFilter>): List<ModalityFilter> = ModalityFilter.entries.filter { it != ModalityFilter.ALL && (it in required || it in available) }

internal object ModelOriginCyclePrefs {
    const val PREFS_NAME = "bindx_model_list_prefs"
    private const val KEY_GENERAL = "origin_cycle"
    private const val KEY_API_ONLY = "origin_cycle_api_only"

    fun keyFor(apiOnly: Boolean): String = if (apiOnly) KEY_API_ONLY else KEY_GENERAL

    fun normalize(raw: String?, apiOnly: Boolean): ModelOriginCycle {
        val parsed = raw?.let { name -> runCatching { ModelOriginCycle.valueOf(name) }.getOrNull() }
        return if (apiOnly) {
            if (parsed == ModelOriginCycle.API_UP) ModelOriginCycle.API_UP else ModelOriginCycle.API
        } else {
            parsed ?: ModelOriginCycle.ALL
        }
    }

    fun read(prefs: SharedPreferences, apiOnly: Boolean): ModelOriginCycle =
        normalize(runCatching { prefs.getString(keyFor(apiOnly), null) }.getOrNull(), apiOnly)

    fun write(prefs: SharedPreferences, apiOnly: Boolean, cycle: ModelOriginCycle) {
        runCatching { prefs.edit().putString(keyFor(apiOnly), cycle.name).apply() }
    }
}

@Composable
fun rememberModalityListState(apiOnly: Boolean = false): ModalityListState {
    val context = LocalContext.current
    val prefs = remember(context) {
        runCatching {
            context.getSharedPreferences(ModelOriginCyclePrefs.PREFS_NAME, Context.MODE_PRIVATE)
        }.getOrNull()
    }
    val state = rememberSaveable(apiOnly, saver = ModalityListState.Saver) {
        val initialOrigin = prefs?.let { ModelOriginCyclePrefs.read(it, apiOnly) }
            ?: if (apiOnly) ModelOriginCycle.API else ModelOriginCycle.ALL
        ModalityListState(
            filter = ModalityFilter.ALL,
            sort = ModelSort.MODALITY,
            apiOnly = apiOnly,
            origin = initialOrigin,
        )
    }
    LaunchedEffect(state.origin, prefs, apiOnly) {
        prefs?.let { ModelOriginCyclePrefs.write(it, apiOnly, state.origin) }
    }
    return state
}

/**
 * Hierarchical filter & sort bar shared across BindX Service, Model Manager, and Spoke Chat (`AST-05.3`).
 * - Name field: case-insensitive substring on the row name. Shown for any non-empty list.
 * - Left side: `"Show: All"`, or `"N of M"` while a name, chip, or origin narrows the list. The button opens a
 *   hierarchical category picker (`Modality`, `Tier`, `Format`, `Accel Capability`, `Current Accel`) with a `Reset` action.
 *   When the list has a Web API model, the origin button sits beside that summary and cycles `All`, `Local`, `API`, `API up`.
 * - Right side: `"Sort: <Key> ↑/↓"` button that opens a sort popover to toggle ascending/descending order
 *   or select a different sort key.
 * The filter and sort row is hidden when the list has fewer than [minModels] models, unless the origin button is shown.
 * The name field stays.
 */
@Composable
fun ModalityFilterBar(
    state: ModalityListState,
    available: List<ModalityFilter>,
    modelCount: Int,
    /** Rows still shown after the name field, chips, and origin cycle. Defaults to [modelCount]. */
    shownCount: Int = modelCount,
    /** True when the origin cycle is not `All`. Callers pass [ModalityListState.isOriginNarrowed]. */
    originNarrowed: Boolean = false,
    modifier: Modifier = Modifier,
    minModels: Int = 4,
    /** Legacy parameter retained for source compatibility; Sort is always placed on the right of the row. */
    @Suppress("UNUSED_PARAMETER")
    sortFirst: Boolean = false,
    /**
     * Locked chips: always on, cannot be deselected. Other chips then toggle on/off
     * and are AND-ed with the locked ones.
     */
    required: Set<ModalityFilter> = emptySet(),
    /** Hardware backend chips (`NPU Ready`, `GPU`, `CPU`) available for the current list (`AST-05.3.2`). */
    availableHardware: List<HardwareBackendFilter> = emptyList(),
    /** Full model keys for populating Tier, Format, Accel Capability, and Current Accel categories. */
    keyedModels: List<ModelListKeys> = emptyList(),
) {
    if (modelCount < 1) return
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ModelNameSearchField(
            query = state.nameQuery,
            onQueryChange = { state.nameQuery = it },
        )
        val effectiveOriginNarrowed = originNarrowed || state.isOriginNarrowed()
        val showOrigin = showsOriginCycleButton(keyedModels.map { it.isWebApi }, effectiveOriginNarrowed)
        if (modelCount >= minModels || showOrigin) {
            FilterSortRow(
                state = state,
                available = available,
                required = required,
                availableHardware = availableHardware,
                keyedModels = keyedModels,
                totalCount = modelCount,
                shownCount = shownCount,
                originNarrowed = effectiveOriginNarrowed,
                showOrigin = showOrigin,
            )
        }
    }
}

/** Origin cycle control. The visible label is [ModelOriginCycle.label]. */
@Composable
fun ModelOriginCycleButton(
    cycle: ModelOriginCycle,
    onCycle: () -> Unit,
    apiOnly: Boolean = false,
) {
    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val narrowed = if (apiOnly) cycle != ModelOriginCycle.API else cycle != ModelOriginCycle.ALL
    FilterPill(
        label = cycle.label,
        color = if (narrowed) {
            if (isLight) Color(0xFF1565C0) else Color(0xFF80D8FF)
        } else {
            if (isLight) Color(0xFF424E5C) else Color(0xFFB0BEC5)
        },
        selected = narrowed,
        description = "Origin ${cycle.label}",
        onClick = onCycle,
    )
}

/** Case-insensitive name field shared by every model list (`AST-05.3.3`). */
@Composable
fun ModelNameSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val containerColor = if (isLight) Color(0xFFFFFFFF) else Color(0xFF1A1A1A)
    val borderColor = if (isLight) Color(0xFFD0D7DE) else Color(0xFF333333)
    val textColor = if (isLight) Color(0xFF141820) else Color.White
    val mutedColor = if (isLight) Color(0xFF5A6675) else Color(0xFF90A4AE)
    val cursorColor = if (isLight) Color(0xFF1565C0) else Color(0xFF80D8FF)
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp)
                .padding(start = 10.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Default.Search,
                contentDescription = null,
                tint = mutedColor,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = TextStyle(color = textColor, fontSize = 13.sp),
                cursorBrush = SolidColor(cursorColor),
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 8.dp)
                    .semantics { contentDescription = "Search by name" },
                decorationBox = { inner ->
                    Box {
                        if (query.isEmpty()) {
                            Text("Search by name", color = mutedColor, fontSize = 13.sp, maxLines = 1)
                        }
                        inner()
                    }
                },
            )
            if (query.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .clickable { onQueryChange("") },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Clear name search",
                        tint = mutedColor,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilterSortRow(
    state: ModalityListState,
    available: List<ModalityFilter>,
    required: Set<ModalityFilter>,
    availableHardware: List<HardwareBackendFilter>,
    keyedModels: List<ModelListKeys>,
    totalCount: Int,
    shownCount: Int,
    originNarrowed: Boolean,
    showOrigin: Boolean,
) {
    val availableMap = remember(keyedModels, available, availableHardware, required) {
        if (keyedModels.isNotEmpty()) {
            availableHierarchicalFilters(keyedModels, available)
        } else {
            buildMap {
                val modChips = available.filter { it != ModalityFilter.ALL }.map { ModelFilterChip.fromModality(it) }
                if (modChips.isNotEmpty()) put(FilterCategory.MODALITY, modChips)
                val hwChips = availableHardware.filter { it != HardwareBackendFilter.ALL }.map { ModelFilterChip.fromHardware(it) }
                if (hwChips.isNotEmpty()) put(FilterCategory.ACCEL_CAPABILITY, hwChips)
            }
        }
    }

    val activeChips = state.resolvedActiveChips(availableMap, required)
    val lockedModalityChips = remember(required) {
        required.filter { it != ModalityFilter.ALL }.map { ModelFilterChip.fromModality(it) }
    }
    var showFilterMenu by remember { mutableStateOf(false) }
    var expandedCategory by remember { mutableStateOf<FilterCategory?>(FilterCategory.MODALITY) }
    var showSortMenu by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Left side: "Show: All", or "N of M" while a name, chip, or origin narrows the list.
        Box(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val narrowed = modelListIsNarrowed(state.nameQuery, state.hasNarrowingChip(), originNarrowed)
                val summary = formatFilterButtonSummary(
                    total = totalCount,
                    shown = shownCount,
                    nameQuery = state.nameQuery,
                    chipSelected = state.hasNarrowingChip(),
                    originNarrowed = originNarrowed,
                )
                FilterPill(
                    label = summary,
                    color = if (narrowed) Color(0xFF00E5FF) else Color(0xFFB0BEC5),
                    selected = narrowed,
                    description = summary,
                    onClick = { showFilterMenu = true },
                )
                if (showOrigin) {
                    ModelOriginCycleButton(
                        cycle = state.origin,
                        onCycle = { state.cycleOrigin() },
                        apiOnly = state.apiOnly,
                    )
                }
                lockedModalityChips.forEach { lockedChip ->
                    FilterPill(
                        label = "\uD83D\uDD12 ${lockedChip.label}",
                        color = lockedChip.color,
                        selected = true,
                        description = "Filter ${lockedChip.label} (required)",
                        onClick = { showFilterMenu = true },
                        leading = filterChipLeadingIcon(lockedChip, selected = true),
                    )
                }
                activeChips.forEach { chip ->
                    FilterPill(
                        label = "${chip.label} \u00D7",
                        color = chip.color,
                        selected = true,
                        description = "Remove filter ${chip.label}",
                        onClick = { state.toggleChip(chip, required) },
                        leading = filterChipLeadingIcon(chip, selected = true),
                    )
                }
            }

            val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
            val menuBg = if (isLight) Color(0xFFFDFEFE) else Color(0xFF1E1E24)
            val menuTitleColor = if (isLight) Color(0xFF141820) else Color.White
            val menuTextColor = if (isLight) Color(0xFF2B3440) else Color(0xFFE0E0E0)
            val menuDivider = if (isLight) Color(0xFFD0D7DE) else Color(0xFF33333D)
            val menuSubDivider = if (isLight) Color(0xFFE5E9EF) else Color(0xFF2A2A34)
            val menuAccent = if (isLight) Color(0xFF1565C0) else Color(0xFF00E5FF)
            val resetColor = if (isLight) Color(0xFF2E7D32) else Color(0xFF00E676)
            val chevronColor = if (isLight) Color(0xFF5A6675) else Color(0xFF90A4AE)

            DropdownMenu(
                expanded = showFilterMenu,
                onDismissRequest = { showFilterMenu = false },
                containerColor = menuBg,
                modifier = Modifier.widthIn(min = 250.dp, max = 320.dp),
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Filter Models",
                            color = menuTitleColor,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        if (activeChips.isNotEmpty()) {
                            Text(
                                text = "Reset",
                                color = resetColor,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clickable {
                                        state.resetFilters()
                                        showFilterMenu = false
                                    }
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                                    .semantics { contentDescription = "Reset filters" },
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    HorizontalDivider(color = menuDivider)

                    FilterCategory.entries.forEach { category ->
                        val options = availableMap[category].orEmpty()
                        if (options.isNotEmpty()) {
                            val isExpanded = expandedCategory == category
                            val selectedInCat = activeChips.count { it.category == category }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        expandedCategory = if (isExpanded) null else category
                                    }
                                    .padding(vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = if (selectedInCat > 0) "${category.title} ($selectedInCat)" else category.title,
                                    color = if (selectedInCat > 0) menuAccent else menuTextColor,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = if (isExpanded) "\u25B4" else "\u25BE",
                                    color = chevronColor,
                                    fontSize = 12.sp,
                                )
                            }
                            if (isExpanded) {
                                FlowRow(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    options.forEach { option ->
                                        val isLocked = option.category == FilterCategory.MODALITY &&
                                            required.any { it.name == option.id }
                                        val isSelected = isLocked || activeChips.any { it.serializedKey() == option.serializedKey() }
                                        FilterPill(
                                            label = if (isLocked) "\uD83D\uDD12 ${option.label}" else option.label,
                                            color = option.color,
                                            selected = isSelected,
                                            description = "Filter ${category.title}: ${option.label}",
                                            onClick = {
                                                if (!isLocked) {
                                                    state.toggleChip(option, required)
                                                }
                                            },
                                            leading = filterChipLeadingIcon(option, selected = isSelected),
                                        )
                                    }
                                }
                            }
                            HorizontalDivider(color = menuSubDivider)
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.width(8.dp))

        // Right side: "Sort: A-Z ↑" button
        Box {
            val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
            val menuBg = if (isLight) Color(0xFFFDFEFE) else Color(0xFF1E1E24)
            val menuTitleColor = if (isLight) Color(0xFF141820) else Color.White
            val menuTextColor = if (isLight) Color(0xFF2B3440) else Color(0xFFE0E0E0)
            val menuDivider = if (isLight) Color(0xFFD0D7DE) else Color(0xFF33333D)
            val menuAccent = if (isLight) Color(0xFF1565C0) else Color(0xFF00E5FF)
            val chipBg = if (isLight) Color(0xFFDCEBFA) else Color(0xFF2C2C36)
            val sortLabel = formatSortButtonLabel(state.sort, state.sortAscending)
            FilterPill(
                label = sortLabel,
                color = Color(0xFF90A4AE),
                selected = false,
                description = sortLabel,
                onClick = { showSortMenu = true },
            )

            DropdownMenu(
                expanded = showSortMenu,
                onDismissRequest = { showSortMenu = false },
                containerColor = menuBg,
                modifier = Modifier.widthIn(min = 180.dp),
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Sort By",
                            color = menuTitleColor,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = chipBg,
                            border = BorderStroke(1.dp, menuAccent.copy(alpha = 0.6f)),
                            modifier = Modifier.clickable { state.sortAscending = !state.sortAscending },
                        ) {
                            Text(
                                text = if (state.sortAscending) "\u2191 Asc" else "\u2193 Desc",
                                color = menuAccent,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    HorizontalDivider(color = menuDivider)
                    ModelSort.entries.forEach { sortOption ->
                        val isCurrent = state.sort == sortOption
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (isCurrent) {
                                        state.sortAscending = !state.sortAscending
                                    } else {
                                        state.sort = sortOption
                                        state.sortAscending = true
                                    }
                                    showSortMenu = false
                                }
                                .padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = sortOption.label,
                                color = if (isCurrent) menuAccent else menuTextColor,
                                fontSize = 12.sp,
                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                            )
                            if (isCurrent) {
                                Text(
                                    text = if (state.sortAscending) "\u2191" else "\u2193",
                                    color = menuAccent,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

fun filterChipIconRes(chip: ModelFilterChip): Int? = when (chip.category) {
    FilterCategory.MODALITY -> when (runCatching { ModalityFilter.valueOf(chip.id) }.getOrNull()) {
        ModalityFilter.MULTIMODAL -> R.drawable.ic_task_omni
        ModalityFilter.TEXT, ModalityFilter.EMBEDDINGS -> R.drawable.ic_task_text
        ModalityFilter.VISION, ModalityFilter.VIDEO -> R.drawable.ic_task_vision
        ModalityFilter.STT -> R.drawable.ic_task_stt
        ModalityFilter.TTS -> R.drawable.ic_task_tts
        ModalityFilter.IMAGE_GEN, ModalityFilter.IMAGE_EDIT -> R.drawable.ic_task_image
        ModalityFilter.TOOLS -> R.drawable.ic_task_tools
        else -> null
    }

    FilterCategory.FORMAT -> when (chip.id.uppercase()) {
        "GGUF" -> R.drawable.ic_fmt_gguf
        "LITERT", "TFLITE" -> R.drawable.ic_fmt_litert
        "ONNX" -> R.drawable.ic_fmt_onnx
        "SAFETENSORS" -> R.drawable.ic_fmt_safetensors
        else -> R.drawable.ic_fmt_bin
    }

    else -> null
}

private fun filterChipLeadingIcon(chip: ModelFilterChip, selected: Boolean): (@Composable () -> Unit)? = when (chip.category) {
    FilterCategory.MODALITY, FilterCategory.FORMAT -> {
        val iconRes = filterChipIconRes(chip)
        if (iconRes != null) {
            {
                Icon(
                    painter = painterResource(id = iconRes),
                    contentDescription = null,
                    tint = if (selected) chip.color else chip.color.copy(alpha = 0.85f),
                    modifier = Modifier.size(11.dp),
                )
            }
        } else {
            null
        }
    }

    FilterCategory.TIER -> {
        {
            ModelTierBars(
                tier = chip.id,
                activeColor = if (selected) Color.White else chip.color,
                inactiveColor = Color(0xFF546E7A),
            )
        }
    }

    FilterCategory.ACCEL_CAPABILITY, FilterCategory.CURRENT_ACCEL -> {
        {
            Text(
                text = "\uD83D\uDFE2",
                fontSize = 8.sp,
            )
        }
    }
}

@Composable
private fun FilterPill(
    label: String,
    color: Color,
    selected: Boolean,
    description: String,
    onClick: () -> Unit,
    leading: (@Composable () -> Unit)? = null,
) {
    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val displayColor = when {
        !isLight -> color
        color == Color(0xFF90A4AE) -> Color(0xFF424E5C)
        color.luminance() > 0.55f -> Color(
            red = color.red * 0.52f,
            green = color.green * 0.52f,
            blue = color.blue * 0.52f,
            alpha = 1f,
        )
        else -> color
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) displayColor.copy(alpha = if (isLight) 0.14f else 0.25f) else Color.Transparent,
        border = BorderStroke(1.dp, displayColor.copy(alpha = if (selected) 0.9f else 0.45f)),
        modifier = Modifier
            .clickable(onClick = onClick)
            .semantics { contentDescription = description },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            if (leading != null) {
                leading()
                Spacer(modifier = Modifier.width(4.dp))
            }
            Text(
                text = label,
                color = if (selected) displayColor else displayColor.copy(alpha = if (isLight) 0.9f else 0.8f),
                fontSize = 11.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}
