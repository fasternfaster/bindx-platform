package org.bindx.manager.ui.components.playground

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.map
import org.bindx.runtime.common.ui.InfoIconButton
import org.bindx.runtime.common.ui.verticalScrollWithIndicator

/** Matrix layout for a mix of text / TTS / STT results. */
internal fun matrixColumnsFor(
    results: List<BenchmarkCandidateResult>,
    maxTurnCount: Int,
    hasAnyReasoning: Boolean,
    hasAnyEval: Boolean,
): List<SummaryMatrixColumn> {
    val speechTasks = results.filter { it.isSpeech }.map { it.task }.toSet()
    return buildSummaryMatrixColumns(
        maxTurnCount, hasAnyReasoning, hasAnyEval,
        hasText = results.isEmpty() || results.any { it.task == BenchmarkTask.TEXT },
        hasSpeech = speechTasks.isNotEmpty(),
        hasImage = results.any { it.isImage },
        hasWer = results.any { r -> r.turns.any { it.wordErrorRate != null } },
        hasIssues = BenchmarkErrors.anyIssue(results),
        firstOutTitle = when (speechTasks) {
            setOf(BenchmarkTask.STT) -> "1st Token"
            setOf(BenchmarkTask.TTS) -> "1st Audio"
            else -> "1st Out"
        },
    )
}

/**
 * One sortable column of the Summary Performance Matrix.
 * Header text uses [color], the same color as the cell text (per-cell overrides via [cellColor]).
 */
internal data class SummaryMatrixColumn(
    val id: String,
    val title: String,
    val width: androidx.compose.ui.unit.Dp,
    val color: Color,
    val text: (BenchmarkCandidateResult) -> String,
    /** Double for numeric columns, String for text columns, null when the cell is empty ("---"). */
    val sortValue: (BenchmarkCandidateResult) -> Any?,
    val cellColor: (BenchmarkCandidateResult) -> Color = { color },
    val bold: (BenchmarkCandidateResult) -> Boolean = { false },
    val monospace: Boolean = true,
    /** Numeric columns sort high-to-low on first tap, text columns A-Z. */
    val numeric: Boolean = true,
    /** Numeric columns where smaller is better (RTF, WER) sort low-to-high on first tap. */
    val lowerIsBetter: Boolean = false,
    /** Cell text wraps instead of ellipsizing (Model: the accel/voice suffix must stay visible). */
    val wrap: Boolean = false,
)

/** Natural ("numeric-aware") string compare: "Qwen 1.7B" < "Qwen 14B", case-insensitive. */
internal fun naturalCompare(a: String, b: String): Int {
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        val ca = a[i]
        val cb = b[j]
        if (ca.isDigit() && cb.isDigit()) {
            val si = i
            val sj = j
            while (i < a.length && a[i].isDigit()) i++
            while (j < b.length && b[j].isDigit()) j++
            val na = a.substring(si, i).trimStart('0')
            val nb = b.substring(sj, j).trimStart('0')
            if (na.length != nb.length) return na.length - nb.length
            val c = na.compareTo(nb)
            if (c != 0) return c
        } else {
            val c = ca.lowercaseChar().compareTo(cb.lowercaseChar())
            if (c != 0) return c
            i++
            j++
        }
    }
    return (a.length - i) - (b.length - j)
}

/** Numbers compare numerically, everything else naturally. */
internal fun compareMatrixValues(a: Any, b: Any): Int = if (a is Number && b is Number) {
    a.toDouble().compareTo(b.toDouble())
} else {
    naturalCompare(a.toString(), b.toString())
}

/** Stable sort; rows with no value ("---") always go last regardless of direction. */
internal fun <T> sortMatrixRows(rows: List<T>, ascending: Boolean, key: (T) -> Any?): List<T> {
    val (present, missing) = rows.partition { key(it) != null }
    val sorted = present.sortedWith { x, y ->
        val c = compareMatrixValues(key(x)!!, key(y)!!)
        if (ascending) c else -c
    }
    return sorted + missing
}

private fun fmt1(v: Double): String = String.format("%.1f", v)

