package org.bindx.chat.ui.theme

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

@Immutable
data class SpokeColors(
    val isDark: Boolean,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val textOnAccent: Color,
    val surfaceSheet: Color,
    val surfaceCard: Color,
    val surfaceCardElevated: Color,
    val surfacePill: Color,
    val surfaceChip: Color,
    val surfaceInput: Color,
    val surfaceQuote: Color,
    val surfaceOverlay: Color,
    val borderSubtle: Color,
    val borderStrong: Color,
    val borderPill: Color,
    val userBubble: Color,
    val userBubbleHighlight: Color,
    val userBubbleText: Color,
    val userBubbleSecondaryText: Color,
    val assistantAvatarBg: Color,
    val accentBlue: Color,
    val accentBlueContainer: Color,
    val accentGreen: Color,
    val accentGreenContainer: Color,
    val accentAmber: Color,
    val accentAmberContainer: Color,
    val accentRed: Color,
    val accentRedContainer: Color,
    val accentPurple: Color,
    val accentPurpleContainer: Color,
    val accentCyan: Color,
    val iconPrimary: Color,
    val iconSecondary: Color,
    val iconMuted: Color,
)

val DarkSpokeColors = SpokeColors(
    isDark = true,
    textPrimary = Color(0xFFECEFF1),
    textSecondary = Color(0xFFB0BEC5),
    textMuted = Color(0xFF90A4AE),
    textOnAccent = Color.White,
    surfaceSheet = Color(0xFF14181F),
    surfaceCard = Color(0xFF1A1F26),
    surfaceCardElevated = Color(0xFF22252A),
    surfacePill = Color(0xFF212121),
    surfaceChip = Color(0xFF1E222A),
    surfaceInput = Color(0xFF1E1E1E),
    surfaceQuote = Color(0xFF13283F),
    surfaceOverlay = Color(0xFF181C24),
    borderSubtle = Color(0xFF2E343E),
    borderStrong = Color(0xFF3E4552),
    borderPill = Color(0xFF333333),
    userBubble = Color(0xFF1E3A5F),
    userBubbleHighlight = Color(0xFF2D4B68),
    userBubbleText = Color.White,
    userBubbleSecondaryText = Color(0xFFB3E5FC),
    assistantAvatarBg = Color(0xFF1A1F26),
    accentBlue = Color(0xFF64B5F6),
    accentBlueContainer = Color(0xFF10283A),
    accentGreen = Color(0xFF81C784),
    accentGreenContainer = Color(0xFF162C1B),
    accentAmber = Color(0xFFFFB74D),
    accentAmberContainer = Color(0xFF3E2714),
    accentRed = Color(0xFFFF8A80),
    accentRedContainer = Color(0xFF3E1A1A),
    accentPurple = Color(0xFFCE93D8),
    accentPurpleContainer = Color(0xFF2B1933),
    accentCyan = Color(0xFF80D8FF),
    iconPrimary = Color.White,
    iconSecondary = Color(0xFFB0BEC5),
    iconMuted = Color(0xFF90A4AE),
)

val LightSpokeColors = SpokeColors(
    isDark = false,
    textPrimary = Color(0xFF141820),
    textSecondary = Color(0xFF424E5C),
    textMuted = Color(0xFF5A6675),
    textOnAccent = Color.White,
    surfaceSheet = Color(0xFFF6F7F9),
    surfaceCard = Color(0xFFFFFFFF).copy(alpha = 0.88f),
    surfaceCardElevated = Color(0xFFFFFFFF),
    surfacePill = Color(0xFFFFFFFF).copy(alpha = 0.84f),
    surfaceChip = Color(0xFFEFF2F6),
    surfaceInput = Color(0xFFFFFFFF).copy(alpha = 0.90f),
    surfaceQuote = Color(0xFFE3EEF9),
    surfaceOverlay = Color(0xFFFDFEFE),
    borderSubtle = Color(0xFFD0D7DE),
    borderStrong = Color(0xFFB3BDC8),
    borderPill = Color(0xFFCBD2DA),
    userBubble = Color(0xFFD4E6FA),
    userBubbleHighlight = Color(0xFFC0DAF7),
    userBubbleText = Color(0xFF0E233A),
    userBubbleSecondaryText = Color(0xFF1E4E79),
    assistantAvatarBg = Color(0xFFFFFFFF).copy(alpha = 0.85f),
    accentBlue = Color(0xFF1565C0),
    accentBlueContainer = Color(0xFFDCEBFA),
    accentGreen = Color(0xFF2E7D32),
    accentGreenContainer = Color(0xFFDDF3DF),
    accentAmber = Color(0xFF9A5B00),
    accentAmberContainer = Color(0xFFFFF0D4),
    accentRed = Color(0xFFC62828),
    accentRedContainer = Color(0xFFFCE2E2),
    accentPurple = Color(0xFF6A1B9A),
    accentPurpleContainer = Color(0xFFF0E2F8),
    accentCyan = Color(0xFF0277BD),
    iconPrimary = Color(0xFF141820),
    iconSecondary = Color(0xFF424E5C),
    iconMuted = Color(0xFF5A6675),
)

val LocalSpokeColors = staticCompositionLocalOf { DarkSpokeColors }

private val SpokeDarkColorScheme = darkColorScheme(
    primary = Color(0xFF64B5F6),
    onPrimary = Color(0xFF00243D),
    primaryContainer = Color(0xFF10283A),
    onPrimaryContainer = Color(0xFFD1E4FF),
    secondary = Color(0xFF80D8FF),
    onSecondary = Color(0xFF003547),
    background = Color(0xFF0E1118),
    onBackground = Color(0xFFECEFF1),
    surface = Color(0xFF14181F),
    onSurface = Color(0xFFECEFF1),
    surfaceVariant = Color(0xFF1E222A),
    onSurfaceVariant = Color(0xFFB0BEC5),
    outline = Color(0xFF3E4552),
    outlineVariant = Color(0xFF2E343E),
    error = Color(0xFFFF8A80),
    onError = Color(0xFF3E1A1A),
)

private val SpokeLightColorScheme = lightColorScheme(
    primary = Color(0xFF1565C0),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCEBFA),
    onPrimaryContainer = Color(0xFF0E233A),
    secondary = Color(0xFF0277BD),
    onSecondary = Color.White,
    background = Color(0xFFECEEF1),
    onBackground = Color(0xFF141820),
    surface = Color(0xFFF6F7F9),
    onSurface = Color(0xFF141820),
    surfaceVariant = Color(0xFFEFF2F6),
    onSurfaceVariant = Color(0xFF424E5C),
    outline = Color(0xFFB3BDC8),
    outlineVariant = Color(0xFFD0D7DE),
    error = Color(0xFFC62828),
    onError = Color.White,
)

@Composable
fun SpokeChatTheme(
    isDark: Boolean,
    content: @Composable () -> Unit,
) {
    val spokeColors = if (isDark) DarkSpokeColors else LightSpokeColors
    val colorScheme = if (isDark) SpokeDarkColorScheme else SpokeLightColorScheme

    MaterialTheme(colorScheme = colorScheme) {
        CompositionLocalProvider(
            LocalSpokeColors provides spokeColors,
            LocalContentColor provides spokeColors.textPrimary,
            content = content,
        )
    }
}
