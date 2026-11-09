package org.bindx.runtime.ui.inspector

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import org.bindx.runtime.common.ui.verticalScrollWithIndicator
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlinx.coroutines.delay

@Composable
fun InspectorVoiceDetailsDropdown(
    title: String,
    lines: List<String>,
    initiallyExpanded: Boolean = false,
) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = Color(0xFF141C22),
        border = BorderStroke(1.dp, Color(0xFF263644)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
            DisableSelection {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { expanded = !expanded },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(title, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF90CAF9))
                    Icon(
                        if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = Color(0xFF78909C),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            AnimatedVisibility(visible = expanded) {
                SelectionContainer {
                    Column(
                        modifier = Modifier
                            .padding(top = 6.dp)
                            .heightIn(max = 280.dp)
                            .verticalScrollWithIndicator(rememberScrollState())
                            .padding(end = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        lines.filter { it.isNotBlank() }.forEach { line ->
                            Text(
                                text = line,
                                fontSize = 10.sp,
                                color = Color(0xFFB0BEC5),
                                lineHeight = 14.sp,
                                softWrap = true,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun InspectorVoiceDetailsPanel(
    title: String,
    lines: List<String>,
    accent: Color = Color(0xFF90CAF9),
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = Color(0xFF141C22),
        border = BorderStroke(1.dp, Color(0xFF263644)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
            DisableSelection {
                Text(title, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = accent)
            }
            SelectionContainer {
                Column(
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .heightIn(max = 320.dp)
                        .verticalScrollWithIndicator(rememberScrollState())
                        .padding(end = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    lines.filter { it.isNotBlank() }.forEach { line ->
                        Text(
                            text = line,
                            fontSize = 10.sp,
                            color = Color(0xFFB0BEC5),
                            lineHeight = 14.sp,
                            softWrap = true,
                        )
                    }
                }
            }
        }
    }
}
