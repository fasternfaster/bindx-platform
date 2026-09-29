package org.bindx.runtime.ui.dashboard.tabs

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Tune
import androidx.compose.ui.graphics.vector.ImageVector

enum class HubTab(
    val title: String,
    val icon: ImageVector,
) {
    MODELS("Models", Icons.Default.Storage),
    APPS("Apps", Icons.Default.Apps),
    INSPECTOR("Inspector", Icons.Default.Terminal),
    SETTINGS("Settings", Icons.Default.Tune),
}
