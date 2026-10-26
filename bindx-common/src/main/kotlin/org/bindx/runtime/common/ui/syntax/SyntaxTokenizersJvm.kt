package org.bindx.runtime.common.ui.syntax

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight

/**
 * Kotlin / Java tokenizers extracted from SyntaxHighlighter.
 */
internal object SyntaxTokenizersJvm {
    fun tokenizeKotlin(code: String): List<SyntaxHighlightCore.Token> {
        val kw =
            listOf(
                "abstract",
                "actual",
                "annotation",
                "as",
                "break",
                "by",
                "catch",
                "class",
                "companion",
                "const",
                "constructor",
                "continue",
                "crossinline",
                "data",
                "delegate",
                "do",
                "else",
                "enum",
                "expect",
                "external",
                "final",
                "finally",
                "for",
                "fun",
                "get",
                "if",
                "import",
                "in",
                "infix",
                "init",
                "inline",
                "inner",
                "interface",
                "internal",
                "is",
                "it",
                "lateinit",
                "noinline",
                "object",
                "open",
                "operator",
                "out",
                "override",
                "package",
                "private",
                "protected",
                "public",
                "reified",
                "return",
                "sealed",
                "set",
                "super",
                "suspend",
                "tailrec",
                "this",
                "throw",
                "try",
                "typealias",
                "val",
                "var",
                "vararg",
                "when",
                "where",
                "while",
            )
        val types =
            listOf(
                "Any",
                "Boolean",
                "Byte",
                "Char",
                "Double",
                "Float",
                "Int",
                "Long",
                "Nothing",
                "Short",
                "String",
                "Unit",
                "Array",
                "List",
                "Map",
                "Set",
                "MutableList",
                "MutableMap",
                "MutableSet",
                "Pair",
                "Triple",
                "Sequence",
                "Comparable",
            )
        val t = mutableListOf<SyntaxHighlightCore.Token>()
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.cBlockComment, code, SpanStyle(color = SyntaxHighlightCore.COMMENT, fontStyle = FontStyle.Italic))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.cLineComment, code, SpanStyle(color = SyntaxHighlightCore.COMMENT, fontStyle = FontStyle.Italic))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.triDqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.dqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.sqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.annotPat, code, SpanStyle(color = SyntaxHighlightCore.ANNOTATION))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.kwPat(kw), code, SpanStyle(color = SyntaxHighlightCore.KEYWORD, fontWeight = FontWeight.Bold))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.typPat(types), code, SpanStyle(color = SyntaxHighlightCore.TYPE))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.boolLit, code, SpanStyle(color = SyntaxHighlightCore.CONSTANT))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.nullLit, code, SpanStyle(color = SyntaxHighlightCore.CONSTANT))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.numLit, code, SpanStyle(color = SyntaxHighlightCore.NUMBER))
        t += SyntaxHighlightCore.matchAllGroup(SyntaxHighlightCore.funcCall, code, 1, SpanStyle(color = SyntaxHighlightCore.FUNCTION))
        return t
    }

    fun tokenizeJava(code: String): List<SyntaxHighlightCore.Token> {
        val kw =
            listOf(
                "abstract",
                "assert",
                "break",
                "case",
                "catch",
                "class",
                "continue",
                "default",
                "do",
                "else",
                "enum",
                "extends",
                "final",
                "finally",
                "for",
                "if",
                "implements",
                "import",
                "instanceof",
                "interface",
                "native",
                "new",
                "package",
                "private",
                "protected",
                "public",
                "return",
                "static",
                "strictfp",
                "super",
                "switch",
                "synchronized",
                "this",
                "throw",
                "throws",
                "transient",
                "try",
                "void",
                "volatile",
                "while",
                "var",
                "yield",
                "record",
                "sealed",
                "permits",
            )
        val types =
            listOf(
                "boolean",
                "byte",
                "char",
                "double",
                "float",
                "int",
                "long",
                "short",
                "String",
                "Integer",
                "Boolean",
                "Double",
                "Float",
                "Long",
                "Short",
                "Object",
                "Class",
                "List",
                "Map",
                "Set",
                "ArrayList",
                "HashMap",
                "Optional",
            )
        val t = mutableListOf<SyntaxHighlightCore.Token>()
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.cBlockComment, code, SpanStyle(color = SyntaxHighlightCore.COMMENT, fontStyle = FontStyle.Italic))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.cLineComment, code, SpanStyle(color = SyntaxHighlightCore.COMMENT, fontStyle = FontStyle.Italic))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.dqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.sqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.annotPat, code, SpanStyle(color = SyntaxHighlightCore.ANNOTATION))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.kwPat(kw), code, SpanStyle(color = SyntaxHighlightCore.KEYWORD, fontWeight = FontWeight.Bold))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.typPat(types), code, SpanStyle(color = SyntaxHighlightCore.TYPE))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.boolLit, code, SpanStyle(color = SyntaxHighlightCore.CONSTANT))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.nullLit, code, SpanStyle(color = SyntaxHighlightCore.CONSTANT))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.numLit, code, SpanStyle(color = SyntaxHighlightCore.NUMBER))
        t += SyntaxHighlightCore.matchAllGroup(SyntaxHighlightCore.funcCall, code, 1, SpanStyle(color = SyntaxHighlightCore.FUNCTION))
        return t
    }
}
