package org.bindx.manager.ui.components.playground

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.bindx.core.Modality
import org.bindx.manager.R
import org.bindx.manager.ui.components.PlaygroundListBadge
import org.bindx.manager.ui.components.centeredBelowAnchorPopup
import org.bindx.manager.ui.components.getModalityColor
import org.bindx.manager.ui.components.getModalityIcon
import org.bindx.manager.ui.components.playgroundDetail
import org.bindx.manager.ui.components.playgroundMenuHeightPx
import org.bindx.manager.ui.model.PlaygroundModel
import org.bindx.runtime.common.ui.*
import org.bindx.runtime.common.ui.FavoriteCardMark
import org.bindx.runtime.common.ui.favoriteModalitiesShown
import org.bindx.runtime.common.ui.verticalScrollWithIndicator

/**
 * Candidate item for comparative benchmark selection.
 * For TTS models, allows distinguishing individual voice embeddings on the same underlying model.
 */
data class BenchmarkCandidate(
    val model: PlaygroundModel,
    val voiceId: String? = null,
    val isModelAvailable: Boolean = true,
    /** Task 10: requested acceleration profile (AUTO / GPU / NPU / CPU); null = none (speech, or the model's setting is unknown). */
    val acceleration: String? = null,
    /** ENG-13.7: optional per-entry tuning sweep override; null / isDefault = Hub saved setting. */
    val tuning: BenchmarkTuningProfile? = null,
) {
    private val baseKey: String get() = if (voiceId != null) "${model.id}::$voiceId" else model.id
    private val accelKey: String get() = if (acceleration != null) "$baseKey${BenchmarkAcceleration.KEY_SEP}$acceleration" else baseKey
    val uniqueKey: String
        get() = if (tuning != null && !tuning.isDefault) "$accelKey${BenchmarkTuningSweep.KEY_SEP}${tuning.encodeKey()}" else accelKey
    val displayLabel: String get() {
        val base = if (voiceId != null) "${model.displayName} ($voiceId)" else model.displayName
        val withAccel = if (acceleration != null) "$base \u00B7 $acceleration" else base
        return if (tuning != null && !tuning.isDefault) "$withAccel \u00B7 ${tuning.shortLabel()}" else withAccel
    }
}

