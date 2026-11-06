package org.bindx.manager.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.client.BindXClient
import org.bindx.runtime.common.ui.AppIconImage

/** Compact cross-link button to the BindX app. */
@Composable
fun BindXAppLinkButton(
    isBindXInstalled: Boolean,
    onOpenBindX: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FilledTonalButton(
        onClick = onOpenBindX,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        modifier = modifier,
    ) {
        AppIconImage(packageName = BindXClient.BINDX_RUNTIME_PACKAGE, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            if (isBindXInstalled) "Open BindX" else "Get BindX",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/** Cross-link to the BindX app, which owns the installed-model list, cache, and deletion. */
@Composable
fun BindXAppLinkCard(
    isBindXInstalled: Boolean,
    onOpenBindX: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpenBindX)
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AppIconImage(packageName = BindXClient.BINDX_RUNTIME_PACKAGE, modifier = Modifier.size(32.dp))
            Column {
                Text(
                    if (isBindXInstalled) "Open BindX" else "Get BindX",
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    fontSize = 14.sp,
                )
                Text(
                    "Installed models, cache, and deletion live in the BindX app.",
                    fontSize = 11.sp,
                    color = Color(0xFFAAAAAA),
                )
            }
        }
    }
}