internal fun buildSummaryMatrixColumns(
    maxTurnCount: Int,
    hasAnyReasoning: Boolean,
    hasAnyEval: Boolean,
    hasText: Boolean = true,
    hasSpeech: Boolean = false,
    hasWer: Boolean = false,
    firstOutTitle: String = "1st Audio",
    hasIssues: Boolean = false,
    hasImage: Boolean = false,
): List<SummaryMatrixColumn> {
    val cols = mutableListOf<SummaryMatrixColumn>()
    cols += SummaryMatrixColumn(
        id = "model", title = "Model", width = 130.dp, color = Color.White,
        text = { it.candidate.displayLabel }, sortValue = { it.candidate.displayLabel },
        cellColor = { r -> if (BenchmarkErrors.hasError(r)) BenchmarkErrors.ERROR_COLOR else Color.White },
        monospace = false, numeric = false, wrap = true,
    )
    if (hasIssues) {
        // Error state per row: red "Error: <message>", amber "Skipped", else "OK". Sorts A-Z like other text columns.
        cols += SummaryMatrixColumn(
            id = "status", title = "Status", width = 180.dp, color = Color(0xFFB0BEC5),
            text = { r -> BenchmarkErrors.statusText(r) }, sortValue = { r -> BenchmarkErrors.statusText(r) },
            cellColor = { r ->
                when {
                    BenchmarkErrors.hasError(r) -> BenchmarkErrors.ERROR_COLOR
                    r.skippedReason != null -> Color(0xFFFFA726)
                    else -> Color(0xFF00E676)
                }
            },
            bold = { r -> BenchmarkErrors.hasError(r) },
            monospace = false, numeric = false,
        )
    }
    cols += SummaryMatrixColumn(
        id = "format",
        title = "Format",
        width = 62.dp,
        color = Color(0xFF90CAF9),
        text = { it.candidate.model.format },
        sortValue = { it.candidate.model.format.ifBlank { null } },
        numeric = false,
    )
    if (hasText) cols += accelMatrixColumn()
    if (hasSpeech) {
        // Primary speech metric (TTS and STT): generation time / audio duration, lower is better; n/a when not reported.
        cols += SummaryMatrixColumn(
            id = "rtf", title = "RTF", width = 56.dp, color = BenchmarkSpeech.RTF_FAST_COLOR,
            text = { r -> BenchmarkSpeech.rtfText(r.overallRealTimeFactor) },
            sortValue = { r -> r.overallRealTimeFactor.takeIf { it > 0 } },
            cellColor = { r -> BenchmarkSpeech.rtfColor(r.overallRealTimeFactor) },
            bold = { true },
            lowerIsBetter = true,
        )
        cols += SummaryMatrixColumn(
            id = "ttfa",
            title = firstOutTitle,
            width = 70.dp,
            color = Color(0xFF00B0FF),
            text = { r -> r.turns.firstOrNull()?.takeIf { r.isSpeech && it.ttftMs > 0 }?.let { formatBenchmarkTtft(it.ttftMs) } ?: "---" },
            sortValue = { r -> r.turns.firstOrNull()?.takeIf { r.isSpeech && it.ttftMs > 0 }?.ttftMs?.toDouble() },
        )
        cols += SummaryMatrixColumn(
            id = "audio",
            title = "Audio",
            width = 62.dp,
            color = Color(0xFFCE93D8),
            text = { r -> if (r.totalAudioMs > 0) String.format("%.1fs", r.totalAudioMs / 1000.0) else "---" },
            sortValue = { r -> r.totalAudioMs.takeIf { it > 0 }?.toDouble() },
        )
    }
    if (hasWer) {
        cols += SummaryMatrixColumn(
            id = "wer",
            title = "WER",
            width = 58.dp,
            color = Color(0xFFFFD54F),
            text = { r -> r.meanWordErrorRate?.let { String.format("%.1f%%", it * 100) } ?: "---" },
            sortValue = { r -> r.meanWordErrorRate },
            bold = { true },
            lowerIsBetter = true,
        )
    }
    if (hasText) cols += textMatrixColumns(maxTurnCount, hasAnyReasoning)
    if (hasImage) cols += imageMatrixColumns()
    cols += peakRamMatrixColumn()
    cols += SummaryMatrixColumn(
        id = "total",
        title = "Total Time",
        width = 74.dp,
        color = Color(0xFFEC4899),
        text = { r -> String.format("%.2fs", r.totalDurationMs / 1000.0) },
        sortValue = { r -> r.totalDurationMs.toDouble() },
    )
    cols += SummaryMatrixColumn(
        id = "dtemp",
        title = "\u0394Temp",
        width = 60.dp,
        color = Color(0xFFFF5252),
        text = { r -> "+${fmt1(r.tempDeltaCelsius.toDouble())}\u00B0C" },
        sortValue = { r -> r.tempDeltaCelsius.toDouble() },
    )
    cols += thermalMatrixColumn()
    if (hasAnyEval) cols += evalMatrixColumn()
    return cols
}

