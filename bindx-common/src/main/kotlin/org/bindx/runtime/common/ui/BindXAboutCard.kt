package org.bindx.runtime.common.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.pm.PackageInfoCompat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

const val BINDX_WEBSITE_URL = "https://www.bindx.dev"
const val BINDX_WEBSITE_LABEL = "www.bindx.dev"

val BINDX_OPEN_SOURCE_NOTICES: List<Pair<String, String>> =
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
        "TensorFold" to
            "Apache License 2.0 (ashhart/TensorFold and ThinkOffApp/TensorFold Android Vulkan engine). " +
            "Optional Hexagon HMX prefill kernels are MIT License (adapted from llama.cpp ggml-hexagon).",
        "AndroidX, Kotlin, OkHttp, and Compose" to
            "Apache License 2.0.",
    )

fun openBindXWebsite(context: Context) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(BINDX_WEBSITE_URL)))
    }
}

fun formatBindXVersionLabel(
    versionName: String?,
    versionCode: Long?,
): String? {
    val cleanName = versionName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return if (versionCode != null && versionCode > 0L) {
        "Version $cleanName ($versionCode)"
    } else {
        "Version $cleanName"
    }
}

@Composable
fun OpenSourceLicensesDialog(onDismiss: () -> Unit) {
    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val dialogBg = if (isLight) Color(0xFFFDFEFE) else Color(0xFF1E1E1E)
    val titleColor = if (isLight) Color(0xFF141820) else Color.White
    val dividerColor = if (isLight) Color(0xFFD0D7DE) else Color(0xFF333333)
    val headingColor = if (isLight) Color(0xFF1565C0) else Color(0xFF00B0FF)
    val bodyColor = if (isLight) Color(0xFF424E5C) else Color(0xFFCCCCCC)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .fillMaxHeight(0.86f),
            shape = RoundedCornerShape(16.dp),
            color = dialogBg,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(20.dp),
            ) {
                Text("Open Source Licenses", fontWeight = FontWeight.Bold, color = titleColor, fontSize = 18.sp)
                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(color = dividerColor)
                Spacer(modifier = Modifier.height(12.dp))
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScrollWithIndicator(rememberScrollState())
                        .padding(end = 12.dp),
                ) {
                    Column {
                        BINDX_OPEN_SOURCE_NOTICES.forEachIndexed { index, (title, body) ->
                            if (index > 0) {
                                Spacer(modifier = Modifier.height(14.dp))
                            }
                            Text(
                                title,
                                fontWeight = FontWeight.SemiBold,
                                color = headingColor,
                                fontSize = 14.sp,
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                body,
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                color = bodyColor,
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(color = dividerColor)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Close", color = headingColor)
                    }
                }
            }
        }
    }
}

@Composable
fun BindXAboutCard(
    modifier: Modifier = Modifier,
    containerColor: Color? = null,
    border: BorderStroke? = null,
    appName: String? = null,
) {
    val isLight = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val resolvedContainerColor = containerColor ?: if (isLight) Color.White else Color(0xFF1E1E1E)
    val titleColor = if (isLight) Color(0xFF141820) else Color.White
    val mutedColor = if (isLight) Color(0xFF5A6675) else Color(0xFF9E9E9E)
    val accentColor = if (isLight) Color(0xFF1565C0) else Color(0xFF80D8FF)
    val btnBorder = if (isLight) Color(0xFFD0D7DE) else Color(0xFF333333)
    val btnContent = if (isLight) Color(0xFF424E5C) else Color(0xFFB0BEC5)
    val context = LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    var showLicensesDialog by remember { mutableStateOf(false) }
    var activeLegalDoc by remember { mutableStateOf<BindXLegalDocument?>(null) }
    val resolvedAppName = remember(context, appName) {
        appName?.takeIf { it.isNotBlank() }
            ?: runCatching {
                context.packageManager.getApplicationLabel(context.applicationInfo).toString()
            }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: "BindX"
    }
    val versionLabel = remember(context) {
        runCatching {
            val pkgInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            formatBindXVersionLabel(
                versionName = pkgInfo.versionName,
                versionCode = PackageInfoCompat.getLongVersionCode(pkgInfo),
            )
        }.getOrNull()
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = resolvedContainerColor),
        shape = RoundedCornerShape(12.dp),
        border = border,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Default.Info,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "About $resolvedAppName",
                        fontWeight = FontWeight.Medium,
                        color = titleColor,
                        fontSize = 14.sp,
                    )
                    if (versionLabel != null) {
                        Text(
                            versionLabel,
                            color = mutedColor,
                            fontSize = 11.sp,
                        )
                    }
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Collapse" else "Expand",
                    tint = mutedColor,
                    modifier = Modifier.size(20.dp),
                )
            }
            if (expanded) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier
                        .clickable { openBindXWebsite(context) }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Default.OpenInBrowser,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        BINDX_WEBSITE_LABEL,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = accentColor,
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        "Privacy policy" to { activeLegalDoc = BINDX_PRIVACY_POLICY },
                        "Terms of use" to { activeLegalDoc = BINDX_TERMS_OF_USE },
                        "Disclaimer" to { activeLegalDoc = BINDX_DISCLAIMER },
                        "Open Source Licenses & Attributions" to { showLicensesDialog = true },
                    ).forEach { (label, onClick) ->
                        OutlinedButton(
                            onClick = onClick,
                            border = BorderStroke(1.dp, btnBorder),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = btnContent),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(label, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }

    if (showLicensesDialog) {
        OpenSourceLicensesDialog(onDismiss = { showLicensesDialog = false })
    }
    activeLegalDoc?.let { doc ->
        LegalDocumentDialog(document = doc, onDismiss = { activeLegalDoc = null })
    }
}
