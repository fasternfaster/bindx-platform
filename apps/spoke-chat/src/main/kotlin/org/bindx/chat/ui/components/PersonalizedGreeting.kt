package org.bindx.chat.ui.components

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
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.ui.LocalBackdropActive
import org.bindx.chat.ui.backdropIconShadow
import org.bindx.chat.ui.backdropSubtleColor
import org.bindx.chat.ui.backdropTextShadow
import org.bindx.chat.ui.theme.LocalSpokeColors
import java.util.Calendar

data class SuggestionChipItem(
    val icon: ImageVector,
    val title: String,
    val prompt: String,
)

object GreetingHelper {
    private const val PREFS_NAME = "spoke_chat_prefs"
    private const val KEY_CUSTOM_USER_NAME = "custom_user_name"

    fun getTimeGreeting(hour: Int): String = when (hour) {
        in 5..11 -> "Good morning"
        in 12..16 -> "Good afternoon"
        else -> "Good evening"
    }

    fun formatDisplayName(rawName: String): String? {
        val cleanTokens = rawName
            .replace(Regex("(?i)(phone|galaxy|pixel|tablet|device|s25|ultra)"), "")
            .trim()
            .split(" ", "_", "-")
            .filter { it.isNotBlank() }

        val candidate = cleanTokens.firstOrNull() ?: return null
        val stripped = candidate.replace(Regex("(?i)['’]s?$"), "").trim()

        return if (stripped.length > 1) {
            stripped.replaceFirstChar { it.uppercase() }
        } else {
            null
        }
    }

