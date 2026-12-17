package org.bindx.runtime.common.ui.syntax

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle

/**
 * Shared palette, token type, and regex match helpers for [SyntaxHighlighter].
 */
internal object SyntaxHighlightCore {
    // VS Code Dark+ inspired palette
    val KEYWORD = Color(0xFFC586C0) // Purple-pink (control flow)
    val TYPE = Color(0xFF4EC9B0) // Teal (types/classes)
    val STRING = Color(0xFFCE9178) // Orange-brown
    val NUMBER = Color(0xFFB5CEA8) // Light green
    val COMMENT = Color(0xFF6A9955) // Green
    val FUNCTION = Color(0xFFDCDCAA) // Yellow
    val CONSTANT = Color(0xFF4FC1FF) // Light blue
    val PROPERTY = Color(0xFF9CDCFE) // Light blue
    val TAG = Color(0xFF569CD6) // Blue (HTML tags)
    val ATTR_NAME = Color(0xFF9CDCFE) // Light blue (HTML attrs)
    val ANNOTATION = Color(0xFFDCDCAA) // Yellow
    val PUNCTUATION = Color(0xFF808080) // Gray
    val DEFAULT = Color(0xFFD4D4D4) // Default text

    // VS Code Light+ / GitHub Light high-contrast equivalents
    val DEFAULT_LIGHT = Color(0xFF1F2328)
    private val LIGHT_MAP = mapOf(
        KEYWORD to Color(0xFFAF00DB),
        TYPE to Color(0xFF267F99),
        STRING to Color(0xFFA31515),
        NUMBER to Color(0xFF098658),
        COMMENT to Color(0xFF008000),
        FUNCTION to Color(0xFF795E26),
        CONSTANT to Color(0xFF0070C1),
        PROPERTY to Color(0xFF001080),
        TAG to Color(0xFF800000),
        PUNCTUATION to Color(0xFF57606A),
        DEFAULT to DEFAULT_LIGHT,
    )

    fun mapToLight(color: Color): Color = LIGHT_MAP[color] ?: color

    data class Token(
        val start: Int,
        val end: Int,
        val style: SpanStyle,
    )

    fun matchAll(
        pattern: Regex,
        code: String,
        style: SpanStyle,
    ): List<Token> = pattern
        .findAll(code)
        .map { match ->
            Token(match.range.first, match.range.last + 1, style)
        }.toList()

    fun matchAllGroup(
        pattern: Regex,
        code: String,
        group: Int,
        style: SpanStyle,
    ): List<Token> {
        return pattern
            .findAll(code)
            .mapNotNull { match ->
                val g = match.groups[group] ?: return@mapNotNull null
                Token(g.range.first, g.range.last + 1, style)
            }.toList()
    }

    // Common patterns
    val cLineComment = Regex("//[^\n]*")
    val cBlockComment = Regex("/\\*[\\s\\S]*?\\*/")
    val hashComment = Regex("#[^\n]*")
    val dqString = Regex("\"(?:[^\"\\\\]|\\\\.)*\"")
    val sqString = Regex("'(?:[^'\\\\]|\\\\.)*'")
    val triDqString = Regex("\"\"\"[\\s\\S]*?\"\"\"")
    val triSqString = Regex("'''[\\s\\S]*?'''")
    val btString = Regex("`(?:[^`\\\\]|\\\\.)*`")
    val numLit = Regex("\\b(?:0[xXbBoO][0-9a-fA-F_]+|\\d[\\d_]*\\.?[\\d_]*(?:[eE][+-]?\\d+)?[fFdDlLuU]?)\\b")
    val boolLit = Regex("\\b(?:true|false)\\b")
    val nullLit = Regex("\\b(?:null|nil|None|undefined|NaN)\\b")
    val annotPat = Regex("@\\w+")
    val funcCall = Regex("\\b([a-zA-Z_]\\w*)\\s*\\(")

    fun kwPat(kw: List<String>): Regex = Regex("\\b(?:${kw.joinToString("|") { Regex.escape(it) }})\\b")

    fun typPat(types: List<String>): Regex = Regex("\\b(?:${types.joinToString("|") { Regex.escape(it) }})\\b")
}
