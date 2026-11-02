package org.bindx.manager.ui.components.playground

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONException
import org.json.JSONObject

/**
 * TTS sample texts shared by the TTS Playground, the Voice Sampler and the TTS benchmark (one source).
 * They live in assets/[ASSET] (config, not code); a malformed file fails with a clear error.
 */
object TtsSamplePhrases {
    const val ASSET = "tts_sample_phrases.json"
    const val SCHEMA_VERSION = 1

    @Volatile private var cached: List<String>? = null

    /** Parses the asset JSON: {"schema_version": 1, "phrases": ["...", ...]} with at least one non-blank phrase. */
    fun parse(json: String): List<String> {
        val root = try {
            JSONObject(json)
        } catch (e: JSONException) {
            throw IllegalStateException("$ASSET is not valid JSON: ${e.message}", e)
        }
        val version = root.optInt("schema_version", -1)
        check(version == SCHEMA_VERSION) { "$ASSET: schema_version must be $SCHEMA_VERSION (found $version)" }
        val arr = root.optJSONArray("phrases") ?: throw IllegalStateException("$ASSET: missing \"phrases\" array")
        check(arr.length() > 0) { "$ASSET: \"phrases\" is empty" }
        return List(arr.length()) { i ->
            val v = arr.opt(i)
            check(v is String && v.isNotBlank()) { "$ASSET: phrases[$i] must be a non-blank string" }
            v
        }
    }

    /** Phrases from the app asset (read once). */
    fun load(context: Context): List<String> =
        cached ?: parse(context.assets.open(ASSET).bufferedReader().use { it.readText() }).also { cached = it }

    /** Index of [text] among [phrases], or -1 for custom text. */
    fun indexOf(phrases: List<String>, text: String): Int = phrases.indexOf(text)
}

/** Numbered sample chips (1-9). [onLongClick] is optional (the Playground uses it to save the current text). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TtsSamplePhraseChips(
    count: Int,
    selectedIndex: Int,
    onClick: (Int) -> Unit,
    onLongClick: ((Int) -> Unit)? = null,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(count) { idx ->
            val isSelected = selectedIndex == idx
            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .combinedClickable(
                        enabled = enabled,
                        onClick = { onClick(idx) },
                        onLongClick = onLongClick?.let { { it(idx) } },
                    ),
                shape = RoundedCornerShape(12.dp),
                color = if (isSelected) Color(0xFF10B981).copy(alpha = 0.25f) else Color(0xFF222222),
                border = BorderStroke(1.dp, if (isSelected) Color(0xFF10B981) else Color(0xFF333333)),
            ) {
                Text(
                    text = "${idx + 1}",
                    color = if (isSelected) Color(0xFF10B981) else Color(0xFFCCCCCC),
                    fontSize = 12.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                )
            }
        }
    }
}
