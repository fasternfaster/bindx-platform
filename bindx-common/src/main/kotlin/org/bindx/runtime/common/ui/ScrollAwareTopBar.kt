package org.bindx.runtime.common.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Dashboard top bar shared by the BindX Hub and the Model Manager (AST-05.9).
 *
 * Expanded it shows [header] plus icon + name per tab; once [collapsed] the header is gone and every tab
 * holds its name alone. The bar always reserves the status bar inset, so the tabs stay below the
 * notification bar whether or not a header is present.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScrollAwareTopBar(
    tabs: List<ChromeTab>,
    selectedTabIndex: Int,
    collapsed: Boolean,
    onTabSelected: (Int) -> Unit,
    header: @Composable () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Surface(color = CHROME_SURFACE, modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout)),
        ) {
            AnimatedVisibility(visible = !collapsed) {
                header()
            }
            TabRow(
                selectedTabIndex = selectedTabIndex,
                containerColor = CHROME_SURFACE,
                contentColor = Color.White,
                indicator = { tabPositions ->
                    if (selectedTabIndex < tabPositions.size) {
                        TabRowDefaults.SecondaryIndicator(
                            Modifier.tabIndicatorOffset(tabPositions[selectedTabIndex]),
                            color = ACCENT,
                        )
                    }
                },
                divider = {
                    HorizontalDivider(color = Color(0xFF2C2C2C), thickness = 1.dp)
                },
            ) {
                tabs.forEachIndexed { index, tab ->
                    val selected = index == selectedTabIndex
                    val tabHeight by animateDpAsState(
                        if (collapsed) COMPACT_TAB_HEIGHT else EXPANDED_TAB_HEIGHT,
                        label = "chromeTabHeight",
                    )
                    // Content overload: no 16 dp text padding, so labels get the full tab width and never wrap.
                    Tab(
                        selected = selected,
                        onClick = { onTabSelected(index) },
                        modifier = Modifier.height(tabHeight),
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                            modifier = Modifier.fillMaxSize().padding(horizontal = 2.dp),
                        ) {
                            AnimatedVisibility(visible = !collapsed) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    BadgedBox(
                                        badge = {
                                            // The badge clips at the collapsed height, so it goes with the icon.
                                            if (tab.badgeCount != null && tab.badgeCount > 0) {
                                                Badge(
                                                    modifier = Modifier.offset(x = 6.dp, y = (-8).dp),
                                                    containerColor = if (selected) ACCENT else Color(0xFF546E7A),
                                                    contentColor = if (selected) Color(0xFF003300) else Color.White,
                                                ) {
                                                    Text(
                                                        text = tab.badgeCount.toString(),
                                                        fontSize = 9.sp,
                                                        fontWeight = FontWeight.Bold,
                                                    )
                                                }
                                            }
                                        },
                                    ) {
                                        Icon(
                                            imageVector = tab.icon,
                                            contentDescription = tab.title,
                                            tint = if (selected) ACCENT else MUTED,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                    Spacer(Modifier.height(4.dp))
                                }
                            }
                            SingleLineFitText(
                                text = tab.title,
                                color = if (selected) ACCENT else MUTED,
                                fontSize = 13.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** One tab in the shared dashboard chrome. [badgeCount] renders only while the chrome is expanded. */
data class ChromeTab(
    val title: String,
    val icon: ImageVector,
    val badgeCount: Int? = null,
)

private val CHROME_SURFACE = Color(0xFF1E1E1E)
private val ACCENT = Color(0xFF00E676)
private val MUTED = Color(0xFF888888)
private val EXPANDED_TAB_HEIGHT = 72.dp
private val COMPACT_TAB_HEIGHT = 34.dp