/** Max Android thermal status over the run's turns: red "Throttled (X)" at MODERATE+, amber LIGHT, green NONE, "---" unknown. */
private fun thermalMatrixColumn(): SummaryMatrixColumn = SummaryMatrixColumn(
    id = "thermal", title = "Thermal", width = 148.dp, color = Color(0xFFB0BEC5),
    text = { r -> BenchmarkThrottle.thermalCell(r) },
    sortValue = { r -> BenchmarkThrottle.maxStatus(r)?.toDouble() },
    cellColor = { r -> BenchmarkThrottle.statusColor(BenchmarkThrottle.maxStatus(r)) },
    bold = { r -> BenchmarkThrottle.isThrottled(BenchmarkThrottle.maxStatus(r)) },
    monospace = false,
    wrap = true,
)

private fun imageMatrixColumns(): List<SummaryMatrixColumn> = listOf(
    SummaryMatrixColumn(
        id = "steps",
        title = "Steps",
        width = 64.dp,
        color = Color(0xFFFFCC80),
        text = { r -> stepsTakenText(r) },
        sortValue = { r -> r.turns.map { it.tokens }.filter { it > 0 }.takeIf { it.isNotEmpty() }?.average() },
        bold = { true },
    ),
    SummaryMatrixColumn(
        id = "step1",
        title = "1st Step",
        width = 70.dp,
        color = Color(0xFFF06292),
        text = { r -> r.turns.firstOrNull()?.ttftMs?.takeIf { it > 0L }?.let { formatBenchmarkTtft(it) } ?: "---" },
        sortValue = { r -> r.turns.firstOrNull()?.ttftMs?.takeIf { it > 0L }?.toDouble() },
        lowerIsBetter = true,
    ),
    SummaryMatrixColumn(
        id = "stepss",
        title = "Steps/s",
        width = 68.dp,
        color = Color(0xFFF48FB1),
        text = { r -> r.turns.map { it.tokPerSec }.filter { it > 0.0 }.takeIf { it.isNotEmpty() }?.average()?.let { fmt1(it) } ?: "---" },
        sortValue = { r -> r.turns.map { it.tokPerSec }.filter { it > 0.0 }.takeIf { it.isNotEmpty() }?.average() },
        bold = { true },
    ),
)

/** Steps the model actually ran. One number when every turn used the same count. */
private fun stepsTakenText(r: BenchmarkCandidateResult): String {
    val counts = r.turns.map { it.tokens }.filter { it > 0 }
    if (counts.isEmpty()) return "---"
    val distinct = counts.distinct()
    return if (distinct.size == 1) distinct.first().toString() else counts.joinToString("/")
}

