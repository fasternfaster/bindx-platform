package org.bindx.manager.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun TaxonomyLegendCard() {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E2A38)),
        shape = RoundedCornerShape(12.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Info, contentDescription = null, tint = Color(0xFF00B0FF), modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Hugging Face Taxonomy Guide", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 14.sp)
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text("• Text Generation: Large Language Models for chat, reasoning, writing, and coding.", fontSize = 12.sp, color = Color(0xFFDDDDDD))
            Spacer(modifier = Modifier.height(4.dp))
            Text("• Automatic Speech Recognition: Transcribes speech into text locally.", fontSize = 12.sp, color = Color(0xFFDDDDDD))
            Spacer(modifier = Modifier.height(4.dp))
            Text("• GGUF: The universal format for running quantized neural models efficiently on device CPUs and NPUs.", fontSize = 12.sp, color = Color(0xFFDDDDDD))
        }
    }
}
