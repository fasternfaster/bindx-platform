package org.bindx.manager.ui.model

import androidx.compose.ui.graphics.Color

data class PackageFile(
    val path: String,
    val downloadUrl: String,
    val sizeBytes: Long = 0L,
)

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
    val downloadUrl: String = "",
    val packageFiles: List<PackageFile> = emptyList(),
    val manifestJson: String? = null,
) {
    val isPackage: Boolean get() = packageFiles.isNotEmpty()
}
