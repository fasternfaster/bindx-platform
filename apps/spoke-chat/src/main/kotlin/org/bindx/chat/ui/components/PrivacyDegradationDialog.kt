package org.bindx.chat.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun PrivacyDegradationDialog(
    /** True when Chat TTS uses an on-device BindX TTS/audio model. */
    hasLocalTts: Boolean = false,
    /** True when Chat STT uses an on-device BindX STT/audio model. False while SpeechRecognizer. */
    hasLocalStt: Boolean = false,
    onAccept: (dontAskAgain: Boolean) -> Unit,
    onUpgradeInHub: () -> Unit,
    onDismiss: () -> Unit,
) {
    var dontAskAgain by remember { mutableStateOf(false) }
    val platformStt = !hasLocalStt
    val platformTts = !hasLocalTts

    val headline = when {
        platformStt && platformTts ->
            "Voice recognition and speech synthesis will use your device's built-in platform speech engines."

        platformStt && !platformTts ->
            "Speech recognition will use Android system dictation (platform STT). Local speech synthesis remains on-device via BindX."

        else ->
            "Speech synthesis will fall back to your device's built-in platform TTS engine."
    }

    val detail = when {
        platformStt && platformTts ->
            "⚠️ Privacy Notice: Built-in system providers may transmit your voice and transcripts to external cloud servers (Google or Samsung) for recognition and synthesis.\n\nInstalling and enabling on-device BindX speech models keeps audio on-device. This notice appears only for the platform engines Spoke Chat is actually using."

        platformStt && !platformTts ->
            "⚠️ Privacy Notice: Android SpeechRecognizer / system dictation may leave the device (Google or Samsung cloud). Your on-device BindX speech output stays local.\n\nThis notice appears only when Spoke Chat is not routing recognition through a local BindX speech model."

        else ->
            "⚠️ Privacy Notice: Built-in system TTS providers may transmit text to external cloud servers (Google or Samsung) for synthesis."
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Default.Security,
                contentDescription = null,
                tint = Color(0xFFFFA000),
                modifier = Modifier.size(32.dp),
            )
        },
        title = {
            Text(
                text = "Audio Privacy Notice",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = headline,
                    fontSize = 14.sp,
                    color = Color.White,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = detail,
                    fontSize = 13.sp,
                    color = Color(0xFFB0BEC5),
                    lineHeight = 19.sp,
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { dontAskAgain = !dontAskAgain }
                        .padding(top = 4.dp),
                ) {
                    Checkbox(
                        checked = dontAskAgain,
                        onCheckedChange = { dontAskAgain = it },
                        colors = CheckboxDefaults.colors(
                            checkedColor = Color(0xFF00E676),
                            checkmarkColor = Color.Black,
                        ),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Don't ask again (change in Settings)",
                        fontSize = 12.sp,
                        color = Color.LightGray,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onAccept(dontAskAgain) },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00E676)),
            ) {
                Text("Accept & Continue", color = Color.Black, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onUpgradeInHub) {
                    Text("Upgrade in BindX", color = Color(0xFF64B5F6), fontWeight = FontWeight.SemiBold)
                }
                TextButton(onClick = onDismiss) {
                    Text("Dismiss", color = Color.Gray)
                }
            }
        },
        containerColor = Color(0xFF1E1E1E),
    )
}
