package org.bindx.chat.tools

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.Charset
import kotlinx.coroutines.CancellationException

/**
 * Open page reads past style, script, and svg without keeping those bytes.
 * Web request and search do not use this reader.
 */
internal object PageBytes {
    const val MAX_WIRE_BYTES = 12 * 1024 * 1024
    const val MAX_CONTENT_BYTES = 512 * 1024

    data class Result(val html: String, val truncated: Boolean, val strippedScriptBytes: Int = 0)

    fun read(
        stream: InputStream,
        cancelled: () -> Boolean,
        charset: Charset,
        maxWireBytes: Int = MAX_WIRE_BYTES,
        maxContentBytes: Int = MAX_CONTENT_BYTES,
    ): Result {
        val content = ByteArrayOutputStream()
        val pending = ArrayList<Byte>(24)
        var wire = 0
        var state = State.NORMAL
        var matched = 0
        var truncated = false
        var scriptBytes = 0
        val buf = ByteArray(8192)
        stream.use { input ->
            while (wire < maxWireBytes && content.size() < maxContentBytes) {
                if (cancelled()) throw CancellationException()
                val n = input.read(buf, 0, minOf(buf.size, maxWireBytes - wire))
                if (n < 0) {
                    if (state == State.NORMAL && pending.isNotEmpty()) {
                        truncated = !write(content, pending, maxContentBytes) || truncated
                        pending.clear()
                    }
                    return Result(String(content.toByteArray(), charset), truncated, scriptBytes)
                }
                var index = 0
                while (index < n && wire < maxWireBytes && content.size() < maxContentBytes) {
                    val byte = buf[index]
                    index++
                    wire++
                    if (state == State.NORMAL) {
                        when (val step = take(byte, pending)) {
                            Step.Keep -> if (!write(content, byte, maxContentBytes)) truncated = true
                            Step.Hold -> Unit
                            Step.Flush -> {
                                if (!write(content, pending, maxContentBytes)) truncated = true
                                pending.clear()
                            }
                            is Step.Skip -> {
                                state = step.state
                                matched = 0
                                pending.clear()
                            }
                        }
                    } else {
                        if (state == State.SCRIPT) scriptBytes++
                        matched = close(state, byte, matched)
                        if (matched < 0) state = State.NORMAL
                    }
                }
                if (truncated || index < n || wire >= maxWireBytes || content.size() >= maxContentBytes) {
                    if (index < n || input.read() >= 0) truncated = true
                    break
                }
            }
        }
        return Result(String(content.toByteArray(), charset), truncated, scriptBytes)
    }

    private sealed class Step {
        data object Keep : Step()
        data object Hold : Step()
        data object Flush : Step()
        data class Skip(val state: State) : Step()
    }

    private enum class State { NORMAL, SCRIPT, STYLE, SVG, COMMENT }

    /** A tag name counts only when the next byte is whitespace, `>`, or `/`. */
    private fun take(byte: Byte, pending: MutableList<Byte>): Step {
        if (pending.isEmpty() && byte != OPEN) return Step.Keep
        pending.add(byte)
        return when (val open = classify(pending)) {
            Open.NEED_MORE -> Step.Hold
            Open.NOT_A_TAG -> Step.Flush
            Open.SCRIPT -> Step.Skip(State.SCRIPT)
            Open.STYLE -> Step.Skip(State.STYLE)
            Open.SVG -> Step.Skip(State.SVG)
            Open.COMMENT -> Step.Skip(State.COMMENT)
        }
    }

    private enum class Open { NEED_MORE, NOT_A_TAG, SCRIPT, STYLE, SVG, COMMENT }

    private fun classify(pending: List<Byte>): Open {
        val rest = StringBuilder(pending.size)
        for (index in 1 until pending.size) {
            rest.append((pending[index].toInt() and 0xFF).toChar().lowercaseChar())
        }
        val text = rest.toString()
        if (text == "!--") return Open.COMMENT
        if (text.length < 3 && "!--".startsWith(text)) return Open.NEED_MORE
        var prefix = false
        for ((name, kind) in TAGS) {
            if (text.length < name.length && name.startsWith(text)) {
                prefix = true
            } else if (text.startsWith(name)) {
                if (text.length == name.length) return Open.NEED_MORE
                val mark = text[name.length]
                return if (mark.isWhitespace() || mark == '>' || mark == '/') kind else Open.NOT_A_TAG
            }
        }
        if (prefix) return Open.NEED_MORE
        return Open.NOT_A_TAG
    }

    private fun close(state: State, byte: Byte, matched: Int): Int {
        val token = when (state) {
            State.SCRIPT -> "</script>"
            State.STYLE -> "</style>"
            State.SVG -> "</svg>"
            State.COMMENT -> "-->"
            State.NORMAL -> return 0
        }
        val char = (byte.toInt() and 0xFF).toChar().lowercaseChar()
        if (char == token[matched]) {
            return if (matched + 1 == token.length) -1 else matched + 1
        }
        return if (char == token[0]) 1 else 0
    }

    private fun write(content: ByteArrayOutputStream, byte: Byte, maxContentBytes: Int): Boolean {
        if (content.size() >= maxContentBytes) return false
        content.write(byte.toInt())
        return true
    }

    private fun write(content: ByteArrayOutputStream, bytes: List<Byte>, maxContentBytes: Int): Boolean {
        for (byte in bytes) {
            if (!write(content, byte, maxContentBytes)) return false
        }
        return true
    }

    private val OPEN = '<'.code.toByte()
    private val TAGS = listOf("script" to Open.SCRIPT, "style" to Open.STYLE, "svg" to Open.SVG)
}
