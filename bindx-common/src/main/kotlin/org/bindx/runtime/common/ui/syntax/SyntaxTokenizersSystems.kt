package org.bindx.runtime.common.ui.syntax

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight

/**
 * C / C++ / Rust / Go tokenizers extracted from SyntaxHighlighter.
 */
internal object SyntaxTokenizersSystems {
    fun tokenizeC(code: String): List<SyntaxHighlightCore.Token> {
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
        val t = mutableListOf<SyntaxHighlightCore.Token>()
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.cBlockComment, code, SpanStyle(color = SyntaxHighlightCore.COMMENT, fontStyle = FontStyle.Italic))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.cLineComment, code, SpanStyle(color = SyntaxHighlightCore.COMMENT, fontStyle = FontStyle.Italic))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.dqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.sqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t +=
            SyntaxHighlightCore.matchAll(
                Regex("#\\s*(?:include|define|ifdef|ifndef|endif|pragma|if|else|elif|undef|error|warning)[^\n]*"),
                code,
                SpanStyle(color = SyntaxHighlightCore.KEYWORD),
            )
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.kwPat(kw), code, SpanStyle(color = SyntaxHighlightCore.KEYWORD, fontWeight = FontWeight.Bold))
        t += SyntaxHighlightCore.matchAll(Regex("\\b(?:NULL|EOF|TRUE|FALSE|EXIT_SUCCESS|EXIT_FAILURE)\\b"), code, SpanStyle(color = SyntaxHighlightCore.CONSTANT))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.numLit, code, SpanStyle(color = SyntaxHighlightCore.NUMBER))
        t += SyntaxHighlightCore.matchAllGroup(SyntaxHighlightCore.funcCall, code, 1, SpanStyle(color = SyntaxHighlightCore.FUNCTION))
        return t
    }

    fun tokenizeCpp(code: String): List<SyntaxHighlightCore.Token> {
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
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.kwPat(cppKw), code, SpanStyle(color = SyntaxHighlightCore.KEYWORD, fontWeight = FontWeight.Bold))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.typPat(cppTypes), code, SpanStyle(color = SyntaxHighlightCore.TYPE))
        t += SyntaxHighlightCore.matchAll(Regex("\\bstd::\\w+"), code, SpanStyle(color = SyntaxHighlightCore.TYPE))
        return t
    }

    fun tokenizeRust(code: String): List<SyntaxHighlightCore.Token> {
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
        val t = mutableListOf<SyntaxHighlightCore.Token>()
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.cBlockComment, code, SpanStyle(color = SyntaxHighlightCore.COMMENT, fontStyle = FontStyle.Italic))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.cLineComment, code, SpanStyle(color = SyntaxHighlightCore.COMMENT, fontStyle = FontStyle.Italic))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.dqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.sqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(Regex("#\\[\\w+(?:\\([^)]*\\))?\\]"), code, SpanStyle(color = SyntaxHighlightCore.ANNOTATION))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.kwPat(kw), code, SpanStyle(color = SyntaxHighlightCore.KEYWORD, fontWeight = FontWeight.Bold))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.typPat(types), code, SpanStyle(color = SyntaxHighlightCore.TYPE))
        t += SyntaxHighlightCore.matchAll(Regex("\\b(?:Some|None|Ok|Err)\\b"), code, SpanStyle(color = SyntaxHighlightCore.CONSTANT))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.boolLit, code, SpanStyle(color = SyntaxHighlightCore.CONSTANT))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.numLit, code, SpanStyle(color = SyntaxHighlightCore.NUMBER))
        t += SyntaxHighlightCore.matchAll(Regex("\\b\\w+!"), code, SpanStyle(color = SyntaxHighlightCore.FUNCTION))
        t += SyntaxHighlightCore.matchAllGroup(SyntaxHighlightCore.funcCall, code, 1, SpanStyle(color = SyntaxHighlightCore.FUNCTION))
        return t
    }

    fun tokenizeGo(code: String): List<SyntaxHighlightCore.Token> {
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
        val t = mutableListOf<SyntaxHighlightCore.Token>()
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.cBlockComment, code, SpanStyle(color = SyntaxHighlightCore.COMMENT, fontStyle = FontStyle.Italic))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.cLineComment, code, SpanStyle(color = SyntaxHighlightCore.COMMENT, fontStyle = FontStyle.Italic))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.btString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.dqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.sqString, code, SpanStyle(color = SyntaxHighlightCore.STRING))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.kwPat(kw), code, SpanStyle(color = SyntaxHighlightCore.KEYWORD, fontWeight = FontWeight.Bold))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.typPat(types), code, SpanStyle(color = SyntaxHighlightCore.TYPE))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.kwPat(builtins), code, SpanStyle(color = SyntaxHighlightCore.FUNCTION))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.boolLit, code, SpanStyle(color = SyntaxHighlightCore.CONSTANT))
        t += SyntaxHighlightCore.matchAll(Regex("\\bnil\\b"), code, SpanStyle(color = SyntaxHighlightCore.CONSTANT))
        t += SyntaxHighlightCore.matchAll(SyntaxHighlightCore.numLit, code, SpanStyle(color = SyntaxHighlightCore.NUMBER))
        t += SyntaxHighlightCore.matchAllGroup(SyntaxHighlightCore.funcCall, code, 1, SpanStyle(color = SyntaxHighlightCore.FUNCTION))
        return t
    }
}