private fun textMatrixColumns(maxTurnCount: Int, hasAnyReasoning: Boolean): List<SummaryMatrixColumn> {
    val cols = mutableListOf<SummaryMatrixColumn>()
    val turnIndices = if (maxTurnCount > 1) (0 until maxTurnCount).toList() else listOf(0)
    for (i in turnIndices) {
        val prefix = if (maxTurnCount > 1) "P${i + 1} " else ""
        cols += SummaryMatrixColumn(
            id = "ttft$i",
            title = if (maxTurnCount > 1) "${prefix}TTFT" else "TTFT",
            width = 62.dp,
            color = Color(0xFF00B0FF),
            text = { r -> r.turns.getOrNull(i)?.ttftMs?.takeIf { it > 0L }?.let { formatBenchmarkTtft(it) } ?: "---" },
            sortValue = { r -> r.turns.getOrNull(i)?.ttftMs?.takeIf { it > 0L }?.toDouble() },
            lowerIsBetter = true,
        )
        cols += SummaryMatrixColumn(
            id = "prefill$i",
            title = if (maxTurnCount > 1) "${prefix}Prefill" else "Prefill t/s",
            width = 80.dp,
            color = Color(0xFF81D4FA),
            text = { r -> r.turns.getOrNull(i)?.prefillTokPerSec?.takeIf { it > 0 }?.let { fmt1(it) } ?: "---" },
            sortValue = { r -> r.turns.getOrNull(i)?.prefillTokPerSec?.takeIf { it > 0 } },
        )
        cols += SummaryMatrixColumn(
            id = "gen$i",
            title = "${prefix}Gen t/s",
            width = 78.dp,
            color = Color(0xFF80CBC4),
            text = { r -> r.turns.getOrNull(i)?.tokPerSec?.takeIf { it > 0 }?.let { fmt1(it) } ?: "---" },
            sortValue = { r -> r.turns.getOrNull(i)?.tokPerSec?.takeIf { it > 0 } },
        )
    }
    cols += SummaryMatrixColumn(
        id = "avg",
        title = "Avg t/s",
        width = 66.dp,
        color = Color(0xFF00E676),
        text = { r -> if (r.overallTokPerSec > 0) fmt1(r.overallTokPerSec) else "---" },
        sortValue = { r -> r.overallTokPerSec.takeIf { it > 0 } },
        bold = { true },
    )
    // Fastest 16-token decode slice over the run's turns (client-side arrival times).
    cols += SummaryMatrixColumn(
        id = "peaktps",
        title = "Peak t/s",
        width = 68.dp,
        color = Color(0xFF69F0AE),
        text = { r -> BenchmarkThrottle.peakTps(r)?.let { fmt1(it) } ?: "---" },
        sortValue = { r -> BenchmarkThrottle.peakTps(r) },
    )
    // Secondary throttle hint, separate from Thermal: worst last/first 16-token slice ratio; amber below 0.75.
    cols += SummaryMatrixColumn(
        id = "tpsdrop",
        title = "TPS drop",
        width = 70.dp,
        color = Color(0xFFFFA726),
        text = { r -> BenchmarkThrottle.minTpsRatio(r)?.let { String.format(java.util.Locale.US, "%.2f\u00D7", it) } ?: "---" },
        sortValue = { r -> BenchmarkThrottle.minTpsRatio(r) },
        cellColor = { r -> BenchmarkThrottle.tpsColor(BenchmarkThrottle.minTpsRatio(r)) },
    )
    cols += SummaryMatrixColumn(
        id = "tokens",
        title = "Tokens",
        width = 62.dp,
        color = Color(0xFFFFD54F),
        text = { r -> "${r.totalTokens}" },
        sortValue = { r -> r.totalTokens.toDouble() },
        bold = { true },
    )
    if (hasAnyReasoning) {
        cols += SummaryMatrixColumn(
            id = "reasoning",
            title = "Reasoning",
            width = 76.dp,
            color = Color(0xFFCE93D8),
            text = { r -> if (r.totalThoughtTokens > 0) "${r.totalThoughtTokens}" else "---" },
            sortValue = { r -> r.totalThoughtTokens.takeIf { it > 0 }?.toDouble() },
            cellColor = { r -> if (r.totalThoughtTokens > 0) Color(0xFFCE93D8) else Color.DarkGray },
            bold = { r -> r.totalThoughtTokens > 0 },
        )
    }
    return cols
}

internal fun formatPeakRam(kb: Long): String = "${kb / 1024} MB"

/** Worker peak RSS (max over turns). Lower is better; "---" when the runtime did not measure it. */

/** Task 10: backend the turns ran on ("GPU"); "requested → actual" in red only when an explicit profile ran elsewhere. */
private fun accelMatrixColumn(): SummaryMatrixColumn = SummaryMatrixColumn(
    id = "accel",
    title = "Accel",
    width = 84.dp,
    color = BenchmarkAcceleration.GPU_COLOR,
    text = { r -> BenchmarkAcceleration.cellText(r) },
    sortValue = { r -> BenchmarkAcceleration.cellText(r) },
    cellColor = { r -> BenchmarkAcceleration.cellColor(r) },
    numeric = false,
)

private fun peakRamMatrixColumn(): SummaryMatrixColumn = SummaryMatrixColumn(
    id = "peakram",
    title = "Peak RAM",
    width = 76.dp,
    color = Color(0xFFFFAB40),
    text = { r -> r.peakRssKb?.let(::formatPeakRam) ?: "---" },
    sortValue = { r -> r.peakRssKb?.toDouble() },
)

private fun evalMatrixColumn(): SummaryMatrixColumn = SummaryMatrixColumn(
    id = "eval",
    title = "Eval",
    width = 56.dp,
    color = Color(0xFF00E676),
    text = { r -> evalLabel(r) },
    sortValue = { r ->
        when (evalLabel(r)) {
            "PASS" -> 1.0
            "FAIL" -> 0.0
            else -> null
        }
    },
    cellColor = { r ->
        when (evalLabel(r)) {
            "PASS" -> Color(0xFF00E676)
            "FAIL" -> Color(0xFFFF5252)
            else -> Color.Gray
        }
    },
    bold = { true },
)

