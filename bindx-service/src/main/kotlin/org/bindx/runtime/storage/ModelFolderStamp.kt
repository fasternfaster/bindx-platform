package org.bindx.runtime.storage

/** One file or directory name used to notice that a model folder changed. */
internal data class StampNode(
    val name: String,
    val length: Long,
    val children: List<StampNode> = emptyList(),
)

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
