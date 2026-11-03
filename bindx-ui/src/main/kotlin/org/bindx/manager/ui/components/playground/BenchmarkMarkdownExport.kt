package org.bindx.manager.ui.components.playground

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.draw.clip

/** A table cell: pipes escaped and line breaks flattened so one row stays one row. */
private fun markdownCell(text: String): String = text.replace("|", "\\|").replace(Regex("\\s*\\n\\s*"), " ")

internal fun generateMarkdownSummary(
    results: List<BenchmarkCandidateResult>,
    prompts: List<String>,
    showEval: Boolean,
    imageNames: List<String> = emptyList(),
    hiddenColumns: Set<String> = emptySet(),
    task: BenchmarkTask = BenchmarkTask.TEXT,
): String {
    val sb = StringBuilder()
    sb.appendLine("### BindX Serial Multi-Model Benchmark Report")
    if (imageNames.isNotEmpty()) sb.appendLine("**Attachments (every turn):** ${imageNames.joinToString(", ")}")
    // Turn inputs: prompts (Text), phrases (TTS) or clip labels (STT).
    val inputKind = when (task) {
        BenchmarkTask.TEXT -> "Prompt"
        BenchmarkTask.TTS -> "Text"
        BenchmarkTask.STT -> "Clip"
        BenchmarkTask.IMAGE -> "Prompt"
    }
    prompts.forEachIndexed { idx, p ->
        sb.appendLine("**Turn ${idx + 1} $inputKind:** \"$p\"")
    }
    sb.appendLine()
    val maxTurnCount = prompts.size.coerceAtLeast(results.maxOfOrNull { it.turns.size } ?: 1)
    val hasEval = showEval && results.any { r -> r.turns.any { it.evalPassed != null } }
    val hasReasoning = results.any { it.totalThoughtTokens > 0 }
    // Same visible columns as the on-screen matrix, so Copy MD always matches what is shown.
    val columns = BenchmarkMatrixColumns.visible(matrixColumnsFor(results, maxTurnCount, hasReasoning, hasEval), hiddenColumns)
    sb.appendLine("| " + columns.joinToString(" | ") { it.title } + " |")
    sb.appendLine("| " + columns.joinToString(" | ") { ":---:" } + " |")
    results.forEach { r ->
        sb.appendLine("| " + columns.joinToString(" | ") { markdownCell(it.text(r)) } + " |")
    }
    if (columns.any { it.id == "rtf" }) {
        sb.appendLine()
        sb.appendLine("_${BenchmarkSpeech.RTF_NOTE}_")
    }
    return sb.toString()
}
