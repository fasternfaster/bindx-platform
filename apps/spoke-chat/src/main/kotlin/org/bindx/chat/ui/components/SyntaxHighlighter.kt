package org.bindx.chat.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight

/**
 * Pure-Kotlin syntax highlighter for code blocks.
 * Uses regex-based tokenization to produce colored AnnotatedString output
 * with a VS Code Dark+ inspired color palette.
 *
 * Supported languages: kotlin, java, python, javascript, typescript, c, cpp,
 * rust, go, sql, bash/shell, html, xml, css, json, yaml, swift, ruby, php
 */
object SyntaxHighlighter {
    // VS Code Dark+ inspired palette
    private val KEYWORD = Color(0xFFC586C0) // Purple-pink (control flow)
    private val TYPE = Color(0xFF4EC9B0) // Teal (types/classes)
    private val STRING = Color(0xFFCE9178) // Orange-brown
    private val NUMBER = Color(0xFFB5CEA8) // Light green
    private val COMMENT = Color(0xFF6A9955) // Green
    private val FUNCTION = Color(0xFFDCDCAA) // Yellow
    private val CONSTANT = Color(0xFF4FC1FF) // Light blue
    private val PROPERTY = Color(0xFF9CDCFE) // Light blue
    private val TAG = Color(0xFF569CD6) // Blue (HTML tags)
    private val ATTR_NAME = Color(0xFF9CDCFE) // Light blue (HTML attrs)
    private val ANNOTATION = Color(0xFFDCDCAA) // Yellow
    private val PUNCTUATION = Color(0xFF808080) // Gray
    private val DEFAULT = Color(0xFFD4D4D4) // Default text

    data class Token(
        val start: Int,
        val end: Int,
        val style: SpanStyle,
    )

    fun highlight(
        code: String,
        language: String,
    ): AnnotatedString {
        val lang = language.lowercase().trim()
        val tokens = tokenize(code, lang)

        return buildAnnotatedString {
            append(code)
            addStyle(SpanStyle(color = DEFAULT), 0, code.length)
            for (token in tokens.sortedBy { it.start }) {
                if (token.start < code.length && token.end <= code.length) {
                    addStyle(token.style, token.start, token.end)
                }
            }
        }
    }

    private fun tokenize(
        code: String,
        language: String,
    ): List<Token> = when (language) {
        "kotlin", "kt", "kts" -> tokenizeKotlin(code)
        "java" -> tokenizeJava(code)
        "python", "py" -> tokenizePython(code)
        "javascript", "js", "jsx" -> tokenizeJavaScript(code)
        "typescript", "ts", "tsx" -> tokenizeTypeScript(code)
        "c" -> tokenizeC(code)
        "cpp", "c++", "cc", "cxx" -> tokenizeCpp(code)
        "rust", "rs" -> tokenizeRust(code)
        "go", "golang" -> tokenizeGo(code)
        "sql" -> tokenizeSql(code)
        "bash", "sh", "shell", "zsh" -> tokenizeBash(code)
        "html", "htm" -> tokenizeHtml(code)
        "xml", "svg" -> tokenizeXml(code)
        "css", "scss", "less" -> tokenizeCss(code)
        "json" -> tokenizeJson(code)
        "yaml", "yml" -> tokenizeYaml(code)
        "swift" -> tokenizeSwift(code)
        "ruby", "rb" -> tokenizeRuby(code)
        "php" -> tokenizePhp(code)
        else -> tokenizeGeneric(code)
    }

    private fun matchAll(
        pattern: Regex,
        code: String,
        style: SpanStyle,
    ): List<Token> = pattern
        .findAll(code)
        .map { match ->
            Token(match.range.first, match.range.last + 1, style)
        }.toList()

