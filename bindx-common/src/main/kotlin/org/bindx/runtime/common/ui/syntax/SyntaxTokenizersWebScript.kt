package org.bindx.runtime.common.ui.syntax

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight

/**
 * Python / JS / TS tokenizers extracted from SyntaxHighlighter.
 */
internal object SyntaxTokenizersWebScript {
    fun tokenizePython(code: String): List<SyntaxHighlightCore.Token> {
        val kw =
            listOf(
                "and",
                "as",
                "assert",
                "async",
                "await",
                "break",
                "class",
                "continue",
                "def",
                "del",
                "elif",
                "else",
                "except",
                "finally",
                "for",
                "from",
                "global",
                "if",
                "import",
                "in",
                "is",
                "lambda",
                "nonlocal",
                "not",
                "or",
                "pass",
                "raise",
                "return",
                "try",
                "while",
                "with",
                "yield",
            )
        val builtins =
            listOf(
                "print",
                "range",
                "len",
                "int",
                "str",
                "float",
                "bool",
                "list",
                "dict",
                "set",
                "tuple",
                "type",
                "isinstance",
                "enumerate",
                "zip",
                "map",
                "filter",
                "sorted",
                "reversed",
                "open",
                "input",
                "super",
                "property",
                "staticmethod",
                "classmethod",
                "abs",
                "all",
                "any",
                "bin",
                "hex",
                "oct",
                "ord",
                "chr",
                "round",
                "min",
                "max",
                "sum",
            )
        val t = mutableListOf<SyntaxHighlightCore.Token>()
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.hashComment, code, SpanStyle(color = SyntaxHighlightCore.COMMENT, fontStyle = FontStyle.Italic))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.triDqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.triSqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.dqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.sqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(Regex("\\b(?:self|cls)\\b"), code, SpanStyle(color = SyntaxHighlightCore.CONSTANT, fontStyle = FontStyle.Italic))
        t += SyntaxHighlightCore.matchAll(Regex("@[\\w.]+"), code, SpanStyle(color = SyntaxHighlightCore.ANNOTATION))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.kwPat(kw), code, SpanStyle(color = SyntaxHighlightCore.KEYWORD, fontWeight = FontWeight.Bold))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.kwPat(builtins), code, SpanStyle(color = SyntaxHighlightCore.FUNCTION))
        t += SyntaxHighlightCore.matchAll(Regex("\\b(?:True|False)\\b"), code, SpanStyle(color = SyntaxHighlightCore.CONSTANT))
        t += SyntaxHighlightCore.matchAll(Regex("\\bNone\\b"), code, SpanStyle(color = SyntaxHighlightCore.CONSTANT))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.numLit, code, SpanStyle(color = SyntaxHighlightCore.NUMBER))
        t += SyntaxHighlightCore.matchAllGroup(SyntaxHighlightCore.funcCall, code, 1, SpanStyle(color = SyntaxHighlightCore.FUNCTION))
        return t
    }

    fun tokenizeJavaScript(code: String): List<SyntaxHighlightCore.Token> {
        val kw =
            listOf(
                "async",
                "await",
                "break",
                "case",
                "catch",
                "class",
                "const",
                "continue",
                "debugger",
                "default",
                "delete",
                "do",
                "else",
                "export",
                "extends",
                "finally",
                "for",
                "from",
                "function",
                "if",
                "import",
                "in",
                "instanceof",
                "let",
                "new",
                "of",
                "return",
                "static",
                "super",
                "switch",
                "this",
                "throw",
                "try",
                "typeof",
                "var",
                "void",
                "while",
                "with",
                "yield",
            )
        val builtins =
            listOf(
                "console",
                "window",
                "document",
                "Promise",
                "Array",
                "Object",
                "Map",
                "Set",
                "JSON",
                "Math",
                "Date",
                "RegExp",
                "Error",
                "Symbol",
                "WeakMap",
                "WeakSet",
                "parseInt",
                "parseFloat",
                "isNaN",
                "isFinite",
                "setTimeout",
                "setInterval",
                "fetch",
                "require",
            )
        val t = mutableListOf<SyntaxHighlightCore.Token>()
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.cBlockComment, code, SpanStyle(color = SyntaxHighlightCore.COMMENT, fontStyle = FontStyle.Italic))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.cLineComment, code, SpanStyle(color = SyntaxHighlightCore.COMMENT, fontStyle = FontStyle.Italic))
        t += SyntaxHighlightCore.matchAll(Regex("`(?:[^`\\\\]|\\\\.|\\$\\{[^}]*\\})*`"), code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.dqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.sqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.kwPat(kw), code, SpanStyle(color = SyntaxHighlightCore.KEYWORD, fontWeight = FontWeight.Bold))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.kwPat(builtins), code, SpanStyle(color = SyntaxHighlightCore.TYPE))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.boolLit, code, SpanStyle(color = SyntaxHighlightCore.CONSTANT))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.nullLit, code, SpanStyle(color = SyntaxHighlightCore.CONSTANT))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.numLit, code, SpanStyle(color = SyntaxHighlightCore.NUMBER))
        t += SyntaxHighlightCore.matchAll(Regex("=>"), code, SpanStyle(color = SyntaxHighlightCore.KEYWORD))
        t += SyntaxHighlightCore.matchAllGroup(SyntaxHighlightCore.funcCall, code, 1, SpanStyle(color = SyntaxHighlightCore.FUNCTION))
        return t
    }

    fun tokenizeTypeScript(code: String): List<SyntaxHighlightCore.Token> {
        val t = tokenizeJavaScript(code).toMutableList()
        val tsKw =
            listOf(
                "type",
                "interface",
                "enum",
                "namespace",
                "module",
                "declare",
                "abstract",
                "implements",
                "readonly",
                "keyof",
                "infer",
                "as",
                "is",
                "satisfies",
            )
        val tsTypes =
            listOf(
                "string",
                "number",
                "boolean",
                "any",
                "void",
                "never",
                "unknown",
                "undefined",
                "null",
                "bigint",
                "symbol",
                "object",
                "Record",
                "Partial",
                "Required",
                "Pick",
                "Omit",
                "Exclude",
                "Extract",
                "NonNullable",
                "ReturnType",
            )
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.kwPat(tsKw), code, SpanStyle(color = SyntaxHighlightCore.KEYWORD, fontWeight = FontWeight.Bold))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.typPat(tsTypes), code, SpanStyle(color = SyntaxHighlightCore.TYPE))
        return t
    }
}
