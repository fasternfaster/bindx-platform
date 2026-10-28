package org.bindx.manager.ui.components.playground

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.bindx.runtime.common.stats.TurnPhases

/** Wall clock that moves every tenth of a second while [active], so a timer line redraws only itself. */
@Composable
fun rememberTickingNowMs(active: Boolean): State<Long> = produceState(System.currentTimeMillis(), active) {
    while (active) {
        value = System.currentTimeMillis()
        delay(100)
    }
}

private val CAPTION_COLOR = Color(0xFF78909C)

/**
 * Under the user's bubble: `Read: ...` ticking from the end of a real load (or from Send) until
 * generation starts, then the engine's own prompt tokens, time and rate. [reply] is the assistant row after it.
 */
@Composable
fun PlaygroundReadCaption(reply: PlaygroundChatMessage?) {
    if (reply == null) return
    val finished = reply.metrics?.let { TurnPhases.readFinishedLabel(it.promptTokens, it.readMs) }
    val ticking = reply.isStreaming && finished == null
    val now by rememberTickingNowMs(ticking)
    val line = finished ?: if (ticking) TurnPhases.readLabel(reply.phaseMarks, now) else null
    if (line != null) {
        Text(text = line, fontSize = 11.sp, color = CAPTION_COLOR, modifier = Modifier.padding(top = 2.dp, end = 4.dp))
    }
}

/**
 * In the reply's action row, left of the copy button (wraps there on a narrow screen), one line like Spoke Chat's: the live `Load` (only when a model is being
 * loaded) and `Gen` clocks while it streams, then `Load • Gen • t/s` once it is done. Everything else
 * is in the Metrics panel and the copied JSON.
 */
@Composable
fun PlaygroundTurnCaption(reply: PlaygroundChatMessage) {
    val line = if (reply.isStreaming) {
        val now by rememberTickingNowMs(true)
        TurnPhases.assistantLabel(reply.phaseMarks, now, reply.telemetry?.totalTokens ?: 0)
    } else {
        reply.metrics?.let { PlaygroundSessionStats.bubbleLine(it) }
    }
    if (line != null) {
        Text(text = line, fontSize = 11.sp, color = CAPTION_COLOR)
    }
}

/**
 * The bubble's own TTFT and rate row, only for a finished turn the runtime gave no timing for. A turn with
 * timed metrics, or one still streaming, shows [PlaygroundTurnCaption] instead.
 */
fun PlaygroundChatMessage.showsBubbleFooter(): Boolean =
    !isStreaming && metrics?.let { PlaygroundSessionStats.bubbleLine(it) } == null