package org.bindx.runtime.common.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** White: the multimodal colour (badge, outline, parking border), never a single modality's colour. */
val MultimodalWhite = Color(0xFFF5F5F5)

/** Canonical modality tags shared by Hub, Manager and Spoke lists (EPIC_MULTIMODAL_UX). */
object ModalityTags {
    val ORDER = listOf("TEXT_LLM", "VISION", "VIDEO", "STT", "TTS", "TEXT_TO_IMAGE", "IMAGE_EDIT", "EMBEDDINGS")

    fun canonical(raw: String): String? = when (raw.trim().uppercase().replace('-', '_').replace(' ', '_')) {
        "TEXT_LLM", "TEXT", "LLM", "TEXT_GENERATION" -> "TEXT_LLM"
        "VISION", "IMAGE_TEXT_TO_TEXT", "IMAGE_TO_TEXT", "VISUAL_QUESTION_ANSWERING" -> "VISION"
        "VIDEO" -> "VIDEO"
        "STT", "AUTOMATIC_SPEECH_RECOGNITION", "SPEECH_TO_TEXT", "ASR" -> "STT"
        "TTS", "TEXT_TO_SPEECH", "TEXT_TO_AUDIO" -> "TTS"
        "TEXT_TO_IMAGE", "IMAGE_GENERATION", "IMAGE" -> "TEXT_TO_IMAGE"
        "IMAGE_EDIT", "INPAINT", "IMAGE_INPAINT", "IMG_EDIT" -> "IMAGE_EDIT"
        "EMBEDDINGS", "FEATURE_EXTRACTION" -> "EMBEDDINGS"
        else -> null
    }

    /** Every modality of a model, in [ORDER]. A bare MULTIMODAL tag means text + vision. */
    fun of(primary: String, modalitiesCsv: String = ""): List<String> =
        (listOf(primary) + modalitiesCsv.split(',', ';', '|'))
            .flatMap { if (it.trim().equals("MULTIMODAL", ignoreCase = true)) listOf("TEXT_LLM", "VISION") else listOf(it) }
            .mapNotNull { canonical(it) }
            .distinct()
            .sortedBy { ORDER.indexOf(it) }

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
    ;

    fun matches(tags: List<String>): Boolean = when (this) {
        ALL -> true
        MULTIMODAL -> tags.size > 1
        else -> tag in tags
    }
}

enum class ModelSort(val label: String) {
    MODALITY("Modality"),
    NAME("Name"),
    SIZE("Size"),
    ;

    fun next(): ModelSort = entries[(ordinal + 1) % entries.size]
}

/** What a list row exposes for filtering and sorting. */
data class ModelListKeys(val tags: List<String>, val name: String, val sizeBytes: Long = 0L)

/**
 * Filter then sort. MODALITY: multimodal models first, then by first modality in [ModalityTags.ORDER], then name.
 * NAME: case-insensitive. SIZE: smallest first, then name.
 */
fun <T> filterAndSortModels(items: List<T>, filter: ModalityFilter, sort: ModelSort, keys: (T) -> ModelListKeys): List<T> {
    val keyed = items.map { it to keys(it) }.filter { (_, k) -> filter.matches(k.tags) }
    val byName = compareBy<Pair<T, ModelListKeys>> { it.second.name.lowercase() }
    val sorted = when (sort) {
        ModelSort.MODALITY -> keyed.sortedWith(
            compareBy<Pair<T, ModelListKeys>>(
                { if (it.second.tags.size > 1) 0 else 1 },
                { it.second.tags.firstOrNull()?.let { t -> ModalityTags.ORDER.indexOf(t) } ?: Int.MAX_VALUE },
            ).then(byName),
        )
        ModelSort.NAME -> keyed.sortedWith(byName)
        ModelSort.SIZE -> keyed.sortedWith(compareBy<Pair<T, ModelListKeys>> { it.second.sizeBytes }.then(byName))
    }
    return sorted.map { it.first }
}

/** Models that match every filter in [filters] (AND), then sorted as above. An empty set keeps every model. */
fun <T> filterAndSortModels(items: List<T>, filters: Set<ModalityFilter>, sort: ModelSort, keys: (T) -> ModelListKeys): List<T> {
    val matching = items.filter { item -> keys(item).tags.let { tags -> filters.all { it.matches(tags) } } }
    return filterAndSortModels(matching, ModalityFilter.ALL, sort, keys)
}

/** "1.2 GB" / "500 MB" / "60MB" -> bytes, for catalogs that only carry display text. Unparseable -> 0. */
fun sizeTextToBytes(text: String): Long {
    val m = Regex("([0-9]+(?:\\.[0-9]+)?)\\s*([KMGT]?)B", RegexOption.IGNORE_CASE).find(text) ?: return 0L
    val n = m.groupValues[1].toDoubleOrNull() ?: return 0L
    val mult = when (m.groupValues[2].uppercase()) { "K" -> 1L shl 10; "M" -> 1L shl 20; "G" -> 1L shl 30; "T" -> 1L shl 40; else -> 1L }
    return (n * mult).toLong()
}

