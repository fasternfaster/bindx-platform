package org.bindx.runtime.common.ui.syntax

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight

/**
 * SQL / Bash / HTML / CSS / JSON / YAML tokenizers extracted from SyntaxHighlighter.
 */
internal object SyntaxTokenizersMarkup {
    fun tokenizeSql(code: String): List<SyntaxHighlightCore.Token> {
        val kw =
            listOf(
                "SELECT",
                "FROM",
                "WHERE",
                "AND",
                "OR",
                "NOT",
                "INSERT",
                "INTO",
                "VALUES",
                "UPDATE",
                "SET",
                "DELETE",
                "CREATE",
                "TABLE",
                "DROP",
                "ALTER",
                "ADD",
                "JOIN",
                "INNER",
                "LEFT",
                "RIGHT",
                "OUTER",
                "ON",
                "AS",
                "IN",
                "BETWEEN",
                "LIKE",
                "IS",
                "NULL",
                "ORDER",
                "BY",
                "GROUP",
                "HAVING",
                "LIMIT",
                "OFFSET",
                "UNION",
                "ALL",
                "DISTINCT",
                "EXISTS",
                "CASE",
                "WHEN",
                "THEN",
                "ELSE",
                "END",
                "PRIMARY",
                "KEY",
                "FOREIGN",
                "REFERENCES",
                "UNIQUE",
                "INDEX",
                "VIEW",
                "WITH",
                "RETURNING",
                "select",
                "from",
                "where",
                "and",
                "or",
                "not",
                "insert",
                "into",
                "values",
                "update",
                "set",
                "delete",
                "create",
                "table",
                "drop",
                "alter",
                "join",
                "on",
                "as",
                "in",
                "between",
                "like",
                "is",
                "null",
                "order",
                "by",
                "group",
                "having",
                "limit",
                "union",
                "all",
                "distinct",
                "exists",
                "case",
                "when",
                "then",
                "else",
                "end",
            )
        val t = mutableListOf<SyntaxHighlightCore.Token>()
        t += SyntaxHighlightCore.matchAll(Regex("--[^\n]*"), code, SpanStyle(color = SyntaxHighlightCore.COMMENT, fontStyle = FontStyle.Italic))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.cBlockComment, code, SpanStyle(color = SyntaxHighlightCore.COMMENT, fontStyle = FontStyle.Italic))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.sqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.dqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.kwPat(kw), code, SpanStyle(color = SyntaxHighlightCore.KEYWORD, fontWeight = FontWeight.Bold))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.numLit, code, SpanStyle(color = SyntaxHighlightCore.NUMBER))
        return t
    }

    fun tokenizeBash(code: String): List<SyntaxHighlightCore.Token> {
        val kw =
            listOf(
                "if",
                "then",
                "else",
                "elif",
                "fi",
                "for",
                "while",
                "do",
                "done",
                "in",
                "case",
                "esac",
                "function",
                "return",
                "local",
                "declare",
                "export",
                "readonly",
                "unset",
                "shift",
                "exit",
                "break",
                "continue",
                "source",
                "select",
                "until",
                "trap",
            )
        val builtins =
            listOf(
                "echo",
                "printf",
                "read",
                "cd",
                "pwd",
                "ls",
                "cp",
                "mv",
                "rm",
                "mkdir",
                "cat",
                "grep",
                "sed",
                "awk",
                "find",
                "sort",
                "uniq",
                "wc",
                "head",
                "tail",
                "cut",
                "tr",
                "tee",
                "xargs",
                "chmod",
                "chown",
                "curl",
                "wget",
                "tar",
                "ssh",
                "git",
                "docker",
                "npm",
                "pip",
                "python",
                "node",
                "adb",
                "test",
            )
        val t = mutableListOf<SyntaxHighlightCore.Token>()
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.hashComment, code, SpanStyle(color = SyntaxHighlightCore.COMMENT, fontStyle = FontStyle.Italic))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.dqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.sqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(Regex("\\$\\{?\\w+\\}?"), code, SpanStyle(color = SyntaxHighlightCore.PROPERTY))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.kwPat(kw), code, SpanStyle(color = SyntaxHighlightCore.KEYWORD, fontWeight = FontWeight.Bold))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.kwPat(builtins), code, SpanStyle(color = SyntaxHighlightCore.FUNCTION))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.numLit, code, SpanStyle(color = SyntaxHighlightCore.NUMBER))
        return t
    }

    fun tokenizeHtml(code: String): List<SyntaxHighlightCore.Token> {
        val t = mutableListOf<SyntaxHighlightCore.Token>()
        t += SyntaxHighlightCore.matchAll(Regex("<!--[\\s\\S]*?-->"), code, SpanStyle(color = SyntaxHighlightCore.COMMENT, fontStyle = FontStyle.Italic))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.dqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.sqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(Regex("</?\\w+"), code, SpanStyle(color = SyntaxHighlightCore.TAG, fontWeight = FontWeight.Bold))
        t += SyntaxHighlightCore.matchAll(Regex("/?>"), code, SpanStyle(color = SyntaxHighlightCore.TAG))
        t += SyntaxHighlightCore.matchAll(Regex("\\b\\w+(?==)"), code, SpanStyle(color = SyntaxHighlightCore.ATTR_NAME))
        t += SyntaxHighlightCore.matchAll(Regex("&\\w+;"), code, SpanStyle(color = SyntaxHighlightCore.CONSTANT))
        return t
    }

    fun tokenizeXml(code: String): List<SyntaxHighlightCore.Token> = tokenizeHtml(code)

    fun tokenizeCss(code: String): List<SyntaxHighlightCore.Token> {
        val t = mutableListOf<SyntaxHighlightCore.Token>()
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.cBlockComment, code, SpanStyle(color = SyntaxHighlightCore.COMMENT, fontStyle = FontStyle.Italic))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.dqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.sqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(Regex("[.#]\\w[\\w-]*"), code, SpanStyle(color = SyntaxHighlightCore.TYPE))
        t += SyntaxHighlightCore.matchAll(Regex("@\\w+"), code, SpanStyle(color = SyntaxHighlightCore.KEYWORD))
        t += SyntaxHighlightCore.matchAll(Regex("[\\w-]+(?=\\s*:)"), code, SpanStyle(color = SyntaxHighlightCore.PROPERTY))
        t += SyntaxHighlightCore.matchAll(Regex("#[0-9a-fA-F]{3,8}\\b"), code, SpanStyle(color = SyntaxHighlightCore.NUMBER))
        t += SyntaxHighlightCore.matchAll(Regex("\\b\\d+\\.?\\d*(?:px|em|rem|%|vh|vw|deg|s|ms|fr)?\\b"), code, SpanStyle(color = SyntaxHighlightCore.NUMBER))
        return t
    }

    fun tokenizeJson(code: String): List<SyntaxHighlightCore.Token> {
        val t = mutableListOf<SyntaxHighlightCore.Token>()
        t += SyntaxHighlightCore.matchAll(Regex("\"(?:[^\"\\\\]|\\\\.)*\"\\s*(?=:)"), code, SpanStyle(color = SyntaxHighlightCore.PROPERTY))
        t += SyntaxHighlightCore.matchAll(Regex(":\\s*(\"(?:[^\"\\\\]|\\\\.)*\")"), code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.numLit, code, SpanStyle(color = SyntaxHighlightCore.NUMBER))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.boolLit, code, SpanStyle(color = SyntaxHighlightCore.CONSTANT))
        t += SyntaxHighlightCore.matchAll(Regex("\\bnull\\b"), code, SpanStyle(color = SyntaxHighlightCore.CONSTANT))
        return t
    }

    fun tokenizeYaml(code: String): List<SyntaxHighlightCore.Token> {
        val t = mutableListOf<SyntaxHighlightCore.Token>()
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.hashComment, code, SpanStyle(color = SyntaxHighlightCore.COMMENT, fontStyle = FontStyle.Italic))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.dqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.sqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(Regex("^[\\w.-]+(?=\\s*:)", RegexOption.MULTILINE), code, SpanStyle(color = SyntaxHighlightCore.PROPERTY, fontWeight = FontWeight.Bold))
        t += SyntaxHighlightCore.matchAll(Regex("^\\s+[\\w.-]+(?=\\s*:)", RegexOption.MULTILINE), code, SpanStyle(color = SyntaxHighlightCore.PROPERTY))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.boolLit, code, SpanStyle(color = SyntaxHighlightCore.CONSTANT))
        t += SyntaxHighlightCore.matchAll(Regex("\\bnull\\b"), code, SpanStyle(color = SyntaxHighlightCore.CONSTANT))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.numLit, code, SpanStyle(color = SyntaxHighlightCore.NUMBER))
        t += SyntaxHighlightCore.matchAll(Regex("---"), code, SpanStyle(color = SyntaxHighlightCore.PUNCTUATION))
        return t
    }
}
