package org.bindx.manager.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.manager.ModelManagerApp
import org.bindx.runtime.common.ui.CompactSwitch
import org.bindx.runtime.common.ui.verticalScrollWithIndicator

const val SHOW_ACCESS_PREVIEW_PREF = "show_access_preview"

@Composable
fun AccessPreviewSetting(
    visible: Boolean,
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
) {
    if (!visible) return
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text("Access preview", fontWeight = FontWeight.Medium, color = Color.White, fontSize = 13.sp)
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    "Shows sign-in, license, and granted on a model page. Turn this off to see the page without them.",
                    fontSize = 11.sp,
                    color = Color(0xFFAAAAAA),
                )
            }
            CompactSwitch(checked = enabled, onCheckedChange = onEnabledChange)
        }
    }
}

@Composable
fun SettingsSection(
    app: ModelManagerApp,
    onNavigateToApiTab: () -> Unit = {},
) {
    var showSettings by remember { mutableStateOf(false) }
    var geminiKey by remember { mutableStateOf(app.vault.getApiKey("GEMINI") ?: "") }
    var hfToken by remember { mutableStateOf(app.vault.getHfToken() ?: "") }
    var showSavedMessage by remember { mutableStateOf(false) }
    var showSavedHfMessage by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        // Web API Endpoint Configuration Card (AST-05.10.1)
        WebApiSettingsCard(
            app = app,
            onNavigateToApiTab = onNavigateToApiTab,
        )

        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Advanced: Cloud Fallback API Keys", fontWeight = FontWeight.Medium, color = Color.White, fontSize = 13.sp)
                    }
                    IconButton(onClick = { showSettings = !showSettings }) {
                        Icon(
                            if (showSettings) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null,
                            tint = Color.White,
                        )
                    }
                }

                if (showSettings) {
                    Column(modifier = Modifier.padding(top = 10.dp)) {
                        Text(
                            "Optional: Store personal API keys securely in the hardware Keystore if you want cloud fallback.",
                            fontSize = 11.sp,
                            color = Color(0xFFAAAAAA),
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedTextField(
                            value = geminiKey,
                            onValueChange = { geminiKey = it },
                            label = { Text("Gemini API Key") },
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    app.vault.storeApiKey("GEMINI", geminiKey)
                                    showSavedMessage = true
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00B0FF)),
                            ) {
                                Text("Save Key")
                            }
                            if (app.vault.hasApiKey("GEMINI")) {
                                OutlinedButton(onClick = {
                                    app.vault.removeApiKey("GEMINI")
                                    geminiKey = ""
                                }) {
                                    Text("Clear")
                                }
                            }
                        }
                        if (showSavedMessage) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text("Key safely stored in Keystore.", color = Color(0xFF00E676), fontSize = 11.sp)
                        }

                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            "Hugging Face User Access Token (Required for downloading gated models):",
                            fontSize = 11.sp,
                            color = Color(0xFFAAAAAA),
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        OutlinedTextField(
                            value = hfToken,
                            onValueChange = { hfToken = it },
                            label = { Text("Hugging Face Access Token (hf_...)") },
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    app.vault.storeHfToken(hfToken.trim())
                                    showSavedHfMessage = true
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFFFB74D), contentColor = Color.Black),
                            ) {
                                Text("Save HF Token", fontWeight = FontWeight.Bold)
                            }
                            if (app.vault.hasHfToken()) {
                                OutlinedButton(onClick = {
                                    app.vault.removeHfToken()
                                    hfToken = ""
                                }) {
                                    Text("Clear")
                                }
                            }
                        }
                        if (showSavedHfMessage) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text("Hugging Face token safely stored in Keystore.", color = Color(0xFF00E676), fontSize = 11.sp)
                        }

                        Spacer(modifier = Modifier.height(16.dp))
                        HorizontalDivider(color = Color(0xFF333333))
                        Spacer(modifier = Modifier.height(12.dp))

                        var showLicensesDialog by remember { mutableStateOf(false) }

                        OutlinedButton(
                            onClick = { showLicensesDialog = true },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFB0BEC5)),
                        ) {
                            Text("Open Source Licenses & Attributions", fontSize = 12.sp)
                        }

                        if (showLicensesDialog) {
                            AlertDialog(
                                onDismissRequest = { showLicensesDialog = false },
                                title = {
                                    Text("Open Source Licenses", fontWeight = FontWeight.Bold, color = Color.White)
                                },
                                text = {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(max = 350.dp)
                                            .verticalScrollWithIndicator(rememberScrollState())
                                            .padding(end = 12.dp),
                                    ) {
                                        Column {
                                            openSourceNotices.forEachIndexed { index, (title, body) ->
                                                if (index > 0) {
                                                    Spacer(modifier = Modifier.height(12.dp))
                                                }
                                                Text(
                                                    title,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = Color(0xFF00B0FF),
                                                    fontSize = 13.sp,
                                                )
                                                Spacer(modifier = Modifier.height(4.dp))
                                                Text(
                                                    body,
                                                    fontSize = 11.sp,
                                                    color = Color(0xFFCCCCCC),
                                                )
                                            }
                                        }
                                    }
                                },
                                confirmButton = {
                                    TextButton(onClick = { showLicensesDialog = false }) {
                                        Text("Close", color = Color(0xFF00B0FF))
                                    }
                                },
                                containerColor = Color(0xFF222222),
                            )
                        }
                    }
                }
            }
        }
    }
}

private val openSourceNotices =
    listOf(
        "BindX platform code" to
            "BindX's own platform source is licensed under the GNU General Public License, version 3. " +
            "The full text is the LICENSE file in the bindx-platform repository. " +
            "Third-party components listed here keep their own licenses.",
        "BindX Open SDK" to
            "Apache License 2.0. AIDL contracts and the Kotlin client live in the bindx-open repository.",
        "Qualcomm AI Engine Direct (QNN)" to
            "Copyright (c) 2020-2024 Qualcomm Technologies, Inc. All rights reserved.\n\n" +
            "Qualcomm is a trademark of Qualcomm Incorporated, registered in the United States and other countries. " +
            "All Qualcomm Incorporated trademarks are used with permission. Other products and brand names may be " +
            "trademarks or registered trademarks of their respective owners.\n\n" +
            "The QNN headers and libraries are Qualcomm confidential and proprietary. They are not covered by the GPL. " +
            "See NOTICE.txt.",
        "llama.cpp and ggml" to
            "Copyright (c) 2023-2026 The ggml authors. MIT License.",
        "whisper.cpp" to
            "Copyright (c) 2023-2024 The ggml authors. MIT License.",
        "stable-diffusion.cpp (vendored header)" to
            "Copyright (c) 2023 leejet. MIT License. Only the generated CLIP merges table ships, at qnn/clip_merges.hpp.",
        "sherpa-onnx" to
            "Apache License 2.0. Xiaomi Corporation and the k2-fsa sherpa-onnx authors. " +
            "The C header is vendored. The upstream LICENSE file is not stored beside it.",
        "ONNX Runtime" to
            "Copyright (c) Microsoft Corporation. MIT License. Piper voices run through this runtime. " +
            "Piper's own code is MIT and is not vendored here.",
        "LiteRT-LM" to
            "Apache License 2.0. Google.",
        "Vulkan-Hpp" to
            "Copyright 2015-2022 The Khronos Group Inc. Apache License 2.0 or the MIT License.",
        "AndroidX, Kotlin, OkHttp, and Compose" to
            "Apache License 2.0.",
    )
