package org.bindx.chat.ui.components

import org.bindx.chat.ui.theme.LocalSpokeColors

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.tools.SpokeToolRunner
import org.bindx.chat.tools.ToolRound

data class WebSearchSource(
    val title: String,
    val url: String,
    val snippet: String,
)

private val BLOCK_SEPARATOR = Regex("""\r?\n\r?\n---\r?\n\r?\n""")

internal fun parseWebSearchQueries(rounds: List<ToolRound>): List<String> {
    val queries = ArrayList<String>()
    val seen = HashSet<String>()
    for (round in rounds) {
        if (round.name != "web_search" || round.error || round.result.isBlank()) continue
        val query = SpokeToolRunner.stringField(round.arguments, "query")?.trim()
            ?: round.arguments.trim().takeUnless { it.startsWith("{") }
            ?: ""
        if (query.isNotEmpty() && seen.add(query.lowercase())) {
            queries.add(query)
        }
    }
    return queries
}

internal fun parseWebSearchSources(rounds: List<ToolRound>): List<WebSearchSource> {
    val sources = ArrayList<WebSearchSource>()
    val seenUrls = HashSet<String>()
    for (round in rounds) {
        if (round.name != "web_search" || round.error || round.result.isBlank()) continue
        for (block in BLOCK_SEPARATOR.split(round.result)) {
            var title = ""
            var url = ""
            var snippet = ""
            for (rawLine in block.lines()) {
                val line = rawLine.trim()
                when {
                    line.startsWith("Title:") -> title = line.removePrefix("Title:").trim()
                    line.startsWith("URL:") -> url = line.removePrefix("URL:").trim()
                    line.startsWith("Snippet:") -> snippet = line.removePrefix("Snippet:").trim()
                }
            }
            if (title.isEmpty() && url.isEmpty()) continue
            val dedupKey = url.ifEmpty { title }
            if (seenUrls.add(dedupKey)) {
                sources.add(
                    WebSearchSource(
                        title = title.ifEmpty { url },
                        url = url,
                        snippet = snippet,
                    ),
                )
            }
        }
    }
    return sources
}

internal fun webSearchHeaderLabel(
    count: Int,
    queries: List<String> = emptyList(),
): String {
    val countLabel = if (count == 1) "1 source" else "$count sources"
    if (queries.isEmpty()) return "Web Search - $countLabel"
    val queryText = queries.joinToString(", ") { "\"$it\"" }
    return "Web Search - $queryText ($countLabel)"
}

internal fun formatWebSearchSourceForCopy(source: WebSearchSource): String = buildString {
    append(source.title)
    if (source.url.isNotBlank()) {
        append('\n')
        append(source.url)
    }
    if (source.snippet.isNotBlank()) {
        append('\n')
        append(source.snippet)
    }
}

@Composable
fun WebSearchBubble(
    sources: List<WebSearchSource>,
    queries: List<String> = emptyList(),
    initiallyExpanded: Boolean = false,
    modifier: Modifier = Modifier,
) {
    if (sources.isEmpty()) return
    var isExpanded by remember { mutableStateOf(initiallyExpanded) }
    val clipboard = LocalClipboardManager.current
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    val spoke = LocalSpokeColors.current

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (spoke.isDark) Color(0xFF1E1C24) else spoke.accentPurpleContainer.copy(alpha = 0.5f),
        border = BorderStroke(1.dp, if (spoke.isDark) Color(0xFF38334C) else spoke.accentPurple.copy(alpha = 0.35f)),
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
    ) {
        DisableSelection {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button) { isExpanded = !isExpanded },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Default.Search,
                        contentDescription = "Web Search",
                        tint = spoke.accentAmber,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = webSearchHeaderLabel(sources.size, queries),
                        color = if (spoke.isDark) Color(0xFFD1C4E9) else spoke.accentPurple,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        if (isExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = if (isExpanded) "Collapse" else "Expand",
                        tint = spoke.iconMuted,
                        modifier = Modifier.size(18.dp),
                    )
                }

                AnimatedVisibility(
                    visible = isExpanded,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically(),
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(top = 6.dp),
                    ) {
                        HorizontalDivider(
                            color = if (spoke.isDark) Color(0xFF38334C) else spoke.accentPurple.copy(alpha = 0.25f),
                            thickness = 0.5.dp,
                        )
                        sources.forEachIndexed { index, source ->
                            val hasWebUrl = source.url.startsWith("http://", ignoreCase = true) ||
                                source.url.startsWith("https://", ignoreCase = true)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        clipboard.setText(AnnotatedString(formatWebSearchSourceForCopy(source)))
                                        Toast.makeText(context, "Copied source", Toast.LENGTH_SHORT).show()
                                    }
                                    .padding(vertical = 4.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Text(
                                    text = "${index + 1}.",
                                    color = spoke.textMuted,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.width(22.dp),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = source.title,
                                        color = if (hasWebUrl) spoke.accentBlue else spoke.textPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        textDecoration = if (hasWebUrl) TextDecoration.Underline else TextDecoration.None,
                                        modifier = if (hasWebUrl) {
                                            Modifier.clickable(role = Role.Button) {
                                                runCatching { uriHandler.openUri(source.url) }
                                            }
                                        } else {
                                            Modifier
                                        },
                                    )
                                    if (source.snippet.isNotBlank()) {
                                        Text(
                                            text = source.snippet,
                                            color = spoke.textSecondary,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Normal,
                                            modifier = Modifier.padding(top = 2.dp),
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
