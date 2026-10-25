package org.bindx.manager.ui.model

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Tune
import androidx.compose.ui.graphics.vector.ImageVector

enum class ManagerTab(
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
) {
    CATALOG("Catalog", "Discover & Download Models for BindX", Icons.Default.Inventory2),
    TEST_WORKSPACE("Playground", "Interactive Test & Benchmark Workspace", Icons.Default.PlayArrow),
    SETTINGS("Settings", "Storage, Cloud Gateways & Environment", Icons.Default.Tune),
}
