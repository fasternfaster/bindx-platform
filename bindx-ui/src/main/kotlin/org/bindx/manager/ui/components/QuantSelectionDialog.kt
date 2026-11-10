package org.bindx.manager.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import org.bindx.manager.marketplace.HubSearch
import org.bindx.manager.ui.model.ModelVariant
import org.bindx.runtime.common.ui.verticalScrollWithIndicator

@Composable
fun QuantSelectionDialog(
    modelName: String,
    variants: List<ModelVariant>,
    selectedVariant: ModelVariant,
    onVariantSelected: (ModelVariant) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = Color(0xFF1E1E1E),
            border = BorderStroke(1.dp, Color(0xFF333333)),
            modifier = Modifier.fillMaxWidth().padding(8.dp),
        ) {
            BoxWithConstraints {
                val listMax = if (maxHeight == Dp.Unspecified || maxHeight == Dp.Infinity) {
                    420.dp
                } else {
                    (maxHeight - 148.dp).coerceIn(180.dp, 520.dp)
                }
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Select Quantization",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                        )
                        TextButton(onClick = onDismiss) {
                            Text("Cancel", color = Color(0xFFAAAAAA), fontSize = 13.sp)
                        }
                    }
                    Text(
                        modelName,
                        color = Color(0xFF90CAF9),
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    HorizontalDivider(color = Color(0xFF333333))

                    Column(
                        modifier = Modifier
                            .heightIn(max = listMax)
                            .verticalScrollWithIndicator(rememberScrollState())
                            .padding(end = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        variants.forEach { variant ->
                            QuantRow(variant, selectedVariant, onVariantSelected, onDismiss)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuantRow(
    variant: ModelVariant,
    selectedVariant: ModelVariant,
    onVariantSelected: (ModelVariant) -> Unit,
    onDismiss: () -> Unit,
) {
    val isPicked = variant.quant == selectedVariant.quant
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (isPicked) Color(0xFF2C323D) else Color(0xFF252525),
        border = BorderStroke(
            1.dp,
            if (isPicked) Color(0xFF00E676) else Color(0xFF333333),
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                onVariantSelected(variant)
                onDismiss()
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp).clipToBounds()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        variant.quant,
                        fontWeight = FontWeight.Bold,
                        color = if (isPicked) Color(0xFF00E676) else Color.White,
                        fontSize = 13.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (variant.isDefault) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = Color(0x3300E676),
                        ) {
                            Text(
                                "Recommended",
                                color = Color(0xFF69F0AE),
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                            )
                        }
                    }
                }
                if (variant.format.isNotBlank()) {
                    val otherChip = variant.format == "other chip"
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (otherChip) {
                            Icon(
                                Icons.Default.Warning,
                                contentDescription = "Built for another chip",
                                tint = Color(0xFFFFB74D),
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                        }
                        Text(
                            variant.format,
                            color = if (otherChip) Color(0xFFFFB74D) else Color(0xFFB0BEC5),
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            val sizeLabel = variant.sizeText.ifBlank { HubSearch.sizeText(variant.sizeBytes) }
            if (sizeLabel.isNotBlank()) {
                Text(
                    sizeLabel,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFFAAAAAA),
                    fontSize = 12.sp,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}
