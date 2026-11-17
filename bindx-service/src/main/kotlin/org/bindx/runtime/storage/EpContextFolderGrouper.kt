package org.bindx.runtime.storage

/**
 * EPContext image-model folders: a `kind.txt` naming the pipeline at the folder root and one
 * subfolder per NPU graph, each with `model.onnx` (+ `model.bin`). One catalog model per folder;
 * the graph files are its components, never models of their own. The catalog URI is the folder,
 * which the worker opens as the model directory.
 */
internal data class EpContextFolderInfo(
    val dirKey: String,
    val folderName: String,
    val kind: String,
    val directoryUri: String,
    val totalSize: Long,
    val missing: List<String>,
    val componentUris: Set<String>,
) {
    val complete: Boolean get() = missing.isEmpty()
}

internal object EpContextFolderGrouper {
    const val KIND_FILE = "kind.txt"
    const val KIND_INPAINT = "inpaint"

    /** Graph subfolders each kind needs. */
    private val requiredGraphs = mapOf(
        KIND_INPAINT to listOf("text_encoder_npu", "vae_encoder_npu", "unet", "vae_decoder_npu"),
    )

    fun group(scannedFiles: List<ScannedFile>): Map<String, EpContextFolderInfo> {
        val out = mutableMapOf<String, EpContextFolderInfo>()
        for (kindFile in scannedFiles.filter { it.name == KIND_FILE && it.dirKey.isNotBlank() }) {
            val kind = try {
                kindFile.openStream()?.use { it.readBytes().decodeToString().trim().lowercase() }
            } catch (_: Exception) {
                null
            } ?: continue
            val graphs = requiredGraphs[kind] ?: continue
            val root = kindFile.dirKey
            val inside = scannedFiles.filter { it.dirKey == root || it.dirKey.startsWith("$root/") }
            val missing = graphs.filter { g -> inside.none { it.dirKey == "$root/$g" && it.name == "model.onnx" } }
                .map { "$it/model.onnx" }
            val info = EpContextFolderInfo(
                dirKey = root,
                folderName = root.substringAfterLast('/'),
                kind = kind,
                directoryUri = ModelFolderUris.parentDirectoryUri(kindFile.uriString),
                totalSize = inside.sumOf { it.length },
                missing = missing,
                componentUris = inside.map { it.uriString }.toSet(),
            )
            out[root] = info
            android.util.Log.i(
                "SafModelLoader",
                "EPContext folder dirKey=$root kind=$kind complete=${info.complete} missing=$missing size=${info.totalSize}",
            )
        }
        return out
    }
}
