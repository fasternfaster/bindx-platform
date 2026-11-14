package org.bindx.manager.ui.model

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Compare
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
    API("API", "External Web API & Remote Models", Icons.Default.Cloud),
    TEST_WORKSPACE("Playground", "Interactive Single-Model Testing", Icons.Default.PlayArrow),
    BENCHMARK("Benchmark", "Serial Multi-Model Comparative Suite", Icons.Default.Compare),
    SETTINGS("Settings", "Storage, Cloud Gateways & Environment", Icons.Default.Tune),
}
