package org.bindx.manager.ui.components

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.School
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * A dismissible What / Why / How tutorial for one section, plus optional extra notes.
 * [prefsName]/[hiddenKey] hold its "Don't show again" choice.
 */
data class FeatureTutorial(
    val id: String,
    val title: String,
    val what: String,
    val why: String,
    val how: List<String>,
    val notesTitle: String? = null,
    val notes: List<String> = emptyList(),
    val prefsName: String = TutorialPrefs.PREFS_NAME,
    val hiddenKey: String = "hide_tutorial_$id",
)

/** The section tutorials (Catalog, Playground, Benchmark). */
object FeatureTutorials {
    val CATALOG = FeatureTutorial(
        id = "catalog",
        title = "Catalog",
        what = "Models you can download to run on this phone, by task and size.",
        why = "Models run on the device, so pick ones that fit its storage and memory.",
        how = listOf(
            "Filter by task or sort by size.",
            "Tap Download and choose a folder.",
            "Follow progress under Active Downloads.",
            "Try the model in Playground.",
        ),
    )

    val PLAYGROUND = FeatureTutorial(
        id = "playground",
        title = "Playground",
        what = "Try one installed model at a time.",
        why = "Check its output and speed before you benchmark or use it.",
        how = listOf(
            "Pick a model from the dropdown.",
            "For a multimodal model, pick what to test.",
            "Enter a prompt, text or audio and run it.",
            "Open Metrics for speed and memory.",
        ),
    )

    val BENCHMARK = FeatureTutorial(
        id = "benchmark",
        title = "Benchmark",
        what = "Runs several models on the same task, one after another, and compares them.",
        why = "Find which model and accelerator suit this phone best.",
        how = listOf(
            "Pick the task: Text, TTS or STT.",
            "Add models and set each one's accelerator or voice.",
            "Tap Run and keep BindX open.",
            "Compare the results. Save the benchmark to add models later.",
        ),
        notesTitle = "Before you run",
        notes = listOf(
            "Keep the screen on until it finishes.",
            "SoC temps of 100 \u00B0C+ under sustained inference are normal. The phone throttles itself to stay safe; runs that hit it are flagged Throttled.",
            "The cooldown between models waits for temps to drop so results are comparable.",
            "Take the phone out of its case and put it on a hard, cool surface: not charging, out of the sun.",
            "Close other apps for steadier numbers.",
            "No need to run everything at once: add models to a saved benchmark later, and re-run single models with Re-run Selected.",
            "Battery use is high.",
            "Compare runs from the same phone, settings and conditions.",
        ),
        // Same store and key as the earlier guidance notice, so an existing "Don't show again" still holds.
        prefsName = "bindx_benchmarks_store",
        hiddenKey = "hide_benchmark_guidance",
    )

    val ALL = listOf(CATALOG, PLAYGROUND, BENCHMARK)
}

/** "Don't show again" persistence. The checkbox shows the stored value; unchecking it re-enables auto-show. */
object TutorialPrefs {
    const val PREFS_NAME = "bindx_tutorials"

    fun prefs(context: Context, tutorial: FeatureTutorial): SharedPreferences =
        context.getSharedPreferences(tutorial.prefsName, Context.MODE_PRIVATE)

    fun isHidden(prefs: SharedPreferences, tutorial: FeatureTutorial): Boolean = prefs.getBoolean(tutorial.hiddenKey, false)

    fun autoShow(prefs: SharedPreferences, tutorial: FeatureTutorial): Boolean = !isHidden(prefs, tutorial)

    /** Saves the checkbox as it was when the tutorial was closed (checked = hidden, unchecked = auto-show). */
    fun onClose(prefs: SharedPreferences, tutorial: FeatureTutorial, dontShowAgain: Boolean) {
        prefs.edit().putBoolean(tutorial.hiddenKey, dontShowAgain).apply()
    }
}

/** Open/closed state of one tutorial; [open] reopens it from its (i) button. */
@Stable
class TutorialState internal constructor(val tutorial: FeatureTutorial, private val prefs: SharedPreferences) {
    var visible by mutableStateOf(TutorialPrefs.autoShow(prefs, tutorial))
        private set

    /** Stored "Don't show again" value, for the checkbox's initial state. */
    fun storedHidden(): Boolean = TutorialPrefs.isHidden(prefs, tutorial)

    fun open() { visible = true }

    fun close(dontShowAgain: Boolean) {
        TutorialPrefs.onClose(prefs, tutorial, dontShowAgain)
        visible = false
    }
}

@Composable
fun rememberTutorialState(tutorial: FeatureTutorial): TutorialState {
    val context = LocalContext.current
    return remember(tutorial.id) { TutorialState(tutorial, TutorialPrefs.prefs(context, tutorial)) }
}

/** Small (i) next to a section header that reopens its tutorial. */
@Composable
fun TutorialInfoButton(state: TutorialState, modifier: Modifier = Modifier) {
    org.bindx.runtime.common.ui.InfoIconButton(
        contentDescription = "${state.tutorial.title} tutorial",
        onClick = { state.open() },
        modifier = modifier,
    )
}

/** The tutorial card: What / Why / How (numbered), optional notes, a "Don't show again" checkbox and Got it. */
@Composable
fun FeatureTutorialCard(state: TutorialState, modifier: Modifier = Modifier) {
    if (!state.visible) return
    val t = state.tutorial
    // Reflects the stored choice each time the card opens.
    var dontShowAgain by remember(state.visible) { mutableStateOf(state.storedHidden()) }
    val accent = Color(0xFF00B0FF)

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E24)),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.5f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Default.School, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
                    Text(t.title, color = accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
                IconButton(onClick = { state.close(dontShowAgain) }, modifier = Modifier.size(24.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "Close tutorial", tint = Color.Gray, modifier = Modifier.size(16.dp))
                }
            }

            TutorialLine("What", t.what, accent)
            TutorialLine("Why", t.why, accent)
            Text("How", color = accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            t.how.forEachIndexed { i, step -> TutorialItem("${i + 1}.", step, accent) }

            if (t.notes.isNotEmpty()) {
                t.notesTitle?.let { Text(it, color = Color(0xFFE5A93C), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 2.dp)) }
                t.notes.forEach { TutorialItem("\u2022", it, Color(0xFFE5A93C)) }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.clickable { dontShowAgain = !dontShowAgain },
                ) {
                    Checkbox(
                        checked = dontShowAgain,
                        onCheckedChange = { dontShowAgain = it },
                        colors = CheckboxDefaults.colors(checkedColor = Color(0xFF00E676), uncheckedColor = Color.Gray),
                        modifier = Modifier.size(24.dp),
                    )
                    Text("Don't show again", color = Color.LightGray, fontSize = 11.sp)
                }
                TextButton(onClick = { state.close(dontShowAgain) }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                    Text("Got it", color = Color(0xFF00E676), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun TutorialLine(label: String, text: String, accent: Color) {
    Text(
        text = androidx.compose.ui.text.buildAnnotatedString {
            pushStyle(androidx.compose.ui.text.SpanStyle(color = accent, fontWeight = FontWeight.Bold)); append("$label  "); pop()
            append(text)
        },
        color = Color(0xFFCCCCCC), fontSize = 11.sp, lineHeight = 15.sp,
    )
}

@Composable
private fun TutorialItem(marker: String, text: String, color: Color) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(start = 4.dp)) {
        Text(marker, color = color, fontSize = 11.sp, lineHeight = 15.sp, fontWeight = FontWeight.Bold)
        Text(text, color = Color(0xFFCCCCCC), fontSize = 11.sp, lineHeight = 15.sp)
    }
}
