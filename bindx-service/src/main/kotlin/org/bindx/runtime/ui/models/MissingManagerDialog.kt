package org.bindx.runtime.ui.models

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun MissingManagerDialog(
    onDismiss: () -> Unit,
    onInstallManager: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(Icons.Default.Download, contentDescription = null, tint = Color(0xFFB388FF))
        },
        title = {
            Text("Model Manager Required", fontWeight = FontWeight.Bold, color = Color.White)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "BindX Service runs zero-network, local-only neural inference and does not have internet access.",
                    fontSize = 13.sp,
                    color = Color(0xFFCCCCCC),
                    lineHeight = 18.sp,
                )
                Surface(
                    color = Color(0xFF1E2638),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            "Option 1: BindX Model Manager",
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF82B1FF),
                            fontSize = 13.sp,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            "Install BindX Model Manager for 1-tap model acquisition, multi-file packages (STT, TTS, Vision), and automatic directory envelopes (bindx.json).",
                            fontSize = 12.sp,
                            color = Color(0xFFDDDDDD),
                            lineHeight = 16.sp,
                        )
                    }
                }
                Surface(
                    color = Color(0xFF242424),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            "Option 2: Manual Storage Slotting",
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF00E676),
                            fontSize = 13.sp,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            "Download GGUF or ONNX model files on your PC or browser, and place them directly into your configured BindX storage folder.",
                            fontSize = 12.sp,
                            color = Color(0xFFBBBBBB),
                            lineHeight = 16.sp,
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onInstallManager,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7C4DFF)),
            ) {
                Text("Install Model Manager", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Dismiss", color = Color.Gray)
            }
        },
        containerColor = Color(0xFF1E1E1E),
    )
}
