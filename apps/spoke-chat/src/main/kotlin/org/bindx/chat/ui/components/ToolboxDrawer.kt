package org.bindx.chat.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.chat.tools.SpokeToolSettings
import org.bindx.chat.tools.SpokeTools
import org.bindx.chat.tools.ToolboxCategory
import org.bindx.runtime.common.ui.CompactSwitch

/**
 * Toolbox drawer. Three category switches. The chat list is a different drawer.
 * Clock, Calculator, Search this chat, Remember, Recall all, Recall item,
 * Generate image, and Ask about a picture stay on their settings switches.
 */
@Composable
fun ToolboxDrawerContent(
    settings: SpokeToolSettings,
    onSettingsChange: (SpokeToolSettings) -> Unit,
    modifier: Modifier = Modifier,
) {
    ModalDrawerSheet(
        drawerContainerColor = Color(0xFF191919),
        modifier = modifier
            .fillMaxWidth(0.82f)
            .widthIn(min = 280.dp, max = 360.dp),
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                Text(
                    "Toolbox",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                )
                ToolboxCategory.entries.forEach { category ->
                    CategorySwitch(
                        title = category.title,
                        tools = SpokeTools.toolsIn(category).joinToString { it.title },
                        checked = SpokeTools.categoryOn(settings, category),
                        onCheckedChange = { on ->
                            onSettingsChange(SpokeTools.withCategory(settings, category, on))
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun CategorySwitch(
    title: String,
    tools: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                title,
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
                modifier = Modifier.weight(1f),
            )
            CompactSwitch(checked = checked, onCheckedChange = onCheckedChange)
        }
        Text(
            tools,
            color = Color(0xFFB0BEC5),
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}
