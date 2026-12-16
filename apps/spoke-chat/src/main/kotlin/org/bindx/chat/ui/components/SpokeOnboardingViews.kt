package org.bindx.chat.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.ui.theme.LocalSpokeColors
import org.bindx.client.OnboardingCopy
import org.bindx.runtime.common.R as CommonR
import org.bindx.runtime.common.ui.AppIconImage
import org.bindx.runtime.common.ui.BindXLearnMoreLink
import org.bindx.runtime.common.ui.OnboardingStep
import org.bindx.runtime.common.ui.OnboardingStepIndicator

private val PlayStoreGreen = Color(0xFF01875F)
private val SoftAccentBlue = Color(0xFF4FC3F7)
private val CalmSurface = Color(0xFF1A1F24)
private val CalmBorder = Color(0xFF2E3B46)

/**
 * Full-page, non-scary onboarding view when BindX (`org.bindx.runtime`) is not installed (AST-04.1).
 */
@Composable
fun SpokeMissingBindXView(
    onInstallBindX: () -> Unit,
    onUseWithoutIntelligence: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val spoke = LocalSpokeColors.current
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = spoke.surfaceCard,
            border = BorderStroke(1.dp, spoke.borderSubtle),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                OnboardingStepIndicator(currentStep = OnboardingStep.INSTALL_BINDX)
                Spacer(modifier = Modifier.height(18.dp))
                // Hero relationship: Spoke App <-> BindX
                Row(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppIconImage(
                        packageName = context.packageName,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(12.dp)),
                    )
                    Icon(
                        imageVector = Icons.Default.SwapHoriz,
                        contentDescription = "Connects to",
                        tint = spoke.accentBlue,
                        modifier = Modifier.size(28.dp),
                    )
                    AppIconImage(
                        packageName = "org.bindx.runtime",
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(12.dp)),
                    )
                }
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "Enable On-Device Intelligence",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = spoke.textPrimary,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = OnboardingCopy.DEFAULT.message,
                    fontSize = 13.5.sp,
                    color = spoke.textSecondary,
                    textAlign = TextAlign.Center,
                    lineHeight = 19.sp,
                )
                Spacer(modifier = Modifier.height(14.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = spoke.surfaceChip,
                    border = BorderStroke(1.dp, spoke.borderSubtle),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "What happens next:",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = spoke.textPrimary,
                        )
                        Text(
                            text = "• Install BindX once from Google Play\n• Choose a folder where your AI models live\n• Approve this app and add local models or a Web API",
                            fontSize = 12.sp,
                            color = spoke.textMuted,
                            lineHeight = 18.sp,
                        )
                    }
                }
                Spacer(modifier = Modifier.height(18.dp))
                Button(
                    onClick = onInstallBindX,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PlayStoreGreen,
                        contentColor = Color.White,
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Image(
                        painter = painterResource(id = CommonR.drawable.ic_google_play),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Image(
                        painter = painterResource(id = CommonR.drawable.ic_bindx_logo),
                        contentDescription = null,
                        modifier = Modifier
                            .size(20.dp)
                            .clip(RoundedCornerShape(4.dp)),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Install BindX on Google Play",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    onClick = onUseWithoutIntelligence,
                    border = BorderStroke(1.dp, spoke.borderStrong),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp),
                ) {
                    Text(
                        text = "Cancel - ${OnboardingCopy.DEFAULT.degradedLabel}",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = spoke.textSecondary,
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                BindXLearnMoreLink()
            }
        }
    }
}

/**
 * Informative connected degraded-state card when BindX is installed/connected
 * but no compatible models are available yet (AST-04.1).
 */
@Composable
fun SpokeMissingModelsView(
    onOpenBindX: () -> Unit,
    onOpenModelManager: () -> Unit,
    isModelManagerInstalled: Boolean,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val spoke = LocalSpokeColors.current
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = spoke.surfaceCard,
            border = BorderStroke(1.dp, spoke.borderSubtle),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                OnboardingStepIndicator(currentStep = OnboardingStep.GET_MODELS)
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppIconImage(
                        packageName = context.packageName,
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(10.dp)),
                    )
                    Icon(
                        imageVector = Icons.Default.SwapHoriz,
                        contentDescription = "Connected to",
                        tint = spoke.accentBlue,
                        modifier = Modifier.size(24.dp),
                    )
                    AppIconImage(
                        packageName = "org.bindx.runtime",
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(10.dp)),
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Add AI Models to Get Started",
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    color = spoke.textPrimary,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Spoke Chat connects to BindX to run private on-device models or Web APIs you configure. No compatible models are ready in your BindX library yet.",
                    fontSize = 13.sp,
                    color = spoke.textSecondary,
                    textAlign = TextAlign.Center,
                    lineHeight = 18.sp,
                )
                Spacer(modifier = Modifier.height(12.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = spoke.surfaceChip,
                    border = BorderStroke(1.dp, spoke.borderSubtle),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Memory,
                                contentDescription = null,
                                tint = spoke.accentBlue,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Ways to add models:",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = spoke.textPrimary,
                            )
                        }
                        Text(
                            text = "• Download local weights or connect a Web API via BindX Manager\n• Or place existing GGUF/ONNX models in your BindX storage folder",
                            fontSize = 12.sp,
                            color = spoke.textMuted,
                            lineHeight = 17.sp,
                        )
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
                Button(
                    onClick = onOpenBindX,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PlayStoreGreen,
                        contentColor = Color.White,
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                ) {
                    AppIconImage(
                        packageName = "org.bindx.runtime",
                        modifier = Modifier
                            .size(22.dp)
                            .clip(RoundedCornerShape(5.dp)),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Continue to BindX",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = onOpenModelManager,
                    border = BorderStroke(1.dp, spoke.accentBlue.copy(alpha = 0.6f)),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp),
                ) {
                    AppIconImage(
                        packageName = "org.bindx.manager",
                        modifier = Modifier
                            .size(20.dp)
                            .clip(RoundedCornerShape(4.dp)),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isModelManagerInstalled) "Open BindX Manager" else "Get BindX Manager (Optional)",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = spoke.accentBlue,
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = onCancel,
                    border = BorderStroke(1.dp, spoke.borderStrong),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp),
                ) {
                    Text(
                        text = "Cancel - Browse App & Search Sessions",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = spoke.textSecondary,
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                BindXLearnMoreLink()
            }
        }
    }
}