/**
 * Dropdown-based Candidate Selector for Benchmark Workspace.
 * Uses the exact same dropdown popup and ModalityFilterBar as TestWorkspaceSection.
 * When a model is selected, automatically filters candidate models to matching modalities.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BenchmarkCandidateDropdownSelector(
    models: List<PlaygroundModel>,
    selectedCandidates: Set<BenchmarkCandidate>,
    completedCandidateKeys: Set<String> = emptySet(),
    onToggleCandidate: (BenchmarkCandidate) -> Unit,
    onRemoveCandidate: (BenchmarkCandidate) -> Unit,
    /** Run Selected: entries not ticked to run. */
    untickedKeys: Set<String> = emptySet(),
    onToggleTick: (BenchmarkCandidate) -> Unit = {},
    /** Third row: the entry's states (no metrics). */
    entryStates: (BenchmarkCandidate) -> List<EntryStateChip> = { emptyList() },
    onViewCandidateResult: (BenchmarkCandidate) -> Unit = {},
    requirements: List<ModalityRequirement> = emptyList(),
    /** Benchmark modality chips, locked on in the filter bar (no "All"). */
    requiredFilters: Set<ModalityFilter> = emptySet(),
    /** TTS task: voices a model can speak with; empty = candidates carry no voice. */
    voicesFor: (PlaygroundModel) -> List<String> = { emptyList() },
    onChangeVoice: (BenchmarkCandidate, String) -> Unit = { _, _ -> },
    onAddVoice: (BenchmarkCandidate) -> Unit = {},
    /** Task 10: task the acceleration profiles are gated for. */
    accelerationTask: BenchmarkTask = BenchmarkTask.TEXT,
    onChangeAcceleration: (BenchmarkCandidate, String?) -> Unit = { _, _ -> },
    onAddAcceleration: (BenchmarkCandidate) -> Unit = {},
    onChangeTuning: (BenchmarkCandidate, BenchmarkTuningProfile?) -> Unit = { _, _ -> },
    onAddTuning: (BenchmarkCandidate, BenchmarkTuningProfile) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    var expandedDropdown by remember { mutableStateOf(false) }
    var isSelectionCollapsed by remember { mutableStateOf(false) }
    val pgFilterState = rememberModalityListState()

    // Only models with the benchmark's modality are listed (incapable ones are hidden, not greyed out).
    val eligibleModels = remember(models, requirements) {
        BenchmarkModalityGate.capable(models, { m -> ModalityTags.of(m.modality, m.modalitiesCsv) }, requirements)
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF181818)),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, Color(0xFF2C2C2C)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Dropdown Anchor Button (identical styled pill to TestWorkspaceSection)
            val density = LocalDensity.current
            val view = LocalView.current
            val windowHeightPx = view.rootView.height
            val windowWidthPx = view.rootView.width
            val navBottomPx = ViewCompat.getRootWindowInsets(view)
                ?.getInsets(WindowInsetsCompat.Type.navigationBars())
                ?.bottom
                ?: 0
            var anchorBottomPx by remember { mutableIntStateOf(0) }
            val menuHeight = with(density) {
                playgroundMenuHeightPx(windowHeightPx, anchorBottomPx, navBottomPx).toDp()
            }
            val menuWidth = with(density) { (windowWidthPx - 24.dp.roundToPx()).coerceAtLeast(0).toDp() }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .onGloballyPositioned { anchorBottomPx = it.boundsInWindow().bottom.toInt() },
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xFF222226),
                    border = BorderStroke(1.dp, Color(0xFF383840)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { expandedDropdown = true },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val firstCandidate = selectedCandidates.firstOrNull()
                            if (firstCandidate != null) {
                                Icon(
                                    imageVector = getModalityIcon(firstCandidate.model.modality),
                                    contentDescription = null,
                                    tint = getModalityColor(firstCandidate.model.modality),
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                            }
                            Text(
                                text = if (selectedCandidates.isEmpty()) {
                                    "Tap to select candidate models..."
                                } else {
                                    "Add / Manage Models (${selectedCandidates.size} chosen)"
                                },
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (selectedCandidates.isEmpty()) Color.Gray else Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.ArrowDropDown,
                            contentDescription = null,
                            tint = Color.LightGray,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                // Popup Dropdown Menu matching single playground
                if (expandedDropdown && anchorBottomPx > 0 && menuHeight > 0.dp) {
                    Popup(
                        popupPositionProvider = remember { centeredBelowAnchorPopup() },
                        onDismissRequest = { expandedDropdown = false },
                        properties = PopupProperties(focusable = true),
                    ) {
                        Column(
                            modifier = Modifier
                                .width(menuWidth)
                                .height(menuHeight)
                                .background(Color(0xFF141414), RoundedCornerShape(12.dp))
                                .verticalScrollWithIndicator(rememberScrollState())
                                .padding(end = 8.dp),
                        ) {
                            val pgKeys = PlaygroundModel::toModelListKeys
                            val pgFilters = availableModalityFiltersOf(eligibleModels.map { pgKeys(it) })
                            val shownModels = filterAndSortModels(
                                eligibleModels,
                                pgFilterState,
                                pgKeys,
                                pgFilters,
                                requiredFilters,
                            )

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = formatModelListCount(
                                        "Select Candidate Models",
                                        eligibleModels.size,
                                        shownModels.size,
                                        pgFilterState.nameQuery,
                                        pgFilterState.hasNarrowingChip(),
                                        pgFilterState.isOriginNarrowed(),
                                    ),
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                                TextButton(
                                    onClick = { expandedDropdown = false },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                ) {
                                    Text("Done", color = Color(0xFF00E676), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            }

                            ModalityFilterBar(
                                sortFirst = true,
                                state = pgFilterState,
                                available = pgFilters,
                                modelCount = eligibleModels.size,
                                shownCount = shownModels.size,
                                originNarrowed = pgFilterState.isOriginNarrowed(),
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                minModels = if (requiredFilters.isEmpty()) 4 else 1,
                                required = requiredFilters,
                                keyedModels = eligibleModels.map(pgKeys),
                            )
                            shownModels.forEach { model ->
                                    // Tapping toggles the model (all its voices); a new TTS pick starts on the first voice.
                                    val isSelected = selectedCandidates.any { it.model.id == model.id }
                                    val candidate = BenchmarkAcceleration.newCandidate(model, accelerationTask, if (isSelected) null else voicesFor(model).firstOrNull())
                                    val favoriteTags = favoriteModalitiesShown(model.favoriteModalities, model.modality, model.modalitiesCsv)

                                    BindXModelCard(
                                        name = model.displayName,
                                        detail = playgroundDetail(model),
                                        formatLabel = if (model.isCloud) "" else model.format,
                                        formatIcon = null,
                                        outlineColor = modalityOutlineColor(model.modality, model.modalitiesCsv),
                                        onClick = {
                                            onToggleCandidate(candidate)
                                        },
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                        selected = isSelected,
                                        leading = if (favoriteTags.isEmpty()) null else {
                                            { FavoriteCardMark(favoriteTags) }
                                        },
                                        // In the benchmark: thick green border (no checkbox).
                                        strokeColor = if (isSelected) Color(0xFF00E676) else null,
                                        strokeWidth = if (isSelected) 2.dp else 1.dp,
                                        nameColor = Color.White,
                                        detailColor = Color(0xFFAAAAAA),
                                        tier = if (model.isCloud) "" else model.tier,
                                        modality = { PlaygroundListBadge(model) },
                                        line2Extra = if (model.isCloud) {
                                            {
                                                Surface(
                                                    shape = RoundedCornerShape(4.dp),
                                                    color = Color(0xFF10283A),
                                                    border = BorderStroke(1.dp, Color(0xFF80D8FF).copy(alpha = 0.5f)),
                                                ) {
                                                    Text(
                                                        text = "☁️ API",
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = Color(0xFF80D8FF),
                                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                                    )
                                                }
                                            }
                                        } else {
                                            null
                                        },
                                    )
                                }
                        }
                    }
                }
            }

            // Selected Models Chips / List (Collapsible)
            if (selectedCandidates.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xFF1B1B20),
                    border = BorderStroke(1.dp, Color(0xFF2E2E36)),
                    modifier = Modifier.fillMaxWidth().clickable { isSelectionCollapsed = !isSelectionCollapsed },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${selectedCandidates.size} ${if (selectedCandidates.size == 1) "Model" else "Models"} in Benchmark${if (isSelectionCollapsed) " (Tap to expand)" else ""}",
                            color = Color(0xFF00E676),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Icon(
                            imageVector = if (isSelectionCollapsed) Icons.Default.ExpandMore else Icons.Default.ExpandLess,
                            contentDescription = if (isSelectionCollapsed) "Expand" else "Collapse",
                            tint = Color.Gray,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                if (!isSelectionCollapsed) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        selectedCandidates.forEach { cand ->
                            val hasResults = completedCandidateKeys.contains(cand.uniqueKey)
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (hasResults) Color(0xFF16251B) else Color(0xFF1E2024),
                                border = BorderStroke(1.dp, if (hasResults) Color(0xFF00E676).copy(alpha = 0.6f) else Color(0xFF383840)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(modifier = Modifier.padding(start = 2.dp, end = 2.dp)) {
                                    // Row 1: [check] (runs with Run Selected), modality icon, name (2 lines), Remove.
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        val ticked = BenchmarkRunSelection.isTicked(cand, untickedKeys)
                                        BenchmarkActionChip(
                                            text = "",
                                            icon = if (ticked && cand.isModelAvailable) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank,
                                            color = if (ticked && cand.isModelAvailable) Color(0xFF00E676) else Color(0xFF9E9E9E),
                                            enabled = cand.isModelAvailable,
                                            onClick = { onToggleTick(cand) },
                                            description = if (ticked) "Untick: skip on Run Selected" else "Tick: run on Run Selected",
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Icon(
                                            imageVector = getModalityIcon(cand.model.modality),
                                            contentDescription = null,
                                            tint = getModalityColor(cand.model.modality),
                                            modifier = Modifier.size(14.dp),
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            // Name only: voice and accel have their own controls in row 2.
                                            text = cand.model.displayName,
                                            color = Color.White,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        BenchmarkActionChip(
                                            text = "",
                                            icon = Icons.Default.Close,
                                            color = Color(0xFFBBBBBB),
                                            onClick = { onRemoveCandidate(cand) },
                                            description = "Remove",
                                        )
                                    }
                                    // Row 2: format, then voice / accel controls; the results button on the right.
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.Center,
                                            modifier = Modifier.padding(start = 12.dp).weight(1f),
                                        ) {
                                            Text(
                                                text = cand.model.format,
                                                color = Color(0xFF90CAF9),
                                                fontSize = 10.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.align(Alignment.CenterVertically),
                                            )
                                            // STT: streaming or batch, display only.
                                            if (accelerationTask == BenchmarkTask.STT && cand.model.sttMode.isNotBlank()) {
                                                Text(
                                                    text = cand.model.sttMode,
                                                    color = Color(0xFFAAAAAA),
                                                    fontSize = 10.5.sp,
                                                    modifier = Modifier.align(Alignment.CenterVertically),
                                                )
                                            }
                                            // Not installed: voice/accel as plain text so variants of one model stay distinguishable.
                                            if (!cand.isModelAvailable) {
                                                listOfNotNull(
                                                    cand.voiceId?.let { "Voice: $it" },
                                                    cand.acceleration?.let { "Accel: ${BenchmarkAcceleration.label(it)}" },
                                                ).forEach { label ->
                                                    Text(
                                                        text = label,
                                                        color = Color(0xFFAAAAAA),
                                                        fontSize = 10.5.sp,
                                                        modifier = Modifier.align(Alignment.CenterVertically),
                                                    )
                                                }
                                            }
                                            val voiceOptions = if (cand.isModelAvailable && cand.voiceId != null) voicesFor(cand.model) else emptyList()
                                            if (voiceOptions.isNotEmpty()) {
                                                val usedVoices = selectedCandidates.filter { it.model.id == cand.model.id }.map { it.voiceId }
                                                var voiceMenuOpen by remember { mutableStateOf(false) }
                                                Box {
                                                    BenchmarkActionChip(
                                                        text = "Voice: ${cand.voiceId}",
                                                        color = Color(0xFFCE93D8),
                                                        dropdown = true,
                                                        onClick = { voiceMenuOpen = true },
                                                    )
                                                    DropdownMenu(expanded = voiceMenuOpen, onDismissRequest = { voiceMenuOpen = false }) {
                                                        voiceOptions.filter { it == cand.voiceId || it !in usedVoices }.forEach { v ->
                                                            DropdownMenuItem(
                                                                text = { Text(v, fontSize = 12.sp) },
                                                                onClick = {
                                                                    voiceMenuOpen = false
                                                                    if (v != cand.voiceId) onChangeVoice(cand, v)
                                                                },
                                                            )
                                                        }
                                                    }
                                                }
                                                if (BenchmarkSpeech.nextUnusedVoice(voiceOptions, usedVoices) != null) {
                                                    BenchmarkActionChip(text = "+ Voice", color = Color(0xFF00B0FF), onClick = { onAddVoice(cand) })
                                                }
                                            }
                                            if (cand.isModelAvailable && BenchmarkAcceleration.hasProfiles(cand.model, accelerationTask)) {
                                                BenchmarkAccelerationControls(
                                                    cand = cand,
                                                    task = accelerationTask,
                                                    used = selectedCandidates
                                                        .filter { it.model.id == cand.model.id && it.voiceId == cand.voiceId && it.tuning == cand.tuning }
                                                        .map { it.acceleration },
                                                    onChange = onChangeAcceleration,
                                                    onAdd = onAddAcceleration,
                                                )
                                            }
                                            if (cand.isModelAvailable && BenchmarkTuningSweep.supportsTuning(cand.model, accelerationTask)) {
                                                BenchmarkTuningControls(
                                                    cand = cand,
                                                    onChange = onChangeTuning,
                                                    onAdd = onAddTuning,
                                                )
                                            }
                                        }
                                        if (hasResults) BenchmarkResultsButton(onClick = { onViewCandidateResult(cand) })
                                    }
                                    // Row 3: states only (not installed is one of them).
                                    val states = entryStates(cand)
                                    if (states.isNotEmpty()) {
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                            modifier = Modifier.padding(start = 12.dp, bottom = 8.dp),
                                        ) {
                                            states.forEach { s ->
                                                if (s.state == EntryState.FAILED) {
                                                    // The one tappable state: opens the entry's results with the full error.
                                                    BenchmarkActionChip(
                                                        text = s.text,
                                                        color = entryStateColor(s.state),
                                                        onClick = { onViewCandidateResult(cand) },
                                                        modifier = Modifier.align(Alignment.CenterVertically),
                                                    )
                                                } else {
                                                    BenchmarkStateLabel(s, Modifier.align(Alignment.CenterVertically))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Compact results button: the green results icon with "Results available" beneath it; the whole block is tappable. */
@Composable
private fun BenchmarkResultsButton(onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .padding(start = 4.dp, end = 4.dp)
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClickLabel = "View Model Results", onClick = onClick)
            .semantics { contentDescription = "View Model Results" }
            .padding(horizontal = 6.dp, vertical = 3.dp),
    ) {
        Icon(
            imageVector = Icons.Default.Assessment,
            contentDescription = null,
            tint = Color(0xFF00E676),
            modifier = Modifier.size(18.dp),
        )
        Text("Results available", color = Color(0xFF00E676), fontSize = 9.sp, maxLines = 1)
    }
}

/** Display-only state: filled pill, no border or ripple, so it never looks tappable. */
@Composable
private fun BenchmarkStateLabel(s: EntryStateChip, modifier: Modifier = Modifier) {
    val c = entryStateColor(s.state)
    Surface(shape = RoundedCornerShape(10.dp), color = c.copy(alpha = 0.16f), modifier = modifier) {
        Text(
            text = s.text,
            color = c,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
        )
    }
}

private fun entryStateColor(s: EntryState): Color = when (s) {
    EntryState.QUEUED -> Color(0xFFB0BEC5)
    EntryState.COOLING -> Color(0xFF00B0FF)
    EntryState.LOADING, EntryState.GENERATING, EntryState.RUNNING -> Color(0xFF00E5FF)
    EntryState.PARTIAL, EntryState.SKIPPED, EntryState.SPEED_DROP -> Color(0xFFFFA726)
    EntryState.FAILED, EntryState.NOT_INSTALLED, EntryState.THROTTLED -> BenchmarkErrors.ERROR_COLOR
    EntryState.ACCEL_MISMATCH -> BenchmarkAcceleration.MISMATCH_COLOR
}

/** Task 10: "Accel: GPU" picker (unsupported profiles shown disabled with the reason) and "+ Accel", as action chips. */
@Composable
private fun BenchmarkAccelerationControls(
    cand: BenchmarkCandidate,
    task: BenchmarkTask,
    used: List<String?>,
    onChange: (BenchmarkCandidate, String?) -> Unit,
    onAdd: (BenchmarkCandidate) -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        BenchmarkActionChip(
            text = "Accel: ${BenchmarkAcceleration.label(cand.acceleration)}",
            color = BenchmarkAcceleration.GPU_COLOR,
            dropdown = true,
            onClick = { menuOpen = true },
        )
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            BenchmarkAcceleration.PROFILES.filter { it == cand.acceleration || it !in used }.forEach { p ->
                val reason = BenchmarkAcceleration.disabledReason(cand.model, task, p)
                DropdownMenuItem(
                    enabled = reason == null,
                    text = {
                        Column {
                            Text(BenchmarkAcceleration.label(p), fontSize = 12.sp)
                            if (reason != null) Text(reason, fontSize = 10.sp, color = Color.Gray)
                        }
                    },
                    onClick = {
                        menuOpen = false
                        if (p != cand.acceleration) onChange(cand, p)
                    },
                )
            }
        }
    }
    if (BenchmarkAcceleration.nextUnused(cand.model, task, used) != null) {
        BenchmarkActionChip(text = "+ Accel", color = Color(0xFF00B0FF), onClick = { onAdd(cand) })
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun BenchmarkTuningControls(
    cand: BenchmarkCandidate,
    onChange: (BenchmarkCandidate, BenchmarkTuningProfile?) -> Unit,
    onAdd: (BenchmarkCandidate, BenchmarkTuningProfile) -> Unit,
) {
    var changeMenuOpen by remember { mutableStateOf(false) }
    var addMenuOpen by remember { mutableStateOf(false) }
    var customTargetIsAdd by remember { mutableStateOf<Boolean?>(null) }
    val presets = remember(cand.model.id, cand.model.format) { BenchmarkTuningSweep.presetsFor(cand.model) }
    val currentLabel = cand.tuning?.takeUnless { it.isDefault }?.shortLabel() ?: "Default"

    Box {
        BenchmarkActionChip(
            text = "Tune: $currentLabel",
            color = Color(0xFF80CBC4),
            dropdown = true,
            onClick = { changeMenuOpen = true },
        )
        DropdownMenu(expanded = changeMenuOpen, onDismissRequest = { changeMenuOpen = false }) {
            DropdownMenuItem(
                text = { Text("Default (Hub saved)", fontSize = 12.sp) },
                onClick = {
                    changeMenuOpen = false
                    onChange(cand, null)
                },
            )
            presets.forEach { (name, profile) ->
                DropdownMenuItem(
                    text = { Text(name, fontSize = 12.sp) },
                    onClick = {
                        changeMenuOpen = false
                        onChange(cand, profile)
                    },
                )
            }
            DropdownMenuItem(
                text = { Text("Custom\u2026", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) },
                onClick = {
                    changeMenuOpen = false
                    customTargetIsAdd = false
                },
            )
        }
    }

    Box {
        BenchmarkActionChip(
            text = "+ Tune",
            color = Color(0xFF00B0FF),
            dropdown = true,
            onClick = { addMenuOpen = true },
        )
        DropdownMenu(expanded = addMenuOpen, onDismissRequest = { addMenuOpen = false }) {
            presets.forEach { (name, profile) ->
                DropdownMenuItem(
                    text = { Text(name, fontSize = 12.sp) },
                    onClick = {
                        addMenuOpen = false
                        onAdd(cand, profile)
                    },
                )
            }
            DropdownMenuItem(
                text = { Text("Custom\u2026", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) },
                onClick = {
                    addMenuOpen = false
                    customTargetIsAdd = true
                },
            )
        }
    }

    customTargetIsAdd?.let { isAdd ->
        BenchmarkCustomTuningDialog(
            model = cand.model,
            initial = cand.tuning ?: BenchmarkTuningProfile(),
            confirmLabel = if (isAdd) "Add Entry" else "Apply",
            onDismiss = { customTargetIsAdd = null },
            onConfirm = { profile ->
                customTargetIsAdd = null
                val normalized = profile.takeUnless { it.isDefault }
                if (isAdd) {
                    if (normalized != null) onAdd(cand, normalized)
                } else {
                    onChange(cand, normalized)
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun BenchmarkCustomTuningDialog(
    model: PlaygroundModel,
    initial: BenchmarkTuningProfile,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (BenchmarkTuningProfile) -> Unit,
) {
    val isTensorFold = remember(model.id, model.format) { BenchmarkTuningSweep.isTensorFold(model) }
    var fastMode by remember { mutableStateOf(initial.tfFastMode) }
    var expBits by remember { mutableStateOf(initial.tfExpBits) }
    var cacheMib by remember { mutableStateOf(initial.moeCacheMib) }
    var mtpEnabled by remember { mutableStateOf(initial.tfMtpEnabled) }
    var prefillChunk by remember { mutableStateOf(initial.tfPrefillChunk) }
    var contextLength by remember { mutableStateOf(initial.contextLength) }
    var threadCount by remember { mutableStateOf(initial.threadCount) }
    var thoughtTier by remember { mutableStateOf(initial.thoughtTier) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Tuning Override \u00B7 ${model.displayName}", fontSize = 15.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScrollWithIndicator(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (isTensorFold) {
                    Text("Dense Precision (TF_VK_Q4)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(null to "Hub", true to "Fast (4b)", false to "Exact (8b)").forEach { (v, label) ->
                            FilterChip(selected = fastMode == v, onClick = { fastMode = v }, label = { Text(label, fontSize = 11.sp) })
                        }
                    }
                    Text("Expert Cache Precision (TF_VK_EXP_BITS)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(null to "Hub", 4 to "4-bit", 3 to "3-bit", 2 to "2-bit").forEach { (v, label) ->
                            FilterChip(selected = expBits == v, onClick = { expBits = v }, label = { Text(label, fontSize = 11.sp) })
                        }
                    }
                    Text("MoE Cache (TF_VK_CACHE_MB)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(null to "Hub", 1024 to "1024M", 1536 to "1536M", 2048 to "2048M", 3072 to "3072M").forEach { (v, label) ->
                            FilterChip(selected = cacheMib == v, onClick = { cacheMib = v }, label = { Text(label, fontSize = 11.sp) })
                        }
                    }
                    Text("MTP Draft Head (TF_VK_MTP)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(null to "Hub", true to "On", false to "Off").forEach { (v, label) ->
                            FilterChip(selected = mtpEnabled == v, onClick = { mtpEnabled = v }, label = { Text(label, fontSize = 11.sp) })
                        }
                    }
                    Text("Prefill Chunk (TF_VK_PREFILL_CHUNK)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(null to "Hub", 0 to "Off", 32 to "32", 64 to "64", 128 to "128").forEach { (v, label) ->
                            FilterChip(selected = prefillChunk == v, onClick = { prefillChunk = v }, label = { Text(label, fontSize = 11.sp) })
                        }
                    }
                } else {
                    Text("Context Length", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(null to "Hub", 2048 to "2K", 4096 to "4K", 8192 to "8K").forEach { (v, label) ->
                            FilterChip(selected = contextLength == v, onClick = { contextLength = v }, label = { Text(label, fontSize = 11.sp) })
                        }
                    }
                    Text("CPU Threads", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(null to "Hub", 2 to "2T", 4 to "4T", 6 to "6T", 8 to "8T").forEach { (v, label) ->
                            FilterChip(selected = threadCount == v, onClick = { threadCount = v }, label = { Text(label, fontSize = 11.sp) })
                        }
                    }
                }
                Text("Thinking", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(null to "Bench Default", "off" to "Off", "low" to "Low", "high" to "High").forEach { (v, label) ->
                        FilterChip(selected = thoughtTier == v, onClick = { thoughtTier = v }, label = { Text(label, fontSize = 11.sp) })
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm(
                        BenchmarkTuningProfile(
                            contextLength = contextLength,
                            threadCount = threadCount,
                            thoughtTier = thoughtTier,
                            moeCacheMib = cacheMib,
                            tfFastMode = fastMode,
                            tfExpBits = expBits,
                            tfMtpEnabled = mtpEnabled,
                            tfPrefillChunk = prefillChunk,
                        ),
                    )
                },
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
