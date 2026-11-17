package org.bindx.chat.tools

import java.io.IOException

/**
 * One file or folder inside the workspace tree. Paths are resolved by walking
 * [child], so a call cannot leave the root the user picked.
 */
internal interface WorkspaceEntry {
    val name: String
    val isDirectory: Boolean

    fun children(): List<WorkspaceEntry>

    fun child(name: String): WorkspaceEntry?

    /** Byte length when the provider knows it. Zero means unknown. */
    fun byteLength(): Long

    /** At most [maxBytes] of the file. A short array is the whole file. */
    @Throws(IOException::class)
    fun readBytes(maxBytes: Int): ByteArray

    /** Replaces the file text. False when the provider refuses the write. */
    @Throws(IOException::class)
    fun writeText(text: String): Boolean

    fun addFile(name: String): WorkspaceEntry?

    fun addDirectory(name: String): WorkspaceEntry?
}
