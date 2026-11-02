package org.bindx.manager.ui.components.playground

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** TTS sample texts shared by the TTS Playground, the Voice Sampler and the TTS benchmark (one source). */
object TtsSamplePhrases {
    val PHRASES: List<String> = listOf(
        "This sample showcases world currency normalization. The item costs $24.99 in the United States, €15.50 across Europe, and £8.75 in London. In Tokyo, street food was Y5.05 for a small treat and ¥1,250 for a full dinner. Digital assets traded at ₿0.005, alongside ₹1,200 in Mumbai and ₽500 in Moscow.",
        "This sample demonstrates comprehensive measurement units. The athlete is 6'2\" tall and carries a 10\" tablet. Outside, the weather is 25°C, which equals 77°F, while the wind blows at 90°. For nutrition, prepare 2dL of milk, 75cl of water, and 10kg of grain. Laboratory diagnostics recorded a healthy blood glucose of 95 mg/dL.",
        "This sample showcases technical electrical, acoustic, and computing units. The power supply delivers 12V at 5A across a 100Ω precision resistor. In the filter circuit, capacitance is 10μF with 100mH inductance. Engine output measures 150kW (200hp), operating quietly with 85dB noise isolation. The local neural accelerator runs at 50t/s with 200ms initial token latency.",
        "This sample demonstrates mathematical formulas, chemical formulas, and subscript or superscript notation. Solving basic arithmetic yields $5 - 2 = 3$. Water is H₂O, carbon dioxide is CO₂, and sulfuric acid is H₂SO₄. In mathematics and physics, x² + y² = z² governs distance, while x₁ + x₂ = x₃ relates the sequence terms. The speed of light is approximately 3 × 10^8 meters per second, with tolerance of ±0.05%.",
        "This sample highlights developer code normalization. In our codebase, org.bindx.runtime.audio.SpeechTextSanitizer handles incoming text streams. When calling process_audio_stream(), ensure validateModelParameters() passes before invoking executeInferenceRequest(). Notice how snake_case and camelCase identifiers are split into natural, articulate spoken words.",
        "### Markdown Structure Test\n\nThis sample showcases natural spoken prosody for markdown structure. Key observations are highlighted in **bold emphasis** and *subtle italics* without audible punctuation artifacts.\n\n1. First, tables and lists are spoken row by row.\n2. Second, markdown headers introduce natural conversational section pauses.\n\n| Feature | Status |\n| Normalization | Active |\n| Privacy | 100% |",
        "This sample demonstrates acronym and initialism processing. The BindX SDK provides an open-source AIDL API for local AI inference. Hardware acceleration leverages the CPU, GPU, and Qualcomm Hexagon NPU. When running an on-device LLM with TTS audio feedback, VAD detection ensures real-time duplex conversational responsiveness across the USA.",
        "This sample showcases conversational pause prosody. Parenthetical clarifications (such as this helpful explanatory aside) are converted into clean pauses rather than being dropped. When technical acronyms (NPU) appear inside parentheses, they remain intact. Linebreaks flow as natural rhythmic breaths so ideas never collide into run-on sentences.",
        "This sample demonstrates raw verbatim mode. When the None preset is selected, zero text sanitizing is applied. The exact characters $5.00, 12V, 6'2\", and raw symbols are delivered straight to the neural speech synthesis engine. This allows developers to directly inspect how Phonon or Piper natively interprets raw input text.",
    )

    /** Index of [text] among the samples, or -1 for custom text. */
    fun indexOf(text: String): Int = PHRASES.indexOf(text)
}

/** Numbered sample chips (1-9). [onLongClick] is optional (the Playground uses it to save the current text). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TtsSamplePhraseChips(
    count: Int,
    selectedIndex: Int,
    onClick: (Int) -> Unit,
    onLongClick: ((Int) -> Unit)? = null,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(count) { idx ->
            val isSelected = selectedIndex == idx
            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .combinedClickable(
                        enabled = enabled,
                        onClick = { onClick(idx) },
                        onLongClick = onLongClick?.let { { it(idx) } },
                    ),
                shape = RoundedCornerShape(12.dp),
                color = if (isSelected) Color(0xFF10B981).copy(alpha = 0.25f) else Color(0xFF222222),
                border = BorderStroke(1.dp, if (isSelected) Color(0xFF10B981) else Color(0xFF333333)),
            ) {
                Text(
                    text = "${idx + 1}",
                    color = if (isSelected) Color(0xFF10B981) else Color(0xFFCCCCCC),
                    fontSize = 12.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                )
            }
        }
    }
}
