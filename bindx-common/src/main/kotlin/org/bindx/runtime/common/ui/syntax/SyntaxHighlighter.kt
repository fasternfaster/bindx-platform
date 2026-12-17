package org.bindx.runtime.common.ui.syntax

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString

/**
 * Pure-Kotlin syntax highlighter for code blocks.
 * Uses regex-based tokenization to produce colored AnnotatedString output
 * with a VS Code Dark+ inspired color palette.
 *
 * Supported languages: kotlin, java, python, javascript, typescript, c, cpp,
 * rust, go, sql, bash/shell, html, xml, css, json, yaml, swift, ruby, php
 *
 * Language tokenizers live in SyntaxTokenizers* collaborators; palette/match
 * helpers in [SyntaxHighlightCore].
 */
object SyntaxHighlighter {
    data class Token(
        val start: Int,
        val end: Int,
        val style: SpanStyle,
    )

    fun highlight(
        code: String,
        language: String,
        darkTheme: Boolean = true,
    ): AnnotatedString {
        val lang = language.lowercase().trim()
        val tokens = tokenize(code, lang)
        val baseColor = if (darkTheme) SyntaxHighlightCore.DEFAULT else SyntaxHighlightCore.DEFAULT_LIGHT

        return buildAnnotatedString {
            append(code)
            addStyle(SpanStyle(color = baseColor), 0, code.length)
            for (token in tokens.sortedBy { it.start }) {
                if (token.start < code.length && token.end <= code.length) {
                    val style = if (darkTheme) {
                        token.style
                    } else {
                        token.style.copy(color = SyntaxHighlightCore.mapToLight(token.style.color))
                    }
                    addStyle(style, token.start, token.end)
                }
            }
        }
    }

    private fun tokenize(
        code: String,
        language: String,
    ): List<SyntaxHighlightCore.Token> = when (language) {
        "kotlin", "kt", "kts" -> SyntaxTokenizersJvm.tokenizeKotlin(code)
        "java" -> SyntaxTokenizersJvm.tokenizeJava(code)
        "python", "py" -> SyntaxTokenizersWebScript.tokenizePython(code)
        "javascript", "js", "jsx" -> SyntaxTokenizersWebScript.tokenizeJavaScript(code)
        "typescript", "ts", "tsx" -> SyntaxTokenizersWebScript.tokenizeTypeScript(code)
        "c" -> SyntaxTokenizersSystems.tokenizeC(code)
        "cpp", "c++", "cc", "cxx" -> SyntaxTokenizersSystems.tokenizeCpp(code)
        "rust", "rs" -> SyntaxTokenizersSystems.tokenizeRust(code)
        "go", "golang" -> SyntaxTokenizersSystems.tokenizeGo(code)
        "sql" -> SyntaxTokenizersMarkup.tokenizeSql(code)
        "bash", "sh", "shell", "zsh" -> SyntaxTokenizersMarkup.tokenizeBash(code)
        "html", "htm" -> SyntaxTokenizersMarkup.tokenizeHtml(code)
        "xml", "svg" -> SyntaxTokenizersMarkup.tokenizeXml(code)
        "css", "scss", "less" -> SyntaxTokenizersMarkup.tokenizeCss(code)
        "json" -> SyntaxTokenizersMarkup.tokenizeJson(code)
        "yaml", "yml" -> SyntaxTokenizersMarkup.tokenizeYaml(code)
        "swift" -> SyntaxTokenizersOther.tokenizeSwift(code)
        "ruby", "rb" -> SyntaxTokenizersOther.tokenizeRuby(code)
        "php" -> SyntaxTokenizersOther.tokenizePhp(code)
        else -> SyntaxTokenizersOther.tokenizeGeneric(code)
    }
}
