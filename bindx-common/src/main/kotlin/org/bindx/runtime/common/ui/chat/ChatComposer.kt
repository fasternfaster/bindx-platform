package org.bindx.runtime.common.ui.chat

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicNone
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.common.ui.rememberMultiLineEntry

/** The mic icon inside the composer. */
enum class ComposerMicLook(val description: String) {
    IDLE("Dictate"),
    RECORDING("Stop dictation"),
    TRANSCRIBING("Cancel transcription"),
}

/**
 * The pulse on the active mic (recording or transcribing): a slow, subtle fade and grow, so the button reads
 * as something to tap. The idle mic does not pulse.
 */
object ComposerMicPulse {
    const val PERIOD_MS = 900
    const val MIN_ALPHA = 0.6f
    const val MAX_SCALE = 1.08f
}

/**
 * What the shared composer shows and allows (Sprint 22 Task 15). Pure so it is unit-tested.
 * The field is always editable and never carries status text: the prompt the user types stays theirs while
 * the mic records or a transcription runs. Status shows above the pill ([statusLine]); the transcript is
 * inserted by the caller at the caret when it arrives.
 */
data class ComposerState(
    val idlePlaceholder: String,
    val isGenerating: Boolean = false,
    val isRecording: Boolean = false,
    val isTranscribing: Boolean = false,
    /** Attachments, image chips or audio clips staged for the next send. */
    val hasStagedInput: Boolean = false,
    /** Ask the user is waiting. Send stays available so the composer text can answer it. */
    val replyInComposer: Boolean = false,
) {
    /** The field's hint; never a recording or transcribing status. */
    val placeholder: String get() = idlePlaceholder

    /** Subtle text above the pill, where the graph shows while recording; tapping it cancels. */
    val statusLine: String? get() = if (isTranscribing) TRANSCRIBING_STATUS else null

    /** The mic pulses while it records and while it transcribes; idle it does not. */
    val micPulses: Boolean get() = isRecording || isTranscribing

    /** An active mic (stop recording, cancel transcription) can always be tapped, even while disabled for a new start. */
    fun micTappable(enabled: Boolean): Boolean = enabled || micLook != ComposerMicLook.IDLE

    val micLook: ComposerMicLook
        get() = when {
            isTranscribing -> ComposerMicLook.TRANSCRIBING
            isRecording -> ComposerMicLook.RECORDING
            else -> ComposerMicLook.IDLE
        }

    /** The scrolling graph shows only while the mic records. */
    val showsWaveform: Boolean get() = isRecording && !isTranscribing

    fun canSend(text: String): Boolean {
        if (isRecording || isTranscribing) return false
        if (isGenerating && !replyInComposer) return false
        if (replyInComposer) return text.isNotBlank()
        return text.isNotBlank() || hasStagedInput
    }

    companion object {
        const val TRANSCRIBING_STATUS = "Transcribing, tap to cancel"

        /** "Ns left" for a capped capture; null without a cap (streaming dictation). */
        fun remainingLabel(elapsedMs: Long, capSec: Int): String? {
            if (capSec <= 0) return null
            val capMs = capSec * 1000L
            val left = ((capMs - elapsedMs.coerceIn(0L, capMs)) / 1000L).toInt()
            return "${left}s left"
        }
    }
}

/**
 * Pure layout calculations for [ChatComposer] so inline-vs-stacked switching is deterministic and
 * unit-tested without Compose UI dependencies.
 */
object ComposerLayout {
    private const val BUTTON_SIZE_DP = 40
    private const val TRAILING_GAP_DP = 10
    private const val FIELD_OUTER_PADDING_DP = 8
    private const val FIELD_INTERNAL_PADDING_DP = 32
    private const val SCROLL_THUMB_PADDING_DP = 8
    private const val TRAILING_START_PADDING_DP = 4

