package org.bindx.manager.ui.components.playground

import org.bindx.client.ui.playground.PlaygroundAudioPlayerCard
import org.bindx.client.ui.playground.TtsSamplePhraseChips
import org.bindx.client.ui.playground.TtsSamplePhrases

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.bindx.core.Modality
import org.bindx.manager.ui.components.ModelStatusParkingStrip
import org.bindx.manager.ui.components.ParkingModality
import org.bindx.manager.ui.components.ResidentModalitySlot
import org.bindx.runtime.common.attachment.ImageAttachmentHelper
import org.bindx.runtime.common.attachment.ImageAttachmentMeta
import org.bindx.runtime.common.hardware.HardwareThermalMonitor
import org.bindx.runtime.common.ui.ModalityTags
import org.bindx.runtime.common.ui.chat.DraftImageAttachmentStrip
import org.bindx.runtime.common.ui.chat.VideoAttachmentCard
import org.bindx.runtime.common.ui.rememberMultiLineEntry
import org.bindx.runtime.common.ui.statuschrome.ModelChromeStatus
import org.bindx.runtime.common.ui.verticalScrollWithIndicator

// Benchmark setup column (split from BenchmarkWorkspaceView.kt, Sprint 26).

@Composable
internal fun BenchmarkWorkspaceState.BenchmarkWorkspaceSections(
    modifier: Modifier,
    tutorial: org.bindx.manager.ui.components.TutorialState,
    modalityRequirements: List<ModalityRequirement>,
) {
    val turnLabels = if (benchmarkTask == BenchmarkTask.STT) benchmarkClips.map { it.label } else prompts
    val turnInputsReady = BenchmarkRunControls.inputsReady(benchmarkTask, prompts, benchmarkClips.size)
    val taskResults = BenchmarkTaskScope.resultsFor(results, benchmarkTask)

    // Setup & Configuration Screen
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(vertical = 6.dp)
            .verticalScrollWithIndicator(rememberScrollState())
            .padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Tutorial (What / Why / How + thermal notes); "(i) Notice" on the Benchmark row reopens it.
        org.bindx.manager.ui.components.FeatureTutorialCard(tutorial)

        // Top Toolbar: Named Benchmark Selector & Live Thermal Clickable Gauge
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Benchmark Name Pill with Dropdown Menu (shrinks with an ellipsis so the row never wraps)
            Box(modifier = Modifier.weight(1f, fill = false)) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF222228),
                    border = BorderStroke(1.dp, Color(0xFF333333)),
                    modifier = Modifier.clickable { showBenchmarkListMenu = true },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(imageVector = Icons.Default.Bookmark, contentDescription = null, tint = Color(0xFF00E676), modifier = Modifier.size(14.dp))
                        Text(
                            text = currentBenchmarkName,
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Icon(imageVector = Icons.Default.ArrowDropDown, contentDescription = null, tint = Color.Gray, modifier = Modifier.size(16.dp))
                    }
                }

                DropdownMenu(
                    expanded = showBenchmarkListMenu,
                    onDismissRequest = { showBenchmarkListMenu = false },
                    modifier = Modifier.background(Color(0xFF1E1E22)),
                ) {
                    DropdownMenuItem(
                        text = { Text("+ Save Benchmark As...", color = Color(0xFF00E676), fontSize = 12.5.sp, fontWeight = FontWeight.Bold) },
                        onClick = {
                            showBenchmarkListMenu = false
                            newBenchmarkNameInput = currentBenchmarkName
                            showSaveDialog = true
                        },
                    )
                    HorizontalDivider(color = Color(0xFF333333))
                    BenchmarkTaskScope.offeredFor(savedBenchmarks, benchmarkTask).forEach { config ->
                        val isPreset = BenchmarkTaskScope.isPreset(config, SAMPLE_BENCHMARKS)
                        val isCurrent = BenchmarkTaskScope.isSlot(config, currentBenchmarkName, benchmarkTask)
                        DropdownMenuItem(
                            text = {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f, fill = false)) {
                                        Text(
                                            // Each task is its own slot under a name.
                                            text = "${config.name} \u00B7 ${BenchmarkTaskScope.task(config).label}",
                                            color = if (isCurrent) Color(0xFF00E676) else Color.White,
                                            fontSize = 12.sp,
                                            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                        )
                                        if (isPreset) {
                                            Text("Built-in Preset", color = Color(0xFF00B0FF), fontSize = 10.sp)
                                        }
                                    }
                                    if (!isPreset) {
                                        IconButton(
                                            onClick = {
                                                if (BenchmarkEntries.savedResultCount(config) > 0) {
                                                    showBenchmarkListMenu = false
                                                    pendingDeleteConfig = config
                                                } else {
                                                    deleteSaved(config)
                                                }
                                            },
                                            modifier = Modifier.size(24.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Delete,
                                                contentDescription = "Delete Benchmark",
                                                tint = Color(0xFFFF5252),
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    }
                                }
                            },
                            onClick = {
                                showBenchmarkListMenu = false
                                requestOpen(config)
                            },
                        )
                    }
                }
            }

            // Right side: Settings Button & Thermal Clickable Badge with Modality Parking Strip
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                // Modality status parking strip: only visible when a model is active/transitioning, or executing
                if (currentExecutionStatus != null && currentExecutionStatus != ModelChromeStatus.IDLE) {
                    val parkingModality = currentActiveModality ?: ParkingModality.TEXT
                    ModelStatusParkingStrip(
                        slots = listOf(
                            ResidentModalitySlot(
                                modality = parkingModality,
                                status = currentExecutionStatus ?: ModelChromeStatus.IDLE,
                            ),
                        ),
                        modifier = Modifier.height(34.dp),
                    )
                }

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF222228),
                    border = BorderStroke(1.dp, Color(0xFF333333)),
                    modifier = Modifier.clickable { isSettingsFullScreen = true },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(imageVector = Icons.Default.Tune, contentDescription = null, tint = Color(0xFF00E676), modifier = Modifier.size(14.dp))
                        Text(text = "Settings", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                    }
                }

                val snapshot = rememberLiveThermalSnapshot()
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF1E1E22),
                    border = BorderStroke(1.dp, Color(0xFF2A2A2A)),
                    modifier = Modifier.clickable { showThermalDialog = true },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Thermostat,
                            contentDescription = null,
                            tint = if (snapshot.peakTempCelsius >= 45f) Color(0xFFFF5252) else Color(0xFF00E676),
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = formatThermalChip(snapshot),
                            color = Color.LightGray,
                            fontSize = 10.sp,
                            lineHeight = 11.sp,
                            maxLines = 2,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }

        // Benchmark task (Task 8): sets which models can be picked and which metrics are measured.
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("Benchmark:", color = Color.Gray, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
            // Task chips scroll sideways as modalities are added; Notice stays pinned at the end.
            Row(
                modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BENCHMARK_TASKS_OFFERED.forEach { task ->
                    FilterChip(
                        selected = benchmarkTask == task,
                        onClick = { switchTask(task) },
                        enabled = !isBenchmarkRunning,
                        label = { Text(task.label, fontSize = 12.sp, maxLines = 1, softWrap = false) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Color(0xFF00E676).copy(alpha = 0.2f),
                            selectedLabelColor = Color(0xFF00E676),
                            labelColor = Color.LightGray,
                        ),
                    )
                }
            }
            // Reopens the tutorial, even after "Don't show again".
            Row(
                modifier = Modifier
                    .clickable { tutorial.open() }
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Icon(Icons.Default.Info, contentDescription = null, tint = Color(0xFFE5A93C), modifier = Modifier.size(13.dp))
                Text("Notice", color = Color(0xFFE5A93C), fontSize = 11.sp, maxLines = 1, softWrap = false)
            }
        }

        // Candidate Selector Dropdown (Replaces static card, uses single-model dropdown design)
        BenchmarkCandidateDropdownSelector(
            models = availableModels,
            selectedCandidates = selectedCandidates,
            completedCandidateKeys = taskResults.filterValues { it.isFinished || it.turns.isNotEmpty() }.keys,
            onToggleCandidate = { cand ->
                val entries = selectedCandidates.filter { it.model.id == cand.model.id }
                if (entries.isNotEmpty()) requestRemoval(entries) else selectedCandidates = selectedCandidates + cand
            },
            onRemoveCandidate = { cand -> requestRemoval(listOf(cand)) },
            untickedKeys = untickedKeys,
            // Untick never confirms: it only skips the entry on the next Run Selected.
            entryStates = { cand ->
                val run = if (isBenchmarkRunning) {
                    BenchmarkRunProgress(
                        queue = runQueueKeys,
                        currentKey = selectedCandidates.toList().getOrNull(currentRunningCandidateIndex)?.uniqueKey,
                        coolingDown = isCoolingDown,
                        status = currentExecutionStatus,
                    )
                } else {
                    null
                }
                BenchmarkEntryState.chips(cand, taskResults[cand.uniqueKey], run)
            },
            onToggleTick = { cand ->
                untickedKeys = BenchmarkRunSelection.toggle(untickedKeys, cand)
                autoSaveResults(results, evenWithoutResults = true)
            },
            onViewCandidateResult = { cand ->
                val candIndex = selectedCandidates.indexOfFirst { it.uniqueKey == cand.uniqueKey }
                resultsInitialPageIndex = if (candIndex >= 0) candIndex else 0
                isResultsViewActive = true
            },
            requirements = modalityRequirements,
            requiredFilters = BenchmarkModalityGate.requiredFilters(
                benchmarkTask,
                benchmarkImages.count { it.isImage },
                benchmarkImages.any { it.isVideo },
            ),
            voicesFor = { m -> if (benchmarkTask == BenchmarkTask.TTS) BenchmarkSpeech.voiceOptions(m.id, m.voices) else emptyList() },
            // With results the old entry keeps them and the new combo gets its own entry; else edit in place.
            onChangeVoice = { cand, voice ->
                selectedCandidates = BenchmarkEntries.change(
                    selectedCandidates.toList(),
                    cand,
                    cand.copy(voiceId = voice),
                    BenchmarkEntries.resultKeys(results),
                ).toSet()
            },
            onAddVoice = { cand ->
                val used = selectedCandidates.filter { it.model.id == cand.model.id }.map { it.voiceId }
                val next = BenchmarkSpeech.nextUnusedVoice(BenchmarkSpeech.voiceOptions(cand.model.id, cand.model.voices), used)
                    ?: error("No unused voice for ${cand.model.displayName}")
                // Insert right after the last candidate of the same model so voices stay grouped.
                val list = selectedCandidates.toMutableList()
                list.add(list.indexOfLast { it.model.id == cand.model.id } + 1, cand.copy(voiceId = next))
                selectedCandidates = list.toSet()
            },
            accelerationTask = benchmarkTask,
            onChangeAcceleration = { cand, profile ->
                selectedCandidates = BenchmarkEntries.change(
                    selectedCandidates.toList(),
                    cand,
                    cand.copy(acceleration = profile),
                    BenchmarkEntries.resultKeys(results),
                ).toSet()
            },
            onChangeTuning = { cand, tuning ->
                val normalized = tuning?.takeUnless { it.isDefault }
                selectedCandidates = BenchmarkEntries.change(
                    selectedCandidates.toList(),
                    cand,
                    cand.copy(tuning = normalized),
                    BenchmarkEntries.resultKeys(results),
                ).toSet()
            },
            onAddTuning = { cand, tuning ->
                val normalized = tuning.takeUnless { it.isDefault }
                val added = cand.copy(tuning = normalized)
                if (selectedCandidates.none { it.uniqueKey == added.uniqueKey }) {
                    val list = selectedCandidates.toMutableList()
                    list.add(list.indexOfLast { it.model.id == cand.model.id } + 1, added)
                    selectedCandidates = list.toSet()
                }
            },
            onAddAcceleration = { cand ->
                val used = selectedCandidates.filter { it.model.id == cand.model.id && it.voiceId == cand.voiceId && it.tuning == cand.tuning }.map { it.acceleration }
                val next = BenchmarkAcceleration.nextUnused(cand.model, benchmarkTask, used)
                    ?: error("No unused acceleration profile for ${cand.model.displayName}")
                // Keep a model's profiles grouped, like voices.
                val list = selectedCandidates.toMutableList()
                list.add(list.indexOfLast { it.model.id == cand.model.id } + 1, cand.copy(acceleration = next))
                selectedCandidates = list.toSet()
            },
        )

        // STT test clips (Task 8) replace prompts for speech-to-text runs.
        if (benchmarkTask == BenchmarkTask.STT) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF18181C)),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, Color(0xFF2C2C2C)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Test Audio Clips", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        org.bindx.runtime.common.ui.InfoIconButton(
                            title = "Test audio clips",
                            infoText = BenchmarkSttInputs.CLIPS_INFO,
                        )
                    }
                    if (benchmarkClips.isEmpty()) {
                        Text("Add at least one clip to run an STT benchmark.", color = Color.Gray, fontSize = 11.sp)
                    }
                    benchmarkClips.forEachIndexed { idx, clip ->
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "Clip ${idx + 1}: ${clip.label}",
                                    color = Color(0xFF00E676),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(
                                    onClick = { guardedEdit { benchmarkClips = benchmarkClips.filterIndexed { i, _ -> i != idx } } },
                                    enabled = !isBenchmarkRunning,
                                    modifier = Modifier.size(24.dp),
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "Remove clip", tint = Color.Gray, modifier = Modifier.size(14.dp))
                                }
                            }
                            // Listen before, during or after a run (plays in the Manager, not the runtime).
                            val clipFile = remember(clip.path) { java.io.File(clip.path) }
                            if (clipFile.exists()) {
                                PlaygroundAudioPlayerCard(audioFile = clipFile, decodedWav = null, caption = "Input clip")
                            } else {
                                Text("Clip file missing: ${clip.path}", color = Color(0xFFFF8A80), fontSize = 11.sp)
                            }
                            OutlinedTextField(
                                value = clip.expectedTranscript,
                                onValueChange = { v ->
                                    guardedEdit { benchmarkClips = benchmarkClips.mapIndexed { i, c -> if (i == idx) c.copy(expectedTranscript = v) else c } }
                                },
                                enabled = !isBenchmarkRunning,
                                label = { Text("Expected transcript (for WER)", fontSize = 10.sp) },
                                placeholder = { Text("What the clip says; leave empty to skip WER", fontSize = 11.sp) },
                                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 12.sp, color = Color.White),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { pickAudioClip() }, enabled = !isBenchmarkRunning) {
                            Text("+ Audio File", fontSize = 12.sp)
                        }
                        OutlinedButton(onClick = { addClip { BenchmarkSttInputs.importSample(context) } }, enabled = !isBenchmarkRunning) {
                            Text("+ Sample Speech", fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // Prompt Queue Card (Prompt 1 + Follow-ups)
        if (benchmarkTask != BenchmarkTask.STT) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF18181C)),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, Color(0xFF2C2C2C)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = when (benchmarkTask) {
                            BenchmarkTask.TTS -> "Text to Speak"
                            BenchmarkTask.IMAGE -> "Image Prompt(s)"
                            else -> "Benchmark Evaluation Prompt(s)"
                        },
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                    )

                    prompts.forEachIndexed { index, promptText ->
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = if (index == 0) "Primary Prompt (Turn 1):" else "Follow-up Prompt (Turn ${index + 1}):",
                                    color = if (index == 0) Color(0xFF00E676) else Color(0xFF00B0FF),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (benchmarkTask == BenchmarkTask.TTS && promptText.isNotBlank() && !isBenchmarkRunning) {
                                        PlaygroundPromptClearButton(onClick = {
                                            guardedEdit { prompts = prompts.mapIndexed { i, txt -> if (i == index) "" else txt } }
                                        })
                                    }
                                    val isExpanded = expandedPromptIndex == index
                                    IconButton(
                                        onClick = { expandedPromptIndex = if (isExpanded) null else index },
                                        modifier = Modifier.size(24.dp),
                                    ) {
                                        Icon(
                                            imageVector = if (isExpanded) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                                            contentDescription = if (isExpanded) "Collapse" else "Expand Editor",
                                            tint = if (isExpanded) Color(0xFF00E676) else Color.Gray,
                                            modifier = Modifier.size(15.dp),
                                        )
                                    }
                                    if (index > 0) {
                                        TextButton(
                                            onClick = {
                                                guardedEdit {
                                                    prompts = prompts.filterIndexed { i, _ -> i != index }
                                                    expectedAnswers = expectedAnswers.filterIndexed { i, _ -> i != index }
                                                    if (expandedPromptIndex == index) expandedPromptIndex = null
                                                }
                                            },
                                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                                            modifier = Modifier.height(24.dp),
                                        ) {
                                            Text("Remove", color = Color(0xFFFF5252), fontSize = 11.sp)
                                        }
                                    }
                                }
                            }

                            if (benchmarkTask == BenchmarkTask.TTS) {
                                // Same sample texts as the TTS Playground; editing the field below makes it custom text.
                                val phrases = TtsSamplePhrases.load(context)
                                TtsSamplePhraseChips(
                                    count = phrases.size,
                                    selectedIndex = TtsSamplePhrases.indexOf(phrases, promptText),
                                    onClick = { i ->
                                        guardedEdit { prompts = prompts.mapIndexed { pi, txt -> if (pi == index) phrases[i] else txt } }
                                    },
                                    enabled = !isBenchmarkRunning,
                                )
                            }
                            val isCurrentExpanded = expandedPromptIndex == index
                            val entry = rememberMultiLineEntry(
                                maxLines = if (isCurrentExpanded) 16 else 3,
                                minHeight = if (isCurrentExpanded) 180.dp else Dp.Unspecified,
                                maxHeight = if (isCurrentExpanded) 320.dp else null,
                                focusedBorderColor = Color(0xFF00E676),
                                unfocusedBorderColor = Color(0xFF333333),
                            )
                            OutlinedTextField(
                                value = promptText,
                                onValueChange = { newTxt ->
                                    guardedEdit { prompts = prompts.mapIndexed { i, txt -> if (i == index) newTxt else txt } }
                                },
                                placeholder = { Text("Enter prompt text...", fontSize = 12.sp, color = Color.Gray) },
                                modifier = Modifier.fillMaxWidth().then(entry.modifier),
                                interactionSource = entry.interactionSource,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = Color.Transparent,
                                    unfocusedBorderColor = Color.Transparent,
                                    focusedTextColor = Color.White,
                                    unfocusedTextColor = Color.White,
                                ),
                                maxLines = entry.fieldMaxLines,
                            )

                            // Expected answer is text eval only. TTS has no text answer. Image generation has no eval.
                            val curExpected = expectedAnswers.getOrNull(index) ?: ""
                            if (benchmarkTask != BenchmarkTask.TTS && benchmarkTask != BenchmarkTask.IMAGE) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    OutlinedTextField(
                                        value = curExpected,
                                        onValueChange = { newExp ->
                                            guardedEdit {
                                                val updated = expectedAnswers.toMutableList()
                                                while (updated.size <= index) updated.add("")
                                                updated[index] = newExp
                                                expectedAnswers = updated
                                            }
                                        },
                                        placeholder = { Text("Expected Answer / Substring (Optional for auto-eval)...", fontSize = 11.sp, color = Color.DarkGray) },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f),
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedBorderColor = Color(0xFF00E676),
                                            unfocusedBorderColor = Color(0xFF262626),
                                            focusedTextColor = Color.White,
                                            unfocusedTextColor = Color.White,
                                        ),
                                    )
                                    IconButton(
                                        onClick = { showExpectedAnswerInfoDialog = true },
                                        modifier = Modifier.size(28.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Info,
                                            contentDescription = "Expected Answer Info",
                                            tint = Color.Gray,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Follow-up turns are Text only: TTS speaks one text, STT transcribes one clip per turn.
                    if (benchmarkTask == BenchmarkTask.TEXT) {
                        TextButton(
                            onClick = {
                                guardedEdit {
                                    prompts = prompts + "Now summarize the above in exactly ten words."
                                    expectedAnswers = expectedAnswers + ""
                                }
                            },
                            enabled = !isBenchmarkRunning,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                            modifier = Modifier.height(26.dp),
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, tint = Color(0xFF00B0FF), modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(3.dp))
                            Text("Add Follow-up", color = Color(0xFF00B0FF), fontSize = 11.sp, maxLines = 1)
                        }
                    }

                    if (benchmarkTask == BenchmarkTask.TEXT) BenchmarkAttachments()
                }
            }
        }

        // Run controls: shared by Text, TTS and STT (outside the prompt card, which STT replaces with clips).
        // Row 1 (with results): View Results | Re-run All. Row 2: full-width Run Selected (N).
        val runControls = BenchmarkRunControls.state(selectedCandidates, untickedKeys, taskResults.keys, turnInputsReady, isBenchmarkRunning)

        val startRun: (List<BenchmarkCandidate>) -> Unit = { runList ->
            // Keep old data: only entries that actually run get their result replaced.
            results = BenchmarkInstallCheck.resultsForRerun(results, selectedCandidates.map { it.uniqueKey }.toSet())
            runEpoch++
            val epoch = runEpoch
            cancelRequested = false
            isBenchmarkRunning = true
            runQueueKeys = runList.map { it.uniqueKey }
            resultsInitialPageIndex = 0
            isResultsViewActive = true
            val snap = HardwareThermalMonitor.takeSnapshot(context)
            suiteStartingTemp = snap.socTempCelsius
            thermalPoints = listOf(
                BenchmarkThermalPoint(
                    timestampMs = System.currentTimeMillis(),
                    tempCelsius = snap.socTempCelsius,
                    batteryTempCelsius = snap.batteryTempCelsius,
                    eventLabel = "Suite Restarted",
                ),
            )

            val bindxClient = bindxClient
            coroutineScope.launch {
                runSerialBenchmarkSuite(
                    context = context,
                    client = bindxClient,
                    candidates = runList,
                    prompts = turnLabels,
                    expectedAnswers = expectedAnswers,
                    images = benchmarkImages,
                    clips = benchmarkClips,
                    task = benchmarkTask,
                    settings = benchmarkSettings,
                    onUpdateResult = { res ->
                        if (epoch == runEpoch) results = results + (res.candidate.uniqueKey to res)
                    },
                    previousResult = { c -> results[c.uniqueKey] },
                    onRecordThermalRaw = { pt ->
                        if (epoch == runEpoch) thermalPoints = thermalPoints + pt
                    },
                    onCommitModelThermal = { key ->
                        if (epoch == runEpoch) {
                            untickedKeys = BenchmarkRunSelection.untickFinished(untickedKeys, key)
                            val slice = BenchmarkThermalSeries.forModel(thermalPoints, key)
                            val current = results[key]
                            if (slice.isNotEmpty() && current != null) {
                                results = results + (key to current.copy(thermalPoints = slice))
                            }
                        }
                    },
                    onStatusChange = { idx, status, chromeStatus, modality ->
                        if (epoch == runEpoch) {
                            currentRunningCandidateIndex = BenchmarkRunSelection.displayIndex(selectedCandidates.toList(), runList, idx)
                            cooldownStatusText = status
                            currentExecutionStatus = chromeStatus
                            currentActiveModality = modality
                        }
                    },
                    isCancelRequested = { cancelRequested },
                    isSkipCooldownRequested = { skipCooldownRequested },
                    onCooldownActive = { active ->
                        if (epoch == runEpoch) {
                            skipCooldownRequested = false
                            isCoolingDown = active
                        }
                    },
                )
                if (epoch != runEpoch) return@launch
                isBenchmarkRunning = false
                runQueueKeys = emptyList()
                currentRunningCandidateIndex = -1
                cooldownStatusText = null
                isCoolingDown = false
                currentExecutionStatus = ModelChromeStatus.IDLE
                currentActiveModality = null
                sendUnloadBroadcast(context)
                autoSaveResults(results)
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (runControls.showViewResults) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BenchmarkRunRowButton(
                        label = "View Results (${BenchmarkEntries.completedCount(selectedCandidates, taskResults)})",
                        icon = Icons.Default.Assessment,
                        color = Color(0xFF00E676),
                        enabled = true,
                        onClick = {
                            resultsInitialPageIndex = selectedCandidates.size
                            isResultsViewActive = true
                        },
                        modifier = Modifier.weight(1f),
                    )
                    // Re-runs every entry, ticked or not; not-installed ones are marked Skipped and keep their results.
                    BenchmarkRunRowButton(
                        label = "Re-run All",
                        icon = Icons.Default.Refresh,
                        color = Color(0xFFFFA726),
                        enabled = runControls.rerunAllEnabled,
                        onClick = { startRun(runControls.rerunAll) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // Runs exactly the ticked, installed entries; the others keep their results.
            Button(
                onClick = { if (runControls.runSelectedEnabled) startRun(runControls.runSelected) },
                enabled = runControls.runSelectedEnabled,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E676)),
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Color.Black, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(runControls.runSelectedLabel, color = Color.Black, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun BenchmarkWorkspaceState.BenchmarkAttachments() {
    var menuOpen by remember { mutableStateOf(false) }
    val images = benchmarkImages.filter { it.isImage }
    val video = benchmarkImages.firstOrNull { it.isVideo }
    val documents = benchmarkImages.filter { it.isDocument }
    val offer = BenchmarkVisionInputs.mediaOffer(
        selectedCandidates.map { ModalityTags.of(it.model.modality, it.model.modalitiesCsv) },
        images.size,
        if (video != null) 1 else 0,
    )
    val canAdd = !isBenchmarkRunning && ImageAttachmentHelper.canAddAttachment(benchmarkImages.size)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Attachments (every turn): ${benchmarkImages.size}",
                color = Color(0xFFC4B5FD),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Box {
                TextButton(
                    onClick = { menuOpen = true },
                    enabled = canAdd,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                    modifier = Modifier.height(26.dp),
                ) {
                    Icon(Icons.Default.AttachFile, contentDescription = null, tint = Color(0xFFC4B5FD), modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(3.dp))
                    Text("Add Attachment", color = Color(0xFFC4B5FD), fontSize = 11.sp)
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("Document") },
                        onClick = {
                            menuOpen = false
                            pickBenchmarkDocument()
                        },
                        leadingIcon = { Icon(Icons.Default.Description, contentDescription = null, tint = Color(0xFFC4B5FD)) },
                    )
                    DropdownMenuItem(
                        text = { Text("Image") },
                        onClick = {
                            menuOpen = false
                            pickBenchmarkImage()
                        },
                        enabled = offer.images,
                        leadingIcon = { Icon(Icons.Default.Image, contentDescription = null, tint = Color(0xFFC4B5FD)) },
                    )
                    DropdownMenuItem(
                        text = { Text("Video") },
                        onClick = {
                            menuOpen = false
                            pickBenchmarkVideo()
                        },
                        enabled = offer.video,
                        leadingIcon = { Icon(Icons.Default.Movie, contentDescription = null, tint = Color(0xFFC4B5FD)) },
                    )
                }
            }
        }
        offer.note?.let { note ->
            Text(text = note, color = Color(0xFF9E9E9E), fontSize = 10.5.sp)
        }
        if (images.isNotEmpty()) {
            DraftImageAttachmentStrip(
                attachments = images.map { img ->
                    ImageAttachmentMeta(id = img.uri, name = img.name, mimeType = "image/jpeg", uriString = img.uri)
                },
                onRemoveAttachment = { id ->
                    if (!isBenchmarkRunning) {
                        guardedEdit { benchmarkImages = benchmarkImages.filterNot { it.isImage && it.uri == id } }
                    }
                },
                onPreviewAttachment = { bmp, title, specs ->
                    previewBitmap = bmp
                    previewTitle = title
                    previewSpecs = specs
                },
            )
        }
        video?.let { clip ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                VideoAttachmentCard(uriString = clip.uri, name = clip.name)
                TextButton(
                    onClick = { guardedEdit { benchmarkImages = benchmarkImages.filterNot { it === clip } } },
                    enabled = !isBenchmarkRunning,
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                ) {
                    Text("Remove", color = Color(0xFFFF5252), fontSize = 11.sp)
                }
            }
        }
        documents.forEach { doc ->
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Description, contentDescription = null, tint = Color.Gray, modifier = Modifier.size(14.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = doc.name,
                    color = Color.White,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = { guardedEdit { benchmarkImages = benchmarkImages.filterNot { it === doc } } },
                    enabled = !isBenchmarkRunning,
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                    modifier = Modifier.height(24.dp),
                ) {
                    Text("Remove", color = Color(0xFFFF5252), fontSize = 11.sp)
                }
            }
        }
    }
}
