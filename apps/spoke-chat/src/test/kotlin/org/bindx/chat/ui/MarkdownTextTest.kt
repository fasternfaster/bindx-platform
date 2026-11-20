package org.bindx.chat.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import org.bindx.chat.ui.components.getHeaderStyle
import org.bindx.chat.ui.components.parseMarkdownBlocks
import org.bindx.runtime.common.ui.markdown.MarkdownBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTextTest {
    @Test
    fun parseMarkdownBlocksParsesHeadingsCorrectly() {
        val markdown =
            """
            # Header 1
            ## Header 2
            ### Header 3
            Some paragraph text
            """.trimIndent()

        val blocks = parseMarkdownBlocks(markdown)
        assertEquals(4, blocks.size)

        val h1 = blocks[0] as MarkdownBlock.Header
        assertEquals(1, h1.level)
        assertEquals("Header 1", h1.text)

        val h2 = blocks[1] as MarkdownBlock.Header
        assertEquals(2, h2.level)
        assertEquals("Header 2", h2.text)

        val h3 = blocks[2] as MarkdownBlock.Header
        assertEquals(3, h3.level)
        assertEquals("Header 3", h3.text)

        val p = blocks[3] as MarkdownBlock.Paragraph
        assertEquals("Some paragraph text", p.text)
    }

    @Test
    fun getHeaderStyleReturnsOnSurfaceForH3AndH1() {
        val testOnSurface = Color(0xFFE6E1E5)

        val (h1Size, h1Color) = getHeaderStyle(1, testOnSurface)
        assertEquals(19.sp, h1Size)
        assertEquals(testOnSurface, h1Color)

        val (h2Size, h2Color) = getHeaderStyle(2, testOnSurface)
        assertEquals(16.sp, h2Size)
        assertEquals(Color(0xFF80D8FF), h2Color)

        val (h3Size, h3Color) = getHeaderStyle(3, testOnSurface)
        assertEquals(14.5.sp, h3Size)
        assertEquals(testOnSurface, h3Color)

        val (h4Size, h4Color) = getHeaderStyle(4, testOnSurface)
        assertEquals(14.5.sp, h4Size)
        assertEquals(testOnSurface, h4Color)
    }

    @Test
    fun getHeaderStyleFallsBackToLightContrastWhenOnSurfaceUnspecified() {
        val (h3Size, h3Color) = getHeaderStyle(3, Color.Unspecified)
        assertEquals(14.5.sp, h3Size)
        assertEquals(Color(0xFFECEFF1), h3Color)
    }

    @Test
    fun parseMarkdownBlocksParsesTable() {
        val blocks = parseMarkdownBlocks("| A | B |\n|:--- |:--- |\n| 1 | **x** |\n| 2 | y |\nafter")
        val t = blocks[0] as MarkdownBlock.Table
        assertEquals(listOf("A", "B"), t.header)
        assertEquals(listOf(listOf("1", "**x**"), listOf("2", "y")), t.rows)
        assertTrue(blocks[1] is MarkdownBlock.Paragraph)
    }

    @Test
    fun formatSymbolsUnwrapsBracesAndSubscripts() {
        assertEquals("e<sup>iπ</sup>", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("e^{i\\pi}", math = true))
        assertEquals("e<sup>iπ</sup>", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("e^{i \\pi}", math = true))
        assertEquals("e<sup>π</sup>", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("e^{\\pi}", math = true))
        assertEquals("H₂O", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("H_2O", math = true))
        assertEquals("snake_case", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("snake_case"))
    }

    @Test
    fun formatSymbolsMultiCharacterSubscriptsAndPowers() {
        // Multi-digit and multi-character subscripts (SPOKE-02.9, INSP-01.2.3, Sprint 8 Task 26)
        assertEquals("x₁₂", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("x_{12}", math = true))
        assertEquals("x₁₂", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("x_12", math = true))
        assertEquals("xᵢⱼ", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("x_ij", math = true))
        assertEquals("a₁₂₃", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("a_123", math = true))
        assertEquals("xᵢ₊₁", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("x_{i+1}", math = true))

        // Chemical formulas
        assertEquals("H₂O", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("H_2O"))
        assertEquals("CO₂", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("CO_2"))
        assertEquals("H₂SO₄", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("H_2SO_4"))
        assertEquals("C₆H₁₂O₆", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("C_6H_12O_6"))
        assertEquals("C₆H₁₂O₆", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("C_{6}H_{12}O_{6}"))

        // Multi-digit powers and superscripts
        assertEquals("10²²", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("10^{22}"))
        assertEquals("10²²", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("10^22"))
        assertEquals("10⁻²²", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("10^{-22}"))
        assertEquals("10⁻²²", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("10^-22"))
        assertEquals("b²", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("b^2"))
        assertEquals("xⁿ⁺¹", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("x^{n+1}"))
        assertEquals("x²ᵏ", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("x^2k"))

        // Prose preservation of identifiers
        assertEquals("snake_case_variable", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("snake_case_variable"))
    }

    @Test
    fun inlineMathInsideBoldHasNoDollarSigns() {
        val s = org.bindx.runtime.common.ui.MathSymbolFormatter.parseInlineMarkdownWithMath("**\$5.3\$** and **\$\\times 10\$:**", Color.White)
        assertEquals("5.3 and × 10:", s.text)
    }

    @Test
    fun parseInlineMarkdownWithMultiCharacterMathExpressions() {
        val s1 = org.bindx.runtime.common.ui.MathSymbolFormatter.parseInlineMarkdownWithMath("\$H_2O\$, \$CO_2\$, \$10^{22}\$, and \$x_{12}\$", Color.White)
        assertEquals("H₂O, CO₂, 10²², and x₁₂", s1.text)

        val s2 = org.bindx.runtime.common.ui.MathSymbolFormatter.parseInlineMarkdownWithMath("\$H_2O\$, \$CO_2\$, \$10^22\$, and \$x_12\$", Color.White)
        assertEquals("H₂O, CO₂, 10²², and x₁₂", s2.text)

        val s3 = org.bindx.runtime.common.ui.MathSymbolFormatter.parseInlineMarkdownWithMath("Water is H_2O, carbon dioxide is CO_2, and 10^22 is huge.", Color.White)
        assertEquals("Water is H₂O, carbon dioxide is CO₂, and 10²² is huge.", s3.text)

        val s4 = org.bindx.runtime.common.ui.MathSymbolFormatter.parseInlineMarkdownWithMath("**\$H_2O\$** and **\$10^{22}\$**", Color.White)
        assertEquals("H₂O and 10²²", s4.text)
    }

    @Test
    fun printAllSuperscriptsAndSubscriptsForVisualInspection() {
        println("================== ALL SUPERSCRIPTS (x^char) ==================")
        val supEntries = org.bindx.runtime.common.ui.MathSymbolFormatter.superscriptMap.entries.chunked(10)
        for (chunk in supEntries) {
            println(chunk.joinToString("  ") { (orig, sup) -> "x$sup ($orig)" })
        }

        println("\nContinuous baseline test (superscripts):")
        val allSup = org.bindx.runtime.common.ui.MathSymbolFormatter.superscriptMap.values.joinToString("")
        println("x$allSup")

        println("\n================== ALL SUBSCRIPTS (x_char) ==================")
        val subEntries = org.bindx.runtime.common.ui.MathSymbolFormatter.subscriptMap.entries.chunked(10)
        for (chunk in subEntries) {
            println(chunk.joinToString("  ") { (orig, sub) -> "x$sub ($orig)" })
        }

        println("\nContinuous baseline test (subscripts):")
        val allSub = org.bindx.runtime.common.ui.MathSymbolFormatter.subscriptMap.values.joinToString("")
        println("x$allSub")

        println("\n================== HTML <sup> AND <sub> UI RENDERING ==================")
        val sSup = org.bindx.runtime.common.ui.MathSymbolFormatter.parseInlineMarkdownWithMath("e<sup>π</sup>, e<sup>iπ</sup>, and \$e^{i\\pi}\$", Color.White)
        println("Rendered text (tags stripped): \"${sSup.text}\"")
        println("Total style spans: ${sSup.spanStyles.size}")
        for (span in sSup.spanStyles) {
            println("  Span [${span.start}..${span.end}] ('${sSup.text.substring(span.start, span.end)}'): baselineShift=${span.item.baselineShift}, fontSize=${span.item.fontSize}")
        }
        println("================================================================")

        assertFalse(sSup.text.contains("<sup>"))
        assertFalse(sSup.text.contains("</sup>"))
        assertEquals("eπ, eiπ, and eiπ", sSup.text)
        assertTrue(sSup.spanStyles.any { it.item.baselineShift == androidx.compose.ui.text.style.BaselineShift.Superscript })
    }

    @Test
    fun formatSymbolsQuadraticFormulaAndNestedFractions() {
        // Quadratic formula (Sprint 8 Task 27 / Exit criteria)
        val quad = org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("\\frac{-b \\pm \\sqrt{b^2 - 4ac}}{2a}")
        assertEquals("(-b ± √(b² - 4ac)) / 2a", quad)

        // Standard fractions
        assertEquals("(a / b)", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("\\frac{a}{b}"))
        assertEquals("(1 / 2)", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("\\frac{1}{2}"))
        assertEquals("(a + b) / (c + d)", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("\\frac{a + b}{c + d}"))

        // Nested fractions
        val nested = org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("\\frac{1}{1 + \\frac{1}{x}}")
        assertEquals("(1 / (1 + (1 / x)))", nested)
    }

    @Test
    fun formatSymbolsSquareRootsAndIndices() {
        assertEquals("√(x)", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("\\sqrt{x}"))
        assertEquals("∛(8)", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("\\sqrt[3]{8}"))
        assertEquals("ⁿ√(x)", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("\\sqrt[n]{x}"))
        assertEquals("√(b² - 4ac)", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("\\sqrt{b^2 - 4ac}"))
        assertEquals("√2", org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("\\sqrt 2"))
    }

    @Test
    fun formatSymbolsMatricesAndCases() {
        val pmatrix = org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols(
            """
            \begin{pmatrix}
            1 & 2 \\
            3 & 4
            \end{pmatrix}
            """.trimIndent(),
            math = true,
        )
        assertTrue(pmatrix.contains("( 1  2 )"))
        assertTrue(pmatrix.contains("( 3  4 )"))

        val bmatrix = org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols(
            """
            \begin{bmatrix}
            a & b \\
            c & d
            \end{bmatrix}
            """.trimIndent(),
            math = true,
        )
        assertTrue(bmatrix.contains("[ a  b ]"))
        assertTrue(bmatrix.contains("[ c  d ]"))

        val cases = org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols(
            """
            \begin{cases}
            x & \text{if } x \ge 0 \\
            -x & \text{otherwise}
            \end{cases}
            """.trimIndent(),
            math = true,
        )
        assertTrue(cases.contains("{ x, if x ≥ 0"))
        assertTrue(cases.contains("{ -x, otherwise"))
    }

    @Test
    fun formatSymbolsSummationsIntegralsAndBlackboard() {
        val sum = org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("\\sum_{i=1}^n x_i", math = true)
        assertEquals("∑ᵢ₌₁ⁿ xᵢ", sum)

        val integral = org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("\\int_{0}^{1} x^2 dx", math = true)
        assertEquals("∫₀¹ x² dx", integral)

        val bb = org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols("\\forall x \\in \\mathbb{R}, \\mathbb{C}, \\mathbb{Z}, \\mathbb{N}")
        assertEquals("∀ x ∈ ℝ, ℂ, ℤ, ℕ", bb)
    }

    @Test
    fun parseInlineMarkdownWithAllMathDelimiters() {
        // Block delimiter \[...\]
        val blockBracket = org.bindx.runtime.common.ui.MathSymbolFormatter.parseInlineMarkdownWithMath("\\[ x = \\frac{-b \\pm \\sqrt{b^2 - 4ac}}{2a} \\]", Color.White)
        assertEquals(" x = (-b ± √(b² - 4ac)) / 2a ", blockBracket.text)

        // Block delimiter $$...$$
        val blockDollar = org.bindx.runtime.common.ui.MathSymbolFormatter.parseInlineMarkdownWithMath("\$\$ x = \\frac{a}{b} \$\$", Color.White)
        assertEquals(" x = (a / b) ", blockDollar.text)

        // Inline delimiter \(...\)
        val inlineParen = org.bindx.runtime.common.ui.MathSymbolFormatter.parseInlineMarkdownWithMath("The variable \\( x = 5 \\) is set.", Color.White)
        assertEquals("The variable x = 5 is set.", inlineParen.text)

        // Inline delimiter $...$
        val inlineDollar = org.bindx.runtime.common.ui.MathSymbolFormatter.parseInlineMarkdownWithMath("The variable \$x = 5\$ is set.", Color.White)
        assertEquals("The variable x = 5 is set.", inlineDollar.text)
    }

    @Test
    fun parseMarkdownBlocksParsesMathBlockProperly() {
        val markdown =
            """
            # Quadratic Formula
            Here is the formula:
            $$
            x = \frac{-b \pm \sqrt{b^2 - 4ac}}{2a}
            $$
            And via LaTeX brackets:
            \[
            E = mc^2
            \]
            Done.
            """.trimIndent()

        val blocks = parseMarkdownBlocks(markdown)
        assertEquals(6, blocks.size)
        assertTrue(blocks[0] is MarkdownBlock.Header)
        assertTrue(blocks[1] is MarkdownBlock.Paragraph)
        assertTrue(blocks[2] is MarkdownBlock.MathBlock)
        assertEquals("x = \\frac{-b \\pm \\sqrt{b^2 - 4ac}}{2a}", (blocks[2] as MarkdownBlock.MathBlock).formula)
        assertTrue(blocks[3] is MarkdownBlock.Paragraph)
        assertTrue(blocks[4] is MarkdownBlock.MathBlock)
        assertEquals("E = mc^2", (blocks[4] as MarkdownBlock.MathBlock).formula)
        assertTrue(blocks[5] is MarkdownBlock.Paragraph)
    }

    @Test
    fun sprint8Task27ExitCriteriaChecklistVerification() {
        // Prompt to test: "Write the quadratic formula, chemical formula for water and carbon dioxide, and 10^22 with LaTeX fractions \frac{-b \pm \sqrt{b^2 - 4ac}}{2a}"
        val promptResponse = "Quadratic formula: \\frac{-b \\pm \\sqrt{b^2 - 4ac}}{2a}, water: H_2O, carbon dioxide: CO_2, power: 10^22, and b^2."
        val formatted = org.bindx.runtime.common.ui.MathSymbolFormatter.formatSymbols(promptResponse, math = true)

        assertEquals("Quadratic formula: (-b ± √(b² - 4ac)) / 2a, water: H₂O, carbon dioxide: CO₂, power: 10²², and b².", formatted)
        assertFalse(formatted.contains("\\frac"))
        assertFalse(formatted.contains("\\sqrt"))
        assertFalse(formatted.contains("\\pm"))
    }

    @Test
    fun orphanBase64CollapsedForHistory() {
        val giant = "A".repeat(5000)
        val polluted =
            """
            *Generating… 40%*
            ![preview](data:image/jpeg;base64,$giant
            $giant
            """.trimIndent()
        val blocks = parseMarkdownBlocks(polluted)
        assertTrue(blocks.none { it is MarkdownBlock.Paragraph && it.text.length > 200 })
        assertTrue(blocks.any { it is MarkdownBlock.Paragraph && it.text == org.bindx.runtime.common.ui.markdown.MarkdownParser.COLLAPSED_IMAGE_PLACEHOLDER })

        val cleaned = org.bindx.runtime.common.ui.markdown.MarkdownParser.sanitizeHistoryMarkdown(polluted)
        assertFalse(cleaned.contains("data:image/"))
        assertTrue(cleaned.length < 200)
        assertTrue(cleaned.contains(org.bindx.runtime.common.ui.markdown.MarkdownParser.COLLAPSED_IMAGE_PLACEHOLDER))
    }

    @Test
    fun completeDataImageStillParsedAsImageBlock() {
        val b64 = "QUJD" + "A".repeat(100)
        val md = "![a red fox](data:image/png;base64,$b64)"
        val blocks = parseMarkdownBlocks(md)
        assertEquals(1, blocks.size)
        val img = blocks[0] as MarkdownBlock.ImageBlock
        assertEquals("a red fox", img.alt)
        assertTrue(img.url.startsWith("data:image/png;base64,"))
    }

    @Test
    fun underlineMacroAndHtmlTagApplyUnderlineWhilePreservingMathAndSubSup() {
        val plain = org.bindx.runtime.common.ui.MathSymbolFormatter.parseInlineMarkdownWithMath(
            "See \\underline{important} and \\underline{x_{12}} and <u>html</u>",
            Color.White,
        )
        assertEquals("See important and x₁₂ and html", plain.text)
        assertFalse(plain.text.contains("\\underline"))
        assertFalse(plain.text.contains("<u>"))
        val underlinedText = plain.spanStyles
            .filter { it.item.textDecoration == androidx.compose.ui.text.style.TextDecoration.Underline }
            .map { plain.text.substring(it.start, it.end) }
        assertTrue(underlinedText.contains("important"))
        assertTrue(underlinedText.contains("x₁₂"))
        assertTrue(underlinedText.contains("html"))

        val mathInline = org.bindx.runtime.common.ui.MathSymbolFormatter.parseInlineMarkdownWithMath(
            "\$\\underline{x_{12}} + \\underline{y^2}\$",
            Color.White,
        )
        assertEquals("x₁₂ + y²", mathInline.text)
        val mathUnderlined = mathInline.spanStyles
            .filter { it.item.textDecoration == androidx.compose.ui.text.style.TextDecoration.Underline }
            .map { mathInline.text.substring(it.start, it.end) }
        assertTrue(mathUnderlined.contains("x₁₂"))
        assertTrue(mathUnderlined.contains("y²"))

        val mathBlock = org.bindx.runtime.common.ui.MathSymbolFormatter.formatMathBlock("\\underline{e^{i\\pi}}")
        assertEquals("eiπ", mathBlock.text)
        assertTrue(
            mathBlock.spanStyles.any {
                it.item.textDecoration == androidx.compose.ui.text.style.TextDecoration.Underline &&
                    mathBlock.text.substring(it.start, it.end) == "eiπ"
            },
        )
        assertTrue(
            mathBlock.spanStyles.any {
                it.item.baselineShift == androidx.compose.ui.text.style.BaselineShift.Superscript
            },
        )

        val subSup = org.bindx.runtime.common.ui.MathSymbolFormatter.parseInlineMarkdownWithMath(
            "min<sub>int</sub> and x<sup>2</sup>",
            Color.White,
        )
        assertEquals("minint and x2", subSup.text)
        assertTrue(
            subSup.spanStyles.any {
                it.item.baselineShift == androidx.compose.ui.text.style.BaselineShift.Subscript &&
                    subSup.text.substring(it.start, it.end) == "int"
            },
        )
        assertTrue(
            subSup.spanStyles.any {
                it.item.baselineShift == androidx.compose.ui.text.style.BaselineShift.Superscript &&
                    subSup.text.substring(it.start, it.end) == "2"
            },
        )
    }
}