    /**
     * Horizontal chrome width (dp) consumed around the text content in inline mode, used to measure
     * whether the prompt wraps to 2+ lines at the inline width without oscillating once stacked.
     */
    fun inlineChromeDp(
        hasLeading: Boolean,
        hasMic: Boolean,
        hasDualAction: Boolean,
        hasScrollThumbPadding: Boolean,
    ): Int {
        val rowPadding = (if (hasLeading) 8 else 12) + 8
        val leadingWidth = if (hasLeading) BUTTON_SIZE_DP else 0
        val scrollThumb = if (hasScrollThumbPadding) SCROLL_THUMB_PADDING_DP else 0
        val trailingCount = (if (hasMic) 1 else 0) + (if (hasDualAction) 2 else 1)
        val trailingWidth = TRAILING_START_PADDING_DP +
            trailingCount * BUTTON_SIZE_DP +
            (trailingCount - 1).coerceAtLeast(0) * TRAILING_GAP_DP
        return rowPadding + leadingWidth + FIELD_OUTER_PADDING_DP + FIELD_INTERNAL_PADDING_DP + scrollThumb + trailingWidth
    }

    /**
     * Replaces contiguous trailing ASCII spaces with non-breaking spaces (`\u00A0`) so
     * `TextMeasurer` / `StaticLayout` measures them instead of hanging them past `maxWidth`
     * without wrapping.
     */
    fun measurementTextForInlineLineCount(text: String): String {
        if (text.isEmpty() || text.last() != ' ') return text
        var firstTrailingSpace = text.length - 1
        while (firstTrailingSpace > 0 && text[firstTrailingSpace - 1] == ' ') {
            firstTrailingSpace--
        }
        return buildString(text.length) {
            append(text, 0, firstTrailingSpace)
            repeat(text.length - firstTrailingSpace) { append('\u00A0') }
        }
    }

    /**
     * Stacks controls vertically on the trailing edge once the text reaches 2+ lines in inline mode,
     * provided there are at least 2 controls to stack.
     */
    fun shouldStackControls(
        text: String,
        measuredInlineLineCount: Int,
        hasLeading: Boolean,
        hasMic: Boolean,
        hasDualAction: Boolean,
    ): Boolean {
        val totalControls = (if (hasLeading) 1 else 0) + (if (hasMic) 1 else 0) + (if (hasDualAction) 2 else 1)
        if (totalControls < 2 || text.isEmpty()) return false
        return text.contains('\n') || measuredInlineLineCount >= 2
    }
}

/**
 * The composer's mic: a trailing icon in the pill (tap to start, tap to stop). [capSec] above 0 shows the
 * time left above the graph (Spoke's batch capture, the Playground's 29 s clip); 0 hides it.
 */
data class ComposerMic(
    val onToggle: () -> Unit,
    val rmsLevel: Float = 0f,
    val elapsedMs: Long = 0L,
    val capSec: Int = 0,
    val enabled: Boolean = true,
    val capLabel: String = "Recording",
    /**
     * True while the session is open but the engine cannot hear yet. The [initializingLabel] takes the graph's
     * space, so a person waiting for a model to load can see they are not being recorded - speaking into that
     * gap loses the words, which is the thing worth warning about.
     */
    val initializing: Boolean = false,
    val initializingLabel: String = "Initializing",
)

@Immutable
data class ChatComposerColors(
    val container: Color,
    val border: Color,
    val text: Color,
    val placeholder: Color,
    val statusText: Color,
    val idleMicIcon: Color,
    val disabledSendContainer: Color,
    val disabledSendContent: Color,
    val stopContainer: Color,
    val stopContent: Color,
    val capRemainingText: Color,
)

object ChatComposerDefaults {
    fun darkColors(): ChatComposerColors = ChatComposerColors(
        container = Color(0xFF1E1E1E),
        border = Color(0xFF333333),
        text = Color.White,
        placeholder = Color(0xFF757575),
        statusText = Color(0xFF90A4AE),
        idleMicIcon = Color(0xFFB0BEC5),
        disabledSendContainer = Color(0xFF2A2A2A),
        disabledSendContent = Color(0xFF616161),
        stopContainer = Color(0xFF422121),
        stopContent = Color(0xFFFF5252),
        capRemainingText = Color(0xFFFFB74D),
    )

