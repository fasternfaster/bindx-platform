package org.bindx.runtime.common.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.unit.em

/**
 * Shared mathematical symbol formatter and inline rich markdown renderer (SPOKE-02.9, SPOKE-03.2.3).
 * Converts LaTeX math notation, symbols, exponents, and delimiters ($...$) into clean Unicode glyphs
 * and styled typography for Spoke Chat and Inspector.
 */
object MathSymbolFormatter {

    val superscriptMap = mapOf(
        '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴',
        '5' to '⁵', '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹',
        '+' to '⁺', '-' to '⁻', '=' to '⁼', '(' to '⁽', ')' to '⁾',
        'a' to 'ᵃ', 'b' to 'ᵇ', 'c' to 'ᶜ', 'd' to 'ᵈ', 'e' to 'ᵉ', 'f' to 'ᶠ', 'g' to 'ᵍ',
        'h' to 'ʰ', 'i' to 'ⁱ', 'j' to 'ʲ', 'k' to 'ᵏ', 'l' to 'ˡ', 'm' to 'ᵐ', 'n' to 'ⁿ',
        'o' to 'ᵒ', 'p' to 'ᵖ', 'r' to 'ʳ', 's' to 'ˢ', 't' to 'ᵗ', 'u' to 'ᵘ', 'v' to 'ᵛ',
        'w' to 'ʷ', 'x' to 'ˣ', 'y' to 'ʸ', 'z' to 'ᶻ',
        'A' to 'ᴬ', 'B' to 'ᴮ', 'D' to 'ᴰ', 'E' to 'ᴱ', 'G' to 'ᴳ', 'H' to 'ᴴ', 'I' to 'ᴵ',
        'J' to 'ᴶ', 'K' to 'ᴷ', 'L' to 'ᴸ', 'M' to 'ᴹ', 'N' to 'ᴺ', 'O' to 'ᴼ', 'P' to 'ᴾ',
        'R' to 'ᴿ', 'T' to 'ᵀ', 'U' to 'ᵁ', 'V' to 'ⱽ', 'W' to 'ᵂ',
        'α' to 'ᵅ', 'β' to 'ᵝ', 'γ' to 'ᵞ', 'δ' to 'ᵟ', 'θ' to 'ᶿ', 'φ' to 'ᵠ', 'χ' to 'ᵡ'
    )

