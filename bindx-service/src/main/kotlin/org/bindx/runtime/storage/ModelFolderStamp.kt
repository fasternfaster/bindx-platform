package org.bindx.runtime.storage

/** One file or directory name used to notice that a model folder changed. */
internal data class StampNode(
    val name: String,
    val length: Long,
    val children: List<StampNode> = emptyList(),
)

/**
 * One level under each model folder, plus the files inside a `voices` directory.
 * A new voice file must change the stamp. Other nested folders stay out of it.
 */
internal fun stampIncludesChildren(name: String, isDirectory: Boolean, depth: Int): Boolean {
    if (!isDirectory) return false
    if (depth < 1) return true
    return depth == 1 && name.equals("voices", ignoreCase = true)
}

internal fun stampFileTree(file: java.io.File, depth: Int = 0): StampNode {
    val children = if (stampIncludesChildren(file.name, file.isDirectory, depth)) {
        file.listFiles()?.map { stampFileTree(it, depth + 1) }.orEmpty()
    } else {
        emptyList()
    }
    return StampNode(file.name, if (file.isDirectory) 0L else file.length(), children)
}

/** Changes when a name or length in [nodes] changes. Order of [nodes] does not matter. */
internal fun folderListingStamp(nodes: List<StampNode>): Long {
    var stamp = 17L
    for (node in nodes.sortedBy { it.name }) {
        stamp = stamp * 31 + node.name.hashCode()
        stamp = stamp xor node.length
        stamp = stamp * 31 + folderListingStamp(node.children)
    }
    return stamp
}
