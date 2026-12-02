package org.bindx.runtime.ui.dashboard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.common.ui.AppIconImage
import org.bindx.runtime.common.ui.BindXLearnMoreLink
import org.bindx.runtime.common.ui.CommonModalityBadge
import org.bindx.runtime.common.ui.InfoTooltipDialog
import org.bindx.runtime.common.ui.OnboardingStep
import org.bindx.runtime.common.ui.OnboardingStepIndicator
import org.bindx.runtime.common.ui.modalityExplainer
import org.bindx.runtime.data.db.AuthorizedApp
import org.bindx.runtime.data.db.RecipeWishlistEntity
import org.bindx.runtime.privacy.ConsentPrefs

/**
 * Guided first-run BindX setup banner (AST-04.2, AST-04.3):
 * Step 2: Select SAF folder -> Step 3: Approve pending app -> Step 4: Get models (BindX Manager or manual).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FirstRunOnboardingBanner(
    hasFolder: Boolean,
    pendingApp: AuthorizedApp?,
    pendingAppWishlist: List<RecipeWishlistEntity> = emptyList(),
    hasUnmetModels: Boolean,
    hasAnyModels: Boolean,
    isManagerInstalled: Boolean,
    onSelectFolder: () -> Unit,
    onApproveApp: (AuthorizedApp, String, Int) -> Unit,
    onDeclineApp: (AuthorizedApp) -> Unit,
    onGetModelsInManager: () -> Unit,
    onManualGuide: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showSafInfoDialog by remember { mutableStateOf(false) }
    var showManualGuideDialog by remember { mutableStateOf(false) }

    val currentStep = when {
        !hasFolder -> OnboardingStep.SELECT_FOLDER
        pendingApp != null -> OnboardingStep.APPROVE_APP
        hasUnmetModels && !hasAnyModels -> OnboardingStep.GET_MODELS
        else -> return
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF151E29)),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, Color(0xFF2E4057)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OnboardingStepIndicator(currentStep = currentStep)

            when (currentStep) {
                OnboardingStep.SELECT_FOLDER -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.FolderOpen,
                            contentDescription = null,
                            tint = Color(0xFF4FC3F7),
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Choose Your Model Folder",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = { showSafInfoDialog = true },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Info,
                                contentDescription = "About model storage",
                                tint = Color(0xFF4FC3F7),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    Text(
                        text = "BindX runs AI models privately on your phone. First, pick the folder where your models are (or will be) stored. You can also install BindX Manager later to download models automatically.",
                        color = Color(0xFFB0BEC5),
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                    )
                    Button(
                        onClick = onSelectFolder,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF01875F),
                            contentColor = Color.White,
                        ),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Select Model Folder", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    }
                }

                OnboardingStep.APPROVE_APP -> if (pendingApp != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AppIconImage(
                            packageName = pendingApp.packageName,
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(8.dp)),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Approve ${pendingApp.appName}",
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp,
                            )
                            Text(
                                text = "Requested on-device AI capabilities:",
                                color = Color(0xFFB0BEC5),
                                fontSize = 12.sp,
                            )
                        }
                    }
                    val modalityEntries = remember(pendingApp.packageName, pendingAppWishlist, pendingApp.allowedModalities) {
                        if (pendingAppWishlist.isNotEmpty()) {
                            pendingAppWishlist
                                .distinctBy { it.requiredModality }
                                .map { it.requiredModality to it.purpose }
                        } else {
                            pendingApp.allowedModalities.split(",")
                                .map { it.trim() }
                                .filter { it.isNotBlank() }
                                .map { it to "" }
                        }
                    }
                    var selectedModalities by remember(pendingApp.packageName, modalityEntries) {
                        mutableStateOf(modalityEntries.map { it.first }.toSet())
                    }
                    if (modalityEntries.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            modalityEntries.forEach { (mod, purpose) ->
                                val isChecked = mod in selectedModalities
                                val toggle = {
                                    selectedModalities = if (isChecked) {
                                        selectedModalities - mod
                                    } else {
                                        selectedModalities + mod
                                    }
                                }
                                Surface(
                                    color = Color(0xFF101720),
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(
                                        1.dp,
                                        if (isChecked) Color(0xFF01875F).copy(alpha = 0.7f) else Color(0xFF233040),
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { toggle() },
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.Top,
                                    ) {
                                        Checkbox(
                                            checked = isChecked,
                                            onCheckedChange = { toggle() },
                                            colors = CheckboxDefaults.colors(
                                                checkedColor = Color(0xFF01875F),
                                                uncheckedColor = Color(0xFF78909C),
                                                checkmarkColor = Color.White,
                                            ),
                                            modifier = Modifier.size(22.dp),
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(5.dp),
                                        ) {
                                            CommonModalityBadge(modalityCode = mod)
                                            val desc = purpose.ifBlank { modalityExplainer(mod).second }
                                            Text(
                                                text = desc,
                                                color = Color(0xFFCFD8DC),
                                                fontSize = 12.sp,
                                                lineHeight = 16.sp,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    val context = LocalContext.current
                    var selectedDuration by remember(pendingApp.packageName) {
                        mutableIntStateOf(ConsentPrefs.defaultDurationHours(context))
                    }
                    Text(
                        text = "Grant Access Duration",
                        color = Color(0xFFB0BEC5),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ConsentPrefs.OPTIONS.forEach { hours ->
                            val isSelected = selectedDuration == hours
                            Surface(
                                color = if (isSelected) Color(0xFF1B382B) else Color(0xFF101720),
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(
                                    1.dp,
                                    if (isSelected) Color(0xFF01875F) else Color(0xFF233040),
                                ),
                                modifier = Modifier.clickable { selectedDuration = hours },
                            ) {
                                Text(
                                    text = ConsentPrefs.labelFor(hours),
                                    color = if (isSelected) Color.White else Color(0xFFB0BEC5),
                                    fontSize = 12.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedButton(
                            onClick = { onDeclineApp(pendingApp) },
                            border = BorderStroke(1.dp, Color(0xFF546E7A)),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Decline", color = Color(0xFFCFD8DC), fontSize = 13.sp)
                        }
                        val approveLabel = when {
                            selectedModalities.size == modalityEntries.size -> "Approve All"
                            else -> "Approve (${selectedModalities.size})"
                        }
                        Button(
                            onClick = {
                                val csv = modalityEntries
                                    .map { it.first }
                                    .filter { it in selectedModalities }
                                    .joinToString(",")
                                onApproveApp(pendingApp, csv, selectedDuration)
                            },
                            enabled = selectedModalities.isNotEmpty() || modalityEntries.isEmpty(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF01875F),
                                contentColor = Color.White,
                            ),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1.4f),
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(approveLabel, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        }
                    }
                }

                OnboardingStep.GET_MODELS -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Download,
                            contentDescription = null,
                            tint = Color(0xFF4FC3F7),
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Add Required AI Models",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp,
                        )
                    }
                    Text(
                        text = "Your folder and app are ready. Download recommended models or connect a Web API with BindX Manager, or place model files in your folder manually.",
                        color = Color(0xFFB0BEC5),
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                    )
                    Button(
                        onClick = onGetModelsInManager,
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
                                .size(20.dp)
                                .clip(RoundedCornerShape(4.dp)),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (isManagerInstalled) "Open BindX Manager" else "Get BindX Manager (Google Play)",
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                        )
                    }
                    OutlinedButton(
                        onClick = { showManualGuideDialog = true },
                        border = BorderStroke(1.dp, Color(0xFF546E7A)),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Add Models Manually", color = Color(0xFFCFD8DC), fontSize = 13.sp)
                    }
                }

                OnboardingStep.INSTALL_BINDX -> Unit
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BindXLearnMoreLink()
                OutlinedButton(
                    onClick = onDismiss,
                    border = BorderStroke(1.dp, Color(0xFF455A64)),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Text("Not Now", color = Color(0xFFCFD8DC), fontSize = 12.sp)
                }
            }
        }
    }

    if (showSafInfoDialog) {
        InfoTooltipDialog(
            title = "How BindX Storage Works",
            infoText = "Android's Storage Access Framework lets you keep large AI models in a folder you control (for example Documents/LLM Models) so multiple apps can share them without duplicating files. BindX Manager (optional) can download models directly into this same folder.",
            onDismiss = { showSafInfoDialog = false },
        )
    }

    if (showManualGuideDialog) {
        AlertDialog(
            onDismissRequest = { showManualGuideDialog = false },
            containerColor = Color(0xFF151E29),
            titleContentColor = Color.White,
            textContentColor = Color(0xFFCFD8DC),
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.FolderOpen,
                        contentDescription = null,
                        tint = Color(0xFF4FC3F7),
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Adding Models Manually",
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp,
                    )
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Recommended: Keep one model per subfolder inside your BindX model folder.",
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                    )
                    Text(
                        text = "Multimodal (mmproj) & multi-file models: Always place each model that uses an mmproj projector, mtp- draft, or ONNX/QNN pack in its own subfolder with its single base model. Mixing an mmproj file with multiple .gguf models in the same folder causes a layout conflict and prevents them from loading.",
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                    Text(
                        text = "Standalone .gguf files: Multiple standalone .gguf files in one folder (with no mmproj or mtp- files) still scan and work normally, though one folder per model avoids conflicts if you add projectors later.",
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                    Surface(
                        color = Color(0xFF0D141C),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, Color(0xFF233040)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "LLM Models/\n  gemma-4-E2B/\n    gemma-4-E2B-it-Q4_K_M.gguf\n    mmproj-gemma-4-E2B-it-Q8_0.gguf\n  qwen2.5-0.5b-instruct-q4_k_m.gguf",
                            color = Color(0xFF81D4FA),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showManualGuideDialog = false }) {
                    Text("Got It", color = Color(0xFFB0BEC5))
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showManualGuideDialog = false
                        onManualGuide()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF01875F),
                        contentColor = Color.White,
                    ),
                ) {
                    Text("Rescan Folder", fontWeight = FontWeight.Bold)
                }
            },
        )
    }
}
