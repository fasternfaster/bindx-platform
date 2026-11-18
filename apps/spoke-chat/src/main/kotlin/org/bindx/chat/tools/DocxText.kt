package org.bindx.chat.tools

import java.io.ByteArrayInputStream
import java.io.File
import org.zwobble.mammoth.DocumentConverter

/**
 * A DOCX becomes HTML, then the same page extractor used for an HTML attachment.
 * Embedded images are written under [imageDir]. The model text keeps alt text
 * and does not include the image bytes or their paths.
 */
internal object DocxText {
    private val IMG = Regex("""(?is)<img\b([^>]*)/?>""")
    private val ALT = Regex("""(?is)\balt\s*=\s*(?:"([^"]*)"|'([^']*)')""")

    fun extract(bytes: ByteArray, imageDir: File): String {
        imageDir.mkdirs()
        var count = 0
        val converter = DocumentConverter().imageConverter { image ->
            count += 1
            val out = File(imageDir, "$count.${extension(image.contentType)}")
            image.inputStream.use { input ->
                out.outputStream().use { output -> input.copyTo(output) }
            }
            emptyMap()
        }
        val html = ByteArrayInputStream(bytes).use { stream ->
            converter.convertToHtml(stream).value
        }
        return PageText.extract(withImageAlt(html))
    }

    /** An image tag becomes its alt text. The tag, including any source, is dropped. */
    internal fun withImageAlt(html: String): String = IMG.replace(html) { match ->
        val found = ALT.find(match.groupValues[1])
        val raw = when {
            found == null -> ""
            found.groupValues[1].isNotEmpty() -> found.groupValues[1]
            else -> found.groupValues[2]
        }
        val alt = PageText.decode(raw).replace(Regex("""\s+"""), " ").trim()
        if (alt.isEmpty()) {
            ""
        } else {
            "<p>${alt.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")}</p>"
        }
    }

    /** The content type is not a path. An unknown type is stored as `.bin`. */
    private fun extension(contentType: String): String = when (contentType.substringBefore(';').trim().lowercase()) {
        "image/png" -> "png"
        "image/jpeg", "image/jpg" -> "jpg"
        "image/gif" -> "gif"
        "image/webp" -> "webp"
        "image/bmp" -> "bmp"
        "image/tiff" -> "tiff"
        else -> "bin"
    }
}
