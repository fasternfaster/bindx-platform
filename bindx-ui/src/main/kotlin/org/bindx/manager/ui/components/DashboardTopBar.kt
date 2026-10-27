package org.bindx.manager.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.manager.ui.model.ManagerTab

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DashboardHeaderTabs(
    currentTab: ManagerTab,
    onTabSelected: (ManagerTab) -> Unit,
    modifier: Modifier = Modifier,
    isCompact: Boolean = false,
) {
    val compact = isCompact || WindowInsets.isImeVisible

    Surface(
        color = Color(0xFF1E1E1E),
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .displayCutoutPadding()
                .padding(horizontal = 8.dp, vertical = if (compact) 0.dp else 4.dp),
        ) {
            TabRow(
                selectedTabIndex = currentTab.ordinal,
                containerColor = Color(0xFF1E1E1E),
                contentColor = Color.White,
                indicator = { tabPositions ->
                    if (currentTab.ordinal < tabPositions.size) {
                        TabRowDefaults.SecondaryIndicator(
                            Modifier.tabIndicatorOffset(tabPositions[currentTab.ordinal]),
                            color = Color(0xFF00E676),
                        )
                    }
                },
                divider = {
                    HorizontalDivider(color = Color(0xFF2C2C2C), thickness = 1.dp)
                },
            ) {
                ManagerTab.entries.forEach { tab ->
                    val selected = currentTab == tab
                    Tab(
                        selected = selected,
                        onClick = { onTabSelected(tab) },
                        icon = {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = tab.title,
                                tint = if (selected) Color(0xFF00E676) else Color(0xFF888888),
                                modifier = Modifier.size(if (compact) 18.dp else 20.dp),
                            )
                        },
                        text = if (!compact) {
                            {
                                Text(
                                    text = tab.title,
                                    fontSize = 13.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                    color = if (selected) Color(0xFF00E676) else Color(0xFF888888),
                                )
                            }
                        } else {
                            null
                        },
                        modifier = if (compact) Modifier.height(34.dp) else Modifier,
                    )
                }
            }
        }
    }
}
