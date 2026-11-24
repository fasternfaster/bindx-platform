package org.bindx.runtime.common.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

const val BINDX_LEARN_MORE_URL = "https://www.bindx.dev"

enum class OnboardingStep(
    val stepNumber: Int,
    val shortLabel: String,
) {
    INSTALL_BINDX(1, "BindX"),
    SELECT_FOLDER(2, "Folder"),
    APPROVE_APP(3, "Approve"),
    GET_MODELS(4, "Models"),
}

/**
 * Shared 4-step onboarding progress indicator carried consistently across Spoke apps,
 * BindX Service, and Model Manager.
 */
@Composable
fun OnboardingStepIndicator(
    currentStep: OnboardingStep,
    modifier: Modifier = Modifier,
) {
    val steps = OnboardingStep.entries
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "Step ${currentStep.stepNumber} of ${steps.size}",
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = Color(0xFF90A4AE),
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            steps.forEachIndexed { index, step ->
                val isCompleted = step.stepNumber < currentStep.stepNumber
                val isCurrent = step.stepNumber == currentStep.stepNumber
                val circleBg = when {
                    isCompleted -> Color(0xFF01875F)
                    isCurrent -> Color(0xFF29B6F6).copy(alpha = 0.2f)
                    else -> Color(0xFF263238)
                }
                val circleBorder = when {
                    isCompleted -> Color(0xFF01875F)
                    isCurrent -> Color(0xFF29B6F6)
                    else -> Color(0xFF546E7A)
                }
                val labelColor = when {
                    isCompleted -> Color(0xFFA5D6A7)
                    isCurrent -> Color.White
                    else -> Color(0xFF78909C)
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.weight(1f),
                ) {
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(circleBg)
                            .border(1.5.dp, circleBorder, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isCompleted) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = "${step.shortLabel} completed",
                                tint = Color.White,
                                modifier = Modifier.size(14.dp),
                            )
                        } else {
                            Text(
                                text = step.stepNumber.toString(),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (isCurrent) Color(0xFF29B6F6) else Color(0xFF90A4AE),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = step.shortLabel,
                        fontSize = 11.sp,
                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                        color = labelColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }

                if (index < steps.lastIndex) {
                    val lineColor = if (step.stepNumber < currentStep.stepNumber) {
                        Color(0xFF01875F)
                    } else {
                        Color(0xFF37474F)
                    }
                    Box(
                        modifier = Modifier
                            .width(18.dp)
                            .height(2.dp)
                            .padding(bottom = 0.dp)
                            .background(lineColor),
                    )
                }
            }
        }
    }
}

/**
 * Consistent Learn More link opening [BINDX_LEARN_MORE_URL] (`https://www.bindx.dev`).
 */
@Composable
fun BindXLearnMoreLink(
    modifier: Modifier = Modifier,
    label: String = "Learn more at www.bindx.dev",
    onClick: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable {
                if (onClick != null) {
                    onClick()
                } else {
                    runCatching {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(BINDX_LEARN_MORE_URL)).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            },
                        )
                    }
                }
            }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = Color(0xFF4FC3F7),
        )
        Spacer(modifier = Modifier.width(5.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
            contentDescription = null,
            tint = Color(0xFF4FC3F7),
            modifier = Modifier.size(13.dp),
        )
    }
}
