package org.bindx.manager.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.common.R as CommonR
import org.bindx.runtime.common.folder.FolderOffer
import org.bindx.runtime.common.ui.BindXLearnMoreLink
import org.bindx.runtime.common.ui.CommonModalityBadge
import org.bindx.runtime.common.ui.CommonTierBadge
import org.bindx.runtime.common.ui.OnboardingStep
import org.bindx.runtime.common.ui.OnboardingStepIndicator

/**
 * Persistent, dismissable in-place requirements checklist shown at the top of the Catalog
 * and Hugging Face search tabs when fulfilling BindX app requirements (AST-04.2, AST-04.3).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RequirementsFulfillmentBanner(
    callingApp: String,
    matchedGroups: List<MatchedRecipeGroup>,
    isSearchingHf: Boolean,
    hasFolder: Boolean = true,
    folderOffer: FolderOffer? = null,
    onUseFolderOffer: (FolderOffer) -> Unit = {},
    onDismissFolderOffer: (FolderOffer) -> Unit = {},
    onSearchModalityOnHf: (MatchedRecipeGroup) -> Unit = {},
    onSwitchToHfSearch: () -> Unit,
    onSwitchToCatalog: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF151E29)),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, Color(0xFF2E4057)),
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 12.dp),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Required Models",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                    )
                    if (callingApp.isNotBlank()) {
                        Text(
                            text = "Requested by $callingApp",
                            color = Color(0xFF90A4AE),
                            fontSize = 12.sp,
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Dismiss requirements",
                        tint = Color(0xFF90A4AE),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            OnboardingStepIndicator(currentStep = OnboardingStep.GET_MODELS)

            if (!hasFolder && folderOffer != null) {
                Surface(
                    color = Color(0xFF101822),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, Color(0xFF335275)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.FolderOpen,
                                contentDescription = null,
                                tint = Color(0xFF4FC3F7),
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Use BindX's model folder (${folderOffer.label})?",
                                color = Color.White,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { onDismissFolderOffer(folderOffer) },
                                border = BorderStroke(1.dp, Color(0xFF455A64)),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Skip", color = Color(0xFFCFD8DC), fontSize = 12.sp)
                            }
                            Button(
                                onClick = { onUseFolderOffer(folderOffer) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Color(0xFF01875F),
                                    contentColor = Color.White,
                                ),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.weight(1.3f),
                            ) {
                                Text("Use This Folder", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            Text(
                text = "Pick 1 model per modality below (or 1 omni model). As you download models, requirements check off automatically. Prefer cloud or LAN models? Connect a Web API in Settings.",
                color = Color(0xFFB0BEC5),
                fontSize = 12.sp,
                lineHeight = 17.sp,
            )

            if (matchedGroups.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    matchedGroups.forEach { group ->
                        val isGroupInstalled = group.candidates.any { it.isInstalled }
                        Surface(
                            color = Color(0xFF101720),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(
                                1.dp,
                                if (isGroupInstalled) Color(0xFF2E7D32).copy(alpha = 0.65f) else Color(0xFF233040),
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = if (isGroupInstalled) {
                                        Icons.Default.CheckCircle
                                    } else {
                                        Icons.Default.RadioButtonUnchecked
                                    },
                                    contentDescription = if (isGroupInstalled) "Satisfied" else "Needed",
                                    tint = if (isGroupInstalled) Color(0xFF00E676) else Color(0xFFFFD54F),
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        CommonModalityBadge(modalityCode = group.request.requiredModality)
                                        if (group.request.minTier.isNotBlank()) {
                                            CommonTierBadge(tier = group.request.minTier)
                                        }
                                    }
                                    if (group.request.purpose.isNotBlank()) {
                                        Text(
                                            text = group.request.purpose,
                                            color = Color(0xFFB0BEC5),
                                            fontSize = 11.5.sp,
                                            lineHeight = 15.sp,
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                OutlinedButton(
                                    onClick = { onSearchModalityOnHf(group) },
                                    border = BorderStroke(1.dp, Color(0xFF4FC3F7).copy(alpha = 0.7f)),
                                    shape = RoundedCornerShape(8.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = "HF",
                                                color = Color(0xFF4FC3F7),
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Image(
                                                painter = painterResource(id = CommonR.drawable.ic_huggingface),
                                                contentDescription = null,
                                                modifier = Modifier.size(15.dp),
                                            )
                                        }
                                        Text(
                                            text = "Search",
                                            color = Color(0xFF4FC3F7),
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!isSearchingHf) {
                    Button(
                        onClick = onSwitchToHfSearch,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF1976D2),
                            contentColor = Color.White,
                        ),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Image(
                            painter = painterResource(id = CommonR.drawable.ic_huggingface),
                            contentDescription = null,
                            modifier = Modifier.size(17.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Search Hugging Face", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    OutlinedButton(
                        onClick = onSwitchToCatalog,
                        border = BorderStroke(1.dp, Color(0xFF4FC3F7)),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Back to Recommended", color = Color(0xFF4FC3F7), fontSize = 12.sp)
                    }
                }
                OutlinedButton(
                    onClick = onDismiss,
                    border = BorderStroke(1.dp, Color(0xFF455A64)),
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Text("Close", color = Color(0xFFCFD8DC), fontSize = 12.sp)
                }
            }

            BindXLearnMoreLink()
        }
    }
}
