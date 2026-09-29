package org.bindx.manager.ui.model

import androidx.compose.ui.graphics.Color

data class CatalogModel(
    val id: String,
    val name: String,
    val taskTag: String,
    val taskColor: Color,
    val modalityCode: String,
    val tier: String,
    val sizeText: String,
    val compatibilityBadge: String,
    val isFeatured: Boolean,
    val description: String,
    val downloadUrl: String,
)
