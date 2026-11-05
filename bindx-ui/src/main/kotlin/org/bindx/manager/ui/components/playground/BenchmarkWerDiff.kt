package org.bindx.manager.ui.components.playground

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Optional word-level WER diff on STT results: off by default, the choice is remembered. */
internal object BenchmarkWerDiff {
    /** Legend for the diff colours/marks, shown in the (i) dialog instead of inline. */
    const val LEGEND =
        "\u2022 Struck through = the expected word\n\u2022 \u2192 = heard as a different word\n\u2022 - = missing word\n\u2022 + = extra word"

    private const val PREFS_NAME = "bindx_benchmarks_store"
    private const val KEY_SHOW = "show_wer_word_diff"
    private var shown: MutableState<Boolean>? = null

    val WRONG = Color(0xFFFFD54F)
    val MISSING = Color(0xFFFF5252)
    val EXTRA = Color(0xFFFFA726)
    private val OK = Color(0xFFB0BEC5)

    /** One state shared by every results page, so toggling on one card applies to all. */
    fun shownState(context: Context): MutableState<Boolean> = shown ?: mutableStateOf(
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_SHOW, false),
    ).also { shown = it }

    fun setShown(context: Context, value: Boolean) {
        shownState(context).value = value
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putBoolean(KEY_SHOW, value).apply()
    }

    /** "1 wrong · 2 missing · 0 extra of 12 words" from the same alignment the WER counts. */
    fun summary(edits: List<WordEdit>): String {
        val ref = edits.count { it.expected != null }
        return "${edits.count { it.op == WordOp.SUBSTITUTION }} wrong \u00B7 " +
            "${edits.count { it.op == WordOp.DELETION }} missing \u00B7 " +
            "${edits.count { it.op == WordOp.INSERTION }} extra of $ref words"
    }

    /** Plain-text form (also what the annotated view shows): wrong = [expected→actual], missing = -word, extra = +word. */
    fun plain(edits: List<WordEdit>): String = edits.joinToString(" ") { token(it) }

    private fun token(e: WordEdit): String = when (e.op) {
        WordOp.MATCH -> e.expected.orEmpty()
        WordOp.SUBSTITUTION -> "[${e.expected}\u2192${e.actual}]"
        WordOp.DELETION -> "-${e.expected}"
        WordOp.INSERTION -> "+${e.actual}"
    }

    fun annotated(edits: List<WordEdit>): AnnotatedString = buildAnnotatedString {
        edits.forEachIndexed { idx, e ->
            if (idx > 0) append(" ")
            when (e.op) {
                WordOp.MATCH -> withStyle(SpanStyle(color = OK)) { append(e.expected.orEmpty()) }

                WordOp.SUBSTITUTION -> {
                    withStyle(SpanStyle(color = MISSING, textDecoration = TextDecoration.LineThrough)) { append(e.expected.orEmpty()) }
                    withStyle(SpanStyle(color = WRONG, fontWeight = FontWeight.Bold)) { append("\u2192${e.actual}") }
                }

                WordOp.DELETION -> withStyle(SpanStyle(color = MISSING, textDecoration = TextDecoration.LineThrough)) {
                    append("-${e.expected}")
                }

                WordOp.INSERTION -> withStyle(SpanStyle(color = EXTRA, fontWeight = FontWeight.Bold, textDecoration = TextDecoration.Underline)) {
                    append("+${e.actual}")
                }
            }
        }
    }
}

/** WER line for one STT turn with a remembered "Word diff" toggle; the diff is against the ground truth. */
@Composable
internal fun BenchmarkWerLine(wer: Double, expected: String, actual: String) {
    val context = LocalContext.current
    val shown = BenchmarkWerDiff.shownState(context)
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = String.format("WER %.1f%% (Expected: \"%s\")", wer * 100, expected),
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Bold,
            color = if (wer == 0.0) Color(0xFF00E676) else Color(0xFFFFD54F),
            fontFamily = FontFamily.Monospace,
        )
        // Own line so it never squeezes the expected transcript.
        Text(
            text = if (shown.value) "Hide word diff" else "Word diff",
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Bold,
            color = Color(0xFF00B0FF),
            modifier = Modifier
                .clickable { BenchmarkWerDiff.setShown(context, !shown.value) }
                .padding(top = 4.dp, bottom = 2.dp, end = 8.dp),
        )
        if (shown.value) {
            val edits = BenchmarkSttInputs.alignWords(expected, actual)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = BenchmarkWerDiff.summary(edits),
                    fontSize = 10.sp,
                    color = Color(0xFF78909C),
                    fontFamily = FontFamily.Monospace,
                )
                org.bindx.runtime.common.ui.InfoIconButton(
                    title = "Word diff",
                    infoText = BenchmarkWerDiff.LEGEND,
                    iconSize = 13.dp,
                    touchTargetSize = 24.dp,
                )
            }
            Text(
                text = BenchmarkWerDiff.annotated(edits),
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}
