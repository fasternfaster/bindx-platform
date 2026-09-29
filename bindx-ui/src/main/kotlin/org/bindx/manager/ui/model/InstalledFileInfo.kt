package org.bindx.manager.ui.model

import androidx.documentfile.provider.DocumentFile

data class InstalledFileInfo(
    val name: String,
    val sizeBytes: Long,
    val documentFile: DocumentFile,
)
