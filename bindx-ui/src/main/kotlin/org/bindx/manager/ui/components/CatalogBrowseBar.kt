package org.bindx.manager.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.client.BindXClient
import org.bindx.manager.marketplace.LiveModality
import org.bindx.runtime.common.ui.AppIconImage
import org.bindx.runtime.common.ui.commonModalityColor
import org.bindx.runtime.common.ui.commonModalityIcon

/** Bottom of the catalog viewport. BindX is the local catalog. Each other tab is one live modality. */
enum class CatalogBrowse(val label: String, val modality: LiveModality?, val iconTag: String) {
    BINDX("BindX", null, ""),
    TEXT("Text", LiveModality.TEXT, "TEXT"),
    MULTI("Multi", LiveModality.VISION, "ANY_TO_ANY"),
    STT("STT", LiveModality.STT, "STT"),
    TTS("TTS", LiveModality.TTS, "TTS"),
}

private val InactiveLabel = Color(0xFF888888)

@Composable
fun CatalogBrowseBar(
    selected: CatalogBrowse,
    onSelect: (CatalogBrowse) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Color(0xFF121212))
            .windowInsetsPadding(WindowInsets.navigationBars),
    ) {
        Spacer(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(Color(0xFF2A2A2A)),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CatalogBrowse.entries.forEach { tab ->
                val on = tab == selected
                val tint = if (tab == CatalogBrowse.BINDX) Color(0xFF29B6F6) else commonModalityColor(tab.iconTag)
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onSelect(tab) }
                        .padding(bottom = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        modifier = Modifier
                            .padding(bottom = 6.dp)
                            .size(width = 28.dp, height = 3.dp)
                            .background(
                                if (on) tint else Color.Transparent,
                                RoundedCornerShape(2.dp),
                            ),
                    )
                    if (tab == CatalogBrowse.BINDX) {
                        AppIconImage(
                            packageName = BindXClient.BINDX_RUNTIME_PACKAGE,
                            modifier = Modifier.size(22.dp),
                        )
                    } else {
                        Icon(
                            painter = painterResource(commonModalityIcon(tab.iconTag)),
                            contentDescription = tab.label,
                            tint = tint,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        tab.label,
                        fontSize = 11.sp,
                        color = if (on) tint else InactiveLabel,
                        fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}