    val subscriptMap = mapOf(
        '0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄',
        '5' to '₅', '6' to '₆', '7' to '₇', '8' to '₈', '9' to '₉',
        '+' to '₊', '-' to '₋', '=' to '₌', '(' to '₍', ')' to '₎',
        'a' to 'ₐ', 'e' to 'ₑ', 'h' to 'ₕ', 'i' to 'ᵢ', 'j' to 'ⱼ', 'k' to 'ₖ', 'l' to 'ₗ',
        'm' to 'ₘ', 'n' to 'ₙ', 'o' to 'ₒ', 'p' to 'ₚ', 'r' to 'ᵣ', 's' to 'ₛ', 't' to 'ₜ',
        'u' to 'ᵤ', 'v' to 'ᵥ', 'x' to 'ₓ',
        'β' to 'ᵦ', 'γ' to 'ᵧ', 'ρ' to 'ᵨ', 'φ' to 'ᵩ', 'χ' to 'ᵪ'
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
    private val exponentRegex = Regex("""\^([0-9a-zA-Zα-ωΑ-Ω+\-()=]+)""")
    private val bracedSubscriptRegex = Regex("""_\{([^{}]*)\}""")
    private val subscriptRegex = Regex("""(?<=[A-Za-z0-9\])}])_([0-9a-zα-ω+\-()=]+)""")
    private val chemicalSubscriptRegex = Regex("""(?<=[A-Z][a-z]?)_([0-9]+)""")

    /**
     * Converts common LaTeX symbols, superscripts, subscripts, and chemical formulas in [raw]
     * to clean Unicode characters or <sup>/<sub> tags when Unicode lacks dedicated glyphs (e.g. π).
     * Snake_case prose is untouched when [math] is false.
     */
    fun formatSymbols(raw: String, math: Boolean = false): String {
        var s = raw
        for ((regex, rep) in symbolReplacements) {
            s = regex.replace(s, rep)
        }
        s = bracedExponentRegex.replace(s) { match ->
            val inner = match.groupValues[1].filter { it != ' ' }
            val mapped = inner.map { superscriptMap[it] }
            if (mapped.all { it != null }) {
                mapped.filterNotNull().joinToString("")
            } else {
                "<sup>$inner</sup>"
            }
        }
        s = exponentRegex.replace(s) { match ->
            val inner = match.groupValues[1]
            val mapped = inner.map { superscriptMap[it] }
            if (mapped.all { it != null }) {
                mapped.filterNotNull().joinToString("")
            } else {
                "<sup>$inner</sup>"
            }
        }
        s = bracedSubscriptRegex.replace(s) { match ->
            val inner = match.groupValues[1].filter { it != ' ' }
            val mapped = inner.map { subscriptMap[it] }
            if (mapped.all { it != null }) {
                mapped.filterNotNull().joinToString("")
            } else {
                "<sub>$inner</sub>"
            }
        }
        s = chemicalSubscriptRegex.replace(s) { match ->
            match.groupValues[1].map { subscriptMap[it] ?: it }.joinToString("")
        }
        if (math) {
            s = subscriptRegex.replace(s) { match ->
                val inner = match.groupValues[1]
                val mapped = inner.map { subscriptMap[it] }
                if (mapped.all { it != null }) {
                    mapped.filterNotNull().joinToString("")
                } else {
                    "<sub>$inner</sub>"
                }
            }
        }
        return s
    }

    private fun AnnotatedString.Builder.appendFormattedWithSubSuper(content: String) {
        val tagRegex = Regex("""(<sup>([^<]+)</sup>)|(<sub>([^<]+)</sub>)""")
        var cursor = 0
        for (m in tagRegex.findAll(content)) {
            if (m.range.first > cursor) {
                append(content.substring(cursor, m.range.first))
            }
            if (m.value.startsWith("<sup>")) {
                pushStyle(SpanStyle(baselineShift = BaselineShift.Superscript, fontSize = 0.75.em))
                append(formatSymbols(m.groupValues[2]))
                pop()
            } else if (m.value.startsWith("<sub>")) {
                pushStyle(SpanStyle(baselineShift = BaselineShift.Subscript, fontSize = 0.75.em))
                append(formatSymbols(m.groupValues[4]))
                pop()
            }
            cursor = m.range.last + 1
        }
        if (cursor < content.length) {
            append(content.substring(cursor))
        }
    }

    /**
     * Parses inline markdown and math delimiters ($...$, $$...$$, **bold**, *italic*, `code`, <sup>...</sup>, <sub>...</sub>)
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
        // 6. <sup>superscript</sup>
        // 7. <sub>subscript</sub>
        // 8. Lone symbol macros
        val regex = Regex(
            """(\$\$([^\$]+)\$\$)|(\$(?!\s)([^\$\n]+?)(?<!\s)\$)|(\*\*([^*]+)\*\*)|(\*([^*]+)\*)|(`([^`]+)`)|(<sup>([^<]+)</sup>)|(<sub>([^<]+)</sub>)|(\\times\b|\\approx\b|\\cdot\b|\\neq\b|\\leq\b|\\geq\b|\\pm\b)"""
        )
        val matches = regex.findAll(text)

        for (match in matches) {
            val range = match.range
            if (range.first > cursor) {
                val plainChunk = text.substring(cursor, range.first)
                appendFormattedWithSubSuper(formatSymbols(plainChunk))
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
                    append(" ")
                    appendFormattedWithSubSuper(inner)
                    append(" ")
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
                    appendFormattedWithSubSuper(inner)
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

                // <sup>superscript</sup>
                v.startsWith("<sup>") && v.endsWith("</sup>") -> {
                    val inner = match.groupValues[12]
                    pushStyle(SpanStyle(baselineShift = BaselineShift.Superscript, fontSize = 0.75.em))
                    append(formatSymbols(inner))
                    pop()
                }

                // <sub>subscript</sub>
                v.startsWith("<sub>") && v.endsWith("</sub>") -> {
                    val inner = match.groupValues[14]
                    pushStyle(SpanStyle(baselineShift = BaselineShift.Subscript, fontSize = 0.75.em))
                    append(formatSymbols(inner))
                    pop()
                }

                // Lone symbol macro matched
                else -> {
                    appendFormattedWithSubSuper(formatSymbols(v))
                }
            }
            cursor = range.last + 1
        }

        if (cursor < text.length) {
            val remaining = text.substring(cursor)
            appendFormattedWithSubSuper(formatSymbols(remaining))
        }
    }
}
