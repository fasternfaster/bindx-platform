package org.bindx.chat.tools

import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.File

/**
 * One PDF page becomes a heading, then its text, then one line per URI link.
 * A link keeps `anchor (url)` when the annotation covers different text, and the URL alone otherwise.
 * A page whose extracted body has fewer than [SCAN_BODY_CHARS] characters is labeled `(scan)` on that heading.
 * Spaces and the link lines do not count. The page is not rendered.
 * Encrypted PDFs fail here: BouncyCastle is not packaged.
 */
/** Extracted PDF text and the line count taken while it was converted. */
internal data class PdfDocument(val text: String, val lineCount: Int)

internal object PdfText {
    /** Fewer characters than this, ignoring spaces, and the page heading says `(scan)`. */
    private const val SCAN_BODY_CHARS = 5

    /** Main-memory ceiling for PDFBox before spilling to temp files. */
    const val PDFBOX_MEMORY_CAP_BYTES = 8L * 1024L * 1024L

    fun extract(bytes: ByteArray): PdfDocument {
        PDDocument.load(bytes).use { document ->
            val count = document.numberOfPages
            if (count == 0) return PdfDocument("", 0)
            val pages = ArrayList<String>(count)
            for (index in 0 until count) {
                pages.add(pageText(document, document.getPage(index), index + 1))
            }
            val text = pages.joinToString("\n")
            return PdfDocument(text, DocumentText.linesOf(text).size)
        }
    }

    /**
     * Streams a PDF from [sourceFile] directly into [outputFile] one page at a time using
     * disk-backed PDFBox memory so large PDFs do not exhaust heap. Returns the total line count.
     */
    fun extractToFile(sourceFile: File, outputFile: File, scratchDir: File? = null): Int {
        val memory = MemoryUsageSetting.setupMixed(PDFBOX_MEMORY_CAP_BYTES)
        if (scratchDir != null) {
            scratchDir.mkdirs()
            memory.setTempDir(scratchDir)
        }
        PDDocument.load(sourceFile, memory).use { document ->
            val count = document.numberOfPages
            if (count == 0) {
                outputFile.writeText("", Charsets.UTF_8)
                return 0
            }
            var totalLines = 0
            outputFile.bufferedWriter(Charsets.UTF_8).use { writer ->
                for (index in 0 until count) {
                    if (index > 0) writer.write('\n'.code)
                    val page = pageText(document, document.getPage(index), index + 1)
                    writer.write(page)
                    totalLines += DocumentText.linesOf(page).size
                }
            }
            return totalLines
        }
    }

    private fun pageText(document: PDDocument, page: PDPage, pageNo: Int): String {
        val stripper = PageGlyphs()
        stripper.startPage = pageNo
        stripper.endPage = pageNo
        stripper.sortByPosition = true
        stripper.setShouldSeparateByBeads(false)
        val body = lines(stripper.getText(document))
        val links = linkLines(page, stripper.positions)
        val scan = body.count { !it.isWhitespace() } < SCAN_BODY_CHARS
        return buildString {
            append("# Page ")
            append(pageNo)
            if (scan) append(" (scan)")
            if (body.isNotEmpty()) {
                append('\n')
                append(body)
            }
            for (link in links) {
                append('\n')
                append(link)
            }
        }
    }

    /** URI annotations only. A GoTo stays out because the words are already in the page text. */
    private fun linkLines(page: PDPage, positions: List<TextPosition>): List<String> {
        val lines = ArrayList<String>()
        for (annotation in page.annotations) {
            if (annotation !is PDAnnotationLink) continue
            val action = annotation.action
            if (action !is PDActionURI) continue
            val url = action.uri?.trim().orEmpty()
            if (url.isEmpty()) continue
            val anchor = anchor(page, annotation.rectangle, positions)
            lines.add(if (anchor.isEmpty() || anchor == url) url else "$anchor ($url)")
        }
        return lines
    }

    /**
     * [TextPosition.getX] and [TextPosition.getY] are crop-box coordinates with the origin at the top.
     * A PDF rectangle has its origin at the bottom. A rotated page keeps the URL and skips the anchor.
     */
    private fun anchor(page: PDPage, rect: PDRectangle?, positions: List<TextPosition>): String {
        if (rect == null || page.rotation != 0 || positions.isEmpty()) return ""
        val box = page.cropBox
        val left = rect.lowerLeftX - box.lowerLeftX
        val right = rect.upperRightX - box.lowerLeftX
        val top = box.upperRightY - rect.upperRightY
        val bottom = box.upperRightY - rect.lowerLeftY
        if (right <= left || bottom <= top) return ""
        val hits = positions.filter { pos ->
            val x = pos.x
            val y = pos.y
            x >= left && x < right && y >= top && y < bottom && pos.unicode.isNotEmpty()
        }.sortedWith(compareBy({ it.y }, { it.x }))
        if (hits.isEmpty()) return ""
        val text = StringBuilder()
        var lastEnd = Float.NEGATIVE_INFINITY
        var lastY = hits.first().y
        for (pos in hits) {
            if (text.isNotEmpty()) {
                val gap = pos.x - lastEnd
                if (kotlin.math.abs(pos.y - lastY) > 2f || gap > 1f) text.append(' ')
            }
            text.append(pos.unicode)
            lastEnd = pos.x + pos.width
            lastY = pos.y
        }
        return text.toString().replace(Regex("""\s+"""), " ").trim()
    }

    private fun lines(raw: String): String =
        raw.replace("\u0000", "")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
}

private class PageGlyphs : PDFTextStripper() {
    val positions = ArrayList<TextPosition>()

    override fun processTextPosition(text: TextPosition) {
        positions.add(text)
        super.processTextPosition(text)
    }
}
