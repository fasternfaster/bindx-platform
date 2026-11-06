package org.bindx.manager.ui.model

import androidx.documentfile.provider.DocumentFile

data class InstalledFileInfo(
    val name: String,
    val sizeBytes: Long,
    val documentFile: DocumentFile,
    /** Catalog model id this entry belongs to; for a package it is the folder name. */
    val modelId: String = name.substringBefore('.'),
)