private fun evalLabel(r: BenchmarkCandidateResult): String {
    val evalTurns = r.turns.mapNotNull { it.evalPassed }
    return when {
        evalTurns.isEmpty() -> "--"
        evalTurns.all { it } -> "PASS"
        else -> "FAIL"
    }
}

/**
 * Summary Performance Matrix View comparing all tested candidates.
 * Tap a column heading to sort (tap again to flip direction).
 */
@Composable
fun BenchmarkSummaryMatrixView(
    results: List<BenchmarkCandidateResult>,
    prompts: List<String>,
    showEvalColumn: Boolean = true,
    benchmarkName: String? = null,
    benchmarkSettings: BenchmarkSettings? = null,
    onCopyMarkdown: () -> Unit,
    onBack: (() -> Unit)? = null,
    onOpenThermalGraph: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val matrixContext = LocalContext.current
    var hiddenColumns by remember { mutableStateOf(BenchmarkMatrixColumns.loadHidden(matrixContext)) }
    var showColumnsMenu by remember { mutableStateOf(false) }
    var showOptionsMenu by remember { mutableStateOf(false) }
    // Portrait: one options button (Columns, Copy MD, Thermal graph). Landscape: those buttons, plus the SoC/Bat chip.
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val maxTurnCount = prompts.size.coerceAtLeast(results.maxOfOrNull { it.turns.size } ?: 1)
    val hasAnyEval = showEvalColumn && results.any { r -> r.turns.any { it.evalPassed != null } }
    val hasAnyReasoning = results.any { it.totalThoughtTokens > 0 }
    val allColumns = remember(results, maxTurnCount, hasAnyReasoning, hasAnyEval) {
        matrixColumnsFor(results, maxTurnCount, hasAnyReasoning, hasAnyEval)
    }
    val columns = BenchmarkMatrixColumns.visible(allColumns, hiddenColumns)
    val menuColumns = allColumns
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF16161A)),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, Color(0xFF2C2C2C)),
            modifier = Modifier.weight(1f).fillMaxHeight(),
        ) {
            Column(
                modifier = Modifier
                    .padding(12.dp)
                    .fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "Performance Summary",
                                color = Color.White,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            InfoIconButton(
                                title = "Performance Summary",
                                infoText = BenchmarkAboutResults.text(columns.map { it.id }.toSet(), results.map { it.task }.toSet()),
                                iconSize = 15.dp,
                                touchTargetSize = 28.dp,
                            )
                        }
                        if (!benchmarkName.isNullOrBlank()) {
                            Text(
                                text = benchmarkName,
                                color = Color(0xFF00E676),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Box {
                        if (landscape) {
                            Button(
                                onClick = { showColumnsMenu = true },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF222228)),
                                border = BorderStroke(1.dp, Color(0xFF333333)),
                                shape = RoundedCornerShape(6.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            ) {
                                Text("Columns", color = Color.White, fontSize = 11.sp)
                            }
                        } else {
                            IconButton(onClick = { showOptionsMenu = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = "Matrix options", tint = Color.White)
                            }
                            DropdownMenu(expanded = showOptionsMenu, onDismissRequest = { showOptionsMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text("Columns", fontSize = 12.sp) },
                                    leadingIcon = { Icon(Icons.Default.ViewColumn, contentDescription = null) },
                                    onClick = {
                                        showOptionsMenu = false
                                        showColumnsMenu = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Copy MD", fontSize = 12.sp) },
                                    leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null) },
                                    onClick = {
                                        showOptionsMenu = false
                                        onCopyMarkdown()
                                    },
                                )
                                if (onOpenThermalGraph != null) {
                                    DropdownMenuItem(
                                        text = { Text("Thermal graph", fontSize = 12.sp) },
                                        leadingIcon = { Icon(Icons.Default.Thermostat, contentDescription = null) },
                                        onClick = {
                                            showOptionsMenu = false
                                            onOpenThermalGraph()
                                        },
                                    )
                                }
                            }
                        }
                        DropdownMenu(expanded = showColumnsMenu, onDismissRequest = { showColumnsMenu = false }) {
                            BenchmarkMatrixColumns.groups(menuColumns).forEach { (group, label) ->
                                DropdownMenuItem(
                                    text = { Text(label, fontSize = 12.sp) },
                                    leadingIcon = { Checkbox(checked = group !in hiddenColumns, onCheckedChange = null) },
                                    onClick = {
                                        hiddenColumns = BenchmarkMatrixColumns.toggle(hiddenColumns, group)
                                        BenchmarkMatrixColumns.saveHidden(matrixContext, hiddenColumns)
                                    },
                                )
                            }
                        }
                    }
                    if (landscape) {
                        Button(
                            onClick = onCopyMarkdown,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF222228)),
                            border = BorderStroke(1.dp, Color(0xFF333333)),
                            shape = RoundedCornerShape(6.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, tint = Color(0xFF00E676), modifier = Modifier.size(13.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Copy MD", color = Color(0xFF00E676), fontSize = 11.sp)
                        }
                        if (onOpenThermalGraph != null) {
                            val snapshot = rememberLiveThermalSnapshot()
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = Color(0xFF1E1E22),
                                border = BorderStroke(1.dp, Color(0xFF333333)),
                                modifier = Modifier.clickable(onClick = onOpenThermalGraph),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        Icons.Default.Thermostat,
                                        contentDescription = "Thermal graph",
                                        tint = if (snapshot.peakTempCelsius >= 45f) Color(0xFFFF5252) else Color(0xFF00E676),
                                        modifier = Modifier.size(13.dp),
                                    )
                                    Text(
                                        text = formatThermalChip(snapshot),
                                        color = Color.LightGray,
                                        fontSize = 10.sp,
                                        lineHeight = 11.sp,
                                        maxLines = 2,
                                    )
                                }
                            }
                        }
                    }
                    if (onBack != null) {
                        Button(
                            onClick = onBack,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF222228)),
                            border = BorderStroke(1.dp, Color(0xFF333333)),
                            shape = RoundedCornerShape(6.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, tint = Color.White, modifier = Modifier.size(13.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Back", color = Color.White, fontSize = 11.sp)
                        }
                    }
                }

                // Screenshot-friendly Settings Chip Header
                if (benchmarkSettings != null) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = Color(0xFF1C1C22),
                        border = BorderStroke(1.dp, Color(0xFF2A2A30)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 5.dp)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BenchmarkSettingsHeader.items(benchmarkSettings, results.firstOrNull()?.task ?: BenchmarkTask.TEXT).forEach { item ->
                                Text(item.text, color = Color(item.color), fontSize = 10.5.sp, fontFamily = FontFamily.Monospace)
                            }
                        }
                    }
                }

                var sortColumnId by remember { mutableStateOf<String?>(null) }
                var sortAscending by remember { mutableStateOf(true) }
                val sortColumn = columns.firstOrNull { it.id == sortColumnId }
                val rows = if (sortColumn == null) results else sortMatrixRows(results, sortAscending, sortColumn.sortValue)

                val horizontalScrollState = androidx.compose.foundation.rememberScrollState()
                val verticalScrollState = androidx.compose.foundation.rememberScrollState()

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScrollWithIndicator(verticalScrollState)
                        .padding(end = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(modifier = Modifier.fillMaxWidth().horizontalScroll(horizontalScrollState)) {
                        Column(
                            modifier = Modifier.width(IntrinsicSize.Max).padding(vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            // Table Header (tap to sort)
                            Row(
                                modifier = Modifier
                                    .background(Color(0xFF222226), RoundedCornerShape(4.dp))
                                    .padding(vertical = 6.dp, horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                columns.forEach { col ->
                                    val isSorted = col.id == sortColumnId
                                    val arrow = if (!isSorted) {
                                        ""
                                    } else if (sortAscending) {
                                        " \u25B2"
                                    } else {
                                        " \u25BC"
                                    }
                                    Text(
                                        text = col.title + arrow,
                                        color = col.color,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Clip,
                                        modifier = Modifier
                                            .width(col.width)
                                            .clickable {
                                                if (isSorted) {
                                                    sortAscending = !sortAscending
                                                } else {
                                                    sortColumnId = col.id
                                                    sortAscending = !col.numeric || col.lowerIsBetter
                                                }
                                            },
                                    )
                                }
                            }

                            rows.forEach { res ->
                                Row(
                                    modifier = Modifier.padding(vertical = 6.dp, horizontal = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    columns.forEach { col ->
                                        Text(
                                            text = col.text(res),
                                            color = col.cellColor(res),
                                            fontSize = if (col.id == "format") 10.sp else 11.sp,
                                            fontWeight = if (col.bold(res)) FontWeight.Bold else FontWeight.Normal,
                                            fontFamily = if (col.monospace) FontFamily.Monospace else FontFamily.Default,
                                            maxLines = if (col.wrap) 4 else 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.width(col.width),
                                        )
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
