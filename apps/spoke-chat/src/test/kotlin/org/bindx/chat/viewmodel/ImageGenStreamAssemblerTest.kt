package org.bindx.chat.viewmodel

import org.bindx.chat.viewmodel.ImageGenStreamAssembler.Update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageGenStreamAssemblerTest {

    private fun b64(len: Int): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val sb = StringBuilder(len)
        for (i in 0 until len) sb.append(alphabet[i % alphabet.length])
        return sb.toString()
    }

    /** Mirrors WorkerImageTurn's writeRaw sequence for a 2-step run with previews. */
    private fun workerStream(previewLen: Int, finalLen: Int): Pair<String, List<String>> {
        val p1 = b64(previewLen)
        val p2 = b64(previewLen + 4)
        val fin = b64(finalLen)
        val s = StringBuilder()
            .append("<!--bindx:diff-progress step=1 total=2 pct=50-->\n*Generating… 50% (step 1/2)*\n")
            .append("<!--bindx:diff-preview step=1-->\n![preview](data:image/jpeg;base64,$p1)\n")
            .append("<!--bindx:diff-progress step=2 total=2 pct=100-->\n*Generating… 100% (step 2/2)*\n")
            .append("<!--bindx:diff-preview step=2-->\n![preview](data:image/jpeg;base64,$p2)\n")
            .append("<!--bindx:image-settings {\"steps\":2,\"seed\":7} -->\n")
            .append("![a red fox](data:image/png;base64,$fin)\n\n")
            .toString()
        return s to listOf(p1, p2, fin)
    }

    private fun feedInSlices(a: ImageGenStreamAssembler, s: String, slice: Int): List<Update> {
        val out = ArrayList<Update>()
        var i = 0
        while (i < s.length) {
            val end = minOf(s.length, i + slice)
            out += a.feed(s.substring(i, end))
            i = end
        }
        out += a.finish()
        return out
    }

    @Test
    fun reassemblesPreviewsAndFinalAcrossArbitrarySlices() {
        val (stream, parts) = workerStream(previewLen = 60_000, finalLen = 560_000)
        for (slice in listOf(1, 7, 4096, 16384, stream.length)) {
            val updates = feedInSlices(ImageGenStreamAssembler(), stream, slice)
            val kinds = updates.map { it::class.simpleName }
            assertEquals(
                "slice=$slice",
                listOf("Progress", "Preview", "Progress", "Preview", "Settings", "FinalImage"),
                kinds,
            )
            assertEquals("Generating… 50% (step 1/2)", (updates[0] as Update.Progress).label)
            assertEquals("![preview](data:image/jpeg;base64,${parts[0]})", (updates[1] as Update.Preview).markdown)
            assertEquals("![preview](data:image/jpeg;base64,${parts[1]})", (updates[3] as Update.Preview).markdown)
            assertTrue((updates[4] as Update.Settings).marker.contains("\"seed\":7"))
            assertEquals("![a red fox](data:image/png;base64,${parts[2]})", (updates[5] as Update.FinalImage).markdown)
        }
    }

    @Test
    fun neverEmitsPartialBase64AsText() {
        val a = ImageGenStreamAssembler()
        val first = a.feed("<!--bindx:diff-preview step=1-->\n![preview](data:image/jpeg;base64,${b64(16_000)}")
        assertTrue(first.isEmpty())
        assertTrue(a.feed(b64(16_000)).isEmpty())
        // Stream ends mid-image (worker died): the truncated URI is dropped, not shown as text.
        assertTrue(a.finish().isEmpty())
    }

    @Test
    fun finalImageWithoutTrailingNewlineIsFlushedOnFinish() {
        val a = ImageGenStreamAssembler()
        assertTrue(a.feed("![cat](data:image/png;base64,${b64(100)})").isEmpty())
        val tail = a.finish()
        assertEquals(1, tail.size)
        assertTrue(tail[0] is Update.FinalImage)
    }

    @Test
    fun altTextIsSanitizedForMarkdownParser() {
        val parsed = ImageGenStreamAssembler.parseDataImage("![a [b] (c)](data:image/png;base64,QUJD)")
        assertEquals("a b c" to "data:image/png;base64,QUJD", parsed)
    }

    @Test
    fun previewAltWithPngIsTreatedAsFinal() {
        val u = ImageGenStreamAssembler().feed("![preview](data:image/png;base64,QUJD)\n")
        assertTrue(u.single() is Update.FinalImage)
    }

    @Test
    fun plainTextLinesPassThrough() {
        val u = ImageGenStreamAssembler().feed("hello world\n")
        assertEquals(listOf(Update.Text("hello world")), u)
    }
}
