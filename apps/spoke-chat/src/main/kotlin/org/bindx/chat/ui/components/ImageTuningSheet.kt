package org.bindx.chat.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Casino
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlin.random.Random
import org.bindx.core.ImageGenerationParams

/**
 * Inline help sheet for `/image --help` (`IMG-02.3.2`).
 */
@Composable
fun ImageSlashHelpDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1A1D22),
        title = {
            Text(
                text = "Image Slash Commands & Flags",
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "/image <prompt> [flags]  (or /draw)",
                    color = Color(0xFF80D8FF),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                )
                HorizontalDivider(color = Color(0xFF2B3038), modifier = Modifier.padding(vertical = 2.dp))
                FlagHelpLine("--steps, -s <1..100>", "Denoising steps (default: Hub tuning)")
                FlagHelpLine("--cfg, -c <float>", "Classifier-free guidance scale (e.g. 7.5)")
                FlagHelpLine("--seed <long>", "Deterministic RNG seed (> 0)")
                FlagHelpLine("--neg, -n \"<text>\"", "Negative prompt (things to avoid)")
                FlagHelpLine("--strength <0..1>", "Img2img / inpaint denoise strength")
                FlagHelpLine("--width / --height <px>", "Requested output dimensions")
                FlagHelpLine("--n <int>", "Number of images to generate")
                FlagHelpLine("--init <uri>", "Source image URI for img2img")
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = Color(0xFF80D8FF))
            }
        },
    )
}

@Composable
private fun FlagHelpLine(flag: String, desc: String) {
    Column {
        Text(text = flag, color = Color.White, fontFamily = FontFamily.Monospace, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        Text(text = desc, color = Color(0xFFB0BEC5), fontSize = 11.sp)
    }
}

/**
 * Composer attachment tuning sheet for diffusion parameters (`IMG-02.4`).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImageTuningSheet(
    initial: ImageGenerationParams?,
    onDismiss: () -> Unit,
    onApply: (ImageGenerationParams?) -> Unit,
) {
    var stepsEnabled by remember(initial) { mutableStateOf((initial?.steps ?: 0) > 0) }
    var steps by remember(initial) { mutableFloatStateOf((initial?.steps?.takeIf { it > 0 } ?: 20).toFloat()) }

    var cfgEnabled by remember(initial) { mutableStateOf((initial?.cfgScale ?: 0f) > 0f) }
    var cfgScale by remember(initial) { mutableFloatStateOf(initial?.cfgScale?.takeIf { it > 0f } ?: 7.5f) }

    var seedText by remember(initial) { mutableStateOf(initial?.seed?.takeIf { it > 0L }?.toString().orEmpty()) }
    var negativePrompt by remember(initial) { mutableStateOf(initial?.negativePrompt.orEmpty()) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF181A1F),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Image Generation Parameters",
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
            )

            // Steps
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (stepsEnabled) "Steps: ${steps.roundToInt()}" else "Steps: Hub default",
                    color = Color.White,
                    fontSize = 13.sp,
                )
                Switch(checked = stepsEnabled, onCheckedChange = { stepsEnabled = it })
            }
            if (stepsEnabled) {
                Slider(
                    value = steps,
                    onValueChange = { steps = it },
                    valueRange = 1f..100f,
                )
            }

            // CFG Scale
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                val formattedCfg = ((cfgScale * 10f).roundToInt() / 10f)
                Text(
                    text = if (cfgEnabled) "CFG Scale: $formattedCfg" else "CFG Scale: Hub default",
                    color = Color.White,
                    fontSize = 13.sp,
                )
                Switch(checked = cfgEnabled, onCheckedChange = { cfgEnabled = it })
            }
            if (cfgEnabled) {
                Slider(
                    value = cfgScale,
                    onValueChange = { cfgScale = it },
                    valueRange = 1f..20f,
                )
            }

            // Seed
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = seedText,
                    onValueChange = { v -> seedText = v.filter { it.isDigit() } },
                    label = { Text("Seed (blank = random / default)", fontSize = 12.sp) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                    ),
                )
                IconButton(onClick = { seedText = Random.nextLong(1L, 9_999_999L).toString() }) {
                    Icon(Icons.Default.Casino, contentDescription = "Random seed", tint = Color(0xFF80D8FF))
                }
            }

            // Negative prompt
            OutlinedTextField(
                value = negativePrompt,
                onValueChange = { negativePrompt = it },
                label = { Text("Negative prompt", fontSize = 12.sp) },
                placeholder = { Text("blurry, watermark, low quality") },
                maxLines = 2,
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                ),
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { onApply(null) }) {
                    Text("Clear", color = Color(0xFF90A4AE))
                }
                Spacer(modifier = Modifier.width(8.dp))
                Button(onClick = {
                    val s = if (stepsEnabled) steps.roundToInt().coerceIn(1, 100) else 0
                    val c = if (cfgEnabled) ((cfgScale * 10f).roundToInt() / 10f) else 0f
                    val parsedSeed = seedText.toLongOrNull()?.takeIf { it > 0L } ?: 0L
                    val neg = negativePrompt.trim().ifBlank { null }
                    val hasAny = s > 0 || c > 0f || parsedSeed > 0L || neg != null
                    onApply(
                        if (hasAny) {
                            ImageGenerationParams(
                                steps = s,
                                cfgScale = c,
                                seed = parsedSeed,
                                negativePrompt = neg,
                            )
                        } else {
                            null
                        },
                    )
                }) {
                    Text("Apply")
                }
            }
        }
    }
}