    private fun matchAllGroup(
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
    private val cLineComment = Regex("//[^\n]*")
    private val cBlockComment = Regex("/\\*[\\s\\S]*?\\*/")
    private val hashComment = Regex("#[^\n]*")
    private val dqString = Regex("\"(?:[^\"\\\\]|\\\\.)*\"")
    private val sqString = Regex("'(?:[^'\\\\]|\\\\.)*'")
    private val triDqString = Regex("\"\"\"[\\s\\S]*?\"\"\"")
    private val triSqString = Regex("'''[\\s\\S]*?'''")
    private val btString = Regex("`(?:[^`\\\\]|\\\\.)*`")
    private val numLit = Regex("\\b(?:0[xXbBoO][0-9a-fA-F_]+|\\d[\\d_]*\\.?[\\d_]*(?:[eE][+-]?\\d+)?[fFdDlLuU]?)\\b")
    private val boolLit = Regex("\\b(?:true|false)\\b")
    private val nullLit = Regex("\\b(?:null|nil|None|undefined|NaN)\\b")
    private val annotPat = Regex("@\\w+")
    private val funcCall = Regex("\\b([a-zA-Z_]\\w*)\\s*\\(")

    private fun kwPat(kw: List<String>): Regex = Regex("\\b(?:${kw.joinToString("|") { Regex.escape(it) }})\\b")

    private fun typPat(types: List<String>): Regex = Regex("\\b(?:${types.joinToString("|") { Regex.escape(it) }})\\b")

    // ── Kotlin ───────────────────────────────────────────────────────────

    private fun tokenizeKotlin(code: String): List<Token> {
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
        val t = mutableListOf<Token>()
        t += matchAll(cBlockComment, code, SpanStyle(color = COMMENT, fontStyle = FontStyle.Italic))
        t += matchAll(cLineComment, code, SpanStyle(color = COMMENT, fontStyle = FontStyle.Italic))
        t += matchAll(triDqString, code, SpanStyle(color = STRING))
        t += matchAll(dqString, code, SpanStyle(color = STRING))
        t += matchAll(sqString, code, SpanStyle(color = STRING))
        t += matchAll(annotPat, code, SpanStyle(color = ANNOTATION))
        t += matchAll(kwPat(kw), code, SpanStyle(color = KEYWORD, fontWeight = FontWeight.Bold))
        t += matchAll(typPat(types), code, SpanStyle(color = TYPE))
        t += matchAll(boolLit, code, SpanStyle(color = CONSTANT))
        t += matchAll(nullLit, code, SpanStyle(color = CONSTANT))
        t += matchAll(numLit, code, SpanStyle(color = NUMBER))
        t += matchAllGroup(funcCall, code, 1, SpanStyle(color = FUNCTION))
        return t
    }

    // ── Java ─────────────────────────────────────────────────────────────

    private fun tokenizeJava(code: String): List<Token> {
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
        val t = mutableListOf<Token>()
        t += matchAll(cBlockComment, code, SpanStyle(color = COMMENT, fontStyle = FontStyle.Italic))
        t += matchAll(cLineComment, code, SpanStyle(color = COMMENT, fontStyle = FontStyle.Italic))
        t += matchAll(dqString, code, SpanStyle(color = STRING))
        t += matchAll(sqString, code, SpanStyle(color = STRING))
        t += matchAll(annotPat, code, SpanStyle(color = ANNOTATION))
        t += matchAll(kwPat(kw), code, SpanStyle(color = KEYWORD, fontWeight = FontWeight.Bold))
        t += matchAll(typPat(types), code, SpanStyle(color = TYPE))
        t += matchAll(boolLit, code, SpanStyle(color = CONSTANT))
        t += matchAll(nullLit, code, SpanStyle(color = CONSTANT))
        t += matchAll(numLit, code, SpanStyle(color = NUMBER))
        t += matchAllGroup(funcCall, code, 1, SpanStyle(color = FUNCTION))
        return t
    }

    // ── Python ───────────────────────────────────────────────────────────

    private fun tokenizePython(code: String): List<Token> {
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
        val t = mutableListOf<Token>()
        t += matchAll(hashComment, code, SpanStyle(color = COMMENT, fontStyle = FontStyle.Italic))
        t += matchAll(triDqString, code, SpanStyle(color = STRING))
        t += matchAll(triSqString, code, SpanStyle(color = STRING))
        t += matchAll(dqString, code, SpanStyle(color = STRING))
        t += matchAll(sqString, code, SpanStyle(color = STRING))
        t += matchAll(Regex("\\b(?:self|cls)\\b"), code, SpanStyle(color = CONSTANT, fontStyle = FontStyle.Italic))
        t += matchAll(Regex("@[\\w.]+"), code, SpanStyle(color = ANNOTATION))
        t += matchAll(kwPat(kw), code, SpanStyle(color = KEYWORD, fontWeight = FontWeight.Bold))
        t += matchAll(kwPat(builtins), code, SpanStyle(color = FUNCTION))
        t += matchAll(Regex("\\b(?:True|False)\\b"), code, SpanStyle(color = CONSTANT))
        t += matchAll(Regex("\\bNone\\b"), code, SpanStyle(color = CONSTANT))
        t += matchAll(numLit, code, SpanStyle(color = NUMBER))
        t += matchAllGroup(funcCall, code, 1, SpanStyle(color = FUNCTION))
        return t
    }

    // ── JavaScript ───────────────────────────────────────────────────────

    private fun tokenizeJavaScript(code: String): List<Token> {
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
        val t = mutableListOf<Token>()
        t += matchAll(cBlockComment, code, SpanStyle(color = COMMENT, fontStyle = FontStyle.Italic))
        t += matchAll(cLineComment, code, SpanStyle(color = COMMENT, fontStyle = FontStyle.Italic))
        t += matchAll(Regex("`(?:[^`\\\\]|\\\\.|\\$\\{[^}]*\\})*`"), code, SpanStyle(color = STRING))
        t += matchAll(dqString, code, SpanStyle(color = STRING))
        t += matchAll(sqString, code, SpanStyle(color = STRING))
        t += matchAll(kwPat(kw), code, SpanStyle(color = KEYWORD, fontWeight = FontWeight.Bold))
        t += matchAll(kwPat(builtins), code, SpanStyle(color = TYPE))
        t += matchAll(boolLit, code, SpanStyle(color = CONSTANT))
        t += matchAll(nullLit, code, SpanStyle(color = CONSTANT))
        t += matchAll(numLit, code, SpanStyle(color = NUMBER))
        t += matchAll(Regex("=>"), code, SpanStyle(color = KEYWORD))
        t += matchAllGroup(funcCall, code, 1, SpanStyle(color = FUNCTION))
        return t
    }

    // ── TypeScript ───────────────────────────────────────────────────────

    private fun tokenizeTypeScript(code: String): List<Token> {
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
        t += matchAll(kwPat(tsKw), code, SpanStyle(color = KEYWORD, fontWeight = FontWeight.Bold))
        t += matchAll(typPat(tsTypes), code, SpanStyle(color = TYPE))
        return t
    }

    // ── C ────────────────────────────────────────────────────────────────

    private fun tokenizeC(code: String): List<Token> {
        val kw =
            listOf(
                "auto",
                "break",
                "case",
                "char",
                "const",
                "continue",
                "default",
                "do",
                "double",
                "else",
                "enum",
                "extern",
                "float",
                "for",
                "goto",
                "if",
                "inline",
                "int",
                "long",
                "register",
                "restrict",
                "return",
                "short",
                "signed",
                "sizeof",
                "static",
                "struct",
                "switch",
                "typedef",
                "union",
                "unsigned",
                "void",
                "volatile",
                "while",
            )
        val t = mutableListOf<Token>()
        t += matchAll(cBlockComment, code, SpanStyle(color = COMMENT, fontStyle = FontStyle.Italic))
        t += matchAll(cLineComment, code, SpanStyle(color = COMMENT, fontStyle = FontStyle.Italic))
        t += matchAll(dqString, code, SpanStyle(color = STRING))
        t += matchAll(sqString, code, SpanStyle(color = STRING))
        t +=
            matchAll(
                Regex("#\\s*(?:include|define|ifdef|ifndef|endif|pragma|if|else|elif|undef|error|warning)[^\n]*"),
                code,
                SpanStyle(color = KEYWORD),
            )
        t += matchAll(kwPat(kw), code, SpanStyle(color = KEYWORD, fontWeight = FontWeight.Bold))
        t += matchAll(Regex("\\b(?:NULL|EOF|TRUE|FALSE|EXIT_SUCCESS|EXIT_FAILURE)\\b"), code, SpanStyle(color = CONSTANT))
        t += matchAll(numLit, code, SpanStyle(color = NUMBER))
        t += matchAllGroup(funcCall, code, 1, SpanStyle(color = FUNCTION))
        return t
    }

    // ── C++ ──────────────────────────────────────────────────────────────

    private fun tokenizeCpp(code: String): List<Token> {
        val t = tokenizeC(code).toMutableList()
        val cppKw =
            listOf(
                "bool",
                "catch",
                "class",
                "constexpr",
                "decltype",
                "delete",
                "dynamic_cast",
                "explicit",
                "false",
                "friend",
                "mutable",
                "namespace",
                "new",
                "noexcept",
                "nullptr",
                "operator",
                "private",
                "protected",
                "public",
                "reinterpret_cast",
                "requires",
                "static_assert",
                "static_cast",
                "template",
                "this",
                "throw",
                "true",
                "try",
                "typeid",
                "typename",
                "using",
                "virtual",
                "override",
                "final",
                "concept",
                "co_await",
                "co_return",
                "co_yield",
            )
        val cppTypes =
            listOf(
                "string",
                "vector",
                "map",
                "set",
                "unordered_map",
                "unordered_set",
                "pair",
                "tuple",
                "array",
                "list",
                "deque",
                "queue",
                "stack",
                "shared_ptr",
                "unique_ptr",
                "weak_ptr",
                "optional",
                "variant",
                "any",
                "size_t",
            )
        t += matchAll(kwPat(cppKw), code, SpanStyle(color = KEYWORD, fontWeight = FontWeight.Bold))
        t += matchAll(typPat(cppTypes), code, SpanStyle(color = TYPE))
        t += matchAll(Regex("\\bstd::\\w+"), code, SpanStyle(color = TYPE))
        return t
    }

    // ── Rust ─────────────────────────────────────────────────────────────

    private fun tokenizeRust(code: String): List<Token> {
        val kw =
            listOf(
                "as",
                "async",
                "await",
                "break",
                "const",
                "continue",
                "crate",
                "dyn",
                "else",
                "enum",
                "extern",
                "fn",
                "for",
                "if",
                "impl",
                "in",
                "let",
                "loop",
                "match",
                "mod",
                "move",
                "mut",
                "pub",
                "ref",
                "return",
                "self",
                "Self",
                "static",
                "struct",
                "super",
                "trait",
                "type",
                "unsafe",
                "use",
                "where",
                "while",
            )
        val types =
            listOf(
                "bool",
                "char",
                "f32",
                "f64",
                "i8",
                "i16",
                "i32",
                "i64",
                "i128",
                "isize",
                "str",
                "u8",
                "u16",
                "u32",
                "u64",
                "u128",
                "usize",
                "String",
                "Vec",
                "Box",
                "Rc",
                "Arc",
                "Option",
                "Result",
                "HashMap",
                "HashSet",
            )
        val t = mutableListOf<Token>()
        t += matchAll(cBlockComment, code, SpanStyle(color = COMMENT, fontStyle = FontStyle.Italic))
        t += matchAll(cLineComment, code, SpanStyle(color = COMMENT, fontStyle = FontStyle.Italic))
        t += matchAll(dqString, code, SpanStyle(color = STRING))
        t += matchAll(sqString, code, SpanStyle(color = STRING))
        t += matchAll(Regex("#\\[\\w+(?:\\([^)]*\\))?\\]"), code, SpanStyle(color = ANNOTATION))
        t += matchAll(kwPat(kw), code, SpanStyle(color = KEYWORD, fontWeight = FontWeight.Bold))
        t += matchAll(typPat(types), code, SpanStyle(color = TYPE))
        t += matchAll(Regex("\\b(?:Some|None|Ok|Err)\\b"), code, SpanStyle(color = CONSTANT))
        t += matchAll(boolLit, code, SpanStyle(color = CONSTANT))
        t += matchAll(numLit, code, SpanStyle(color = NUMBER))
        t += matchAll(Regex("\\b\\w+!"), code, SpanStyle(color = FUNCTION))
        t += matchAllGroup(funcCall, code, 1, SpanStyle(color = FUNCTION))
        return t
    }

    // ── Go ───────────────────────────────────────────────────────────────

    private fun tokenizeGo(code: String): List<Token> {
        val kw =
            listOf(
                "break",
                "case",
                "chan",
                "const",
                "continue",
                "default",
                "defer",
                "else",
                "fallthrough",
                "for",
                "func",
                "go",
                "goto",
                "if",
                "import",
                "interface",
                "map",
                "package",
                "range",
                "return",
                "select",
                "struct",
                "switch",
                "type",
                "var",
            )
        val types =
            listOf(
                "bool",
                "byte",
                "complex64",
                "complex128",
                "error",
                "float32",
                "float64",
                "int",
                "int8",
                "int16",
                "int32",
                "int64",
                "rune",
                "string",
                "uint",
                "uint8",
                "uint16",
                "uint32",
                "uint64",
                "uintptr",
            )
        val builtins =
            listOf(
                "append",
                "cap",
                "close",
                "copy",
                "delete",
                "len",
                "make",
                "new",
                "panic",
                "print",
                "println",
                "real",
                "recover",
            )
        val t = mutableListOf<Token>()
        t += matchAll(cBlockComment, code, SpanStyle(color = COMMENT, fontStyle = FontStyle.Italic))
        t += matchAll(cLineComment, code, SpanStyle(color = COMMENT, fontStyle = FontStyle.Italic))
        t += matchAll(btString, code, SpanStyle(color = STRING))
        t += matchAll(dqString, code, SpanStyle(color = STRING))
        t += matchAll(sqString, code, SpanStyle(color = STRING))
        t += matchAll(kwPat(kw), code, SpanStyle(color = KEYWORD, fontWeight = FontWeight.Bold))
        t += matchAll(typPat(types), code, SpanStyle(color = TYPE))
        t += matchAll(kwPat(builtins), code, SpanStyle(color = FUNCTION))
        t += matchAll(boolLit, code, SpanStyle(color = CONSTANT))
        t += matchAll(Regex("\\bnil\\b"), code, SpanStyle(color = CONSTANT))
        t += matchAll(numLit, code, SpanStyle(color = NUMBER))
        t += matchAllGroup(funcCall, code, 1, SpanStyle(color = FUNCTION))
        return t
    }

    // ── SQL ──────────────────────────────────────────────────────────────

    private fun tokenizeSql(code: String): List<Token> {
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
        val t = mutableListOf<Token>()
        t += matchAll(Regex("--[^\n]*"), code, SpanStyle(color = COMMENT, fontStyle = FontStyle.Italic))
        t += matchAll(cBlockComment, code, SpanStyle(color = COMMENT, fontStyle = FontStyle.Italic))
        t += matchAll(sqString, code, SpanStyle(color = STRING))
        t += matchAll(dqString, code, SpanStyle(color = STRING))
        t += matchAll(kwPat(kw), code, SpanStyle(color = KEYWORD, fontWeight = FontWeight.Bold))
        t += matchAll(numLit, code, SpanStyle(color = NUMBER))
        return t
    }

    // ── Bash ─────────────────────────────────────────────────────────────

    private fun tokenizeBash(code: String): List<Token> {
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
        val t = mutableListOf<Token>()
        t += matchAll(hashComment, code, SpanStyle(color = COMMENT, fontStyle = FontStyle.Italic))
        t += matchAll(dqString, code, SpanStyle(color = STRING))
        t += matchAll(sqString, code, SpanStyle(color = STRING))
        t += matchAll(Regex("\\$\\{?\\w+\\}?"), code, SpanStyle(color = PROPERTY))
        t += matchAll(kwPat(kw), code, SpanStyle(color = KEYWORD, fontWeight = FontWeight.Bold))
        t += matchAll(kwPat(builtins), code, SpanStyle(color = FUNCTION))
        t += matchAll(numLit, code, SpanStyle(color = NUMBER))
        return t
    }

    // ── HTML / XML ───────────────────────────────────────────────────────

    private fun tokenizeHtml(code: String): List<Token> {
        val t = mutableListOf<Token>()
        t += matchAll(Regex("<!--[\\s\\S]*?-->"), code, SpanStyle(color = COMMENT, fontStyle = FontStyle.Italic))
        t += matchAll(dqString, code, SpanStyle(color = STRING))
        t += matchAll(sqString, code, SpanStyle(color = STRING))
        t += matchAll(Regex("</?\\w+"), code, SpanStyle(color = TAG, fontWeight = FontWeight.Bold))
        t += matchAll(Regex("/?>"), code, SpanStyle(color = TAG))
        t += matchAll(Regex("\\b\\w+(?==)"), code, SpanStyle(color = ATTR_NAME))
        t += matchAll(Regex("&\\w+;"), code, SpanStyle(color = CONSTANT))
        return t
    }

    private fun tokenizeXml(code: String): List<Token> = tokenizeHtml(code)

    // ── CSS ──────────────────────────────────────────────────────────────

    private fun tokenizeCss(code: String): List<Token> {
        val t = mutableListOf<Token>()
        t += matchAll(cBlockComment, code, SpanStyle(color = COMMENT, fontStyle = FontStyle.Italic))
        t += matchAll(dqString, code, SpanStyle(color = STRING))
        t += matchAll(sqString, code, SpanStyle(color = STRING))
        t += matchAll(Regex("[.#]\\w[\\w-]*"), code, SpanStyle(color = TYPE))
        t += matchAll(Regex("@\\w+"), code, SpanStyle(color = KEYWORD))
        t += matchAll(Regex("[\\w-]+(?=\\s*:)"), code, SpanStyle(color = PROPERTY))
        t += matchAll(Regex("#[0-9a-fA-F]{3,8}\\b"), code, SpanStyle(color = NUMBER))
        t += matchAll(Regex("\\b\\d+\\.?\\d*(?:px|em|rem|%|vh|vw|deg|s|ms|fr)?\\b"), code, SpanStyle(color = NUMBER))
        return t
    }

    // ── JSON ─────────────────────────────────────────────────────────────

    private fun tokenizeJson(code: String): List<Token> {
        val t = mutableListOf<Token>()
        t += matchAll(Regex("\"(?:[^\"\\\\]|\\\\.)*\"\\s*(?=:)"), code, SpanStyle(color = PROPERTY))
        t += matchAll(Regex(":\\s*(\"(?:[^\"\\\\]|\\\\.)*\")"), code, SpanStyle(color = STRING))
        t += matchAll(numLit, code, SpanStyle(color = NUMBER))
        t += matchAll(boolLit, code, SpanStyle(color = CONSTANT))
        t += matchAll(Regex("\\bnull\\b"), code, SpanStyle(color = CONSTANT))
        return t
    }

    // ── YAML ─────────────────────────────────────────────────────────────

    private fun tokenizeYaml(code: String): List<Token> {
        val t = mutableListOf<Token>()
        t += matchAll(hashComment, code, SpanStyle(color = COMMENT, fontStyle = FontStyle.Italic))
        t += matchAll(dqString, code, SpanStyle(color = STRING))
        t += matchAll(sqString, code, SpanStyle(color = STRING))
        t += matchAll(Regex("^[\\w.-]+(?=\\s*:)", RegexOption.MULTILINE), code, SpanStyle(color = PROPERTY, fontWeight = FontWeight.Bold))
        t += matchAll(Regex("^\\s+[\\w.-]+(?=\\s*:)", RegexOption.MULTILINE), code, SpanStyle(color = PROPERTY))
        t += matchAll(boolLit, code, SpanStyle(color = CONSTANT))
        t += matchAll(Regex("\\bnull\\b"), code, SpanStyle(color = CONSTANT))
        t += matchAll(numLit, code, SpanStyle(color = NUMBER))
        t += matchAll(Regex("---"), code, SpanStyle(color = PUNCTUATION))
        return t
    }

    // ── Swift ────────────────────────────────────────────────────────────

    private fun tokenizeSwift(code: String): List<Token> {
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
        val t = mutableListOf<Token>()
        t += matchAll(cBlockComment, code, SpanStyle(color = COMMENT, fontStyle = FontStyle.Italic))
        t += matchAll(cLineComment, code, SpanStyle(color = COMMENT, fontStyle = FontStyle.Italic))
        t += matchAll(triDqString, code, SpanStyle(color = STRING))
        t += matchAll(dqString, code, SpanStyle(color = STRING))
        t += matchAll(annotPat, code, SpanStyle(color = ANNOTATION))
        t += matchAll(kwPat(kw), code, SpanStyle(color = KEYWORD, fontWeight = FontWeight.Bold))
        t += matchAll(typPat(types), code, SpanStyle(color = TYPE))
        t += matchAll(boolLit, code, SpanStyle(color = CONSTANT))
        t += matchAll(Regex("\\bnil\\b"), code, SpanStyle(color = CONSTANT))
        t += matchAll(numLit, code, SpanStyle(color = NUMBER))
        t += matchAllGroup(funcCall, code, 1, SpanStyle(color = FUNCTION))
        return t
    }

    // ── Ruby ─────────────────────────────────────────────────────────────

    private fun tokenizeRuby(code: String): List<Token> {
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
        val t = mutableListOf<Token>()
        t += matchAll(hashComment, code, SpanStyle(color = COMMENT, fontStyle = FontStyle.Italic))
        t += matchAll(dqString, code, SpanStyle(color = STRING))
        t += matchAll(sqString, code, SpanStyle(color = STRING))
        t += matchAll(Regex(":\\w+"), code, SpanStyle(color = CONSTANT))
        t += matchAll(Regex("@\\w+"), code, SpanStyle(color = PROPERTY))
        t += matchAll(kwPat(kw), code, SpanStyle(color = KEYWORD, fontWeight = FontWeight.Bold))
        t += matchAll(boolLit, code, SpanStyle(color = CONSTANT))
        t += matchAll(Regex("\\bnil\\b"), code, SpanStyle(color = CONSTANT))
        t += matchAll(numLit, code, SpanStyle(color = NUMBER))
        t += matchAllGroup(funcCall, code, 1, SpanStyle(color = FUNCTION))
        return t
    }

    // ── PHP ──────────────────────────────────────────────────────────────

    private fun tokenizePhp(code: String): List<Token> {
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
        val t = mutableListOf<Token>()
        t += matchAll(cBlockComment, code, SpanStyle(color = COMMENT, fontStyle = FontStyle.Italic))
        t += matchAll(cLineComment, code, SpanStyle(color = COMMENT, fontStyle = FontStyle.Italic))
        t += matchAll(hashComment, code, SpanStyle(color = COMMENT, fontStyle = FontStyle.Italic))
        t += matchAll(dqString, code, SpanStyle(color = STRING))
        t += matchAll(sqString, code, SpanStyle(color = STRING))
        t += matchAll(Regex("\\$\\w+"), code, SpanStyle(color = PROPERTY))
        t += matchAll(kwPat(kw), code, SpanStyle(color = KEYWORD, fontWeight = FontWeight.Bold))
        t += matchAll(boolLit, code, SpanStyle(color = CONSTANT))
        t += matchAll(nullLit, code, SpanStyle(color = CONSTANT))
        t += matchAll(numLit, code, SpanStyle(color = NUMBER))
        t += matchAllGroup(funcCall, code, 1, SpanStyle(color = FUNCTION))
        return t
    }

    // ── Generic (unknown language) ───────────────────────────────────────

    private fun tokenizeGeneric(code: String): List<Token> {
        val t = mutableListOf<Token>()
        t += matchAll(cBlockComment, code, SpanStyle(color = COMMENT, fontStyle = FontStyle.Italic))
        t += matchAll(cLineComment, code, SpanStyle(color = COMMENT, fontStyle = FontStyle.Italic))
        t += matchAll(hashComment, code, SpanStyle(color = COMMENT, fontStyle = FontStyle.Italic))
        t += matchAll(dqString, code, SpanStyle(color = STRING))
        t += matchAll(sqString, code, SpanStyle(color = STRING))
        t += matchAll(btString, code, SpanStyle(color = STRING))
        t += matchAll(numLit, code, SpanStyle(color = NUMBER))
        t += matchAll(boolLit, code, SpanStyle(color = CONSTANT))
        t += matchAll(nullLit, code, SpanStyle(color = CONSTANT))
        t += matchAllGroup(funcCall, code, 1, SpanStyle(color = FUNCTION))
        return t
    }
}
