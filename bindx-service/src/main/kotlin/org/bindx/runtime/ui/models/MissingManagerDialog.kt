package org.bindx.runtime.ui.models

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.common.ui.AppIconImage
import org.bindx.runtime.common.ui.BindXLearnMoreLink

@Composable
fun MissingManagerDialog(
    onDismiss: () -> Unit,
    onInstallManager: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF151E29),
        titleContentColor = Color.White,
        textContentColor = Color(0xFFCFD8DC),
        shape = RoundedCornerShape(16.dp),
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Download,
                    contentDescription = null,
                    tint = Color(0xFF4FC3F7),
                    modifier = Modifier.size(22.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "BindX Manager",
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp,
                    color = Color.White,
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "BindX Service runs zero-network, local-only neural inference and does not have internet access.",
                    fontSize = 13.sp,
                    color = Color(0xFFB0BEC5),
                    lineHeight = 18.sp,
                )
                Surface(
                    onClick = onInstallManager,
                    color = Color(0xFF0D141C),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, Color(0xFF233040)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            "Option 1: BindX Manager",
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF4FC3F7),
                            fontSize = 13.sp,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            "Install BindX Manager for easy model downloads, multi-file packages (STT, TTS, Vision), and automatic directory envelopes. Test, benchmark and add Web API too",
                            fontSize = 12.sp,
                            color = Color(0xFFCFD8DC),
                            lineHeight = 16.sp,
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Button(
                            onClick = onInstallManager,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF01875F),
                                contentColor = Color.White,
                            ),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            AppIconImage(
                                packageName = "org.bindx.manager",
                                modifier = Modifier
                                    .size(18.dp)
                                    .clip(RoundedCornerShape(4.dp)),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Install BindX Manager", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        }
                    }
                }
                Surface(
                    color = Color(0xFF0D141C),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, Color(0xFF233040)),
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
                            color = Color(0xFFCFD8DC),
                            lineHeight = 16.sp,
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            "Folder structure: put 1 model per subfolder along with any projector (mmproj) or sidecar files.",
                            fontSize = 12.sp,
                            color = Color(0xFFB0BEC5),
                            lineHeight = 16.sp,
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = onDismiss,
                            border = BorderStroke(1.dp, Color(0xFF546E7A)),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Close", color = Color(0xFFCFD8DC), fontSize = 13.sp)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                BindXLearnMoreLink()
            }
        },
    )
}
