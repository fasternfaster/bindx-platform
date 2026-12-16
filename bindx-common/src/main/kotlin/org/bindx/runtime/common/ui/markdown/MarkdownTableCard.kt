package org.bindx.runtime.common.ui.markdown

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.common.ui.MathSymbolFormatter

enum class TableSortDirection {
    NONE,
    ASC,
    DESC,
}

data class TableSortState(
    val columnIndex: Int? = null,
    val direction: TableSortDirection = TableSortDirection.NONE,
)

fun nextTableSortState(
    current: TableSortState,
    tappedColumn: Int,
): TableSortState = when {
    current.columnIndex != tappedColumn -> TableSortState(tappedColumn, TableSortDirection.ASC)
    current.direction == TableSortDirection.ASC -> TableSortState(tappedColumn, TableSortDirection.DESC)
    current.direction == TableSortDirection.DESC -> TableSortState(null, TableSortDirection.NONE)
    else -> TableSortState(tappedColumn, TableSortDirection.ASC)
}

fun parseNumericTableCell(value: String): Double? {
    val cleaned = value.trim()
        .removePrefix("$")
        .removePrefix("€")
        .removePrefix("£")
        .removePrefix("¥")
        .removeSuffix("%")
        .replace(",", "")
        .trim()
    if (cleaned.isEmpty()) return null
    return cleaned.toDoubleOrNull()
}

fun sortTableRows(
    rows: List<List<String>>,
    sortState: TableSortState,
): List<List<String>> {
    val col = sortState.columnIndex ?: return rows
    if (sortState.direction == TableSortDirection.NONE || rows.size <= 1) return rows

    val nonBlank = ArrayList<List<String>>(rows.size)
    val blanks = ArrayList<List<String>>()
    for (row in rows) {
        if (row.getOrElse(col) { "" }.isBlank()) {
            blanks.add(row)
        } else {
            nonBlank.add(row)
        }
    }
    if (nonBlank.size <= 1) return rows

    val numericValues = nonBlank.map { parseNumericTableCell(it.getOrElse(col) { "" }) }
    val allNumeric = numericValues.all { it != null }

    val sortedNonBlank = if (allNumeric) {
        nonBlank.sortedBy { parseNumericTableCell(it.getOrElse(col) { "" })!! }
    } else {
        nonBlank.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.getOrElse(col) { "" }.trim() })
    }

    val ordered = if (sortState.direction == TableSortDirection.DESC) sortedNonBlank.reversed() else sortedNonBlank
    return ordered + blanks
}

fun formatTableForClipboard(
    header: List<String>,
    rows: List<List<String>>,
): String {
    val cols = maxOf(header.size, rows.maxOfOrNull { it.size } ?: 0)
    if (cols == 0) return ""
    fun formatRow(cells: List<String>): String =
        "| " + (0 until cols).joinToString(" | ") { idx -> cells.getOrElse(idx) { "" } } + " |"

    return buildString {
        appendLine(formatRow(header))
        appendLine("| " + (0 until cols).joinToString(" | ") { "---" } + " |")
        for (row in rows) {
            appendLine(formatRow(row))
        }
    }.trimEnd()
}

/**
 * Computes reactive column widths (in dp) for a Markdown table given the card's current
 * [availableWidthDp]. Columns never shrink below [minColumnDp] (keeping horizontal scroll
 * intact on narrow screens or wide tables) and expand monotonically to fill [availableWidthDp]
 * when rotated to a wider viewport so wrapped words reflow naturally.
 */
internal fun computeTableColumnWidthsDp(
    header: List<String>,
    rows: List<List<String>>,
    availableWidthDp: Float,
    minColumnDp: Float = 104f,
    maxNaturalColumnDp: Float = 280f,
): List<Float> {
    if (header.isEmpty()) return emptyList()
    val cols = header.size
    val natural = FloatArray(cols) { c ->
        val headerLen = header[c].trim().length + 3 // +3 reserves space for sort indicator (" ▲")
        var maxChars = headerLen
        for (row in rows) {
            val len = row.getOrElse(c) { "" }.trim().length
            if (len > maxChars) maxChars = len
        }
        (maxChars * 7.5f + 24f).coerceIn(minColumnDp, maxNaturalColumnDp)
    }
    val minTotal = cols * minColumnDp
    val effectiveWidth = maxOf(availableWidthDp, 0f)
    if (effectiveWidth <= minTotal) {
        return List(cols) { minColumnDp }
    }
    val totalNatural = natural.sum()
    if (effectiveWidth >= totalNatural) {
        return natural.map { w -> effectiveWidth * (w / totalNatural) }
    }
    val surplus = effectiveWidth - minTotal
    val naturalSurplus = totalNatural - minTotal
    if (naturalSurplus <= 0f) {
        val equal = effectiveWidth / cols
        return List(cols) { equal }
    }
    return natural.map { w ->
        minColumnDp + surplus * ((w - minColumnDp) / naturalSurplus)
    }
}

