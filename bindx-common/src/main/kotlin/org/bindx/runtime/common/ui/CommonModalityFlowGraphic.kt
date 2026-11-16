package org.bindx.runtime.common.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.runtime.common.R

fun commonModalityFace(tag: String): Pair<String, Int> = when (tag.trim().uppercase().replace('-', '_').replace(' ', '_')) {
    "TEXT_LLM", "TEXT", "TEXT_GENERATION", "LLM" -> "Text Gen" to R.drawable.ic_task_text
    "VISION", "IMAGE_TEXT_TO_TEXT", "IMAGE_TO_TEXT", "VISUAL_QUESTION_ANSWERING" -> "Vision" to R.drawable.ic_task_vision
    "VIDEO" -> "Video" to R.drawable.ic_task_vision
    "STT", "AUTOMATIC_SPEECH_RECOGNITION", "SPEECH_TO_TEXT", "ASR", "AUDIO", "SPEECH" -> "STT" to R.drawable.ic_task_stt
    "TTS", "TEXT_TO_SPEECH", "TEXT_TO_AUDIO" -> "TTS" to R.drawable.ic_task_tts
    "TEXT_TO_IMAGE", "IMAGE_GENERATION", "IMAGE", "IMAGE_GEN" -> "Image Gen" to R.drawable.ic_task_image
    "IMAGE_EDIT", "INPAINT", "IMAGE_INPAINT", "IMG_EDIT" -> "Img Edit" to R.drawable.ic_task_image
    "EMBEDDINGS", "FEATURE_EXTRACTION" -> "Embed" to R.drawable.ic_task_text
    "ANY_TO_ANY", "ANY2ANY", "OMNI", "MULTIMODAL_OMNI", "ANY_ANY" -> "Omni" to R.drawable.ic_task_omni
    else -> tag to R.drawable.ic_task_omni
}

fun commonModalityIcon(tag: String): Int = commonModalityFace(tag).second

fun commonFormatIcon(format: String): Int = when (format.trim().uppercase()) {
    "GGUF" -> R.drawable.ic_fmt_gguf
    "LITERT", "TFLITE" -> R.drawable.ic_fmt_litert
    "ONNX" -> R.drawable.ic_fmt_onnx
    "SAFETENSORS" -> R.drawable.ic_fmt_safetensors
    else -> R.drawable.ic_fmt_bin
}

fun commonModalityColor(tag: String): Color = when (tag.trim().uppercase().replace('-', '_').replace(' ', '_')) {
    "TEXT_LLM", "TEXT", "TEXT_GENERATION", "LLM" -> Color(0xFFF59E0B)
    "VISION", "IMAGE_TEXT_TO_TEXT", "IMAGE_TO_TEXT", "VISUAL_QUESTION_ANSWERING" -> Color(0xFF8B5CF6)
    "VIDEO" -> Color(0xFFF97316)
    "STT", "AUTOMATIC_SPEECH_RECOGNITION", "SPEECH_TO_TEXT", "ASR", "AUDIO", "SPEECH" -> Color(0xFF3B82F6)
    "TTS", "TEXT_TO_SPEECH", "TEXT_TO_AUDIO" -> Color(0xFF10B981)
    "TEXT_TO_IMAGE", "IMAGE_GENERATION", "IMAGE", "IMAGE_GEN" -> Color(0xFFEC4899)
    "IMAGE_EDIT", "INPAINT", "IMAGE_INPAINT", "IMG_EDIT" -> Color(0xFFFF8A65)
    "EMBEDDINGS", "FEATURE_EXTRACTION" -> Color(0xFF06B6D4)
    "ANY_TO_ANY", "ANY2ANY", "OMNI", "MULTIMODAL_OMNI", "ANY_ANY" -> Color(0xFFE879F9)
    else -> Color(0xFFB0BEC5)
}

/** Common ModalityFlowGraphic: [Inputs] -> [Model Task] -> [Outputs]. */
@Composable
fun CommonModalityFlowGraphic(tags: List<String>, modifier: Modifier = Modifier) {
    val flow = ModalityFlows.of(tags)
    if (flow.modalities.isEmpty()) return
    val isMulti = flow.modalities.size > 1

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = Color(0xFF1E1E1E),
        border = BorderStroke(1.dp, if (isMulti) Color(0xFF80D8FF).copy(alpha = 0.5f) else Color(0xFF333333)),
        modifier = modifier.semantics {
            contentDescription = "Inputs ${flow.inputs.joinToString()} to ${flow.modalities.joinToString()} to outputs ${flow.outputs.joinToString()}"
        },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(8.dp),
        ) {
            FlowColumn(flow.inputs.map { it to Color(0xFF90A4AE) })
            Text("➔", color = Color(0xFFB0BEC5), fontSize = 14.sp, modifier = Modifier.padding(horizontal = 8.dp))
            FlowColumn(flow.modalities.map { commonModalityFace(it).first to commonModalityColor(it) }, icons = flow.modalities)
            Text("➔", color = Color(0xFFB0BEC5), fontSize = 14.sp, modifier = Modifier.padding(horizontal = 8.dp))
            FlowColumn(flow.outputs.map { it to Color(0xFF90A4AE) })
        }
    }
}

@Composable
private fun FlowColumn(items: List<Pair<String, Color>>, icons: List<String>? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items.forEachIndexed { i, (label, color) ->
            Surface(
                shape = RoundedCornerShape(4.dp),
                color = color.copy(alpha = 0.15f),
                border = BorderStroke(1.dp, color.copy(alpha = 0.6f)),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    icons?.getOrNull(i)?.let { tag ->
                        Icon(
                            painter = painterResource(id = commonModalityFace(tag).second),
                            contentDescription = null,
                            tint = color,
                            modifier = Modifier.size(11.dp),
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                    }
                    Text(label, color = color, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                }
            }
        }
    }
}