    fun getPreferredName(context: Context): String? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val custom = prefs.getString(KEY_CUSTOM_USER_NAME, null)?.trim()
        return if (!custom.isNullOrBlank()) custom else null
    }

    fun setPreferredName(context: Context, name: String?) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val trimmed = name?.trim()
        if (trimmed.isNullOrBlank()) {
            prefs.edit().remove(KEY_CUSTOM_USER_NAME).apply()
        } else {
            prefs.edit().putString(KEY_CUSTOM_USER_NAME, trimmed).apply()
        }
    }

    fun getDeviceUserName(context: Context): String {
        var userName = ""
        try {
            userName = Settings.Global.getString(context.contentResolver, "device_name") ?: ""
        } catch (_: Exception) {}

        if (userName.isBlank()) {
            userName = System.getProperty("user.name") ?: ""
        }
        return userName
    }

    fun getUserGreeting(context: Context, calendar: Calendar = Calendar.getInstance()): String {
        val hour = calendar.get(Calendar.HOUR_OF_DAY)
        val timeGreeting = getTimeGreeting(hour)

        // 1. Check user-configured preferred name in Spoke Chat prefs
        val preferred = getPreferredName(context)
        if (!preferred.isNullOrBlank()) {
            return "$timeGreeting, $preferred"
        }

        // 2. Fall back to sanitized device / system user name
        val deviceName = getDeviceUserName(context)
        val cleanName = formatDisplayName(deviceName)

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
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val spoke = LocalSpokeColors.current
    val backdropActive = LocalBackdropActive.current
    var currentGreeting by remember(greetingText) { mutableStateOf(greetingText) }
    var menuExpanded by remember { mutableStateOf(false) }
    var showEditDialog by remember { mutableStateOf(false) }
    var nameInputText by remember { mutableStateOf("") }
    var suggestionClicked by remember { mutableStateOf(false) }

    val suggestions = listOf(
        SuggestionChipItem(Icons.Default.Lightbulb, "Brainstorm ideas", "Give me 3 creative concepts for an on-device AI app."),
        SuggestionChipItem(Icons.Default.Code, "Write code", "Write a Python script that calculates Fibonacci numbers using memoization."),
        SuggestionChipItem(Icons.AutoMirrored.Filled.Notes, "Summarize notes", "How can I organize my daily task notes efficiently?"),
        SuggestionChipItem(Icons.Default.RecordVoiceOver, "Tell a joke", "Tell me a funny, original one-liner joke about artificial intelligence."),
    )

    if (showEditDialog) {
        AlertDialog(
            onDismissRequest = { showEditDialog = false },
            containerColor = spoke.surfaceOverlay,
            title = { Text("Preferred Name", fontWeight = FontWeight.Bold, color = spoke.textPrimary) },
            text = {
                Column {
                    Text(
                        "What should Spoke Chat call you?",
                        fontSize = 13.sp,
                        color = spoke.textSecondary,
                        modifier = Modifier.padding(bottom = 12.dp),
                    )
                    OutlinedTextField(
                        value = nameInputText,
                        onValueChange = { nameInputText = it },
                        placeholder = { Text("Enter your name") },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = spoke.textPrimary,
                            unfocusedTextColor = spoke.textPrimary,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val trimmed = nameInputText.trim()
                        GreetingHelper.setPreferredName(context, trimmed.ifEmpty { null })
                        currentGreeting = GreetingHelper.getUserGreeting(context)
                        showEditDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = spoke.accentBlue),
                ) {
                    Text("Save", color = spoke.textOnAccent, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showEditDialog = false }) {
                    Text("Cancel", color = spoke.textMuted)
                }
            },
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 24.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        ) {
            Icon(
                Icons.Default.Hub,
                contentDescription = "BindX Mesh",
                tint = spoke.accentBlue,
                modifier = Modifier.size(24.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = currentGreeting,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                color = spoke.textPrimary,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(modifier = Modifier.width(4.dp))
            Box {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        Icons.Default.MoreVert,
                        contentDescription = "Greeting Options",
                        tint = backdropSubtleColor(backdropActive, spoke.iconMuted, Color(0xFFBDBDBD)),
                        modifier = Modifier
                            .size(18.dp)
                            .backdropIconShadow(backdropActive),
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    containerColor = spoke.surfaceOverlay,
                ) {
                    DropdownMenuItem(
                        text = { Text("Edit name", fontSize = 13.sp, color = spoke.textPrimary) },
                        leadingIcon = {
                            Icon(
                                Icons.Default.Edit,
                                contentDescription = null,
                                tint = spoke.accentCyan,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            nameInputText = GreetingHelper.getPreferredName(context)
                                ?: GreetingHelper.formatDisplayName(GreetingHelper.getDeviceUserName(context))
                                ?: ""
                            showEditDialog = true
                        },
                    )
                    if (GreetingHelper.getPreferredName(context) != null) {
                        DropdownMenuItem(
                            text = { Text("Reset to device name", fontSize = 13.sp) },
                            leadingIcon = {
                                Icon(
                                    Icons.Default.RestartAlt,
                                    contentDescription = null,
                                    tint = Color(0xFFFFA726),
                                    modifier = Modifier.size(16.dp),
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                GreetingHelper.setPreferredName(context, null)
                                currentGreeting = GreetingHelper.getUserGreeting(context)
                            },
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "What would you like to explore privately today?",
            fontSize = 14.sp,
            color = backdropSubtleColor(backdropActive, spoke.textSecondary, Color(0xFFE0E0E0)),
            style = LocalTextStyle.current.copy(shadow = backdropTextShadow(backdropActive)),
            modifier = Modifier.padding(horizontal = 16.dp),
        )

        Spacer(modifier = Modifier.height(20.dp))

        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        ) {
            items(suggestions) { item ->
                val canClick = enabled && !suggestionClicked
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = spoke.surfacePill,
                    border = BorderStroke(1.dp, spoke.borderPill),
                    modifier = Modifier.clickable(enabled = canClick) {
                        suggestionClicked = true
                        onSuggestionClick(item.prompt)
                    },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(item.icon, contentDescription = null, tint = spoke.accentGreen, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(item.title, fontSize = 13.sp, color = spoke.textPrimary, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }
}
