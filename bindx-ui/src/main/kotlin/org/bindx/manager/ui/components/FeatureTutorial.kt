package org.bindx.manager.ui.components

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import org.bindx.runtime.common.ui.verticalScrollWithIndicator
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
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
import org.bindx.runtime.common.ui.markdown.CommonMarkdownRenderer

/**
 * A dismissible section tutorial. Its text is Markdown in assets/[asset] (edit the file, not Kotlin);
 * [prefsName]/[hiddenKey] hold its "Don't show again" choice.
 */
data class FeatureTutorial(
    val id: String,
    val title: String,
    val asset: String = "tutorials/$id.md",
    val prefsName: String = TutorialPrefs.PREFS_NAME,
    val hiddenKey: String = "hide_tutorial_$id",
)

/** The section tutorials (Catalog, Playground, Benchmark). */
object FeatureTutorials {
    val CATALOG = FeatureTutorial(id = "catalog", title = "Catalog")
    val PLAYGROUND = FeatureTutorial(id = "playground", title = "Playground")

    // Same store and key as the earlier guidance notice, so an existing "Don't show again" still holds.
    val BENCHMARK = FeatureTutorial(id = "benchmark", title = "Benchmark", prefsName = "bindx_benchmarks_store", hiddenKey = "hide_benchmark_guidance")

    val ALL = listOf(CATALOG, PLAYGROUND, BENCHMARK)
}

/** Loads Markdown from assets. A missing, unreadable or empty file is an error naming the asset (no fallback text). */
object TutorialMarkdown {
    fun load(context: Context, tutorial: FeatureTutorial): String = loadAsset(context, tutorial.asset)

    fun loadAsset(context: Context, asset: String): String {
        val text = try {
            context.assets.open(asset).bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            throw IllegalStateException("Tutorial file $asset is missing or unreadable: ${e.message}", e)
        }
        check(text.isNotBlank()) { "Tutorial file $asset is empty" }
        return text
    }

    fun check(tutorial: FeatureTutorial, text: String): String {
        check(text.isNotBlank()) { "Tutorial file ${tutorial.asset} is empty" }
        return text
    }
}

/** Benchmark (i) pages. The words live in these files. */
object BenchmarkAboutAssets {
    const val CALIBRATION = "about/benchmark-calibration.md"
    const val PROFILE = "about/benchmark-profile.md"
    const val SAMPLING = "about/benchmark-sampling.md"
    const val THINKING = "about/benchmark-thinking.md"
    const val STT = "about/benchmark-stt.md"
    const val TTS = "about/benchmark-tts.md"
    const val COOLDOWN = "about/benchmark-cooldown.md"
    const val EVAL = "about/benchmark-eval.md"
    const val THERMAL = "about/benchmark-thermal.md"
    val ALL = listOf(CALIBRATION, PROFILE, SAMPLING, THINKING, STT, TTS, COOLDOWN, EVAL, THERMAL)
}

/** "Don't show again" persistence. The checkbox shows the stored value; unchecking it re-enables auto-show. */
object TutorialPrefs {
    const val PREFS_NAME = "bindx_tutorials"

    fun prefs(context: Context, tutorial: FeatureTutorial): SharedPreferences = context.getSharedPreferences(tutorial.prefsName, Context.MODE_PRIVATE)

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

    fun open() {
        visible = true
    }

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

/** The tutorial card: the section's Markdown, a "Don't show again" checkbox and Got it. */
@Composable
fun FeatureTutorialCard(state: TutorialState, modifier: Modifier = Modifier) {
    if (!state.visible) return
    val t = state.tutorial
    val context = LocalContext.current
    val markdown = remember(t.asset) { runCatching { TutorialMarkdown.load(context, t) } }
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

            markdown.fold(
                onSuccess = { CommonMarkdownRenderer(markdown = it, baseTextColor = Color(0xFFCCCCCC), fontSize = 12.sp) },
                onFailure = { Text(it.message ?: "Tutorial file ${t.asset} could not be read", color = Color(0xFFFF5252), fontSize = 12.sp) },
            )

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

/** (i) after a heading. The explanation is Markdown in [asset], drawn with the tutorial renderer. */
@Composable
fun MarkdownInfoButton(title: String, asset: String, modifier: Modifier = Modifier) {
    var show by remember { mutableStateOf(false) }
    org.bindx.runtime.common.ui.InfoIconButton(
        contentDescription = "$title info",
        onClick = { show = true },
        modifier = modifier,
    )
    if (show) MarkdownInfoDialog(title = title, asset = asset, onDismiss = { show = false })
}

/** "(i) label" that opens the same Markdown dialog. */
@Composable
fun MarkdownInfoLink(
    label: String,
    title: String,
    asset: String,
    modifier: Modifier = Modifier,
    color: Color = Color(0xFF94A3B8),
) {
    var show by remember { mutableStateOf(false) }
    Row(
        modifier = modifier.clickable { show = true }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(Icons.Default.Info, contentDescription = null, tint = color, modifier = Modifier.size(13.dp))
        Text(text = label, color = color, fontSize = 11.sp, maxLines = 1)
    }
    if (show) MarkdownInfoDialog(title = title, asset = asset, onDismiss = { show = false })
}

@Composable
private fun MarkdownInfoDialog(title: String, asset: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val markdown = remember(asset) { runCatching { TutorialMarkdown.loadAsset(context, asset) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(Icons.Default.Info, contentDescription = null, tint = Color(0xFF38BDF8), modifier = Modifier.size(26.dp))
        },
        title = {
            Text(text = title, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.White)
        },
        text = {
            Column(
                modifier = Modifier
                    .verticalScrollWithIndicator(rememberScrollState())
                    .padding(end = 12.dp),
            ) {
                markdown.fold(
                    onSuccess = { CommonMarkdownRenderer(markdown = it, baseTextColor = Color(0xFFCBD5E1), fontSize = 13.sp) },
                    onFailure = { Text(it.message ?: "Tutorial file $asset could not be read", color = Color(0xFFFF5252), fontSize = 13.sp) },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Got it", color = Color.White) }
        },
        containerColor = Color(0xFF1E293B),
    )
}
