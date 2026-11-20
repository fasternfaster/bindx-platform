package org.bindx.runtime.common.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.em

/**
 * Shared mathematical symbol formatter and inline rich markdown renderer (SPOKE-02.9, INSP-01.2.3).
 * Converts LaTeX math notation, symbols, fractions, square roots, matrices, exponents, and delimiters
 * ($$...$$, $...$, \(...\), \[...\]) into clean Unicode glyphs and styled typography for Spoke Chat and Inspector.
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
        'α' to 'ᵅ', 'β' to 'ᵝ', 'γ' to 'ᵞ', 'δ' to 'ᵟ', 'θ' to 'ᶿ', 'φ' to 'ᵠ', 'χ' to 'ᵡ',
    )

    val subscriptMap = mapOf(
        '0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄',
        '5' to '₅', '6' to '₆', '7' to '₇', '8' to '₈', '9' to '₉',
        '+' to '₊', '-' to '₋', '=' to '₌', '(' to '₍', ')' to '₎',
        'a' to 'ₐ', 'e' to 'ₑ', 'h' to 'ₕ', 'i' to 'ᵢ', 'j' to 'ⱼ', 'k' to 'ₖ', 'l' to 'ₗ',
        'm' to 'ₘ', 'n' to 'ₙ', 'o' to 'ₒ', 'p' to 'ₚ', 'r' to 'ᵣ', 's' to 'ₛ', 't' to 'ₜ',
        'u' to 'ᵤ', 'v' to 'ᵥ', 'x' to 'ₓ',
        'β' to 'ᵦ', 'γ' to 'ᵧ', 'ρ' to 'ᵨ', 'φ' to 'ᵩ', 'χ' to 'ᵪ',
    )

    private val blackboardBoldMap = mapOf(
        'R' to "ℝ", 'C' to "ℂ", 'N' to "ℕ", 'Z' to "ℤ", 'Q' to "ℚ",
        'P' to "ℙ", 'E' to "𝔼", 'H' to "ℍ", 'F' to "𝔽", '1' to "𝟙",
    )

    private val symbolReplacements = listOf(
        // Delimiters & Spacing
        Regex("""\\quad(?![a-zA-Z])""") to "  ",
        Regex("""\\qquad(?![a-zA-Z])""") to "    ",
        Regex("""\\,|\\:|\\;""") to " ",
        Regex("""\\!""") to "",
        Regex("""\\\{""") to "{",
        Regex("""\\\}""") to "}",
        Regex("""\\%""") to "%",
        Regex("""\\&""") to "&",
        Regex("""\\#""") to "#",
        Regex("""\\_""") to "_",
        Regex("""\\left(?![a-zA-Z])|\\right(?![a-zA-Z])""") to "",
        Regex("""\\(?:displaystyle|textstyle|scriptstyle|scriptscriptstyle)(?![a-zA-Z])""") to "",
        Regex("""\\(?:limits|nolimits)(?![a-zA-Z])""") to "",

        // Operators & Relations
        Regex("""\\times(?![a-zA-Z])""") to "×",
        Regex("""\\cdot(?![a-zA-Z])""") to "·",
        Regex("""\\div(?![a-zA-Z])""") to "÷",
        Regex("""\\approx(?![a-zA-Z])""") to "≈",
        Regex("""\\neq(?![a-zA-Z])|\\ne(?![a-zA-Z])""") to "≠",
        Regex("""\\leq(?![a-zA-Z])|\\le(?![a-zA-Z])""") to "≤",
        Regex("""\\geq(?![a-zA-Z])|\\ge(?![a-zA-Z])""") to "≥",
        Regex("""\\pm(?![a-zA-Z])""") to "±",
        Regex("""\\mp(?![a-zA-Z])""") to "∓",
        Regex("""\\degree(?![a-zA-Z])|\^\\circ(?![a-zA-Z])""") to "°",
        Regex("""\\circ(?![a-zA-Z])""") to "°",
        Regex("""\\infty(?![a-zA-Z])""") to "∞",
        Regex("""\\equiv(?![a-zA-Z])""") to "≡",
        Regex("""\\sim(?![a-zA-Z])""") to "∼",
        Regex("""\\simeq(?![a-zA-Z])""") to "≃",
        Regex("""\\cong(?![a-zA-Z])""") to "≅",
        Regex("""\\asymp(?![a-zA-Z])""") to "≍",
        Regex("""\\propto(?![a-zA-Z])""") to "∝",
        Regex("""\\ll(?![a-zA-Z])""") to "≪",
        Regex("""\\gg(?![a-zA-Z])""") to "≫",
        Regex("""\\parallel(?![a-zA-Z])""") to "∥",
        Regex("""\\perp(?![a-zA-Z])""") to "⊥",
        Regex("""\\angle(?![a-zA-Z])""") to "∠",
        Regex("""\\hbar(?![a-zA-Z])""") to "ℏ",
        Regex("""\\ell(?![a-zA-Z])""") to "ℓ",
        Regex("""\\Re(?![a-zA-Z])""") to "ℜ",
        Regex("""\\Im(?![a-zA-Z])""") to "ℑ",
        Regex("""\\aleph(?![a-zA-Z])""") to "ℵ",
        Regex("""\\prime(?![a-zA-Z])""") to "′",

        // Sums, Products, Integrals
        Regex("""\\sum(?![a-zA-Z])""") to "∑",
        Regex("""\\prod(?![a-zA-Z])""") to "∏",
        Regex("""\\coprod(?![a-zA-Z])""") to "∐",
        Regex("""\\iint(?![a-zA-Z])""") to "∬",
        Regex("""\\iiint(?![a-zA-Z])""") to "∭",
        Regex("""\\oint(?![a-zA-Z])""") to "∮",
        Regex("""\\oiint(?![a-zA-Z])""") to "∯",
        Regex("""\\int(?![a-zA-Z])""") to "∫",
        Regex("""\\partial(?![a-zA-Z])""") to "∂",
        Regex("""\\nabla(?![a-zA-Z])""") to "∇",

        // Logic & Set Theory
        Regex("""\\in(?![a-zA-Z])""") to "∈",
        Regex("""\\notin(?![a-zA-Z])""") to "∉",
        Regex("""\\ni(?![a-zA-Z])""") to "∋",
        Regex("""\\subset(?![a-zA-Z])""") to "⊂",
        Regex("""\\supset(?![a-zA-Z])""") to "⊃",
        Regex("""\\subseteq(?![a-zA-Z])""") to "⊆",
        Regex("""\\supseteq(?![a-zA-Z])""") to "⊇",
        Regex("""\\nsubseteq(?![a-zA-Z])""") to "⊈",
        Regex("""\\cup(?![a-zA-Z])""") to "∪",
        Regex("""\\cap(?![a-zA-Z])""") to "∩",
        Regex("""\\setminus(?![a-zA-Z])""") to "∖",
        Regex("""\\emptyset(?![a-zA-Z])|\\varnothing(?![a-zA-Z])""") to "∅",
        Regex("""\\forall(?![a-zA-Z])""") to "∀",
        Regex("""\\exists(?![a-zA-Z])""") to "∃",
        Regex("""\\nexists(?![a-zA-Z])""") to "∄",
        Regex("""\\neg(?![a-zA-Z])|\\lnot(?![a-zA-Z])""") to "¬",
        Regex("""\\land(?![a-zA-Z])|\\wedge(?![a-zA-Z])""") to "∧",
        Regex("""\\lor(?![a-zA-Z])|\\vee(?![a-zA-Z])""") to "∨",
        Regex("""\\oplus(?![a-zA-Z])""") to "⊕",
        Regex("""\\ominus(?![a-zA-Z])""") to "⊖",
        Regex("""\\otimes(?![a-zA-Z])""") to "⊗",
        Regex("""\\odot(?![a-zA-Z])""") to "⊙",

        // Arrows
        Regex("""\\implies(?![a-zA-Z])""") to "⟹",
        Regex("""\\impliedby(?![a-zA-Z])""") to "⟸",
        Regex("""\\iff(?![a-zA-Z])""") to "⟺",
        Regex("""\\to(?![a-zA-Z])|\\rightarrow(?![a-zA-Z])""") to "→",
        Regex("""\\leftarrow(?![a-zA-Z])""") to "←",
        Regex("""\\Rightarrow(?![a-zA-Z])""") to "⇒",
        Regex("""\\Leftarrow(?![a-zA-Z])""") to "⇐",
        Regex("""\\Leftrightarrow(?![a-zA-Z])""") to "⇔",
        Regex("""\\mapsto(?![a-zA-Z])""") to "↦",
        Regex("""\\uparrow(?![a-zA-Z])""") to "↑",
        Regex("""\\downarrow(?![a-zA-Z])""") to "↓",
        Regex("""\\updownarrow(?![a-zA-Z])""") to "↕",
        Regex("""\\Uparrow(?![a-zA-Z])""") to "⇑",
        Regex("""\\Downarrow(?![a-zA-Z])""") to "⇓",
        Regex("""\\longleftarrow(?![a-zA-Z])""") to "⟵",
        Regex("""\\longrightarrow(?![a-zA-Z])""") to "⟶",
        Regex("""\\longleftrightarrow(?![a-zA-Z])""") to "⟷",

        // Dots
        Regex("""\\cdots(?![a-zA-Z])""") to "⋯",
        Regex("""\\ddots(?![a-zA-Z])""") to "⋱",
        Regex("""\\vdots(?![a-zA-Z])""") to "⋮",
        Regex("""\\dots(?![a-zA-Z])|\\ldots(?![a-zA-Z])""") to "…",

        // Greek uppercase
        Regex("""\\Gamma(?![a-zA-Z])""") to "Γ",
        Regex("""\\Delta(?![a-zA-Z])""") to "Δ",
        Regex("""\\Theta(?![a-zA-Z])""") to "Θ",
        Regex("""\\Lambda(?![a-zA-Z])""") to "Λ",
        Regex("""\\Xi(?![a-zA-Z])""") to "Ξ",
        Regex("""\\Pi(?![a-zA-Z])""") to "Π",
        Regex("""\\Sigma(?![a-zA-Z])""") to "Σ",
        Regex("""\\Upsilon(?![a-zA-Z])""") to "Υ",
        Regex("""\\Phi(?![a-zA-Z])""") to "Φ",
        Regex("""\\Psi(?![a-zA-Z])""") to "Ψ",
        Regex("""\\Omega(?![a-zA-Z])""") to "Ω",

        // Greek lowercase
        Regex("""\\alpha(?![a-zA-Z])""") to "α",
        Regex("""\\beta(?![a-zA-Z])""") to "β",
        Regex("""\\gamma(?![a-zA-Z])""") to "γ",
        Regex("""\\delta(?![a-zA-Z])""") to "δ",
        Regex("""\\epsilon(?![a-zA-Z])|\\varepsilon(?![a-zA-Z])""") to "ε",
        Regex("""\\zeta(?![a-zA-Z])""") to "ζ",
        Regex("""\\eta(?![a-zA-Z])""") to "η",
        Regex("""\\theta(?![a-zA-Z])|\\vartheta(?![a-zA-Z])""") to "θ",
        Regex("""\\iota(?![a-zA-Z])""") to "ι",
        Regex("""\\kappa(?![a-zA-Z])""") to "κ",
        Regex("""\\lambda(?![a-zA-Z])""") to "λ",
        Regex("""\\mu(?![a-zA-Z])""") to "μ",
        Regex("""\\nu(?![a-zA-Z])""") to "ν",
        Regex("""\\xi(?![a-zA-Z])""") to "ξ",
        Regex("""\\pi(?![a-zA-Z])|\\varpi(?![a-zA-Z])""") to "π",
        Regex("""\\rho(?![a-zA-Z])|\\varrho(?![a-zA-Z])""") to "ρ",
        Regex("""\\sigma(?![a-zA-Z])|\\varsigma(?![a-zA-Z])""") to "σ",
        Regex("""\\tau(?![a-zA-Z])""") to "τ",
        Regex("""\\upsilon(?![a-zA-Z])""") to "υ",
        Regex("""\\phi(?![a-zA-Z])|\\varphi(?![a-zA-Z])""") to "φ",
        Regex("""\\chi(?![a-zA-Z])""") to "χ",
        Regex("""\\psi(?![a-zA-Z])""") to "ψ",
        Regex("""\\omega(?![a-zA-Z])""") to "ω",

        // Standard Functions
        Regex("""\\(sin|cos|tan|sec|csc|cot|arcsin|arccos|arctan|sinh|cosh|tanh|ln|log|exp|lg|lim|max|min|sup|inf|det|gcd|deg|dim|ker|hom|arg)(?![a-zA-Z])""") to "$1",

        // Text styling wrappers inside math
        Regex("""\\(?:text|mathrm|mathbf|mathit|textbf|textit|bm|boldsymbol|operatorname)\{([^{}]+)\}""") to "$1",

        // Accents
        Regex("""\\vec\{([^{}]+)\}""") to "$1⃗",
        Regex("""\\hat\{([^{}]+)\}""") to "$1̂",
        Regex("""\\bar\{([^{}]+)\}""") to "$1̄",
        Regex("""\\dot\{([^{}]+)\}""") to "$1̇",
        Regex("""\\ddot\{([^{}]+)\}""") to "$1̈",
        Regex("""\\tilde\{([^{}]+)\}""") to "$1̃",
        Regex("""\\overline\{([^{}]+)\}""") to "$1̄",
    )

    private val bracedExponentRegex = Regex("""\^\{([^{}]*)\}""")
    private val exponentRegex = Regex("""\^([0-9a-zA-Zα-ωΑ-Ω+\-()=]+)""")
    private val bracedSubscriptRegex = Regex("""_\{([^{}]*)\}""")
    private val subscriptRegex = Regex("""(?<=[A-Za-z0-9\])}])_([0-9a-zα-ω+\-()=]+)""")
    private val chemicalSubscriptRegex = Regex("""(?<=[A-Z][a-z]?)_([0-9]+)""")
    private val underlinePrefixRegex = Regex("""\\underline(?![a-zA-Z])""")
    private val inlineHtmlOpenTagRegex = Regex("""<(u|sup|sub)>""", RegexOption.IGNORE_CASE)
    private val inlineMarkdownRegex = Regex(
        """(\$\$([\s\S]+?)\$\$)|(\\\[([\s\S]+?)\\\])|(\\\(([\s\S]+?)\\\))|(\$(?!\s)([^\$\n]+?)(?<!\s)\$)|(\*\*([^*]+)\*\*)|(\*([^*]+)\*)|(`([^`]+)`)|(<sup>([^<]+)</sup>)|(<sub>([^<]+)</sub>)|(\\times(?![a-zA-Z])|\\approx(?![a-zA-Z])|\\cdot(?![a-zA-Z])|\\neq(?![a-zA-Z])|\\leq(?![a-zA-Z])|\\geq(?![a-zA-Z])|\\pm(?![a-zA-Z])|\\mp(?![a-zA-Z])|\\sqrt(?![a-zA-Z])|\\frac(?![a-zA-Z])|\\sum(?![a-zA-Z])|\\int(?![a-zA-Z])|\\alpha(?![a-zA-Z])|\\beta(?![a-zA-Z])|\\gamma(?![a-zA-Z])|\\pi(?![a-zA-Z])|\\degree(?![a-zA-Z]))|(\[([^\]\n]+)\]\((https?://[^)\s]+)\))""",
    )

    /**
     * Extracts balanced curly braces `{...}` starting at [startIndex] (skipping any leading whitespace).
     * Returns the inner content and the index immediately following the closing brace, or null if unbalanced.
     */
    fun extractBalancedBraces(text: String, startIndex: Int): Pair<String, Int>? {
        var i = startIndex
        while (i < text.length && text[i].isWhitespace()) i++
        if (i >= text.length || text[i] != '{') return null
        val contentStart = i + 1
        var depth = 1
        var j = contentStart
        while (j < text.length && depth > 0) {
            val c = text[j]
            if (c == '\\') {
                j += 2
                continue
            }
            if (c == '{') {
                depth++
            } else if (c == '}') {
                depth--
            }
            j++
        }
        if (depth == 0) {
            return Pair(text.substring(contentStart, j - 1), j)
        }
        return null
    }

    private fun needsParens(expr: String): Boolean {
        val trimmed = expr.trim()
        if (trimmed.startsWith("(") && trimmed.endsWith(")")) {
            var depth = 0
            var allEnclosed = true
            for (idx in 0 until trimmed.length - 1) {
                if (trimmed[idx] == '(') {
                    depth++
                } else if (trimmed[idx] == ')') {
                    depth--
                }
                if (depth == 0) {
                    allEnclosed = false
                    break
                }
            }
            if (allEnclosed) return false
        }
        val operators = listOf('+', '-', '±', '∓', '=', '<', '>', '≤', '≥', '×', '·', '/', '÷')
        val stripped = if (trimmed.startsWith("-") || trimmed.startsWith("+")) trimmed.substring(1).trim() else trimmed
        return operators.any { stripped.contains(it) } || stripped.contains(" ")
    }

    private fun formatFractions(text: String): String {
        val fracPrefixRegex = Regex("""\\(?:frac|dfrac|tfrac|cfrac)(?![a-zA-Z])""")
        var s = text
        while (true) {
            val match = fracPrefixRegex.find(s) ?: break
            val startIdx = match.range.first
            val afterPrefix = match.range.last + 1

            val numPair = extractBalancedBraces(s, afterPrefix)
            if (numPair == null) {
                val singleMatch = Regex("""^\\(?:frac|dfrac|tfrac|cfrac)\s*([0-9a-zA-Z])\s*([0-9a-zA-Z])""").find(s.substring(startIdx))
                if (singleMatch != null) {
                    val num = singleMatch.groupValues[1]
                    val den = singleMatch.groupValues[2]
                    s = s.substring(0, startIdx) + "($num / $den)" + s.substring(startIdx + singleMatch.value.length)
                    continue
                }
                break
            }
            val (numRaw, denStart) = numPair
            val denPair = extractBalancedBraces(s, denStart)
            if (denPair == null) break
            val (denRaw, endIdx) = denPair

            val numFormatted = formatSymbols(numRaw, math = true).trim()
            val denFormatted = formatSymbols(denRaw, math = true).trim()

            val numStr = if (needsParens(numFormatted)) "($numFormatted)" else numFormatted
            val denStr = if (needsParens(denFormatted)) "($denFormatted)" else denFormatted

            val fractionStr = if (numStr.startsWith("(") && numStr.endsWith(")")) {
                "$numStr / $denStr"
            } else {
                "($numStr / $denStr)"
            }

            s = s.substring(0, startIdx) + fractionStr + s.substring(endIdx)
        }
        return s
    }

    private fun formatSquareRoots(text: String): String {
        val sqrtRegex = Regex("""\\sqrt(?![a-zA-Z])""")
        var s = text
        while (true) {
            val match = sqrtRegex.find(s) ?: break
            val startIdx = match.range.first
            var cursor = match.range.last + 1
            while (cursor < s.length && s[cursor].isWhitespace()) cursor++

            var rootIndex: String? = null
            if (cursor < s.length && s[cursor] == '[') {
                val closeBracket = s.indexOf(']', cursor)
                if (closeBracket != -1) {
                    rootIndex = s.substring(cursor + 1, closeBracket).trim()
                    cursor = closeBracket + 1
                    while (cursor < s.length && s[cursor].isWhitespace()) cursor++
                }
            }

            val bracesPair = extractBalancedBraces(s, cursor)
            if (bracesPair != null) {
                val (innerRaw, endIdx) = bracesPair
                val innerFormatted = formatSymbols(innerRaw, math = true).trim()
                val radical = when (rootIndex) {
                    null, "2" -> "√"

                    "3" -> "∛"

                    "4" -> "∜"

                    else -> {
                        val sup = rootIndex.map { superscriptMap[it] ?: it }.joinToString("")
                        "$sup√"
                    }
                }
                s = s.substring(0, startIdx) + "$radical($innerFormatted)" + s.substring(endIdx)
            } else {
                val singleMatch = Regex("""^\\sqrt\s*([0-9a-zA-Zα-ωΑ-Ω])""").find(s.substring(startIdx))
                if (singleMatch != null) {
                    val token = singleMatch.groupValues[1]
                    s = s.substring(0, startIdx) + "√$token" + s.substring(startIdx + singleMatch.value.length)
                } else {
                    s = s.substring(0, startIdx) + "√" + s.substring(match.range.last + 1)
                }
            }
        }
        return s
    }

    private fun formatBinomials(text: String): String {
        val binomRegex = Regex("""\\binom(?![a-zA-Z])""")
        var s = text
        while (true) {
            val match = binomRegex.find(s) ?: break
            val startIdx = match.range.first
            val nPair = extractBalancedBraces(s, match.range.last + 1) ?: break
            val (nRaw, kStart) = nPair
            val kPair = extractBalancedBraces(s, kStart) ?: break
            val (kRaw, endIdx) = kPair
            val nFormatted = formatSymbols(nRaw, math = true).trim()
            val kFormatted = formatSymbols(kRaw, math = true).trim()
            s = s.substring(0, startIdx) + "($nFormatted choose $kFormatted)" + s.substring(endIdx)
        }
        return s
    }

    private fun formatUnderlines(
        text: String,
        math: Boolean,
    ): String {
        var s = text
        var searchFrom = 0
        while (true) {
            val match = underlinePrefixRegex.find(s, searchFrom) ?: break
            val startIdx = match.range.first
            val braces = extractBalancedBraces(s, match.range.last + 1)
            if (braces == null) {
                searchFrom = match.range.last + 1
                continue
            }
            val (innerRaw, endIdx) = braces
            val innerFormatted = formatSymbols(innerRaw, math = math)
            val replacement = "<u>$innerFormatted</u>"
            s = s.substring(0, startIdx) + replacement + s.substring(endIdx)
            searchFrom = startIdx + replacement.length
        }
        return s
    }

    private fun formatEnvironments(input: String): String {
        val envRegex = Regex("""\\begin\{([a-zA-Z*]+)\}(?:\{[^{}]*\})?([\s\S]*?)\\end\{\1\}""")
        return envRegex.replace(input) { match ->
            val env = match.groupValues[1]
            val body = match.groupValues[2].trim()
            when (env) {
                "pmatrix" -> formatMatrix(body, "(", ")")

                "bmatrix", "matrix", "array" -> formatMatrix(body, "[", "]")

                "Bmatrix" -> formatMatrix(body, "{", "}")

                "vmatrix" -> formatMatrix(body, "|", "|")

                "Vmatrix" -> formatMatrix(body, "‖", "‖")

                "cases" -> formatCases(body)

                "aligned", "align", "align*" -> {
                    body.split(Regex("""\\\\|\\cr""")).joinToString("\n") { line ->
                        line.replace("&", "").trim()
                    }
                }

                else -> body
            }
        }
    }

    private fun formatMatrix(body: String, openBracket: String, closeBracket: String): String {
        val rows = body.split(Regex("""\\\\|\\cr""")).map { it.trim() }.filter { it.isNotEmpty() }
        if (rows.isEmpty()) return "$openBracket $closeBracket"
        val parsedRows = rows.map { row ->
            row.split("&").map { cell -> formatSymbols(cell.trim(), math = true) }
        }
        val colCount = parsedRows.maxOfOrNull { it.size } ?: 0
        val colWidths = IntArray(colCount) { col ->
            parsedRows.maxOfOrNull { row -> row.getOrNull(col)?.length ?: 0 } ?: 0
        }
        return parsedRows.joinToString("\n") { row ->
            val formattedRow = (0 until colCount).joinToString("  ") { col ->
                val cell = row.getOrNull(col) ?: ""
                cell.padEnd(colWidths[col])
            }
            "$openBracket $formattedRow $closeBracket"
        }
    }

    private fun formatCases(body: String): String {
        val rows = body.split(Regex("""\\\\|\\cr""")).map { it.trim() }.filter { it.isNotEmpty() }
        return rows.joinToString("\n") { row ->
            val parts = row.split("&").map { formatSymbols(it.trim(), math = true).replace(Regex(""" {2,}"""), " ") }
            val content = parts.joinToString(", ")
            "{ $content"
        }
    }

    /**
     * Converts common LaTeX symbols, superscripts, subscripts, chemical formulas, fractions,
     * square roots, and matrices in [raw] to clean Unicode characters or <sup>/<sub> tags
     * when Unicode lacks dedicated glyphs (e.g. π).
     * Snake_case prose is untouched when [math] is false.
     */
    fun formatSymbols(raw: String, math: Boolean = false): String {
        var s = raw

        // 1. Environments (matrices, cases, aligned)
        s = formatEnvironments(s)

        // 2. Fractions (\frac, \dfrac, \tfrac, \cfrac) with balanced braces
        s = formatFractions(s)

        // 3. Square roots (\sqrt{x}, \sqrt[n]{x}) with balanced braces
        s = formatSquareRoots(s)

        // 4. Binomial coefficients (\binom{n}{k})
        s = formatBinomials(s)

        // 4b. Underlined spans (\underline{...}) with balanced braces
        s = formatUnderlines(s, math = math)

        // 5. Blackboard bold: \mathbb{R} -> ℝ
        s = Regex("""\\mathbb\{([A-Za-z0-9])\}""").replace(s) { match ->
            val ch = match.groupValues[1].firstOrNull() ?: ' '
            blackboardBoldMap[ch] ?: ch.toString()
        }

        // 6. Common LaTeX symbol replacements
        for ((regex, rep) in symbolReplacements) {
            s = regex.replace(s, rep)
        }

        // 7. Unwrap remaining text styling wrappers
        var prevS = ""
        while (s != prevS) {
            prevS = s
            s = Regex("""\\(?:text|mathrm|mathbf|mathit|textbf|textit|bm|boldsymbol|operatorname)\{([^{}]+)\}""").replace(s, "$1")
        }

        // 8. Exponents & superscripts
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

        // 9. Subscripts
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

    private data class InlineTagMatch(
        val tag: String,
        val openStart: Int,
        val openEnd: Int,
        val closeStart: Int,
        val closeEnd: Int,
    )

    private fun findNextBalancedInlineTag(
        text: String,
        startIndex: Int = 0,
        onlyTag: String? = null,
    ): InlineTagMatch? {
        var searchFrom = startIndex
        while (searchFrom < text.length) {
            val openMatch = inlineHtmlOpenTagRegex.find(text, searchFrom) ?: return null
            val tag = openMatch.groupValues[1].lowercase()
            if (onlyTag != null && tag != onlyTag) {
                searchFrom = openMatch.range.last + 1
                continue
            }
            val tagPairRegex = Regex("""<(/?)$tag>""", RegexOption.IGNORE_CASE)
            var depth = 1
            var scanFrom = openMatch.range.last + 1
            while (true) {
                val next = tagPairRegex.find(text, scanFrom) ?: break
                if (next.groupValues[1].isEmpty()) {
                    depth++
                } else {
                    depth--
                    if (depth == 0) {
                        return InlineTagMatch(
                            tag = tag,
                            openStart = openMatch.range.first,
                            openEnd = openMatch.range.last + 1,
                            closeStart = next.range.first,
                            closeEnd = next.range.last + 1,
                        )
                    }
                }
                scanFrom = next.range.last + 1
            }
            searchFrom = openMatch.range.last + 1
        }
        return null
    }

    private fun findFirstUnderlineMacro(
        text: String,
        startIndex: Int,
    ): Triple<Int, String, Int>? {
        var searchFrom = startIndex
        while (searchFrom < text.length) {
            val match = underlinePrefixRegex.find(text, searchFrom) ?: return null
            val braces = extractBalancedBraces(text, match.range.last + 1)
            if (braces != null) {
                return Triple(match.range.first, braces.first, braces.second)
            }
            searchFrom = match.range.last + 1
        }
        return null
    }

    private fun AnnotatedString.Builder.appendFormattedWithSubSuper(content: String) {
        var cursor = 0
        while (cursor < content.length) {
            val tagMatch = findNextBalancedInlineTag(content, cursor) ?: break
            if (tagMatch.openStart > cursor) {
                append(content.substring(cursor, tagMatch.openStart))
            }
            val inner = content.substring(tagMatch.openEnd, tagMatch.closeStart)
            when (tagMatch.tag) {
                "u" -> {
                    pushStyle(SpanStyle(textDecoration = TextDecoration.Underline))
                    appendFormattedWithSubSuper(inner)
                    pop()
                }

                "sup" -> {
                    pushStyle(SpanStyle(baselineShift = BaselineShift.Superscript, fontSize = 0.75.em))
                    appendFormattedWithSubSuper(formatSymbols(inner, math = true))
                    pop()
                }

                "sub" -> {
                    pushStyle(SpanStyle(baselineShift = BaselineShift.Subscript, fontSize = 0.75.em))
                    appendFormattedWithSubSuper(formatSymbols(inner, math = true))
                    pop()
                }
            }
            cursor = tagMatch.closeEnd
        }
        if (cursor < content.length) {
            append(content.substring(cursor))
        }
    }

    /**
     * Parses inline markdown and math delimiters ($...$, $$...$$, \(...\), \[...\], **bold**, *italic*, `code`, <sup>...</sup>, <sub>...</sub>, <u>...</u>, \underline{...}, [text](https://url))
     * into an [AnnotatedString] styled for dark UI.
     */
    fun parseInlineMarkdownWithMath(text: String, defaultColor: Color): AnnotatedString = buildAnnotatedString {
        var cursor = 0
        while (cursor < text.length) {
            val regexMatch = inlineMarkdownRegex.find(text, cursor)
            val underlineMacro = findFirstUnderlineMacro(text, cursor)
            val inlineTag = findNextBalancedInlineTag(text, cursor)

            val nextStart = listOfNotNull(
                regexMatch?.range?.first,
                underlineMacro?.first,
                inlineTag?.openStart,
            ).minOrNull() ?: break

            if (nextStart > cursor) {
                val plainChunk = text.substring(cursor, nextStart)
                appendFormattedWithSubSuper(formatSymbols(plainChunk))
            }

            if (underlineMacro != null && underlineMacro.first == nextStart) {
                pushStyle(SpanStyle(textDecoration = TextDecoration.Underline))
                append(parseInlineMarkdownWithMath(underlineMacro.second, defaultColor))
                pop()
                cursor = underlineMacro.third
                continue
            }

            if (inlineTag != null && inlineTag.openStart == nextStart) {
                val inner = text.substring(inlineTag.openEnd, inlineTag.closeStart)
                when (inlineTag.tag) {
                    "u" -> {
                        pushStyle(SpanStyle(textDecoration = TextDecoration.Underline))
                        append(parseInlineMarkdownWithMath(inner, defaultColor))
                        pop()
                    }

                    "sup" -> {
                        pushStyle(SpanStyle(baselineShift = BaselineShift.Superscript, fontSize = 0.75.em))
                        appendFormattedWithSubSuper(formatSymbols(inner, math = true))
                        pop()
                    }

                    "sub" -> {
                        pushStyle(SpanStyle(baselineShift = BaselineShift.Subscript, fontSize = 0.75.em))
                        appendFormattedWithSubSuper(formatSymbols(inner, math = true))
                        pop()
                    }
                }
                cursor = inlineTag.closeEnd
                continue
            }

            val match = regexMatch!!
            val range = match.range
            val v = match.value
            when {
                // $$block math$$
                v.startsWith("$$") && v.endsWith("$$") && v.length > 4 -> {
                    val inner = formatSymbols(match.groupValues[2].trim(), math = true)
                    pushStyle(
                        SpanStyle(
                            fontStyle = FontStyle.Italic,
                            fontFamily = FontFamily.Serif,
                            color = Color(0xFF80D8FF),
                            fontWeight = FontWeight.Medium,
                        ),
                    )
                    append(" ")
                    appendFormattedWithSubSuper(inner)
                    append(" ")
                    pop()
                }

                // \[block math\]
                v.startsWith("\\[") && v.endsWith("\\]") && v.length > 4 -> {
                    val inner = formatSymbols(match.groupValues[4].trim(), math = true)
                    pushStyle(
                        SpanStyle(
                            fontStyle = FontStyle.Italic,
                            fontFamily = FontFamily.Serif,
                            color = Color(0xFF80D8FF),
                            fontWeight = FontWeight.Medium,
                        ),
                    )
                    append(" ")
                    appendFormattedWithSubSuper(inner)
                    append(" ")
                    pop()
                }

                // \(inline math\)
                v.startsWith("\\(") && v.endsWith("\\)") && v.length > 4 -> {
                    val inner = formatSymbols(match.groupValues[6].trim(), math = true)
                    pushStyle(
                        SpanStyle(
                            fontStyle = FontStyle.Italic,
                            fontFamily = FontFamily.Serif,
                            color = Color(0xFF80D8FF),
                            fontWeight = FontWeight.Medium,
                        ),
                    )
                    appendFormattedWithSubSuper(inner)
                    pop()
                }

                // $inline math$
                v.startsWith("$") && v.endsWith("$") && v.length > 2 && !v.startsWith("$$") -> {
                    val inner = formatSymbols(match.groupValues[8].trim(), math = true)
                    pushStyle(
                        SpanStyle(
                            fontStyle = FontStyle.Italic,
                            fontFamily = FontFamily.Serif,
                            color = Color(0xFF80D8FF),
                            fontWeight = FontWeight.Medium,
                        ),
                    )
                    appendFormattedWithSubSuper(inner)
                    pop()
                }

                // **bold**
                v.startsWith("**") && v.endsWith("**") -> {
                    val inner = parseInlineMarkdownWithMath(match.groupValues[10], defaultColor)
                    pushStyle(SpanStyle(fontWeight = FontWeight.Bold, color = Color.White))
                    append(inner)
                    pop()
                }

                // *italic*
                v.startsWith("*") && v.endsWith("*") -> {
                    val inner = parseInlineMarkdownWithMath(match.groupValues[12], defaultColor)
                    pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                    append(inner)
                    pop()
                }

                // `code`
                v.startsWith("`") && v.endsWith("`") -> {
                    val inner = match.groupValues[14]
                    pushStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Medium,
                            background = Color(0xFF263238),
                            color = Color(0xFF80D8FF),
                        ),
                    )
                    append(" $inner ")
                    pop()
                }

                // <sup>superscript</sup>
                v.startsWith("<sup>") && v.endsWith("</sup>") -> {
                    val inner = match.groupValues[16]
                    pushStyle(SpanStyle(baselineShift = BaselineShift.Superscript, fontSize = 0.75.em))
                    appendFormattedWithSubSuper(formatSymbols(inner, math = true))
                    pop()
                }

                // <sub>subscript</sub>
                v.startsWith("<sub>") && v.endsWith("</sub>") -> {
                    val inner = match.groupValues[18]
                    pushStyle(SpanStyle(baselineShift = BaselineShift.Subscript, fontSize = 0.75.em))
                    appendFormattedWithSubSuper(formatSymbols(inner, math = true))
                    pop()
                }

                // [text](https://url): tappable link (opens via the platform URI handler)
                match.groups[20] != null -> {
                    val inner = parseInlineMarkdownWithMath(match.groupValues[21], defaultColor)
                    val style = TextLinkStyles(SpanStyle(color = Color(0xFF80D8FF), textDecoration = TextDecoration.Underline))
                    withLink(LinkAnnotation.Url(match.groupValues[22], style)) { append(inner) }
                }

                // Lone symbol macro matched
                else -> {
                    appendFormattedWithSubSuper(formatSymbols(v, math = true))
                }
            }
            cursor = range.last + 1
        }

        if (cursor < text.length) {
            val remaining = text.substring(cursor)
            appendFormattedWithSubSuper(formatSymbols(remaining))
        }
    }

    /**
     * Formats a standalone LaTeX / KaTeX / MathJax block formula into an [AnnotatedString]
     * for block display across Spoke Chat and Inspector.
     */
    fun formatMathBlock(rawFormula: String): AnnotatedString {
        val clean = rawFormula.trim()
            .removePrefix("$$").removeSuffix("$$")
            .removePrefix("\\[").removeSuffix("\\]")
            .trim()
        val formatted = formatSymbols(clean, math = true)
        return parseInlineMarkdownWithMath(formatted, Color(0xFF80D8FF))
    }
}
