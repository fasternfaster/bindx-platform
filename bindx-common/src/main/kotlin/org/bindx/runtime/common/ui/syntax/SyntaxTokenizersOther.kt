package org.bindx.runtime.common.ui.syntax

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight

/**
 * Swift / Ruby / PHP / generic tokenizers extracted from SyntaxHighlighter.
 */
internal object SyntaxTokenizersOther {
    fun tokenizeSwift(code: String): List<SyntaxHighlightCore.Token> {
        val kw =
            listOf(
                "as",
                "break",
                "case",
                "catch",
                "class",
                "continue",
                "default",
                "defer",
                "do",
                "else",
                "enum",
                "extension",
                "fallthrough",
                "for",
                "func",
                "guard",
                "if",
                "import",
                "in",
                "init",
                "inout",
                "is",
                "let",
                "operator",
                "private",
                "protocol",
                "public",
                "repeat",
                "return",
                "self",
                "Self",
                "static",
                "struct",
                "switch",
                "throw",
                "throws",
                "try",
                "typealias",
                "var",
                "where",
                "while",
                "async",
                "await",
                "actor",
                "some",
                "any",
                "weak",
                "unowned",
                "lazy",
                "mutating",
                "override",
                "required",
                "final",
                "internal",
                "open",
                "fileprivate",
            )
        val types =
            listOf(
                "Int",
                "Double",
                "Float",
                "Bool",
                "String",
                "Character",
                "Array",
                "Dictionary",
                "Set",
                "Optional",
                "Any",
                "AnyObject",
                "Void",
                "Never",
                "Error",
                "Codable",
                "Hashable",
                "Equatable",
                "View",
            )
        val t = mutableListOf<SyntaxHighlightCore.Token>()
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.cBlockComment, code, SpanStyle(color = SyntaxHighlightCore.COMMENT, fontStyle = FontStyle.Italic))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.cLineComment, code, SpanStyle(color = SyntaxHighlightCore.COMMENT, fontStyle = FontStyle.Italic))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.triDqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.dqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.annotPat, code, SpanStyle(color = SyntaxHighlightCore.ANNOTATION))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.kwPat(kw), code, SpanStyle(color = SyntaxHighlightCore.KEYWORD, fontWeight = FontWeight.Bold))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.typPat(types), code, SpanStyle(color = SyntaxHighlightCore.TYPE))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.boolLit, code, SpanStyle(color = SyntaxHighlightCore.CONSTANT))
        t += SyntaxHighlightCore.matchAll(Regex("\\bnil\\b"), code, SpanStyle(color = SyntaxHighlightCore.CONSTANT))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.numLit, code, SpanStyle(color = SyntaxHighlightCore.NUMBER))
        t += SyntaxHighlightCore.matchAllGroup(SyntaxHighlightCore.funcCall, code, 1, SpanStyle(color = SyntaxHighlightCore.FUNCTION))
        return t
    }

    fun tokenizeRuby(code: String): List<SyntaxHighlightCore.Token> {
        val kw =
            listOf(
                "alias",
                "and",
                "begin",
                "break",
                "case",
                "class",
                "def",
                "do",
                "else",
                "elsif",
                "end",
                "ensure",
                "for",
                "if",
                "in",
                "module",
                "next",
                "nil",
                "not",
                "or",
                "redo",
                "rescue",
                "retry",
                "return",
                "self",
                "super",
                "then",
                "unless",
                "until",
                "when",
                "while",
                "yield",
                "require",
                "include",
                "extend",
                "raise",
                "puts",
                "print",
            )
        val t = mutableListOf<SyntaxHighlightCore.Token>()
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.hashComment, code, SpanStyle(color = SyntaxHighlightCore.COMMENT, fontStyle = FontStyle.Italic))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.dqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.sqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(Regex(":\\w+"), code, SpanStyle(color = SyntaxHighlightCore.CONSTANT))
        t += SyntaxHighlightCore.matchAll(Regex("@\\w+"), code, SpanStyle(color = SyntaxHighlightCore.PROPERTY))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.kwPat(kw), code, SpanStyle(color = SyntaxHighlightCore.KEYWORD, fontWeight = FontWeight.Bold))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.boolLit, code, SpanStyle(color = SyntaxHighlightCore.CONSTANT))
        t += SyntaxHighlightCore.matchAll(Regex("\\bnil\\b"), code, SpanStyle(color = SyntaxHighlightCore.CONSTANT))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.numLit, code, SpanStyle(color = SyntaxHighlightCore.NUMBER))
        t += SyntaxHighlightCore.matchAllGroup(SyntaxHighlightCore.funcCall, code, 1, SpanStyle(color = SyntaxHighlightCore.FUNCTION))
        return t
    }

    fun tokenizePhp(code: String): List<SyntaxHighlightCore.Token> {
        val kw =
            listOf(
                "abstract",
                "and",
                "as",
                "break",
                "case",
                "catch",
                "class",
                "const",
                "continue",
                "default",
                "do",
                "else",
                "elseif",
                "extends",
                "final",
                "finally",
                "fn",
                "for",
                "foreach",
                "function",
                "if",
                "implements",
                "include",
                "instanceof",
                "interface",
                "match",
                "namespace",
                "new",
                "or",
                "private",
                "protected",
                "public",
                "readonly",
                "require",
                "return",
                "static",
                "switch",
                "throw",
                "trait",
                "try",
                "use",
                "var",
                "while",
                "yield",
                "echo",
                "print",
            )
        val t = mutableListOf<SyntaxHighlightCore.Token>()
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.cBlockComment, code, SpanStyle(color = SyntaxHighlightCore.COMMENT, fontStyle = FontStyle.Italic))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.cLineComment, code, SpanStyle(color = SyntaxHighlightCore.COMMENT, fontStyle = FontStyle.Italic))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.hashComment, code, SpanStyle(color = SyntaxHighlightCore.COMMENT, fontStyle = FontStyle.Italic))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.dqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.sqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(Regex("\\$\\w+"), code, SpanStyle(color = SyntaxHighlightCore.PROPERTY))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.kwPat(kw), code, SpanStyle(color = SyntaxHighlightCore.KEYWORD, fontWeight = FontWeight.Bold))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.boolLit, code, SpanStyle(color = SyntaxHighlightCore.CONSTANT))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.nullLit, code, SpanStyle(color = SyntaxHighlightCore.CONSTANT))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.numLit, code, SpanStyle(color = SyntaxHighlightCore.NUMBER))
        t += SyntaxHighlightCore.matchAllGroup(SyntaxHighlightCore.funcCall, code, 1, SpanStyle(color = SyntaxHighlightCore.FUNCTION))
        return t
    }

    fun tokenizeGeneric(code: String): List<SyntaxHighlightCore.Token> {
        val t = mutableListOf<SyntaxHighlightCore.Token>()
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.cBlockComment, code, SpanStyle(color = SyntaxHighlightCore.COMMENT, fontStyle = FontStyle.Italic))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.cLineComment, code, SpanStyle(color = SyntaxHighlightCore.COMMENT, fontStyle = FontStyle.Italic))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.hashComment, code, SpanStyle(color = SyntaxHighlightCore.COMMENT, fontStyle = FontStyle.Italic))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.dqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.sqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.btString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.numLit, code, SpanStyle(color = SyntaxHighlightCore.NUMBER))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.boolLit, code, SpanStyle(color = SyntaxHighlightCore.CONSTANT))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.nullLit, code, SpanStyle(color = SyntaxHighlightCore.CONSTANT))
        t += SyntaxHighlightCore.matchAllGroup(SyntaxHighlightCore.funcCall, code, 1, SpanStyle(color = SyntaxHighlightCore.FUNCTION))
        return t
    }
}
