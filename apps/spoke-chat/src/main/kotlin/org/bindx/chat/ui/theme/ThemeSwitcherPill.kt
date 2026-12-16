package org.bindx.chat.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun ThemeSwatchCircle(
    theme: ChatTheme,
    size: Dp = 20.dp,
    selected: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val spoke = LocalSpokeColors.current
    val ringColor = if (selected) spoke.accentBlue else spoke.borderStrong
    val ringWidth = if (selected) 2.dp else 1.dp

    Canvas(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .border(ringWidth, ringColor, CircleShape),
    ) {
        val stops = if (theme.midColor != null) {
            listOf(theme.topColor, theme.midColor, theme.bottomColor)
        } else {
            listOf(theme.topColor, theme.bottomColor)
        }
        drawCircle(
            brush = Brush.verticalGradient(colors = stops),
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    theme.glowColor.copy(alpha = theme.glowAlpha.coerceAtLeast(0.55f)),
                    Color.Transparent,
                ),
                center = Offset(this.size.width * 0.65f, this.size.height * 0.25f),
                radius = this.size.maxDimension * 0.75f,
            ),
        )
    }
}

@Composable
fun ThemeSwitcherPill(
    activeTheme: ChatTheme,
    onSelectTheme: (ChatTheme) -> Unit,
    onShuffle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spoke = LocalSpokeColors.current
    var expanded by remember { mutableStateOf(false) }

    Box(modifier = modifier) {
        Surface(
            onClick = { expanded = true },
            shape = CircleShape,
            color = spoke.surfacePill,
            border = BorderStroke(1.dp, spoke.borderPill),
            modifier = Modifier.semantics {
                contentDescription = "Theme: ${activeTheme.name}"
            },
        ) {
            Box(
                modifier = Modifier.padding(4.dp),
                contentAlignment = Alignment.Center,
            ) {
                ThemeSwatchCircle(
                    theme = activeTheme,
                    size = 20.dp,
                    selected = false,
                )
            }
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = spoke.surfaceOverlay,
            modifier = Modifier.widthIn(min = 210.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Theme",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = spoke.textSecondary,
                )
                Surface(
                    onClick = { onShuffle() },
                    shape = RoundedCornerShape(12.dp),
                    color = spoke.accentBlueContainer,
                    border = BorderStroke(1.dp, spoke.accentBlue.copy(alpha = 0.45f)),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Shuffle,
                            contentDescription = "Shuffle theme",
                            tint = spoke.accentBlue,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = "Shuffle",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = spoke.accentBlue,
                        )
                    }
                }
            }
            HorizontalDivider(color = spoke.borderSubtle, modifier = Modifier.padding(bottom = 2.dp))
            for (theme in ChatThemes.all) {
                val isSelected = theme.id == activeTheme.id
                DropdownMenuItem(
                    text = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            ThemeSwatchCircle(
                                theme = theme,
                                size = 20.dp,
                                selected = isSelected,
                            )
                            Text(
                                text = theme.name,
                                fontSize = 13.sp,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isSelected) spoke.accentBlue else spoke.textPrimary,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "Selected",
                                    tint = spoke.accentBlue,
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                        }
                    },
                    onClick = {
                        onSelectTheme(theme)
                        expanded = false
                    },
                )
            }
        }
    }
}

@Composable
fun ThemePickerSettingsSection(
    activeTheme: ChatTheme,
    onSelectTheme: (ChatTheme) -> Unit,
    onShuffle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spoke = LocalSpokeColors.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Background theme",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = spoke.textPrimary,
                )
                Text(
                    text = "${activeTheme.name} · ${if (activeTheme.isDark) "Dark" else "Light"}",
                    fontSize = 11.sp,
                    color = spoke.textMuted,
                )
            }
            Surface(
                onClick = onShuffle,
                shape = RoundedCornerShape(14.dp),
                color = spoke.accentBlueContainer,
                border = BorderStroke(1.dp, spoke.accentBlue.copy(alpha = 0.45f)),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Shuffle,
                        contentDescription = "Shuffle theme",
                        tint = spoke.accentBlue,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "Shuffle",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = spoke.accentBlue,
                    )
                }
            }
        }
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(vertical = 2.dp),
        ) {
            items(ChatThemes.all, key = { it.id }) { theme ->
                val isSelected = theme.id == activeTheme.id
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (isSelected) spoke.accentBlueContainer.copy(alpha = 0.65f) else Color.Transparent,
                        )
                        .clickable { onSelectTheme(theme) }
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                ) {
                    ThemeSwatchCircle(
                        theme = theme,
                        size = 28.dp,
                        selected = isSelected,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = theme.name,
                        fontSize = 10.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (isSelected) spoke.accentBlue else spoke.textSecondary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
