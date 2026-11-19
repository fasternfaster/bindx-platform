package org.bindx.chat.tools

/** What a clipboard read found. An image clip is [NotText]. */
internal sealed class ClipboardRead {
    data class Text(val value: String) : ClipboardRead()
    data object Empty : ClipboardRead()
    data object NotText : ClipboardRead()
    data object Unavailable : ClipboardRead()
}

/** The system clipboard. Tests pass a fake. The app uses [AndroidClipboard]. */
internal interface ClipboardPort {
    fun read(): ClipboardRead
    fun write(text: String): Boolean

    companion object {
        val NONE: ClipboardPort = object : ClipboardPort {
            override fun read(): ClipboardRead = ClipboardRead.Unavailable
            override fun write(text: String): Boolean = false
        }
    }
}

/** Read and write the plain text on the system clipboard. */
internal object ClipboardTool {
    const val EMPTY = "The clipboard is empty."
    const val NOT_TEXT = "The clipboard does not hold text."
    const val UNAVAILABLE = "The clipboard could not be read."
    const val WRITE_FAILED = "The clipboard could not be changed."
    const val NEEDS_TEXT = "Clipboard write needs text."

    fun textOf(arguments: String): String {
        val field = SpokeToolRunner.stringField(arguments, "text")
        if (field != null) return field
        val trimmed = arguments.trim()
        if (trimmed.startsWith("{")) return ""
        return trimmed
    }

    fun read(port: ClipboardPort, maxChars: Int): ToolRun {
        val cap = maxChars.coerceAtLeast(1)
        return when (val clip = port.read()) {
            is ClipboardRead.Text -> ToolRun(clipTo(clip.value, cap), error = false)
            ClipboardRead.Empty -> ToolRun(EMPTY, error = false)
            ClipboardRead.NotText -> ToolRun(NOT_TEXT, error = false)
            ClipboardRead.Unavailable -> ToolRun(UNAVAILABLE, error = true)
        }
    }

    fun write(port: ClipboardPort, arguments: String, maxChars: Int): ToolRun {
        val text = textOf(arguments)
        if (text.isEmpty()) return ToolRun(NEEDS_TEXT, error = true)
        val cap = maxChars.coerceAtLeast(1)
        val cut = text.length > cap
        val body = if (cut) text.take(cap) else text
        if (!port.write(body)) return ToolRun(WRITE_FAILED, error = true)
        val note = if (cut) " Cut to $cap characters." else ""
        return ToolRun("Copied to the clipboard.$note", error = false)
    }

    private fun clipTo(text: String, cap: Int): String {
        if (text.length <= cap) return text
        return text.take(cap) + "\nCut to $cap characters."
    }
}