    fun lightColors(): ChatComposerColors = ChatComposerColors(
        container = Color(0xFFFFFFFF).copy(alpha = 0.90f),
        border = Color(0xFFCBD2DA),
        text = Color(0xFF141820),
        placeholder = Color(0xFF5A6675),
        statusText = Color(0xFF424E5C),
        idleMicIcon = Color(0xFF424E5C),
        disabledSendContainer = Color(0xFFE2E6EC),
        disabledSendContent = Color(0xFF8C96A4),
        stopContainer = Color(0xFFFCE2E2),
        stopContent = Color(0xFFC62828),
        capRemainingText = Color(0xFF9A5B00),
    )
}

/**
 * The one text entry pill for Spoke and the Playground: [leading] slot (Spoke's attach menu, the Playground's
 * image picker), the field, the [mic] icon and Send or Stop. While the mic records, the [LiveWaveform] (and
 * the time left for a capped capture) shows above the pill; otherwise nothing does.
 */
@Composable
fun ChatComposer(
    field: TextFieldValue,
    onFieldChange: (TextFieldValue) -> Unit,
    state: ComposerState,
    onSend: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
    mic: ComposerMic? = null,
    accent: Color = Color(0xFF1E88E5),
    accentContent: Color = Color.White,
    colors: ChatComposerColors = ChatComposerDefaults.darkColors(),
    maxLines: Int = 8,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    leading: (@Composable () -> Unit)? = null,
) {
    val sendable = state.canSend(field.text)
    Column(modifier = modifier.fillMaxWidth()) {
        val status = state.statusLine
        if (mic != null && status != null) {
            Text(
                status,
                fontSize = 11.sp,
                color = colors.statusText,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClickLabel = "Cancel transcription", onClick = mic.onToggle)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
        if (mic != null && state.showsWaveform && mic.initializing) {
            Text(
                mic.initializingLabel,
                fontSize = 11.sp,
                color = colors.statusText,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
        if (mic != null && state.showsWaveform && !mic.initializing) {
            val left = ComposerState.remainingLabel(mic.elapsedMs, mic.capSec)
            if (left != null) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(mic.capLabel, fontSize = 11.sp, color = colors.statusText)
                    Text(left, fontSize = 11.sp, color = colors.capRemainingText)
                }
            }
            LiveWaveform(
                rmsLevel = mic.rmsLevel,
                modifier = Modifier.fillMaxWidth().height(32.dp).padding(bottom = 4.dp),
                color = Color(0xFF66BB6A),
            )
        }
        var pillWidthPx by remember { mutableStateOf(0) }
        val textMeasurer = rememberTextMeasurer()
        val density = LocalDensity.current
        val textStyle = LocalTextStyle.current
        val hasLeading = leading != null
        val hasMic = mic != null
        val hasDualAction = state.replyInComposer && state.isGenerating
        val hasScrollThumbPadding = maxLines > 1
        val inlineChromePx = with(density) {
            ComposerLayout.inlineChromeDp(
                hasLeading = hasLeading,
                hasMic = hasMic,
                hasDualAction = hasDualAction,
                hasScrollThumbPadding = hasScrollThumbPadding,
            ).dp.roundToPx()
        }
        val displayText = remember(field.text, visualTransformation) {
            if (visualTransformation == VisualTransformation.None) {
                field.text
            } else {
                visualTransformation.filter(AnnotatedString(field.text)).text.text
            }
        }
        val inlineLineCount = if (displayText.isEmpty() || displayText.contains('\n') || pillWidthPx <= 0) {
            1
        } else {
            val inlineTextWidthPx = (pillWidthPx - inlineChromePx).coerceAtLeast(1)
            val measureText = remember(displayText) {
                ComposerLayout.measurementTextForInlineLineCount(displayText)
            }
            remember(measureText, inlineTextWidthPx, textStyle) {
                textMeasurer.measure(
                    text = measureText,
                    style = textStyle,
                    constraints = Constraints(maxWidth = inlineTextWidthPx),
                ).lineCount
            }
        }
        val stacked = ComposerLayout.shouldStackControls(
            text = displayText,
            measuredInlineLineCount = inlineLineCount,
            hasLeading = hasLeading,
            hasMic = hasMic,
            hasDualAction = hasDualAction,
        )
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = colors.container,
            border = BorderStroke(1.dp, colors.border),
            modifier = Modifier
                .fillMaxWidth()
                .onSizeChanged { pillWidthPx = it.width },
        ) {
            val entry = rememberMultiLineEntry(maxLines = maxLines)
            val fieldColors = TextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
                disabledContainerColor = Color.Transparent,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
                focusedTextColor = colors.text,
                unfocusedTextColor = colors.text,
            )
            Layout(
                modifier = Modifier
                    .padding(
                        start = if (!stacked && !hasLeading) 12.dp else 8.dp,
                        end = 8.dp,
                        top = if (stacked) 6.dp else 0.dp,
                        bottom = if (stacked) 6.dp else 0.dp,
                    )
                    .fillMaxWidth(),
                content = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        leading?.invoke()
                    }
                    TextField(
                        value = field,
                        onValueChange = onFieldChange,
                        placeholder = { Text(state.placeholder, fontSize = 14.sp, color = colors.placeholder) },
                        modifier = Modifier
                            .padding(horizontal = 4.dp)
                            .then(entry.modifier),
                        colors = fieldColors,
                        maxLines = entry.fieldMaxLines,
                        visualTransformation = visualTransformation,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send, keyboardType = KeyboardType.Text),
                        keyboardActions = KeyboardActions(onSend = { if (sendable) onSend() }),
                    )
                    // Fixed-size trailing slots so mic and send never overlap; no 48 dp minimum in a tight pill.
                    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (mic != null) ComposerMicButton(mic, state, idleMicIcon = colors.idleMicIcon)
                            ComposerActionButtons(
                                state = state,
                                sendable = sendable,
                                onSend = onSend,
                                onStop = onStop,
                                accent = accent,
                                accentContent = accentContent,
                                colors = colors,
                            )
                        }
                    }
                },
            ) { measurables, constraints ->
                val loose = constraints.copy(minWidth = 0, minHeight = 0)
                val leadingPlaceable = measurables[0].measure(loose)
                val trailingPlaceable = measurables[2].measure(loose)
                val gapPx = 4.dp.roundToPx()
                val rowGapPx = 2.dp.roundToPx()
                if (stacked) {
                    val fieldPlaceable = measurables[1].measure(
                        constraints.copy(minWidth = constraints.maxWidth, maxWidth = constraints.maxWidth, minHeight = 0),
                    )
                    val controlsHeight = maxOf(leadingPlaceable.height, trailingPlaceable.height)
                    val totalHeight = fieldPlaceable.height + rowGapPx + controlsHeight
                    layout(constraints.maxWidth, totalHeight) {
                        fieldPlaceable.placeRelative(0, 0)
                        val controlsTop = fieldPlaceable.height + rowGapPx
                        leadingPlaceable.placeRelative(0, controlsTop + (controlsHeight - leadingPlaceable.height) / 2)
                        trailingPlaceable.placeRelative(
                            constraints.maxWidth - trailingPlaceable.width,
                            controlsTop + (controlsHeight - trailingPlaceable.height) / 2,
                        )
                    }
                } else {
                    val trailingGap = if (trailingPlaceable.width > 0) gapPx else 0
                    val fieldWidth = (constraints.maxWidth - leadingPlaceable.width - trailingPlaceable.width - trailingGap).coerceAtLeast(0)
                    val fieldPlaceable = measurables[1].measure(
                        constraints.copy(minWidth = fieldWidth, maxWidth = fieldWidth, minHeight = 0),
                    )
                    val totalHeight = maxOf(leadingPlaceable.height, fieldPlaceable.height, trailingPlaceable.height)
                    layout(constraints.maxWidth, totalHeight) {
                        leadingPlaceable.placeRelative(0, (totalHeight - leadingPlaceable.height) / 2)
                        fieldPlaceable.placeRelative(leadingPlaceable.width, (totalHeight - fieldPlaceable.height) / 2)
                        trailingPlaceable.placeRelative(
                            constraints.maxWidth - trailingPlaceable.width,
                            (totalHeight - trailingPlaceable.height) / 2,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ComposerActionButtons(
    state: ComposerState,
    sendable: Boolean,
    onSend: () -> Unit,
    onStop: () -> Unit,
    accent: Color,
    accentContent: Color,
    colors: ChatComposerColors,
) {
    if (state.replyInComposer) {
        IconButton(
            onClick = onSend,
            enabled = sendable,
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(if (sendable) accent else colors.disabledSendContainer),
        ) {
            Icon(
                Icons.AutoMirrored.Filled.Send,
                contentDescription = "Send",
                tint = if (sendable) accentContent else colors.disabledSendContent,
                modifier = Modifier.size(18.dp),
            )
        }
    }
    if (state.isGenerating) {
        IconButton(
            onClick = onStop,
            modifier = Modifier.size(40.dp).clip(CircleShape).background(colors.stopContainer),
        ) {
            Icon(Icons.Default.Stop, contentDescription = "Stop", tint = colors.stopContent, modifier = Modifier.size(20.dp))
        }
    } else if (!state.replyInComposer) {
        IconButton(
            onClick = onSend,
            enabled = sendable,
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(if (sendable) accent else colors.disabledSendContainer),
        ) {
            Icon(
                Icons.AutoMirrored.Filled.Send,
                contentDescription = "Send",
                tint = if (sendable) accentContent else colors.disabledSendContent,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun ComposerMicButton(
    mic: ComposerMic,
    state: ComposerState,
    idleMicIcon: Color,
) {
    val look = state.micLook
    val active = look != ComposerMicLook.IDLE
    val pulse = rememberInfiniteTransition(label = "micPulse")
    val phase by pulse.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(ComposerMicPulse.PERIOD_MS), RepeatMode.Reverse),
        label = "micPulsePhase",
    )
    val p = if (state.micPulses) phase else 0f
    IconButton(
        onClick = mic.onToggle,
        enabled = state.micTappable(mic.enabled),
        modifier = Modifier
            .size(40.dp)
            .graphicsLayer {
                alpha = 1f - (1f - ComposerMicPulse.MIN_ALPHA) * p
                val s = 1f + (ComposerMicPulse.MAX_SCALE - 1f) * p
                scaleX = s
                scaleY = s
            }
            .clip(CircleShape)
            .background(
                when (look) {
                    ComposerMicLook.TRANSCRIBING -> Color(0xFF1565C0)
                    ComposerMicLook.RECORDING -> Color(0xFF2E7D32)
                    ComposerMicLook.IDLE -> Color.Transparent
                },
            ),
    ) {
        Icon(
            when (look) {
                ComposerMicLook.TRANSCRIBING -> Icons.Default.GraphicEq
                ComposerMicLook.RECORDING -> Icons.Default.Mic
                ComposerMicLook.IDLE -> Icons.Default.MicNone
            },
            contentDescription = look.description,
            tint = if (active) Color.White else idleMicIcon,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** [ChatComposer] for a caller that keeps plain text. The caret is kept while typing. */
@Composable
fun ChatComposer(
    text: String,
    onTextChange: (String) -> Unit,
    state: ComposerState,
    onSend: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
    mic: ComposerMic? = null,
    accent: Color = Color(0xFF1E88E5),
    accentContent: Color = Color.White,
    colors: ChatComposerColors = ChatComposerDefaults.darkColors(),
    maxLines: Int = 8,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    leading: (@Composable () -> Unit)? = null,
) {
    var field by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    val shown = if (field.text == text) field else TextFieldValue(text, TextRange(text.length))
    ChatComposer(
        field = shown,
        onFieldChange = {
            field = it
            onTextChange(it.text)
        },
        state = state,
        onSend = onSend,
        onStop = onStop,
        modifier = modifier,
        mic = mic,
        accent = accent,
        accentContent = accentContent,
        colors = colors,
        maxLines = maxLines,
        visualTransformation = visualTransformation,
        leading = leading,
    )
}
