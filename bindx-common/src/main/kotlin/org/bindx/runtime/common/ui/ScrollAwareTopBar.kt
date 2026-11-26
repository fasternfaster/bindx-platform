package org.bindx.runtime.common.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/**
 * Dashboard top bar shared by the BindX Hub and the Model Manager (AST-05.9).
 *
 * `state.progress` is the scroll position of the chrome: 0 shows the header plus icon + name per tab, 1 shows tab
 * names alone at the collapsed height, and every value in between renders the chrome at that fraction of its
 * travel, so the bar moves with the pixels the user scrolls instead of snapping at a threshold. The bar reports its
 * own measured travel into `state.rangePx`, so the pixels it claims from a gesture are the pixels it gives up to the
 * content area. The bar always
 * reserves the status bar inset, so the tabs stay below the notification bar whether or not a header is present.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScrollAwareTopBar(
    tabs: List<ChromeTab>,
    selectedTabIndex: Int,
    state: ScrollCollapseState,
    onTabSelected: (Int) -> Unit,
    header: @Composable () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val progress = maxOf(state.progress, if (WindowInsets.isImeVisible) 1f else 0f)
    val eased by animateFloatAsState(progress, label = "chromeProgress")
    val tabTravelPx = with(density) { ScrollCollapse.TAB_TRAVEL_DP.dp.toPx() }

    Surface(color = CHROME_SURFACE, modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clipToBounds()
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(
                            constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity),
                        )
                        val fullHeight = placeable.height
                        val targetRange = fullHeight + tabTravelPx
                        if (state.rangePx != targetRange) {
                            state.rangePx = targetRange
                        }
                        val visibleHeight = (fullHeight * (1f - eased)).roundToInt().coerceIn(0, fullHeight)
                        layout(placeable.width, visibleHeight) {
                            placeable.placeRelative(0, visibleHeight - fullHeight)
                        }
                    },
            ) {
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
                    val tabHeight = EXPANDED_TAB_HEIGHT * (1f - eased) + COMPACT_TAB_HEIGHT * eased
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
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(ICON_BLOCK_HEIGHT * (1f - eased))
                                    .clipToBounds()
                                    .graphicsLayer { alpha = 1f - eased },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = tab.icon,
                                    contentDescription = tab.title,
                                    tint = if (selected) ACCENT else MUTED,
                                    modifier = Modifier.size(ICON_SIZE * (1f - eased)),
                                )
                                // The badge has to sit inside the block, otherwise the clipped height cuts it.
                                if (tab.badgeCount != null && tab.badgeCount > 0 && eased < BADGE_MAX_PROGRESS) {
                                    Badge(
                                        modifier = Modifier.align(Alignment.TopEnd),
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

/** Shared brand header displaying an app icon, title, and green tagline above the dashboard tabs (AST-05.9). */
@Composable
fun DashboardBrandHeader(
    title: String,
    tagline: String,
    @DrawableRes iconRes: Int,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            painter = painterResource(id = iconRes),
            contentDescription = null,
            modifier = Modifier.size(36.dp),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                maxLines = 1,
            )
            Text(
                text = tagline,
                fontSize = 12.sp,
                color = ACCENT,
                maxLines = 1,
            )
        }
    }
}

/** One tab in the shared dashboard chrome. [badgeCount] renders while the chrome is open. */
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
private val ICON_BLOCK_HEIGHT = 28.dp
private val ICON_SIZE = 20.dp
private val BADGE_MAX_PROGRESS = 0.5f
