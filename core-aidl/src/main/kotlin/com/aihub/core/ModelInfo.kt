package com.aihub.core

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

@Parcelize
data class ModelInfo(
    val modelId: String,
    val displayName: String,
    val modality: String,
    val tier: String,
    val contextWindow: Int,
    val sizeBytes: Long,
    val isResidentInMemory: Boolean = false
) : Parcelable
