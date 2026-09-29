package org.bindx.manager.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardTopBar(
    onHelp: () -> Unit,
    onSettingsToggle: () -> Unit,
) {
    TopAppBar(
        title = {
            androidx.compose.foundation.layout.Column {
                Text("BindX Manager", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 18.sp)
                Text(
                    "Discover & Download Models for BindX",
                    fontSize = 11.sp,
                    color = Color(0xFF00E676),
                )
            }
        },
        actions = {
            IconButton(onClick = onHelp) {
                Icon(Icons.AutoMirrored.Filled.HelpOutline, contentDescription = "Help Guide", tint = Color(0xFF00B0FF))
            }
            IconButton(onClick = onSettingsToggle) {
                Icon(Icons.Default.Tune, contentDescription = "Settings", tint = Color.White)
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF1E1E1E)),
    )
}
