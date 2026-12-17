package org.bindx.chat.ui.theme

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.DropdownMenu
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
            modifier = Modifier.width(276.dp),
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
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (rowThemes in ChatThemes.all.chunked(3)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        for (theme in rowThemes) {
                            ThemeGridTile(
                                theme = theme,
                                selected = theme.id == activeTheme.id,
                                swatchSize = 38.dp,
                                onClick = {
                                    onSelectTheme(theme)
                                    expanded = false
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        repeat(3 - rowThemes.size) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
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
    var expanded by remember { mutableStateOf(false) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded },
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
            Spacer(modifier = Modifier.width(6.dp))
            Icon(
                imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = if (expanded) "Collapse themes" else "Expand themes",
                tint = spoke.iconMuted,
                modifier = Modifier.size(20.dp),
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (rowThemes in ChatThemes.all.chunked(4)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (theme in rowThemes) {
                            ThemeGridTile(
                                theme = theme,
                                selected = theme.id == activeTheme.id,
                                swatchSize = 42.dp,
                                onClick = { onSelectTheme(theme) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        repeat(4 - rowThemes.size) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ThemeGridTile(
    theme: ChatTheme,
    selected: Boolean,
    swatchSize: Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spoke = LocalSpokeColors.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) spoke.accentBlueContainer.copy(alpha = 0.65f) else Color.Transparent)
            .then(
                if (selected) {
                    Modifier.border(1.dp, spoke.accentBlue.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                } else {
                    Modifier
                },
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp),
    ) {
        Box(contentAlignment = Alignment.BottomEnd) {
            ThemeSwatchCircle(
                theme = theme,
                size = swatchSize,
                selected = selected,
            )
            if (selected) {
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(spoke.accentBlue),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = "Selected",
                        tint = spoke.textOnAccent,
                        modifier = Modifier.size(11.dp),
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = theme.name,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) spoke.accentBlue else spoke.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
