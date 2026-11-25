package org.bindx.manager.ui.components.playground

import org.bindx.client.ui.playground.ImageDimensionPreset
import org.bindx.client.ui.playground.ImagePlaygroundDefaults

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.round
import org.bindx.runtime.common.ui.BitmapGalleryActions
import org.bindx.runtime.common.ui.FullscreenImageViewer
import org.bindx.runtime.common.ui.rememberMultiLineEntry
import org.bindx.runtime.common.ui.verticalScrollWithIndicator

// Image playground sections (split from ImagePlaygroundHarness.kt, Sprint 26).

@Composable
internal fun ImagePlaygroundState.ImagePlaygroundSections(modifier: Modifier = Modifier) {
    val scrollState = rememberScrollState()

    val currentSpecsLine = remember(
        previewBitmap,
        finalImageWidth,
        finalImageHeight,
        finalImageByteSize,
        finalDurationMs,
        finalMimeType,
    ) {
        if (previewBitmap != null) {
            ImagePlaygroundDefaults.formatSpecsLine(
                width = finalImageWidth,
                height = finalImageHeight,
                byteSize = finalImageByteSize,
                durationMs = finalDurationMs,
                mimeType = finalMimeType,
            )
        } else {
            ""
        }
    }

    val appliedDetailLines = remember(
        appliedParams,
        finalImageWidth,
        finalImageHeight,
        steps,
        cfgScale,
        seed,
        negativePrompt,
    ) {
        ImagePlaygroundDefaults.formatAppliedDetails(
            applied = appliedParams,
            width = finalImageWidth,
            height = finalImageHeight,
            fallbackSteps = steps.toInt(),
            fallbackCfg = cfgScale,
            fallbackSeed = seed,
            fallbackNegative = negativePrompt,
        )
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScrollWithIndicator(scrollState)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Sample Prompts Strip
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Sample Prompts",
                        color = Color(0xFFAAAAAA),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = statusHint,
                        color = if (isGenerating) Color(0xFFEC4899) else Color(0xFF888888),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(ImagePlaygroundDefaults.SAMPLE_PROMPTS.size) { idx ->
                        val sample = ImagePlaygroundDefaults.SAMPLE_PROMPTS[idx]
                        val isSelected = promptText == sample
                        Surface(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(enabled = !isGenerating) {
                                    promptText = sample
                                },
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelected) Color(0xFFEC4899).copy(alpha = 0.22f) else Color(0xFF222222),
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) Color(0xFFEC4899) else Color(0xFF333333),
                            ),
                        ) {
                            Text(
                                text = "Sample ${idx + 1}",
                                color = if (isSelected) Color(0xFFF472B6) else Color(0xFFCCCCCC),
                                fontSize = 11.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }

            // Text Prompt Input Composer
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Image Prompt",
                        color = Color(0xFFAAAAAA),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    if (promptText.isNotBlank() && !isGenerating) {
                        PlaygroundPromptClearButton(onClick = { promptText = "" }, color = Color(0xFFEC4899))
                    }
                }

                val entry = rememberMultiLineEntry(
                    maxLines = 4,
                    shape = RoundedCornerShape(10.dp),
                    focusedBorderColor = Color(0xFFEC4899),
                    unfocusedBorderColor = Color(0xFF333333),
                    enabled = !isGenerating,
                )
                OutlinedTextField(
                    value = promptText,
                    onValueChange = { promptText = it },
                    enabled = !isGenerating,
                    modifier = Modifier.fillMaxWidth().then(entry.modifier),
                    interactionSource = entry.interactionSource,
                    minLines = 2,
                    maxLines = entry.fieldMaxLines,
                    placeholder = {
                        Text(
                            text = "Describe the image to synthesize on-device…",
                            color = Color(0xFF666666),
                            fontSize = 13.sp,
                        )
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color.Transparent,
                        unfocusedBorderColor = Color.Transparent,
                        focusedContainerColor = Color(0xFF1E1E1E),
                        unfocusedContainerColor = Color(0xFF1E1E1E),
                        disabledContainerColor = Color(0xFF181818),
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        disabledTextColor = Color(0xFF999999),
                    ),
                    shape = RoundedCornerShape(10.dp),
                )
            }

            // Collapsible Generation Settings Card (Inference Steps, CFG Scale, Dimensions, Seed, Negative Prompt)
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1A1A1A)),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, Color(0xFF2E2E2E)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { dialsExpanded = !dialsExpanded },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Tune,
                                contentDescription = null,
                                tint = Color(0xFFEC4899),
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "Generation Settings",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Icon(
                            imageVector = if (dialsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = "Toggle Generation Settings",
                            tint = Color(0xFF888888),
                            modifier = Modifier.size(18.dp),
                        )
                    }

                    AnimatedVisibility(visible = dialsExpanded) {
                        Column(
                            modifier = Modifier.padding(top = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            // 1. Inference Steps Dial (1..100)
                            Column {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "Inference Steps",
                                        color = Color(0xFFDDDDDD),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = "${steps.toInt()} (default: $defaultSteps)",
                                        color = Color(0xFFEC4899),
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    IconButton(
                                        onClick = {
                                            steps = ImagePlaygroundDefaults.coerceSteps(steps.toInt() - 1).toFloat()
                                        },
                                        enabled = !isGenerating && steps.toInt() > ImagePlaygroundDefaults.STEPS_MIN,
                                        modifier = Modifier.size(30.dp),
                                    ) {
                                        Icon(Icons.Default.Remove, contentDescription = "Decrease Steps", tint = Color.LightGray, modifier = Modifier.size(16.dp))
                                    }
                                    Slider(
                                        value = steps,
                                        onValueChange = { steps = round(it) },
                                        enabled = !isGenerating,
                                        valueRange = ImagePlaygroundDefaults.STEPS_MIN.toFloat()..ImagePlaygroundDefaults.STEPS_MAX.toFloat(),
                                        modifier = Modifier.weight(1f),
                                        colors = SliderDefaults.colors(
                                            thumbColor = Color(0xFFEC4899),
                                            activeTrackColor = Color(0xFFEC4899),
                                            inactiveTrackColor = Color(0xFF333333),
                                        ),
                                    )
                                    IconButton(
                                        onClick = {
                                            steps = ImagePlaygroundDefaults.coerceSteps(steps.toInt() + 1).toFloat()
                                        },
                                        enabled = !isGenerating && steps.toInt() < ImagePlaygroundDefaults.STEPS_MAX,
                                        modifier = Modifier.size(30.dp),
                                    ) {
                                        Icon(Icons.Default.Add, contentDescription = "Increase Steps", tint = Color.LightGray, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }

                            // 2. Guidance / CFG Scale Dial (1.0..15.0)
                            Column {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "CFG Guidance Scale",
                                        color = Color(0xFFDDDDDD),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = String.format(Locale.US, "%.1f (default: %.1f)", cfgScale, defaultCfg),
                                        color = Color(0xFF80D8FF),
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    IconButton(
                                        onClick = {
                                            cfgScale = ImagePlaygroundDefaults.coerceCfg(cfgScale - 0.5f)
                                        },
                                        enabled = !isGenerating && cfgScale > ImagePlaygroundDefaults.CFG_MIN,
                                        modifier = Modifier.size(30.dp),
                                    ) {
                                        Icon(Icons.Default.Remove, contentDescription = "Decrease CFG", tint = Color.LightGray, modifier = Modifier.size(16.dp))
                                    }
                                    Slider(
                                        value = cfgScale,
                                        onValueChange = { cfgScale = ImagePlaygroundDefaults.coerceCfg(it) },
                                        enabled = !isGenerating,
                                        valueRange = ImagePlaygroundDefaults.CFG_MIN..ImagePlaygroundDefaults.CFG_MAX,
                                        modifier = Modifier.weight(1f),
                                        colors = SliderDefaults.colors(
                                            thumbColor = Color(0xFF80D8FF),
                                            activeTrackColor = Color(0xFF80D8FF),
                                            inactiveTrackColor = Color(0xFF333333),
                                        ),
                                    )
                                    IconButton(
                                        onClick = {
                                            cfgScale = ImagePlaygroundDefaults.coerceCfg(cfgScale + 0.5f)
                                        },
                                        enabled = !isGenerating && cfgScale < ImagePlaygroundDefaults.CFG_MAX,
                                        modifier = Modifier.size(30.dp),
                                    ) {
                                        Icon(Icons.Default.Add, contentDescription = "Increase CFG", tint = Color.LightGray, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }

                            // 3. Dimensions Selector
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "Dimensions",
                                        color = Color(0xFFDDDDDD),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = if (dimensionPreset == ImageDimensionPreset.SQUARE_512) {
                                            "512 × 512 (Native NPU Profile)"
                                        } else {
                                            "${dimensionPreset.label} (Clamped to 512×512 on fixed NPU graphs)"
                                        },
                                        color = if (dimensionPreset == ImageDimensionPreset.SQUARE_512) Color(0xFF00E676) else Color(0xFFFFB74D),
                                        fontSize = 10.sp,
                                    )
                                }
                                LazyRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    items(ImageDimensionPreset.entries.size) { idx ->
                                        val preset = ImageDimensionPreset.entries[idx]
                                        val selected = dimensionPreset == preset
                                        FilterChip(
                                            selected = selected,
                                            onClick = { if (!isGenerating) dimensionPreset = preset },
                                            enabled = !isGenerating,
                                            label = { Text(preset.label, fontSize = 11.sp) },
                                            colors = FilterChipDefaults.filterChipColors(
                                                selectedContainerColor = Color(0xFFEC4899).copy(alpha = 0.25f),
                                                selectedLabelColor = Color(0xFFF472B6),
                                            ),
                                            border = FilterChipDefaults.filterChipBorder(
                                                enabled = true,
                                                selected = selected,
                                                borderColor = Color(0xFF3A3A3A),
                                                selectedBorderColor = Color(0xFFEC4899),
                                            ),
                                        )
                                    }
                                }
                            }

                            // 4. Generation Seed Input & Randomize
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "Seed",
                                        color = Color(0xFFDDDDDD),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = if (seed <= 0L) "Random (-1)" else "$seed",
                                        color = Color(0xFF00E676),
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OutlinedTextField(
                                        value = if (seed <= 0L) "-1" else seed.toString(),
                                        onValueChange = { raw ->
                                            val trimmed = raw.trim()
                                            if (trimmed == "-1" || trimmed == "-" || trimmed.isEmpty()) {
                                                seed = -1L
                                            } else {
                                                val parsed = trimmed.filter { it.isDigit() }.take(18).toLongOrNull()
                                                if (parsed != null) seed = parsed
                                            }
                                        },
                                        enabled = !isGenerating,
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(8.dp),
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedBorderColor = Color(0xFF00E676),
                                            unfocusedBorderColor = Color(0xFF3A3A3A),
                                            focusedTextColor = Color.White,
                                            unfocusedTextColor = Color.White,
                                            focusedContainerColor = Color(0xFF141414),
                                            unfocusedContainerColor = Color(0xFF141414),
                                        ),
                                    )
                                    OutlinedButton(
                                        onClick = { seed = (100_000L..999_999_999L).random() },
                                        enabled = !isGenerating,
                                        shape = RoundedCornerShape(8.dp),
                                        border = BorderStroke(1.dp, Color(0xFF3A3A3A)),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                    ) {
                                        Icon(Icons.Default.Casino, contentDescription = "Pick Fixed Seed", tint = Color(0xFF80D8FF), modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Roll", fontSize = 11.sp, color = Color(0xFF80D8FF))
                                    }
                                    OutlinedButton(
                                        onClick = { seed = -1L },
                                        enabled = !isGenerating && seed > 0L,
                                        shape = RoundedCornerShape(8.dp),
                                        border = BorderStroke(1.dp, Color(0xFF3A3A3A)),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                    ) {
                                        Icon(Icons.Default.Refresh, contentDescription = "Random (-1)", tint = Color(0xFF00E676), modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Random", fontSize = 11.sp, color = Color(0xFF00E676))
                                    }
                                }
                            }

                            // 5. Negative Prompt
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = "Negative Prompt",
                                    color = Color(0xFFDDDDDD),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                val negativeEntry = rememberMultiLineEntry(
                                    maxLines = 2,
                                    shape = RoundedCornerShape(8.dp),
                                    focusedBorderColor = Color(0xFFEC4899),
                                    unfocusedBorderColor = Color(0xFF3A3A3A),
                                    enabled = !isGenerating,
                                )
                                OutlinedTextField(
                                    value = negativePrompt,
                                    onValueChange = { negativePrompt = it },
                                    enabled = !isGenerating,
                                    interactionSource = negativeEntry.interactionSource,
                                    maxLines = negativeEntry.fieldMaxLines,
                                    placeholder = {
                                        Text(
                                            text = ImagePlaygroundDefaults.DEFAULT_NEGATIVE_PROMPT,
                                            color = Color(0xFF666666),
                                            fontSize = 12.sp,
                                        )
                                    },
                                    modifier = Modifier.fillMaxWidth().then(negativeEntry.modifier),
                                    shape = RoundedCornerShape(8.dp),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = Color.Transparent,
                                        unfocusedBorderColor = Color.Transparent,
                                        focusedTextColor = Color.White,
                                        unfocusedTextColor = Color.White,
                                        focusedContainerColor = Color(0xFF141414),
                                        unfocusedContainerColor = Color(0xFF141414),
                                    ),
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TextButton(
                                    onClick = {
                                        steps = defaultSteps.toFloat()
                                        cfgScale = defaultCfg
                                        seed = ImagePlaygroundDefaults.DEFAULT_SEED
                                        dimensionPreset = ImageDimensionPreset.SQUARE_512
                                        negativePrompt = ImagePlaygroundDefaults.DEFAULT_NEGATIVE_PROMPT
                                    },
                                    enabled = !isGenerating,
                                ) {
                                    Text("Reset Dials", color = Color(0xFFFFB74D), fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            }

            // Generate / Stop Action Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = { generateImage() },
                    enabled = promptText.isNotBlank() && !isGenerating,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFEC4899),
                        contentColor = Color.Black,
                        disabledContainerColor = Color(0xFF2A2A2A),
                        disabledContentColor = Color(0xFF555555),
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    if (isGenerating) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            color = Color.Black,
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = diffusionProgress?.let { "Generating ${it.percent}% (${it.step}/${it.totalSteps})" }
                                ?: "Generating Image…",
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Generate Image", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                }

                if (isGenerating) {
                    OutlinedButton(
                        onClick = { stopGeneration() },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFEF4444)),
                        border = BorderStroke(1.dp, Color(0xFFEF4444)),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Icon(Icons.Default.Stop, contentDescription = "Stop", modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Cancel", fontSize = 12.sp)
                    }
                }
            }

            // Progress Bar during Denoising
            if (isGenerating && diffusionProgress != null) {
                val prog = diffusionProgress!!
                LinearProgressIndicator(
                    progress = { (prog.percent / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                    color = Color(0xFFEC4899),
                    trackColor = Color(0xFF2A2A2A),
                )
            }

            // Hub Ack Notice Banner (IMG-01.2.3)
            if (ackBannerMessage != null) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xFF1E293B),
                    border = BorderStroke(1.dp, Color(0xFF38BDF8).copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Info,
                            contentDescription = null,
                            tint = Color(0xFF38BDF8),
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "Hub adjusted parameters: $ackBannerMessage",
                            color = Color(0xFFBAE6FD),
                            fontSize = 11.sp,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            if (errorMessage != null) {
                ImageTtsErrorBanner(errorMessage ?: "")
            }

            // High-Resolution Image Preview Card (IMG-02.7 / ENG-13.2)
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1A1A1A)),
                border = BorderStroke(
                    1.dp,
                    if (previewBitmap != null && !isIntermediatePreview) Color(0xFFEC4899).copy(alpha = 0.5f) else Color(0xFF333333),
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 260.dp, max = 360.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF121212))
                            .clickable(enabled = previewBitmap != null) {
                                showFullscreenViewer = true
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (previewBitmap != null) {
                            Image(
                                bitmap = previewBitmap!!.asImageBitmap(),
                                contentDescription = promptText.ifBlank { "Generated Image" },
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Fit,
                            )

                            if (isIntermediatePreview) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = Color(0xCC000000),
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(8.dp),
                                ) {
                                    Text(
                                        text = diffusionProgress?.let { "Step ${it.step}/${it.totalSteps} Preview" } ?: "VAE Step Preview",
                                        color = Color(0xFFF472B6),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        } else {
                            Column(
                                modifier = Modifier.padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Image,
                                    contentDescription = null,
                                    tint = Color(0xFF444444),
                                    modifier = Modifier.size(44.dp),
                                )
                                Text(
                                    text = if (isGenerating) statusHint else "High-Resolution Image Preview",
                                    color = Color(0xFF888888),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "Adjust inference steps, CFG scale, dimensions, or seed above and tap Generate Image.",
                                    color = Color(0xFF555555),
                                    fontSize = 11.sp,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                )
                            }
                        }
                    }

                    if (previewBitmap != null) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = promptText.trim(),
                            fontSize = 12.sp,
                            color = Color(0xFFECEFF1),
                            fontWeight = FontWeight.Medium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )

                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = currentSpecsLine,
                                fontSize = 11.sp,
                                color = Color(0xFF90A4AE),
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.weight(1f),
                            )

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                IconButton(
                                    onClick = { detailsExpanded = !detailsExpanded },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Info,
                                        contentDescription = "Applied Diffusion Parameters",
                                        tint = Color(0xFF80D8FF),
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        previewBitmap?.let { BitmapGalleryActions.copyToClipboard(context, it) }
                                    },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ContentCopy,
                                        contentDescription = "Copy Image",
                                        tint = Color(0xFFB0BEC5),
                                        modifier = Modifier.size(15.dp),
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        previewBitmap?.let { BitmapGalleryActions.saveToGallery(context, it, "bindx_playground") }
                                    },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Download,
                                        contentDescription = "Save to Gallery",
                                        tint = Color(0xFF00E676),
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }

                        AnimatedVisibility(visible = detailsExpanded) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 6.dp, start = 4.dp, end = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                appliedDetailLines.forEach { line ->
                                    Text(
                                        text = line,
                                        fontSize = 11.sp,
                                        color = Color(0xFFB0BEC5),
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Fullscreen Pinch-to-Zoom Image Viewer Overlay
        if (showFullscreenViewer && previewBitmap != null) {
            FullscreenImageViewer(
                bitmap = previewBitmap!!,
                alt = promptText.trim(),
                specs = currentSpecsLine,
                onDismiss = { showFullscreenViewer = false },
                onSave = {
                    previewBitmap?.let { BitmapGalleryActions.saveToGallery(context, it, "bindx_playground") }
                },
                onCopy = {
                    previewBitmap?.let { BitmapGalleryActions.copyToClipboard(context, it) }
                },
            )
        }
    }
}
