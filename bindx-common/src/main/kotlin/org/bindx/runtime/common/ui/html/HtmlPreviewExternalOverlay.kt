package org.bindx.runtime.common.ui.html

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Language
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * In-canvas overlay for [HtmlPreviewCard] and [FullscreenHtmlPreviewViewer] (`SPOKE-02.10`)
 * surfaced when generated HTML references external web resources.
 */
@Composable
fun BoxScope.HtmlPreviewExternalOverlay(
    externalHosts: List<String>,
    allowExternalWeb: Boolean,
    onAllowExternalWebChange: (Boolean) -> Unit,
    onOpenInBrowser: () -> Unit,
    showAllowedPill: Boolean = true,
) {
    if (externalHosts.isEmpty() && !allowExternalWeb) return
    if (allowExternalWeb && !showAllowedPill) return

    if (!allowExternalWeb) {
        val hostSummary = formatHostSummary(externalHosts)
        val bannerShape = RoundedCornerShape(10.dp)
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .background(Color(0xE61A2028), bannerShape)
                .border(1.dp, Color(0xFF37474F), bannerShape)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.CloudOff,
                    contentDescription = null,
                    tint = Color(0xFFFFB74D),
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = "External web resources blocked",
                    color = Color(0xFFECEFF1),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            if (hostSummary.isNotEmpty()) {
                Text(
                    text = hostSummary,
                    color = Color(0xFFB0BEC5),
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = { onAllowExternalWebChange(true) },
                    colors = ButtonDefaults.textButtonColors(
                        containerColor = Color(0xFF1E3A5F),
                        contentColor = Color(0xFF80D8FF),
                    ),
                    shape = RoundedCornerShape(6.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Language,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = "Allow web",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                OutlinedButton(
                    onClick = onOpenInBrowser,
                    border = BorderStroke(1.dp, Color(0xFF455A64)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = Color(0xFFCFD8DC),
                    ),
                    shape = RoundedCornerShape(6.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = "Open in browser",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    } else {
        val pillShape = RoundedCornerShape(16.dp)
        Row(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(8.dp)
                .background(Color(0xCC1A2028), pillShape)
                .border(1.dp, Color(0xFF37474F), pillShape)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onAllowExternalWebChange(false) }
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Language,
                    contentDescription = "Disable external web resources",
                    tint = Color(0xFF80D8FF),
                    modifier = Modifier.size(13.dp),
                )
                Text(
                    text = "Web: On",
                    color = Color(0xFF80D8FF),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                contentDescription = "Open in browser",
                tint = Color(0xFFCFD8DC),
                modifier = Modifier
                    .size(15.dp)
                    .clickable(onClick = onOpenInBrowser),
            )
        }
    }
}

internal fun formatHostSummary(hosts: List<String>): String {
    if (hosts.isEmpty()) return ""
    val shown = hosts.take(3).joinToString(", ")
    val remaining = hosts.size - 3
    return if (remaining > 0) "$shown +$remaining more" else shown
}

internal fun formatErrorsForFeedback(errors: List<String>): String = buildString {
    appendLine("The HTML preview threw these errors:")
    for (err in errors) {
        append("- ").appendLine(err)
    }
}.trimEnd()

@Composable
fun BoxScope.HtmlPreviewErrorOverlay(
    errors: List<String>,
    onDismiss: () -> Unit,
) {
    if (errors.isEmpty()) return
    val context = LocalContext.current
    val shape = RoundedCornerShape(8.dp)
    val itemShape = RoundedCornerShape(5.dp)

    Column(
        modifier = Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .padding(8.dp)
            .background(Color(0xF08E1414), shape)
            .border(1.dp, Color(0xFFEF5350), shape)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (errors.size == 1) "Preview error" else "Preview errors (${errors.size})",
                color = Color.White,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                TextButton(
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        clipboard?.setPrimaryClip(
                            ClipData.newPlainText("HTML preview errors", formatErrorsForFeedback(errors)),
                        )
                        Toast.makeText(context, "All preview errors copied", Toast.LENGTH_SHORT).show()
                    },
                    colors = ButtonDefaults.textButtonColors(
                        containerColor = Color(0x33FFFFFF),
                        contentColor = Color.White,
                    ),
                    shape = RoundedCornerShape(5.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.heightIn(min = 24.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = "Copy all errors",
                        modifier = Modifier.size(12.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (errors.size == 1) "Copy" else "Copy all",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(24.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Dismiss errors",
                        tint = Color.White,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 220.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            for (err in errors) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0x33000000), itemShape)
                        .padding(horizontal = 7.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = err,
                        color = Color(0xFFFFEBEE),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 14.sp,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            clipboard?.setPrimaryClip(ClipData.newPlainText("HTML preview error", err))
                            Toast.makeText(context, "Error copied", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.size(22.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = "Copy error",
                            tint = Color(0xFFFFCDD2),
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }
            }
        }
    }
}