/** ALL plus every filter that matches at least one model, so the bar never offers an empty filter. */
fun availableModalityFilters(tags: List<List<String>>): List<ModalityFilter> =
    ModalityFilter.entries.filter { f -> f == ModalityFilter.ALL || tags.any { f.matches(it) } }

/** Hoisted filter + sort selection, saved across configuration changes. */
class ModalityListState(filter: ModalityFilter, sort: ModelSort, extra: Set<ModalityFilter> = emptySet()) {
    var filter by mutableStateOf(filter)
    var sort by mutableStateOf(sort)

    /** Chips the user added on top of locked ([ModalityFilterBar] `required`) chips; AND-ed together. */
    var extra by mutableStateOf(extra)

    /** The selected filter, or ALL when the list no longer has a model for it. */
    fun filterIn(available: List<ModalityFilter>): ModalityFilter = if (filter in available) filter else ModalityFilter.ALL

    /** Added chips still offered by [available] (never ALL, never a locked chip). */
    fun extraIn(available: List<ModalityFilter>, required: Set<ModalityFilter>): Set<ModalityFilter> =
        extra.filter { it != ModalityFilter.ALL && it in available && it !in required }.toSet()

    /** Locked chips cannot be toggled; others are added to / removed from [extra]. */
    fun toggleExtra(f: ModalityFilter, required: Set<ModalityFilter>) {
        if (f == ModalityFilter.ALL || f in required) return
        extra = if (f in extra) extra - f else extra + f
    }

    companion object {
        val Saver = listSaver<ModalityListState, String>(
            save = { listOf(it.filter.name, it.sort.name, it.extra.joinToString(",") { f -> f.name }) },
            restore = {
                ModalityListState(
                    ModalityFilter.valueOf(it[0]),
                    ModelSort.valueOf(it[1]),
                    it.getOrNull(2).orEmpty().split(',').filter { n -> n.isNotBlank() }.map { n -> ModalityFilter.valueOf(n) }.toSet(),
                )
            },
        )
    }
}

/**
 * Chips the bar shows when some are [required]: no ALL (it would include incapable models), the locked chips
 * (even if no model has them), then every other available chip, in enum order.
 */
fun lockedBarChips(available: List<ModalityFilter>, required: Set<ModalityFilter>): List<ModalityFilter> =
    ModalityFilter.entries.filter { it != ModalityFilter.ALL && (it in required || it in available) }

@Composable
fun rememberModalityListState(): ModalityListState =
    rememberSaveable(saver = ModalityListState.Saver) { ModalityListState(ModalityFilter.ALL, ModelSort.MODALITY) }

/**
 * Horizontal chip bar: one chip per modality present in the list, plus a sort chip that cycles
 * Modality / Name / Size. Hidden when the list has fewer than [minModels] models.
 */
@Composable
fun ModalityFilterBar(
    state: ModalityListState,
    available: List<ModalityFilter>,
    modelCount: Int,
    modifier: Modifier = Modifier,
    minModels: Int = 4,
    /** Put the sort chip first (narrow hosts such as a dropdown menu, where the row end is off screen). */
    sortFirst: Boolean = false,
    /**
     * Locked chips: always on, cannot be deselected, and no ALL chip. Other chips then toggle on/off
     * ([ModalityListState.extra]) and are AND-ed with the locked ones. Empty = classic single-select bar.
     */
    required: Set<ModalityFilter> = emptySet(),
) {
    if (modelCount < minModels) return
    val current = state.filterIn(available)
    val chips = if (required.isEmpty()) available else lockedBarChips(available, required)
    val extras = state.extraIn(available, required)
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val sortPill = @Composable {
            FilterPill(
                label = "Sort: ${state.sort.label}",
                color = Color(0xFF90A4AE),
                selected = false,
                description = "Sort by ${state.sort.label}",
                onClick = { state.sort = state.sort.next() },
            )
        }
        if (sortFirst) sortPill()
        chips.forEach { f ->
            val locked = f in required
            FilterPill(
                label = if (locked) "\uD83D\uDD12 ${f.label}" else f.label,
                color = f.color,
                selected = if (required.isEmpty()) current == f else locked || f in extras,
                description = if (locked) "Filter ${f.label} (required)" else "Filter ${f.label}",
                onClick = { if (required.isEmpty()) state.filter = f else state.toggleExtra(f, required) },
            )
        }
        if (!sortFirst) sortPill()
    }
}

@Composable
private fun FilterPill(label: String, color: Color, selected: Boolean, description: String, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) color.copy(alpha = 0.25f) else Color.Transparent,
        border = BorderStroke(1.dp, color.copy(alpha = if (selected) 0.9f else 0.4f)),
        modifier = Modifier
            .clickable(onClick = onClick)
            .semantics { contentDescription = description },
    ) {
        Text(
            text = label,
            color = if (selected) color else color.copy(alpha = 0.8f),
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}
