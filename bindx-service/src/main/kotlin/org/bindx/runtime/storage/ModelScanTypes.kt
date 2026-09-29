package org.bindx.runtime.storage

/**
 * Scan records extracted from [SafModelLoader]. Behavior unchanged.
 */
data class ModelSidecar(
    val id: String,
    val displayName: String?,
    val modality: String?,
    val tier: String,
    val contextWindow: Int,
    val engine: String,
    /** Comma-separated modality tags for UI chips (may include ANY_TO_ANY / extras). */
    val modalitiesCsv: String = "",
)

data class ScannedFile(
    val name: String,
    val length: Long,
    val uriString: String,
    val parentDirName: String?,
    val dirKey: String,
    val openStream: () -> java.io.InputStream?,
)

data class ShardInfo(
    val isShard: Boolean,
    val isPrimary: Boolean,
    val groupKey: String,
    val partIndex: Int,
    val totalParts: Int,
)
