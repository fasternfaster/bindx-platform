package org.bindx.runtime.common.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight

/**
 * Shared mathematical symbol formatter and inline rich markdown renderer (SPOKE-02.9, SPOKE-03.2.3).
 * Converts LaTeX math notation, symbols, exponents, and delimiters ($...$) into clean Unicode glyphs
 * and styled typography for Spoke Chat and Inspector.
 */
object MathSymbolFormatter {

    private val superscriptMap = mapOf(
        '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴',
        '5' to '⁵', '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹',
        '+' to '⁺', '-' to '⁻', '(' to '⁽', ')' to '⁾', 'n' to 'ⁿ', 'i' to 'ⁱ'
    )

    private val subscriptMap = mapOf(
        '0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄',
        '5' to '₅', '6' to '₆', '7' to '₇', '8' to '₈', '9' to '₉',
        '+' to '₊', '-' to '₋', '(' to '₍', ')' to '₎',
        'a' to 'ₐ', 'e' to 'ₑ', 'h' to 'ₕ', 'i' to 'ᵢ', 'j' to 'ⱼ', 'k' to 'ₖ', 'l' to 'ₗ',
        'm' to 'ₘ', 'n' to 'ₙ', 'o' to 'ₒ', 'p' to 'ₚ', 'r' to 'ᵣ', 's' to 'ₛ', 't' to 'ₜ',
        'u' to 'ᵤ', 'v' to 'ᵥ', 'x' to 'ₓ'
    )

    private val symbolReplacements = listOf(
        Regex("""\\times\b""") to "×",
        Regex("""\\cdot\b""") to "·",
        Regex("""\\approx\b""") to "≈",
        Regex("""\\neq\b""") to "≠",
        Regex("""\\leq\b|\\le\b""") to "≤",
        Regex("""\\geq\b|\\ge\b""") to "≥",
        Regex("""\\pm\b""") to "±",
        Regex("""\\mp\b""") to "∓",
        Regex("""\\degree\b|\^\\circ\b""") to "°",
        Regex("""\\circ\b""") to "°",
        Regex("""\\infty\b""") to "∞",
        Regex("""\\sqrt\{([^{}]+)\}""") to "√($1)",
        Regex("""\\sqrt\b""") to "√",
        Regex("""\\frac\{([^{}]+)\}\{([^{}]+)\}""") to "($1 / $2)",
        Regex("""\\to\b|\\rightarrow\b""") to "→",
        Regex("""\\leftarrow\b""") to "←",
        Regex("""\\Rightarrow\b""") to "⇒",
        Regex("""\\Leftarrow\b""") to "⇐",
        Regex("""\\Leftrightarrow\b""") to "⇔",
        // Greek letters
        Regex("""\\alpha\b""") to "α",
        Regex("""\\beta\b""") to "β",
        Regex("""\\gamma\b""") to "γ",
        Regex("""\\delta\b""") to "δ",
        Regex("""\\Delta\b""") to "Δ",
        Regex("""\\epsilon\b""") to "ε",
        Regex("""\\theta\b""") to "θ",
        Regex("""\\lambda\b""") to "λ",
        Regex("""\\mu\b""") to "μ",
        Regex("""\\pi\b""") to "π",
        Regex("""\\sigma\b""") to "σ",
        Regex("""\\tau\b""") to "τ",
        Regex("""\\phi\b""") to "φ",
        Regex("""\\omega\b""") to "ω",
        Regex("""\\Omega\b""") to "Ω",
        // Additional operators and logic glyphs
        Regex("""\\div\b""") to "÷",
        Regex("""\\equiv\b""") to "≡",
        Regex("""\\sim\b""") to "∼",
        Regex("""\\propto\b""") to "∝",
        Regex("""\\ll\b""") to "≪",
        Regex("""\\gg\b""") to "≫",
        Regex("""\\sum\b""") to "∑",
        Regex("""\\prod\b""") to "∏",
        Regex("""\\int\b""") to "∫",
        Regex("""\\partial\b""") to "∂",
        Regex("""\\nabla\b""") to "∇",
        Regex("""\\in\b""") to "∈",
        Regex("""\\notin\b""") to "∉",
        Regex("""\\subset\b""") to "⊂",
        Regex("""\\cup\b""") to "∪",
        Regex("""\\cap\b""") to "∩",
        Regex("""\\forall\b""") to "∀",
        Regex("""\\exists\b""") to "∃",
        Regex("""\\neg\b|\\lnot\b""") to "¬",
        Regex("""\\land\b|\\wedge\b""") to "∧",
        Regex("""\\lor\b|\\vee\b""") to "∨",
        Regex("""\\hbar\b""") to "ℏ",
        Regex("""\\rho\b""") to "ρ",
        Regex("""\\psi\b""") to "ψ",
        Regex("""\\Sigma\b""") to "Σ",
        Regex("""\\Phi\b""") to "Φ",
        Regex("""\\Psi\b""") to "Ψ",
        Regex("""\\left\b|\\right\b""") to "",
        // LaTeX text styling wrappers inside math
        Regex("""\\(?:text|mathrm|mathbf|mathit|textbf|textit)\{([^{}]+)\}""") to "$1",
    )

