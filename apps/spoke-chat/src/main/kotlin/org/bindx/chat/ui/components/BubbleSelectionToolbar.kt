package org.bindx.chat.ui.components

import org.bindx.chat.ui.theme.LocalSpokeColors

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import kotlin.math.roundToInt
import org.bindx.runtime.common.ui.selection.ConversationalClipboardManager

internal data class SelectedBubbleInfo(
    val nodeId: String?,
    val isAssistant: Boolean,
    val text: String,
)

internal fun extractSelectedBubbleInfo(annotated: AnnotatedString): SelectedBubbleInfo {
    val firstBubbleId = annotated
        .getStringAnnotations(ConversationalClipboardManager.TAG_BUBBLE_INFO, 0, annotated.length)
        .firstOrNull()
        ?.item
        ?.substringBefore("||")
        .orEmpty()
    val (nodeId, isAssistant) = when {
        firstBubbleId.startsWith("ai_") -> firstBubbleId.removePrefix("ai_") to true
        firstBubbleId.startsWith("think_") -> {
            val rest = firstBubbleId.removePrefix("think_")
            rest.substringBeforeLast('_', rest) to true
        }
        firstBubbleId.startsWith("user_") -> firstBubbleId.removePrefix("user_") to false
        else -> null to false
    }
    return SelectedBubbleInfo(
        nodeId = nodeId?.takeIf { it.isNotBlank() },
        isAssistant = isAssistant,
        text = annotated.text.trim(),
    )
}

/**
 * Wraps [delegate] so one-shot selection actions (Quote, Speak) can capture the selected
 * [AnnotatedString] from `SelectionContainer`'s `onCopyRequested` without mutating the
 * system clipboard (`SPOKE-01.2.3`, `SPOKE-01.2.4`).
 */
internal class InterceptingClipboardManager(
    private val delegate: ClipboardManager,
) : ClipboardManager {
    private var oneShotInterceptor: ((AnnotatedString) -> Unit)? = null

    fun interceptNext(handler: (AnnotatedString) -> Unit) {
        oneShotInterceptor = handler
    }

    fun clearIntercept() {
        oneShotInterceptor = null
    }

    override fun getText(): AnnotatedString? = delegate.getText()

    override fun hasText(): Boolean = delegate.hasText()

    override fun setText(annotatedString: AnnotatedString) {
        val interceptor = oneShotInterceptor
        if (interceptor != null) {
            oneShotInterceptor = null
            interceptor(annotatedString)
        } else {
            delegate.setText(annotatedString)
        }
    }
}

/**
 * Custom [TextToolbar] for Spoke Chat transcript selection offering Copy, Quote, Speak, and
 * Select All (`SPOKE-01.2.3`, `SPOKE-01.2.4`).
 */
internal class SpokeSelectionTextToolbar(
    private val interceptingClipboard: InterceptingClipboardManager,
    private val onQuote: (SelectedBubbleInfo) -> Unit,
    private val onSpeak: (SelectedBubbleInfo) -> Unit,
) : TextToolbar {
    var isVisible by mutableStateOf(false)
        private set
    var anchorRect by mutableStateOf(Rect.Zero)
        private set
    private var copyAction: (() -> Unit)? by mutableStateOf(null)
    private var selectAllAction: (() -> Unit)? by mutableStateOf(null)

    override val status: TextToolbarStatus
        get() = if (isVisible) TextToolbarStatus.Shown else TextToolbarStatus.Hidden

    val hasCopy: Boolean get() = copyAction != null
    val hasSelectAll: Boolean get() = selectAllAction != null

    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?,
    ) {
        anchorRect = rect
        copyAction = onCopyRequested
        selectAllAction = onSelectAllRequested
        isVisible = onCopyRequested != null || onSelectAllRequested != null
    }

    override fun hide() {
        isVisible = false
        copyAction = null
        selectAllAction = null
    }

    fun triggerCopy() {
        interceptingClipboard.clearIntercept()
        copyAction?.invoke()
        hide()
    }

    fun triggerQuote() {
        val copy = copyAction ?: return
        interceptingClipboard.interceptNext { annotated ->
            onQuote(extractSelectedBubbleInfo(annotated))
        }
        copy.invoke()
        interceptingClipboard.clearIntercept()
        hide()
    }

    fun triggerSpeak() {
        val copy = copyAction ?: return
        interceptingClipboard.interceptNext { annotated ->
            onSpeak(extractSelectedBubbleInfo(annotated))
        }
        copy.invoke()
        interceptingClipboard.clearIntercept()
        hide()
    }

    fun triggerSelectAll() {
        selectAllAction?.invoke()
    }
}

@Composable
internal fun SpokeSelectionToolbarPopup(toolbar: SpokeSelectionTextToolbar) {
    if (!toolbar.isVisible) return
    val density = LocalDensity.current
    val verticalGapPx = with(density) { 48.dp.roundToPx() }
    val offset = IntOffset(
        x = toolbar.anchorRect.left.roundToInt().coerceAtLeast(16),
        y = (toolbar.anchorRect.top.roundToInt() - verticalGapPx).coerceAtLeast(16),
    )

    val spoke = LocalSpokeColors.current
    Popup(
        offset = offset,
        onDismissRequest = { toolbar.hide() },
        properties = PopupProperties(focusable = false),
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = spoke.surfaceOverlay,
            border = BorderStroke(1.dp, spoke.borderStrong),
            shadowElevation = 8.dp,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (toolbar.hasCopy) {
                    ToolbarChip(
                        label = "Copy",
                        icon = {
                            Icon(
                                imageVector = Icons.Default.ContentCopy,
                                contentDescription = null,
                                tint = spoke.iconPrimary,
                                modifier = Modifier.size(14.dp),
                            )
                        },
                        onClick = { toolbar.triggerCopy() },
                    )
                    ToolbarChip(
                        label = "Quote",
                        icon = {
                            Icon(
                                imageVector = Icons.Default.FormatQuote,
                                contentDescription = null,
                                tint = spoke.accentCyan,
                                modifier = Modifier.size(15.dp),
                            )
                        },
                        onClick = { toolbar.triggerQuote() },
                    )
                    ToolbarChip(
                        label = null,
                        contentDescription = "Speak selected text",
                        icon = {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                                contentDescription = "Speak selected text",
                                tint = spoke.accentGreen,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        onClick = { toolbar.triggerSpeak() },
                    )
                }
                if (toolbar.hasSelectAll) {
                    ToolbarChip(
                        label = "All",
                        contentDescription = "Select all",
                        icon = {
                            Icon(
                                imageVector = Icons.Default.SelectAll,
                                contentDescription = null,
                                tint = spoke.iconSecondary,
                                modifier = Modifier.size(14.dp),
                            )
                        },
                        onClick = { toolbar.triggerSelectAll() },
                    )
                }
            }
        }
    }
}

@Composable
private fun ToolbarChip(
    label: String?,
    contentDescription: String? = label,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                if (!contentDescription.isNullOrBlank()) {
                    this.contentDescription = contentDescription
                }
            }
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        icon()
        if (label != null) {
            Text(
                text = label,
                color = LocalSpokeColors.current.textPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}
