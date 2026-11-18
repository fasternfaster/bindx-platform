package org.bindx.chat.tools

import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject

/** One text file copied into the scratch. The path is relative. There is no URI. */
internal data class ScratchFile(val path: String, val text: String)

/**
 * What the interpreter receives. File bytes are already copied. A SAF URI is never a field.
 */
internal data class CodeJob(
    val language: String,
    val code: String,
    val files: List<ScratchFile>,
    val outputCap: Int = CodeLimits.OUTPUT_CAP,
) {
    fun encode(): String {
        val filesJson = JSONArray()
        files.forEach { file ->
            filesJson.put(JSONObject().put("path", file.path).put("text", file.text))
        }
        return JSONObject()
            .put("language", language)
            .put("code", code)
            .put("files", filesJson)
            .put("outputCap", outputCap)
            .toString()
    }

    companion object {
        const val JAVASCRIPT = "javascript"
        const val PYTHON = "python"

        fun decode(raw: String): CodeJob? {
            val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return null
            if (obj.has("uri")) return null
            val language = obj.optString("language")
            if (language != JAVASCRIPT && language != PYTHON) return null
            val code = obj.optString("code")
            if (code.length > CodeLimits.SOURCE_CAP) return null
            val filesJson = obj.optJSONArray("files") ?: JSONArray()
            if (filesJson.length() > CodeLimits.MAX_FILES) return null
            val files = ArrayList<ScratchFile>()
            for (i in 0 until filesJson.length()) {
                val file = filesJson.optJSONObject(i) ?: return null
                val path = file.optString("path")
                if (WorkspacePaths.segments(path).isNullOrEmpty()) return null
                val text = file.optString("text")
                if (text.length > CodeLimits.FILE_CAP || text.contains('\u0000')) return null
                files.add(ScratchFile(path, text))
            }
            val requested = if (obj.has("outputCap")) obj.optInt("outputCap") else CodeLimits.OUTPUT_CAP
            return CodeJob(language, code, files, ResultCaps.clampText(requested))
        }
    }
}

internal sealed class PreparedCode {
    data class Ready(val job: CodeJob, val notes: List<String>) : PreparedCode()
    data class Failed(val run: ToolRun) : PreparedCode()
}

internal object CodeJobs {
    fun prepare(language: String, arguments: String, workspace: WorkspaceEntry?): PreparedCode {
        val code = SpokeToolRunner.stringField(arguments, "code")?.trim().orEmpty()
        if (code.isEmpty()) return fail("Say which program to run.")
        if (code.length > CodeLimits.SOURCE_CAP) {
            return fail("The program is longer than ${CodeLimits.SOURCE_CAP} characters.")
        }
        val paths = filePaths(arguments) ?: return fail("Files must be a list of paths.")
        if (paths.size > CodeLimits.MAX_FILES) {
            return fail("At most ${CodeLimits.MAX_FILES} files can be copied.")
        }
        if (paths.isNotEmpty() && workspace == null) return fail(WorkspaceTools.NO_FOLDER)
        val files = ArrayList<ScratchFile>()
        val notes = ArrayList<String>()
        for (path in paths) {
            val segments = WorkspacePaths.segments(path)
            if (segments.isNullOrEmpty()) return fail(WorkspaceTools.LEAVES)
            val entry = walk(workspace, segments) ?: return fail("That file is not in the workspace.")
            if (entry.isDirectory) return fail("That path is a folder.")
            val copied = readText(entry) ?: return fail("Could not read the workspace.")
            when (copied) {
                is Copied.Binary -> return fail("That file is not text.")
                is Copied.Text -> {
                    files.add(ScratchFile(segments.joinToString("/"), copied.text))
                    if (copied.cut) {
                        notes.add("${segments.joinToString("/")} was cut to ${CodeLimits.FILE_CAP} characters.")
                    }
                }
            }
        }
        return PreparedCode.Ready(CodeJob(language, code, files), notes)
    }

    private fun filePaths(arguments: String): List<String>? {
        val trimmed = arguments.trim()
        if (!trimmed.startsWith("{")) return emptyList()
        val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return emptyList()
        if (!obj.has("files") || obj.isNull("files")) return emptyList()
        val array = obj.optJSONArray("files") ?: return null
        return List(array.length()) { index -> array.optString(index) }
    }

    private fun walk(root: WorkspaceEntry?, segments: List<String>): WorkspaceEntry? {
        var current = root ?: return null
        for (part in segments) {
            current = current.child(part) ?: return null
        }
        return current
    }

    private fun readText(entry: WorkspaceEntry): Copied? = try {
        val bytes = entry.readBytes(WorkspaceTools.READ_BYTES)
        if (bytes.any { it == 0.toByte() }) {
            Copied.Binary
        } else {
            val text = bytes.toString(Charsets.UTF_8)
            if (text.length > CodeLimits.FILE_CAP) {
                Copied.Text(text.take(CodeLimits.FILE_CAP), cut = true)
            } else {
                Copied.Text(text, cut = false)
            }
        }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    private fun fail(message: String) = PreparedCode.Failed(ToolRun(message, error = true))

    private sealed class Copied {
        data class Text(val text: String, val cut: Boolean) : Copied()
        data object Binary : Copied()
    }
}