@Composable
fun MarkdownTableCard(
    header: List<String>,
    rows: List<List<String>>,
    baseTextColor: Color,
    fontSize: TextUnit,
    tagText: (AnnotatedString) -> AnnotatedString,
    onCopyTable: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val border = if (isLight) Color(0xFFD0D7DE) else Color(0xFF2C2C2C)
    val bodyBg = if (isLight) Color(0xFFFFFFFF) else Color(0xFF141414)
    val toolbarBg = if (isLight) Color(0xFFEFF2F6) else Color(0xFF1A1D22)
    val headerBg = if (isLight) Color(0xFFE3E8EF) else Color(0xFF1F1F1F)
    val headerAccent = if (isLight) Color(0xFF1565C0) else Color(0xFF80D8FF)
    val labelMuted = if (isLight) Color(0xFF5A6675) else Color(0xFF9E9E9E)
    val columns = header.size
    var sortState by remember(header, rows) { mutableStateOf(TableSortState()) }
    val sortedRows = remember(rows, sortState) { sortTableRows(rows, sortState) }
    val shape = RoundedCornerShape(8.dp)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .border(1.dp, border, shape)
            .background(bodyBg),
    ) {
        DisableSelection {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(toolbarBg)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Table",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = labelMuted,
                )
                IconButton(
                    onClick = { onCopyTable(formatTableForClipboard(header, sortedRows)) },
                    modifier = Modifier.size(26.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = "Copy table",
                        tint = headerAccent,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }

        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val columnWidths = remember(header, rows, maxWidth) {
                computeTableColumnWidthsDp(header, rows, maxWidth.value)
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
            ) {
                Row(
                    modifier = Modifier
                        .background(headerBg)
                        .height(IntrinsicSize.Min),
                ) {
                    for (c in 0 until columns) {
                        val cell = header.getOrElse(c) { "" }
                        val colWidth = columnWidths.getOrElse(c) { 130f }.dp
                        val sortIndicator = when {
                            sortState.columnIndex != c -> ""
                            sortState.direction == TableSortDirection.ASC -> " ▲"
                            sortState.direction == TableSortDirection.DESC -> " ▼"
                            else -> ""
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .width(colWidth)
                                .fillMaxHeight()
                                .border(0.5.dp, border)
                                .clickable(role = Role.Button) {
                                    sortState = nextTableSortState(sortState, c)
                                }
                                .semantics {
                                    contentDescription = "Sort by ${cell.ifBlank { "column ${c + 1}" }}"
                                }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = tagText(MathSymbolFormatter.parseInlineMarkdownWithMath(cell, headerAccent)),
                                color = headerAccent,
                                fontSize = (fontSize.value - 1f).sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (sortIndicator.isNotEmpty()) {
                                Spacer(modifier = Modifier.width(2.dp))
                                Text(
                                    text = sortIndicator,
                                    color = headerAccent,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }
                }

                for (cells in sortedRows) {
                    Row(
                        modifier = Modifier.height(IntrinsicSize.Min),
                    ) {
                        for (c in 0 until columns) {
                            val cell = cells.getOrElse(c) { "" }
                            val colWidth = columnWidths.getOrElse(c) { 130f }.dp
                            Text(
                                text = tagText(MathSymbolFormatter.parseInlineMarkdownWithMath(cell, baseTextColor)),
                                color = baseTextColor,
                                fontSize = (fontSize.value - 1f).sp,
                                fontWeight = FontWeight.Normal,
                                modifier = Modifier
                                    .width(colWidth)
                                    .fillMaxHeight()
                                    .border(0.5.dp, border)
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