    private val bracedExponentRegex = Regex("""\^\{([^{}]*)\}""")
    private val exponentRegex = Regex("""\^([0-9+\-()ni]+)""")
    private val bracedSubscriptRegex = Regex("""_\{([^{}]*)\}""")
    private val subscriptRegex = Regex("""(?<=[A-Za-z0-9\])}])_([0-9a-z])""")

    /**
     * Converts common LaTeX symbols, superscripts and (when [math] is true) subscripts in [raw]
     * to clean Unicode characters. Subscripts are math-only so snake_case prose is untouched.
     */
    fun formatSymbols(raw: String, math: Boolean = false): String {
        var s = raw
        for ((regex, rep) in symbolReplacements) {
            s = regex.replace(s, rep)
        }
        s = bracedExponentRegex.replace(s) { match ->
            match.groupValues[1].map { superscriptMap[it] ?: it }.joinToString("")
        }
        s = exponentRegex.replace(s) { match ->
            match.groupValues[1].map { superscriptMap[it] ?: it }.joinToString("")
        }
        if (math) {
            s = bracedSubscriptRegex.replace(s) { match ->
                match.groupValues[1].map { subscriptMap[it] ?: it }.joinToString("")
            }
            s = subscriptRegex.replace(s) { match ->
                (subscriptMap[match.groupValues[1][0]] ?: match.groupValues[1][0]).toString()
            }
        }
        return s
    }

    /**
     * Parses inline markdown and math delimiters ($...$, $$...$$, **bold**, *italic*, `code`)
     * into an [AnnotatedString] styled for dark UI.
     */
    fun parseInlineMarkdownWithMath(text: String, defaultColor: Color): AnnotatedString = buildAnnotatedString {
        var cursor = 0
        // Match patterns in priority order:
        // 1. $$block math$$
        // 2. $inline math$
        // 3. **bold**
        // 4. *italic*
        // 5. `code`
        val regex = Regex(
            """(\$\$([^\$]+)\$\$)|(\$(?!\s)([^\$\n]+?)(?<!\s)\$)|(\*\*([^*]+)\*\*)|(\*([^*]+)\*)|(`([^`]+)`)|(\\times\b|\\approx\b|\\cdot\b|\\neq\b|\\leq\b|\\geq\b|\\pm\b)"""
        )
        val matches = regex.findAll(text)

        for (match in matches) {
            val range = match.range
            if (range.first > cursor) {
                val plainChunk = text.substring(cursor, range.first)
                append(formatSymbols(plainChunk))
            }

            val v = match.value
            when {
                // $$block math$$
                v.startsWith("$$") && v.endsWith("$$") && v.length > 4 -> {
                    val inner = formatSymbols(match.groupValues[2], math = true)
                    pushStyle(
                        SpanStyle(
                            fontStyle = FontStyle.Italic,
                            fontFamily = FontFamily.Serif,
                            color = Color(0xFF80D8FF),
                            fontWeight = FontWeight.Medium,
                        )
                    )
                    append(" $inner ")
                    pop()
                }

                // $inline math$
                v.startsWith("$") && v.endsWith("$") && v.length > 2 && !v.startsWith("$$") -> {
                    val inner = formatSymbols(match.groupValues[4], math = true)
                    pushStyle(
                        SpanStyle(
                            fontStyle = FontStyle.Italic,
                            fontFamily = FontFamily.Serif,
                            color = Color(0xFF80D8FF),
                            fontWeight = FontWeight.Medium,
                        )
                    )
                    append(inner)
                    pop()
                }

                // **bold**
                v.startsWith("**") && v.endsWith("**") -> {
                    val inner = parseInlineMarkdownWithMath(match.groupValues[6], defaultColor)
                    pushStyle(SpanStyle(fontWeight = FontWeight.Bold, color = Color.White))
                    append(inner)
                    pop()
                }

                // *italic*
                v.startsWith("*") && v.endsWith("*") -> {
                    val inner = parseInlineMarkdownWithMath(match.groupValues[8], defaultColor)
                    pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                    append(inner)
                    pop()
                }

                // `code`
                v.startsWith("`") && v.endsWith("`") -> {
                    val inner = match.groupValues[10]
                    pushStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Medium,
                            background = Color(0xFF263238),
                            color = Color(0xFF80D8FF),
                        )
                    )
                    append(" $inner ")
                    pop()
                }

                // Lone symbol macro matched
                else -> {
                    append(formatSymbols(v))
                }
            }
            cursor = range.last + 1
        }

        if (cursor < text.length) {
            val remaining = text.substring(cursor)
            append(formatSymbols(remaining))
        }
    }
}
