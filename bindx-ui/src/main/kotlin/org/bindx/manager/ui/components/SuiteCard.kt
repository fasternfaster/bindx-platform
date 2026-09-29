package org.bindx.manager.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.manager.ui.model.CatalogModel

@Composable
fun SuiteCard(
    catalog: List<CatalogModel>,
    onDownload: (CatalogModel) -> Unit,
) {
    // Expects at least 4 models in catalog for suite display - fallback to first items
    val starter = catalog.find { it.id.contains("smollm2") } ?: catalog.firstOrNull()
    val llama = catalog.find { it.id.contains("llama-3.2") } ?: catalog.getOrNull(1)
    val qwen = catalog.find { it.id.contains("qwen2.5-1.5b") } ?: catalog.getOrNull(2)
    val whisper = catalog.find { it.id.contains("whisper-small") } ?: catalog.getOrNull(3)

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1F1735)),
        border = BorderStroke(1.dp, Color(0xFFB388FF)),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Color(0xFFB388FF).copy(alpha = 0.2f),
                    border = BorderStroke(1.dp, Color(0xFFB388FF).copy(alpha = 0.6f)),
                ) {
                    Text(
                        "🔥 GO FOR BROKE SUITE",
                        color = Color(0xFFD1C4E9),
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                Text("Total: ~2.53 GB", color = Color(0xFFB388FF), fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text("Complete 4-Model On-Device AI Suite", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 16.sp)
            Spacer(modifier = Modifier.height(10.dp))

            listOf(
                Triple("SmolLM2 360M Instruct", "Text Generation", "258 MB"),
                Triple("Llama 3.2 1B Instruct", "Text Generation", "770 MB"),
                Triple("Qwen 2.5 1.5B Instruct", "Text Generation", "1.04 GB"),
                Triple("Whisper Small", "Speech Recognition", "465 MB"),
            ).forEach { (name, tag, size) ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Text("•", color = Color(0xFFB388FF), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(name, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(modifier = Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = Color(0xFFF59E0B).copy(alpha = 0.2f),
                            border = BorderStroke(1.dp, Color(0xFFF59E0B).copy(alpha = 0.5f)),
                        ) {
                            Text(tag, color = Color(0xFFF59E0B), fontSize = 9.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp))
                        }
                    }
                    Text(size, color = Color(0xFFAAAAAA), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                listOfNotNull(starter, llama, qwen, whisper).forEach { model ->
                    Button(
                        onClick = { onDownload(model) },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB388FF).copy(alpha = 0.2f)),
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(4.dp),
                    ) {
                        Text(model.name.take(8), fontSize = 9.sp, color = Color.White)
                    }
                }
            }
        }
    }
}
