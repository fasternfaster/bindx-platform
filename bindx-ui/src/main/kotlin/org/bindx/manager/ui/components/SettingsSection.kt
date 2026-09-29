package org.bindx.manager.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.manager.ModelManagerApp

@Composable
fun SettingsSection(
    app: ModelManagerApp,
) {
    var showSettings by remember { mutableStateOf(false) }
    var geminiKey by remember { mutableStateOf(app.vault.getApiKey("GEMINI") ?: "") }
    var showSavedMessage by remember { mutableStateOf(false) }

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
                                        .verticalScroll(rememberScrollState()),
                                ) {
                                    Column {
                                        Text(
                                            "Qualcomm® AI Engine Direct (QNN)",
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color(0xFF00B0FF),
                                            fontSize = 13.sp,
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            "Copyright (c) 2020-2024 Qualcomm Technologies, Inc. All rights reserved.\n\n" +
                                                "Qualcomm is a trademark of Qualcomm Incorporated, registered in the United States and other countries. " +
                                                "All Qualcomm Incorporated trademarks are used with permission. Other products and brand names may be trademarks or registered trademarks of their respective owners.\n\n" +
                                                "Portions of this software are subject to the terms of the Apache License, Version 2.0 (http://www.apache.org/licenses/LICENSE-2.0).",
                                            fontSize = 11.sp,
                                            color = Color(0xFFCCCCCC),
                                        )
                                        Spacer(modifier = Modifier.height(12.dp))
                                        Text(
                                            "llama.cpp",
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color(0xFF00B0FF),
                                            fontSize = 13.sp,
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            "Copyright (c) 2023-2024 Georgi Gerganov. Licensed under the MIT License.",
                                            fontSize = 11.sp,
                                            color = Color(0xFFCCCCCC),
                                        )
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
