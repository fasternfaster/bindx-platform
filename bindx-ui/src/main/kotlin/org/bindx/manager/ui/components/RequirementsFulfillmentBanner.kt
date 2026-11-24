package org.bindx.manager.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.common.ui.BindXLearnMoreLink
import org.bindx.runtime.common.ui.CommonModalityBadge
import org.bindx.runtime.common.ui.CommonTierBadge
import org.bindx.runtime.common.ui.OnboardingStep
import org.bindx.runtime.common.ui.OnboardingStepIndicator

/**
 * Persistent, dismissable in-place requirements banner shown at the top of the Catalog
 * and Hugging Face search tabs when fulfilling BindX app requirements (AST-04.2, AST-04.3).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RequirementsFulfillmentBanner(
    callingApp: String,
    matchedGroups: List<MatchedRecipeGroup>,
    isSearchingHf: Boolean,
    onSwitchToHfSearch: () -> Unit,
    onSwitchToCatalog: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF151E29)),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, Color(0xFF2E4057)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "${callingApp.ifBlank { "App" }} Model Requirements",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    modifier = Modifier.weight(1f),
                )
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

            Text(
                text = "Pick 1 model per modality below (or 1 omni model that covers all). Tap any badge for details.",
                color = Color(0xFFB0BEC5),
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
            )

            if (matchedGroups.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    matchedGroups.forEach { group ->
                        val isGroupInstalled = group.candidates.any { it.isInstalled }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            CommonModalityBadge(modalityCode = group.request.requiredModality)
                            if (group.request.minTier.isNotBlank()) {
                                CommonTierBadge(tier = group.request.minTier)
                            }
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = if (isGroupInstalled) Color(0xFF1B3828) else Color(0xFF3E2D12),
                            ) {
                                Text(
                                    text = if (isGroupInstalled) "Installed" else "Needed",
                                    color = if (isGroupInstalled) Color(0xFF00E676) else Color(0xFFFFD54F),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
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
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1976D2)),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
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
            }

            BindXLearnMoreLink()
        }
    }
}
