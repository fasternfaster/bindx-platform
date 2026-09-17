package io.aihub.sample.chat.ui.components

import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Notes
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Calendar

data class SuggestionChipItem(
    val icon: ImageVector,
    val title: String,
    val prompt: String
)

object GreetingHelper {
    fun getUserGreeting(context: Context): String {
        val calendar = Calendar.getInstance()
        val hour = calendar.get(Calendar.HOUR_OF_DAY)
        val timeGreeting = when (hour) {
            in 5..11 -> "Good morning"
            in 12..16 -> "Good afternoon"
            else -> "Good evening"
        }

        // Try getting device / user name
        var userName = ""
        try {
            userName = Settings.Global.getString(context.contentResolver, "device_name") ?: ""
        } catch (_: Exception) {}

        if (userName.isBlank()) {
            userName = System.getProperty("user.name") ?: ""
        }

        val cleanName = userName.replace(Regex("(?i)(phone|galaxy|pixel|tablet|device|s25|ultra)"), "")
            .trim()
            .split(" ", "_", "-")
            .firstOrNull { it.isNotBlank() && it.length > 1 }
            ?.replaceFirstChar { it.uppercase() }

        return if (!cleanName.isNullOrBlank()) {
            "$timeGreeting, $cleanName"
        } else {
            timeGreeting
        }
    }
}

@Composable
fun PersonalizedGreeting(
    greetingText: String,
    onSuggestionClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val suggestions = listOf(
        SuggestionChipItem(Icons.Default.Lightbulb, "Brainstorm ideas", "Give me 3 creative concepts for an on-device AI app."),
        SuggestionChipItem(Icons.Default.Code, "Write code", "Write a Python script that calculates Fibonacci numbers using memoization."),
        SuggestionChipItem(Icons.Default.Notes, "Summarize notes", "How can I organize my daily task notes efficiently?"),
        SuggestionChipItem(Icons.Default.RecordVoiceOver, "Tell a joke", "Tell me a funny, original one-liner joke about artificial intelligence.")
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 24.dp, horizontal = 16.dp),
        horizontalAlignment = Alignment.Start
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Default.Hub,
                contentDescription = "AI Hub Mesh",
                tint = Color(0xFF64B5F6),
                modifier = Modifier.size(24.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = greetingText,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
        }

        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "What would you like to explore privately today?",
            fontSize = 14.sp,
            color = Color(0xFF9E9E9E)
        )

        Spacer(modifier = Modifier.height(20.dp))

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(vertical = 4.dp)
        ) {
            items(suggestions) { item ->
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF1E1E1E),
                    border = BorderStroke(1.dp, Color(0xFF2C2C2C)),
                    modifier = Modifier.clickable { onSuggestionClick(item.prompt) }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(item.icon, contentDescription = null, tint = Color(0xFF81C784), modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(item.title, fontSize = 13.sp, color = Color(0xFFE0E0E0), fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }
}
