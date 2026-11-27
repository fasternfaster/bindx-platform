package org.bindx.chat.tools

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.bindx.chat.data.AttachmentItem
import org.bindx.chat.data.ConversationTree
import org.bindx.chat.viewmodel.InferenceTurnText
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentToolsTest {
    @Test
    fun kindKeepsTextFormatsAndLeavesTheOthersOnTheOldPath() {
        assertEquals(DocumentKind.TEXT, DocumentText.kind("notes.TXT", ""))
        assertEquals(DocumentKind.MARKDOWN, DocumentText.kind("notes.md", ""))
        assertEquals(DocumentKind.MARKDOWN, DocumentText.kind("notes.markdown", "application/octet-stream"))
        assertEquals(DocumentKind.CSV, DocumentText.kind("rows.csv", ""))
        assertEquals(DocumentKind.HTML, DocumentText.kind("page.htm", ""))
        assertEquals(DocumentKind.HTML, DocumentText.kind("page.html", ""))
        assertEquals(DocumentKind.DOCX, DocumentText.kind("memo.docx", "application/octet-stream"))
        assertEquals(
            DocumentKind.DOCX,
            DocumentText.kind("no-extension", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
        )
        assertEquals(DocumentKind.PDF, DocumentText.kind("scan.pdf", "application/octet-stream"))
        assertEquals(DocumentKind.PDF, DocumentText.kind("no-extension", "application/pdf"))
        assertNull(DocumentText.kind("book.epub", "application/epub+zip"))
        assertNull(DocumentText.kind("memo.doc", ""))
        assertNull(DocumentText.kind("data.json", ""))
        assertNull(DocumentText.kind("run.log", ""))
        assertEquals(DocumentKind.TEXT, DocumentText.kind("no-extension", "text/plain"))
        assertEquals(DocumentKind.MARKDOWN, DocumentText.kind("no-extension", "text/x-markdown"))
        assertEquals(DocumentKind.CSV, DocumentText.kind("no-extension", "application/csv"))
        assertEquals(DocumentKind.HTML, DocumentText.kind("no-extension", "application/xhtml+xml"))
    }

    @Test
    fun htmlExtractDropsAScriptAndKeepsAHeading() {
        val html = "<html><script>secret()</script><h1>Hello</h1><p>Visible</p></html>"
        val text = DocumentText.extract(DocumentKind.HTML, html.toByteArray(Charsets.UTF_8))
        assertFalse(text.contains("secret"))
        assertTrue(text.contains("# Hello"))
        assertTrue(text.contains("Visible"))
    }

    @Test
    fun htmlExtractKeepsAnAbsoluteLinkAndImageAlt() {
        val html = """
            <div>
              <a href="https://bindx.dev/help">Help</a>
              <a href="/local">Local</a>
              <a href="file:///tmp/x">Secret</a>
              <img alt="Map" src="file:///tmp/map.png">
            </div>
        """.trimIndent()
        val text = DocumentText.extract(DocumentKind.HTML, html.toByteArray(Charsets.UTF_8))
        assertTrue(text.contains("Help (https://bindx.dev/help)"))
        assertTrue(text.contains("Local"))
        assertTrue(text.contains("Secret"))
        assertTrue(text.contains("Map"))
        assertFalse(text.contains("/local"))
        assertFalse(text.contains("file:"))
        assertFalse(text.contains("map.png"))
    }

    @Test
    fun aDocxKeepsLinkTextAndImageAltAndLeavesTheBytesOut() {
        val marker = "PNG-BYTES-NOT-IN-THE-PROMPT".toByteArray(Charsets.UTF_8)
        val root = Files.createTempDirectory("docx").toFile()
        try {
            val store = DocumentStore(root)
            val lines = store.write("doc-1", DocumentKind.DOCX, sampleDocx(marker))
            val text = store.text("doc-1").orEmpty()
            assertTrue(lines > 0)
            assertTrue(text.contains("# Start"))
            assertTrue(text.contains("the site"))
            assertTrue(text.contains("Revenue chart"))
            assertFalse(text.contains("PNG-BYTES-NOT-IN-THE-PROMPT"))
            assertFalse(text.contains("chart.png"))
            assertFalse(text.contains("images/"))
            val image = File(root, "attachments/docs/doc-1/images/1.png")
            assertTrue(image.isFile)
            assertTrue(image.readBytes().contentEquals(marker))
            val result = DocumentTools.read(
                """{"doc_id":"doc-1","offset":1,"limit":80}""",
                ChatDocuments(setOf("doc-1"), store),
                0,
            )
            assertFalse(result.error)
            assertTrue(result.text.contains("the site"))
            assertTrue(result.text.contains("Revenue chart"))
            assertFalse(result.text.contains("PNG-BYTES-NOT-IN-THE-PROMPT"))
            val attachment = AttachmentItem(
                name = "memo.docx",
                mimeType = DocumentKind.DOCX.mime,
                docId = "doc-1",
                lineCount = lines,
            )
            val tree = ConversationTree()
            val user = tree.addRootMessage("USER", "summarize", attachments = listOf(attachment))
            val reply = tree.appendChild(user.id, "AI", "")
            val prompt = InferenceTurnText.buildFullContextPrompt(
                tree,
                reply.id,
                "summarize",
                "",
                documents = store,
                pasteConverted = true,
            )
            assertTrue(prompt.contains("[Attached Document: memo.docx]"))
            assertTrue(prompt.contains("the site"))
            assertTrue(prompt.contains("Revenue chart"))
            assertFalse(prompt.contains("PNG-BYTES-NOT-IN-THE-PROMPT"))
            assertEquals("summarize", user.text)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun anEmptyDocxCachesZeroLines() {
        val root = Files.createTempDirectory("docx-empty").toFile()
        try {
            val store = DocumentStore(root)
            val lines = store.write("doc-1", DocumentKind.DOCX, emptyDocx())
            assertEquals(0, lines)
            assertTrue(store.text("doc-1").isNullOrBlank())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun aBrokenDocxIsNotLeftInTheCache() {
        val root = Files.createTempDirectory("docx-bad").toFile()
        try {
            val store = DocumentStore(root)
            assertThrows(Exception::class.java) {
                store.write("doc-1", DocumentKind.DOCX, "not a zip".toByteArray())
            }
            assertFalse(File(root, "attachments/docs/doc-1").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun aPdfKeepsPageHeadingsAndLinkText() {
        val root = Files.createTempDirectory("pdf").toFile()
        try {
            val store = DocumentStore(root)
            val lines = store.write("doc-1", DocumentKind.PDF, samplePdf())
            val text = store.text("doc-1").orEmpty()
            assertTrue(lines > 1)
            assertEquals(lines, store.cachedLineCount("doc-1"))
            assertEquals(samplePdf().size.toLong(), store.sourceBytes("doc-1"))
            assertTrue(text.contains("# Page 1"))
            assertTrue(text.contains("# Page 2"))
            assertFalse(text.contains("(scan)"))
            assertTrue(text.contains("Hello"))
            assertTrue(text.contains("https://bindx.dev/bare"))
            assertFalse(text.contains("Hello (https://bindx.dev/bare)"))
            assertTrue(text.contains("Notes (https://bindx.dev/notes)"))
            assertFalse(text.contains("%PDF"))
            val section = DocumentText.section(DocumentText.linesOf(text), 1, DocumentText.SECTION_LINES, 4_000)
            assertTrue(section.text.contains("# Page 1"))
            assertTrue(section.text.contains("Hello"))
            assertTrue(section.text.contains("# Page 2"))
            assertTrue(section.text.contains("Notes"))
            val attachment = AttachmentItem(
                name = "notes.pdf",
                mimeType = DocumentKind.PDF.mime,
                docId = "doc-1",
                lineCount = lines,
            )
            val tree = ConversationTree()
            val user = tree.addRootMessage("USER", "summarize", attachments = listOf(attachment))
            val reply = tree.appendChild(user.id, "AI", "")
            val pasted = InferenceTurnText.buildFullContextPrompt(
                tree,
                reply.id,
                "summarize",
                "",
                documents = store,
                pasteConverted = true,
            )
            assertTrue(pasted.contains("[Attached Document: notes.pdf]"))
            assertTrue(pasted.contains("Hello"))
            assertTrue(pasted.contains("Notes (https://bindx.dev/notes)"))
            assertFalse(pasted.contains("%PDF"))
            val indexed = InferenceTurnText.buildFullContextPrompt(
                tree,
                reply.id,
                "summarize",
                "",
                documents = store,
            )
            assertTrue(indexed.contains("Hello"))
            assertTrue(indexed.contains("Notes"))
            assertEquals("summarize", user.text)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun anEmptyPdfPageIsLabeledAsAScan() {
        val root = Files.createTempDirectory("pdf-empty").toFile()
        try {
            val store = DocumentStore(root)
            val lines = store.write("doc-1", DocumentKind.PDF, emptyPagePdf())
            assertEquals(1, lines)
            assertEquals("# Page 1 (scan)", store.text("doc-1"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun aShortPdfPageIsLabeledAsAScanAndKeepsTheCharacters() {
        val root = Files.createTempDirectory("pdf-short").toFile()
        try {
            val store = DocumentStore(root)
            store.write("doc-1", DocumentKind.PDF, shortPagePdf())
            assertEquals("# Page 1 (scan)\n1", store.text("doc-1"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun aPdfLinkDoesNotCountAsPageText() {
        val root = Files.createTempDirectory("pdf-link").toFile()
        try {
            val store = DocumentStore(root)
            store.write("doc-1", DocumentKind.PDF, linkOnlyPdf())
            assertEquals("# Page 1 (scan)\nhttps://bindx.dev/bare", store.text("doc-1"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun aScanFirstPageContinuesIntoTheNextPageText() {
        val root = Files.createTempDirectory("pdf-scan-section").toFile()
        try {
            val store = DocumentStore(root)
            store.write("doc-1", DocumentKind.PDF, scanThenTextPdf())
            val text = store.text("doc-1").orEmpty()
            assertTrue(text.contains("# Page 1 (scan)"))
            assertTrue(text.contains("# Page 2"))
            assertFalse(text.contains("# Page 2 (scan)"))
            assertTrue(text.contains("Hello"))
            val section = DocumentText.section(DocumentText.linesOf(text), 1, DocumentText.SECTION_LINES, 4_000)
            assertTrue(section.text.contains("# Page 1 (scan)"))
            assertTrue(section.text.contains("# Page 2"))
            assertTrue(section.text.contains("Hello"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun aBrokenPdfIsNotLeftInTheCache() {
        val root = Files.createTempDirectory("pdf-bad").toFile()
        try {
            val store = DocumentStore(root)
            assertThrows(Exception::class.java) {
                store.write("doc-1", DocumentKind.PDF, "not a pdf".toByteArray())
            }
            assertFalse(File(root, "attachments/docs/doc-1").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun extractStripsAZeroByteAndNormalizesNewlines() {
        val text = DocumentText.extract(DocumentKind.TEXT, "a\u0000b\r\nc".toByteArray(Charsets.UTF_8))
        assertEquals("ab\nc", text)
        assertEquals(listOf("ab", "c"), DocumentText.linesOf(text))
        assertEquals(listOf("ab", "c"), DocumentText.linesOf("ab\nc\n"))
        assertTrue(DocumentText.linesOf("").isEmpty())
    }

    @Test
    fun indexLineCollapsesTheNameAndCountsLines() {
        assertEquals("[doc-1 — My Notes.md, 1 line]", DocumentText.indexLine("doc-1", "My\nNotes.md", 1))
        assertEquals("[doc-1 — empty.md, 0 lines]", DocumentText.indexLine("doc-1", "empty.md", 0))
        assertEquals("[doc-1 — notes.md, 2 lines]", DocumentText.indexLine("doc-1", "notes.md", 2))
        assertEquals(
            "[doc-1 — notes.md, 2 lines, 40 bytes]",
            DocumentText.indexLine("doc-1", "notes.md", 2, 40),
        )
    }

    @Test
    fun firstSectionStopsBeforeTheNextHeading() {
        val lines = listOf("# Start", "FIRST_BODY", "# Next", "SECRET_REST")
        val page = DocumentText.section(lines, 1, DocumentText.SECTION_LINES, 4_000)
        assertEquals("# Start\nFIRST_BODY", page.text)
        assertEquals(1, page.start)
        assertEquals(2, page.end)
    }

    @Test
    fun firstSectionStopsAtFortyLinesAndAShortFileComesBackWhole() {
        val long = (1..50).map { "LINE-%02d".format(it) }
        val capped = DocumentText.section(long, 1, DocumentText.SECTION_LINES, 4_000)
        assertEquals(long.take(40).joinToString("\n"), capped.text)
        assertFalse(capped.text.contains("LINE-41"))
        val short = listOf("one", "two", "three")
        assertEquals(short.joinToString("\n"), DocumentText.section(short, 1, 40, 4_000).text)
    }

    @Test
    fun attachTurnSendsTheIndexAndFirstSectionAndKeepsTheBubble() {
        val text = "# Start\nFIRST_BODY\n# Next\nSECRET_REST\n"
        val id = "doc-1"
        val attachment = AttachmentItem(
            id = id,
            name = "notes.md",
            mimeType = "text/markdown",
            docId = id,
            lineCount = 4,
        )
        val tree = ConversationTree()
        val user = tree.addRootMessage("USER", "please summarize", attachments = listOf(attachment))
        val reply = tree.appendChild(user.id, "AI", "")
        val library = MapLibrary(mapOf(id to text))
        val prompt = InferenceTurnText.buildFullContextPrompt(
            tree,
            reply.id,
            "please summarize",
            "",
            documents = library,
        )
        assertTrue(
            prompt.contains(
                "[doc-1 — notes.md, lines 1–2 of 4 | call read_document_chunk(doc_id=\"doc-1\", offset=3) or search_document(doc_id=\"doc-1\", query=\"...\") for more]",
            ),
        )
        assertTrue(prompt.contains("FIRST_BODY"))
        assertFalse(prompt.contains("SECRET_REST"))
        assertTrue(prompt.contains("please summarize"))
        assertEquals("please summarize", user.text)
        assertFalse(user.text.contains("FIRST_BODY"))

        val messages = JSONArray(
            ChatToolTranscript.messagesJson(tree, reply.id, "please summarize", "", documents = library),
        )
        val content = messages.getJSONObject(0).getString("content")
        assertTrue(content.contains("FIRST_BODY"))
        assertFalse(content.contains("SECRET_REST"))
        assertEquals("please summarize", user.text)
    }

    @Test
    fun aLaterTurnSendsTheIndexWithoutTheFirstSection() {
        val id = "doc-1"
        val attachment = AttachmentItem(
            name = "notes.md",
            mimeType = "text/markdown",
            docId = id,
            lineCount = 4,
        )
        val tree = ConversationTree()
        val first = tree.addRootMessage("USER", "please summarize", attachments = listOf(attachment))
        val answer = tree.appendChild(first.id, "AI", "Here is the start.")
        val second = tree.appendChild(answer.id, "USER", "and the rest?")
        val reply = tree.appendChild(second.id, "AI", "")
        val library = MapLibrary(mapOf(id to "# Start\nFIRST_BODY\n# Next\nSECRET_REST"))
        val prompt = InferenceTurnText.buildFullContextPrompt(
            tree,
            reply.id,
            "and the rest?",
            "",
            documents = library,
        )
        val expectedHint =
            "[doc-1 — notes.md, 4 lines | call read_document_chunk(doc_id=\"doc-1\") or search_document(doc_id=\"doc-1\", query=\"...\") to read]"
        assertTrue(prompt.contains(expectedHint))
        assertFalse(prompt.contains("FIRST_BODY"))
        assertFalse(prompt.contains("SECRET_REST"))
        assertTrue(prompt.contains("and the rest?"))
        assertEquals("please summarize", first.text)

        val messages = JSONArray(
            ChatToolTranscript.messagesJson(tree, reply.id, "and the rest?", "", documents = library),
        )
        assertTrue(messages.getJSONObject(0).getString("content").contains(expectedHint))
        assertFalse(messages.getJSONObject(0).getString("content").contains("FIRST_BODY"))
        assertFalse(messages.getJSONObject(2).getString("content").contains("FIRST_BODY"))
    }

    @Test
    fun toolsOffAddsTheConvertedTextInsteadOfTheSection() {
        val id = "doc-1"
        val text = "# Start\nFIRST_BODY\n# Next\nSECRET_REST"
        val attachment = AttachmentItem(name = "notes.md", mimeType = "text/markdown", docId = id, lineCount = 4)
        val tree = ConversationTree()
        val user = tree.addRootMessage("USER", "please summarize", attachments = listOf(attachment))
        val reply = tree.appendChild(user.id, "AI", "")
        val library = MapLibrary(mapOf(id to text))
        val prompt = InferenceTurnText.buildFullContextPrompt(
            tree,
            reply.id,
            "please summarize",
            "",
            documents = library,
            pasteConverted = true,
        )
        assertTrue(prompt.contains("[Attached Document: notes.md]\n# Start\nFIRST_BODY\n# Next\nSECRET_REST"))
        assertTrue(prompt.contains("please summarize"))
        assertFalse(prompt.contains("[doc-1 — notes.md, 4 lines]"))
        assertEquals("please summarize", user.text)

        val html = DocumentText.extract(
            DocumentKind.HTML,
            "<html><script>secret()</script><h1>Hello</h1><p>Visible</p></html>".toByteArray(Charsets.UTF_8),
        )
        val htmlId = "doc-html"
        val htmlTree = ConversationTree()
        val htmlUser = htmlTree.addRootMessage(
            "USER",
            "read the page",
            attachments = listOf(AttachmentItem(name = "page.html", mimeType = "text/html", docId = htmlId)),
        )
        val htmlReply = htmlTree.appendChild(htmlUser.id, "AI", "")
        val htmlPrompt = InferenceTurnText.buildFullContextPrompt(
            htmlTree,
            htmlReply.id,
            "read the page",
            "",
            documents = MapLibrary(mapOf(htmlId to html)),
            pasteConverted = true,
        )
        assertTrue(htmlPrompt.contains("[Attached Document: page.html]"))
        assertTrue(htmlPrompt.contains("# Hello"))
        assertTrue(htmlPrompt.contains("Visible"))
        assertFalse(htmlPrompt.contains("secret"))
    }

    @Test
    fun theClockLineSitsAtTheEndOfTheUserMessage() {
        val id = "doc-1"
        val attachment = AttachmentItem(name = "notes.md", mimeType = "text/markdown", docId = id, lineCount = 1)
        val tree = ConversationTree()
        val user = tree.addRootMessage("USER", "please summarize", attachments = listOf(attachment))
        val reply = tree.appendChild(user.id, "AI", "")
        val prompt = InferenceTurnText.buildFullContextPrompt(
            tree,
            reply.id,
            "please summarize",
            "",
            clockEnabled = true,
            documents = MapLibrary(mapOf(id to "only")),
        )
        val clock = prompt.indexOf("Current date:")
        val index = prompt.indexOf("[doc-1 — notes.md, 1 line]")
        val ask = prompt.indexOf("please summarize")
        assertTrue(clock >= 0 && index > clock && ask > index)
        assertTrue(prompt.trimEnd().endsWith("please summarize"))
    }

    @Test
    fun combinedFirstSectionsStayInsideTheOpenPageCap() {
        val firstId = "doc-a"
        val secondId = "doc-b"
        val attachments = listOf(
            AttachmentItem(name = "a.txt", mimeType = "text/plain", docId = firstId, lineCount = 1),
            AttachmentItem(name = "b.txt", mimeType = "text/plain", docId = secondId, lineCount = 1),
        )
        val tree = ConversationTree()
        val user = tree.addRootMessage("USER", "compare", attachments = attachments)
        val reply = tree.appendChild(user.id, "AI", "")
        val library = MapLibrary(
            mapOf(
                firstId to "A".repeat(3_000),
                secondId to "B".repeat(3_000),
            ),
        )
        val prompt = InferenceTurnText.buildFullContextPrompt(
            tree,
            reply.id,
            "compare",
            "",
            documents = library,
        )
        assertTrue(prompt.contains("[doc-a — a.txt, 1 line]"))
        assertTrue(
            prompt.contains(
                "[doc-b — b.txt, lines 1–1 of 1 | truncated — call search_document(doc_id=\"doc-b\", query=\"...\") to search]",
            ),
        )
        assertEquals(3_000, prompt.count { it == 'A' })
        assertEquals(1_000, prompt.count { it == 'B' })
        assertFalse(prompt.contains("B".repeat(1_001)))
    }

    @Test
    fun aFortyLineFileIsCutInTheAttachPrompt() {
        val id = "doc-1"
        val lines = (1..50).map { "LINE-%02d".format(it) }
        val attachment = AttachmentItem(name = "long.txt", mimeType = "text/plain", docId = id, lineCount = 50)
        val tree = ConversationTree()
        val user = tree.addRootMessage("USER", "read it", attachments = listOf(attachment))
        val reply = tree.appendChild(user.id, "AI", "")
        val prompt = InferenceTurnText.buildFullContextPrompt(
            tree,
            reply.id,
            "read it",
            "",
            documents = MapLibrary(mapOf(id to lines.joinToString("\n"))),
        )
        assertTrue(prompt.contains("LINE-01"))
        assertTrue(prompt.contains("LINE-40"))
        assertFalse(prompt.contains("LINE-41"))
        assertEquals("read it", user.text)
    }

    @Test
    fun aLegacyPasteWithoutADocIdIsNotIndexed() {
        val attachment = AttachmentItem(
            name = "old.txt",
            mimeType = "text/plain",
            extractedText = "LEGACY_BODY",
        )
        val tree = ConversationTree()
        val user = tree.addRootMessage("USER", "see attached", attachments = listOf(attachment))
        val reply = tree.appendChild(user.id, "AI", "")
        val prompt = InferenceTurnText.buildFullContextPrompt(tree, reply.id, "see attached", "")
        assertEquals("see attached", prompt.trim())
        assertFalse(prompt.contains("LEGACY_BODY"))
        assertEquals("see attached", user.text)
    }

    @Test
    fun readReturnsARangeAndAMissingLimitIsOneSection() {
        val id = "doc-1"
        val text = "alpha\nbeta\ngamma\n"
        val whole = read(id, text, """{"doc_id":"$id"}""")
        assertFalse(whole.error)
        assertEquals("[$id — lines 1–3 of 3]\nalpha\nbeta\ngamma", whole.text)
        val page = read(id, text, """{"doc_id":"$id","offset":2,"limit":1}""")
        assertEquals("[$id — lines 2–2 of 3 | call read_document_chunk(doc_id=\"$id\", offset=3) to continue]\nbeta", page.text)
        val numbered = read(id, text, """{"doc_id":"$id","offset_line":2,"max_lines":1}""")
        assertEquals(page.text, numbered.text)
        val fromJsonNumber = DocumentTools.read(
            """{"doc_id":"$id","offset":2,"limit":1}""",
            chat(id, text),
            0,
        )
        assertEquals("[$id — lines 2–2 of 3 | call read_document_chunk(doc_id=\"$id\", offset=3) to continue]\nbeta", fromJsonNumber.text)

        val headed = "# One\nkeep\n# Two\ndrop"
        val section = read(id, headed, """{"doc_id":"$id"}""")
        assertEquals("[$id — lines 1–2 of 4 | call read_document_chunk(doc_id=\"$id\", offset=3) to continue]\n# One\nkeep", section.text)
        val explicit = read(id, headed, """{"doc_id":"$id","limit":10}""")
        assertEquals("[$id — lines 1–4 of 4]\n# One\nkeep\n# Two\ndrop", explicit.text)

        val empty = read(id, "", """{"doc_id":"$id"}""")
        assertFalse(empty.error)
        assertEquals("[$id — empty file]", empty.text)
        val past = read(id, text, """{"doc_id":"$id","offset":4}""")
        assertFalse(past.error)
        assertEquals("That document ends before line 4.", past.text)
    }

    @Test
    fun readHonorsTheLineAndCharacterCeilings() {
        val id = "doc-1"
        val short = List(100) { "a" }.joinToString("\n")
        val lines = read(id, short, """{"doc_id":"$id","limit":200}""")
        assertFalse(lines.error)
        assertTrue(lines.text.startsWith("[$id — lines 1–80 of 100 | call read_document_chunk(doc_id=\"$id\", offset=81) to continue]"))
        assertEquals(List(80) { "a" }.joinToString("\n"), lines.text.substringAfter("\n"))

        val wide = List(40) { "x".repeat(100) }.joinToString("\n")
        val chars = read(id, wide, """{"doc_id":"$id","limit":80}""")
        val body = chars.text.substringAfter("\n")
        assertTrue(body.length <= DocumentText.READ_CHARS)
        assertEquals(1_918, body.length)
        assertTrue(chars.text.startsWith("[$id — lines 1–19 of 40 | call read_document_chunk(doc_id=\"$id\", offset=20) to continue]"))

        val smallLines = read(id, short, """{"doc_id":"$id","limit":200}""", 8_192)
        assertTrue(smallLines.text.startsWith("[$id — lines 1–40 of 100 | call read_document_chunk(doc_id=\"$id\", offset=41) to continue]"))
        val smallSection = read(id, short, """{"doc_id":"$id"}""", 8_192)
        assertTrue(smallSection.text.startsWith("[$id — lines 1–20 of 100 | call read_document_chunk(doc_id=\"$id\", offset=21) to continue]"))
    }

    @Test
    fun aSmallContextShortensTheDocumentLimits() {
        val small = DocumentText.limitsFor(8_192)
        assertEquals(20, small.sectionLines)
        assertEquals(40, small.readLines)
        assertEquals(1_000, small.readChars)
        assertEquals(4, small.searchHits)
        assertEquals(2_000, small.sectionChars)
        val full = DocumentText.limitsFor(0)
        assertEquals(DocumentText.SECTION_LINES, full.sectionLines)
        assertEquals(DocumentText.READ_LINES, full.readLines)
        assertEquals(DocumentText.READ_CHARS, full.readChars)
        assertEquals(8, full.searchHits)
        assertEquals(4_000, full.sectionChars)
        assertEquals(full, DocumentText.limitsFor(16_384))
        assertEquals(full, DocumentText.limitsFor(32_768))
    }

    @Test
    fun searchIsACaseInsensitivePhraseAndStopsAfterEightHits() {
        val id = "doc-1"
        val one = search(id, "The Cat sat", """{"doc_id":"$id","query":"cat"}""")
        assertFalse(one.error)
        assertEquals("1: The Cat sat", one.text)
        val hits = (1..9).joinToString("\n") { "cat $it" }
        val many = search(id, hits, """{"doc_id":"$id","query":"CAT"}""")
        assertFalse(many.error)
        assertTrue(many.text.endsWith("1 more line matches."))
        assertEquals(8, many.text.lineSequence().count { it.contains(": cat") })
        assertFalse(many.text.contains("\n9:"))
        val none = search(id, "alpha", """{"doc_id":"$id","query":"zeta"}""")
        assertFalse(none.error)
        assertEquals("No line contains \"zeta\".", none.text)
        val small = search(id, hits, """{"doc_id":"$id","query":"cat"}""", 8_192)
        assertTrue(small.text.endsWith("5 more lines match."))
        assertEquals(4, small.text.lineSequence().count { it.contains(": cat") })
    }

    @Test
    fun readAndSearchRefuseABadArgumentOrADocumentOutsideThisChat() {
        val id = "doc-1"
        val missingRead = read(id, "alpha", "{}")
        assertTrue(missingRead.error)
        assertEquals("Say which document to read.", missingRead.text)
        val badOffset = read(id, "alpha", """{"doc_id":"$id","offset":0}""")
        assertTrue(badOffset.error)
        assertEquals("offset starts at 1.", badOffset.text)
        val badLimit = read(id, "alpha", """{"doc_id":"$id","limit":0}""")
        assertTrue(badLimit.error)
        assertEquals("limit is a positive number.", badLimit.text)
        val other = DocumentTools.read("""{"doc_id":"other"}""", chat(id, "alpha"), 0)
        assertTrue(other.error)
        assertEquals("That document is not attached to this chat.", other.text)
        val none = DocumentTools.read("""{"doc_id":"$id"}""", null, 0)
        assertEquals("That document is not attached to this chat.", none.text)
        val gone = DocumentTools.read(
            """{"doc_id":"$id"}""",
            ChatDocuments(setOf(id), DocumentLibrary.EMPTY),
            0,
        )
        assertTrue(gone.error)
        assertEquals("That document is not available.", gone.text)

        val missingSearch = search(id, "alpha", """{"doc_id":"$id"}""")
        assertTrue(missingSearch.error)
        assertEquals("Say what to look for.", missingSearch.text)
        val blankQuery = search(id, "alpha", """{"doc_id":"$id","query":"  "}""")
        assertEquals("Say what to look for.", blankQuery.text)
        val noDoc = search(id, "alpha", "{}")
        assertEquals("Say which document to search.", noDoc.text)
        val notAttached = DocumentTools.search("""{"doc_id":"other","query":"a"}""", chat(id, "alpha"), 0)
        assertEquals("That document is not attached to this chat.", notAttached.text)
    }

    @Test
    fun theRunnerReadsACachedDocumentOnThisChat() {
        val id = "doc-1"
        val ran = SpokeToolRunner.run(
            "read_document_chunk",
            """{"doc_id":"$id"}""",
            ToolTurnContext(documents = chat(id, "hello")),
        )
        assertFalse(ran.error)
        assertEquals("[$id — lines 1–1 of 1]\nhello", ran.text)
        val found = SpokeToolRunner.run(
            "search_document",
            """{"doc_id":"$id","query":"ell"}""",
            ToolTurnContext(documents = chat(id, "hello")),
        )
        assertEquals("1: hello", found.text)
    }

    @Test
    fun storeWritesTheSourceBesideTheTextAndDeletesThatFolder() {
        val root = Files.createTempDirectory("spoke-docs").toFile()
        try {
            val store = DocumentStore(root)
            val id = "doc-1"
            val bytes = "a\u0000b\r\nc".toByteArray(Charsets.UTF_8)
            assertEquals(2, store.write(id, DocumentKind.TEXT, bytes))
            assertEquals(2, store.cachedLineCount(id))
            assertEquals(bytes.size.toLong(), store.sourceBytes(id))
            assertEquals("ab\nc", store.text(id))
            val read = DocumentTools.read("""{"doc_id":"$id"}""", ChatDocuments(setOf(id), store), 0)
            assertEquals("[$id — lines 1–2 of 2, ${bytes.size} bytes]\nab\nc", read.text)
            assertTrue(store.exists(id))
            val source = File(root, "attachments/docs/$id/source")
            assertTrue(source.readBytes().contentEquals(bytes))
            store.delete(id)
            assertFalse(store.exists(id))
            assertNull(store.text(id))
            assertThrows(IllegalStateException::class.java) {
                store.write("..", DocumentKind.TEXT, byteArrayOf(1))
            }
            assertThrows(IllegalStateException::class.java) {
                store.write("a/b", DocumentKind.TEXT, byteArrayOf(1))
            }
            store.delete("../secret")
            store.deleteAll(listOf("missing"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun attachmentJsonKeepsTheCacheIdAndOldMessagesStayPlain() {
        val item = AttachmentItem(
            id = "doc-1",
            name = "notes.md",
            mimeType = "text/markdown",
            docId = "doc-1",
            lineCount = 3,
        )
        val back = AttachmentItem.fromJson(item.toJson())
        assertEquals("doc-1", back.docId)
        assertEquals(3, back.lineCount)
        val old = AttachmentItem.fromJson(JSONObject().put("name", "a.txt").put("mimeType", "text/plain"))
        assertNull(old.docId)
        assertEquals(0, old.lineCount)
        val blank = AttachmentItem.fromJson(
            JSONObject().put("name", "a.txt").put("mimeType", "text/plain").put("docId", ""),
        )
        assertNull(blank.docId)
    }

    @Test
    fun idsInCoversTheOpenChatAndAPendingChip() {
        val tree = ConversationTree()
        tree.addRootMessage(
            "USER",
            "hi",
            attachments = listOf(AttachmentItem(name = "a.txt", mimeType = "text/plain", docId = "saved")),
        )
        val pending = AttachmentItem(name = "b.txt", mimeType = "text/plain", docId = "wait")
        assertEquals(setOf("saved", "wait"), DocumentPrompt.idsIn(tree, listOf(pending)))
        assertEquals(
            mapOf("saved" to "a.txt", "wait" to "b.txt"),
            DocumentPrompt.namesByIdIn(tree, listOf(pending)),
        )
    }

    @Test
    fun readFileRedirectsToReadDocumentChunkWhenFilenameMatchesAttachedDoc() {
        val docs = ChatDocuments(
            ids = setOf("doc-42"),
            library = MapLibrary(mapOf("doc-42" to "# Page 1\nhello")),
            namesById = mapOf("doc-42" to "report.pdf"),
        )
        val emptyWorkspace = object : WorkspaceEntry {
            override val name = "root"
            override val isDirectory = true
            override fun children() = emptyList<WorkspaceEntry>()
            override fun child(name: String): WorkspaceEntry? = null
            override fun byteLength() = 0L
            override fun readBytes(maxBytes: Int) = ByteArray(0)
            override fun writeText(text: String) = false
            override fun addFile(name: String): WorkspaceEntry? = null
            override fun addDirectory(name: String): WorkspaceEntry? = null
        }

        val matched = SpokeToolRunner.run(
            "read_file",
            """{"path":"report.pdf"}""",
            ToolTurnContext(workspace = emptyWorkspace, documents = docs),
        )
        assertTrue(matched.error)
        assertTrue(matched.text.contains("That file is not in the workspace."))
        assertTrue(matched.text.contains("\"report.pdf\" is an attached chat document"))
        assertTrue(matched.text.contains("read_document_chunk(doc_id=\"doc-42\")"))

        val prefixed = SpokeToolRunner.run(
            "read_file",
            """{"path":"./report.pdf"}""",
            ToolTurnContext(workspace = emptyWorkspace, documents = docs),
        )
        assertTrue(prefixed.error)
        assertTrue(prefixed.text.contains("read_document_chunk(doc_id=\"doc-42\")"))

        val noWorkspace = SpokeToolRunner.run(
            "read_file",
            """{"path":"report.pdf"}""",
            ToolTurnContext(workspace = null, documents = docs),
        )
        assertTrue(noWorkspace.error)
        assertTrue(noWorkspace.text.contains(WorkspaceTools.NO_FOLDER))
        assertTrue(noWorkspace.text.contains("read_document_chunk(doc_id=\"doc-42\")"))

        val unrelated = SpokeToolRunner.run(
            "read_file",
            """{"path":"other.txt"}""",
            ToolTurnContext(workspace = emptyWorkspace, documents = docs),
        )
        assertTrue(unrelated.error)
        assertEquals("Error: That file is not in the workspace.", unrelated.text)
    }

    @Test
    fun writeFromStreamAndStreamingReaderWorkWithoutScratchLeftovers() {
        val root = Files.createTempDirectory("pdf-stream").toFile()
        try {
            val store = DocumentStore(root)
            val lines = store.writeFromStream("doc-stream", DocumentKind.PDF, samplePdf().inputStream())
            assertTrue(lines > 1)
            assertFalse(File(root, "attachments/docs/doc-stream/tmp").exists())
            assertEquals(lines, store.lineCount("doc-stream"))

            val found = store.search("doc-stream", "Notes", 8)
            assertTrue(found != null && found.hits.any { it.contains("Notes") })

            val chunk = store.readLines("doc-stream", startLine = 2, maxLines = 2, maxChars = 2_000, stopAtHeading = false)
            assertTrue(chunk != null && chunk.text.contains("Hello"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun pasteTextCapsOversizedDocumentsAtPasteCap() {
        val root = Files.createTempDirectory("pdf-paste-cap").toFile()
        try {
            val store = DocumentStore(root)
            val big = "A".repeat(DocumentText.PASTE_CAP + 500)
            store.writeFromStream("doc-big", DocumentKind.TEXT, big.toByteArray(Charsets.UTF_8).inputStream())
            val pasted = store.pasteText("doc-big").orEmpty()
            assertTrue(pasted.length < big.length)
            assertTrue(pasted.contains("Truncated at ${DocumentText.PASTE_CAP} characters"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun oneDocumentsSwitchDefaultsOffAndIsNotInTheToolbox() {
        assertFalse(SpokeToolSettings().documents)
        assertFalse(SpokeTools.READ_DOCUMENT.defaultEnabled)
        assertFalse(SpokeTools.SEARCH_DOCUMENT.defaultEnabled)
        assertNull(SpokeTools.toolboxCategory(SpokeToolId.READ_DOCUMENT))
        assertNull(SpokeTools.toolboxCategory(SpokeToolId.SEARCH_DOCUMENT))
        assertEquals(
            "read_document_chunk(doc_id, offset, limit)",
            SpokeTools.READ_DOCUMENT.compactSignature,
        )
        assertEquals("search_document(doc_id, query)", SpokeTools.SEARCH_DOCUMENT.compactSignature)
        assertFalse(SpokeTools.READ_DOCUMENT.modelDescription.contains("Call this"))
        assertFalse(SpokeTools.SEARCH_DOCUMENT.modelDescription.contains("Call this"))
        assertFalse(SpokeTools.READ_DOCUMENT.leavesPhone)
        assertFalse(SpokeTools.SEARCH_DOCUMENT.needsWorkspace)
        assertEquals(ApprovalPolicy.AUTO, SpokeTools.READ_DOCUMENT.approval)
        assertTrue(ToolApproval.taints("read_document_chunk"))
        assertTrue(ToolApproval.taints("search_document"))

        val armed = SpokeToolSettings(master = true, documents = true)
        assertEquals(
            listOf("clock", "calculator", "search_chat"),
            names(armed, documentsInChat = false),
        )
        val offered = names(armed, documentsInChat = true)
        assertTrue(offered.contains("read_document_chunk"))
        assertTrue(offered.contains("search_document"))
        val fromRead = SpokeTools.withEnabled(SpokeToolSettings(master = true), SpokeToolId.READ_DOCUMENT, true)
        assertTrue(fromRead.documents)
        assertTrue(SpokeTools.saved(fromRead, SpokeToolId.SEARCH_DOCUMENT))
        assertTrue(SpokeTools.enabled(fromRead, SpokeToolId.READ_DOCUMENT))
        val cleared = SpokeTools.withEnabled(fromRead, SpokeToolId.SEARCH_DOCUMENT, false)
        assertFalse(cleared.documents)
        assertFalse(SpokeTools.enabled(cleared, SpokeToolId.READ_DOCUMENT))

        assertEquals(
            SchemaDelivery.FULL,
            SpokeTools.contextDelivery(
                SpokeTools.READ_DOCUMENT,
                fromRead,
                templateSupportsTools = true,
                modelLoaded = true,
                documentsInChat = true,
            ),
        )
        assertEquals(
            SchemaDelivery.COMPACT,
            SpokeTools.contextDelivery(
                SpokeTools.SEARCH_DOCUMENT,
                fromRead,
                templateSupportsTools = true,
                modelLoaded = true,
                compactNames = setOf("search_document"),
                documentsInChat = true,
            ),
        )
        assertNull(
            SpokeTools.contextDelivery(
                SpokeTools.READ_DOCUMENT,
                fromRead,
                templateSupportsTools = true,
                modelLoaded = true,
                documentsInChat = false,
            ),
        )
    }

    private fun names(settings: SpokeToolSettings, documentsInChat: Boolean): List<String> =
        SpokeTools.offered(
            settings,
            templateSupportsTools = true,
            documentsInChat = documentsInChat,
        ).map { it.functionName }

    private fun chat(id: String, text: String) = ChatDocuments(setOf(id), MapLibrary(mapOf(id to text)))

    private fun read(id: String, text: String, arguments: String, contextTokens: Int = 0) =
        DocumentTools.read(arguments, chat(id, text), contextTokens)

    private fun search(id: String, text: String, arguments: String, contextTokens: Int = 0) =
        DocumentTools.search(arguments, chat(id, text), contextTokens)

    private fun samplePdf(): ByteArray = pdf(
        listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 6 0 R /Annots [7 0 R 8 0 R] >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 9 0 R /Annots [10 0 R] >>",
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>",
            pageStream("Hello"),
            "<< /Type /Annot /Subtype /Link /Rect [400 40 560 80] /A << /Type /Action /S /URI /URI (https://bindx.dev/bare) >> >>",
            "<< /Type /Annot /Subtype /Link /Rect [60 680 220 730] /Dest [4 0 R /Fit] >>",
            pageStream("Notes"),
            "<< /Type /Annot /Subtype /Link /Rect [60 680 220 730] /A << /Type /Action /S /URI /URI (https://bindx.dev/notes) >> >>",
        ),
    )

    private fun emptyPagePdf(): ByteArray = pdf(
        listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>",
        ),
    )

    private fun shortPagePdf(): ByteArray = pdf(
        listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>",
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>",
            pageStream("1"),
        ),
    )

    private fun linkOnlyPdf(): ByteArray = pdf(
        listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Annots [4 0 R] >>",
            "<< /Type /Annot /Subtype /Link /Rect [400 40 560 80] /A << /Type /Action /S /URI /URI (https://bindx.dev/bare) >> >>",
        ),
    )

    private fun scanThenTextPdf(): ByteArray = pdf(
        listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 6 0 R >>",
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>",
            pageStream("Hello"),
        ),
    )

    private fun pageStream(text: String): String {
        val ops = "BT /F1 12 Tf 72 700 Td ($text) Tj ET\n"
        return "<< /Length ${ops.length} >>\nstream\n${ops}endstream"
    }

    /** A hand-built PDF. The xref lines are 20 bytes, which is what a reader counts. */
    private fun pdf(objects: List<String>): ByteArray {
        val body = StringBuilder("%PDF-1.4\n")
        val offsets = IntArray(objects.size + 1)
        objects.forEachIndexed { index, obj ->
            offsets[index + 1] = body.length
            body.append("${index + 1} 0 obj\n")
            body.append(obj)
            if (!obj.endsWith("\n")) body.append('\n')
            body.append("endobj\n")
        }
        val xrefAt = body.length
        val count = objects.size + 1
        body.append("xref\n0 $count\n")
        body.append("0000000000 65535 f \n")
        for (index in 1 until count) {
            body.append("%010d 00000 n \n".format(offsets[index]))
        }
        body.append("trailer\n<< /Size $count /Root 1 0 R >>\n")
        body.append("startxref\n$xrefAt\n%%EOF\n")
        return body.toString().toByteArray(Charsets.ISO_8859_1)
    }

    private fun sampleDocx(image: ByteArray): ByteArray = zip(
        mapOf(
            "[Content_Types].xml" to """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                  <Default Extension="png" ContentType="image/png"/>
                  <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
                </Types>
            """.trimIndent().toByteArray(),
            "_rels/.rels" to """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
                </Relationships>
            """.trimIndent().toByteArray(),
            "word/_rels/document.xml.rels" to """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rIdLink" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/hyperlink" Target="https://bindx.dev" TargetMode="External"/>
                  <Relationship Id="rIdImg" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="media/chart.png"/>
                </Relationships>
            """.trimIndent().toByteArray(),
            "word/document.xml" to """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture">
                  <w:body>
                    <w:p>
                      <w:pPr><w:pStyle w:val="Heading1"/></w:pPr>
                      <w:r><w:t>Start</w:t></w:r>
                    </w:p>
                    <w:p>
                      <w:r><w:t>See </w:t></w:r>
                      <w:hyperlink r:id="rIdLink"><w:r><w:t>the site</w:t></w:r></w:hyperlink>
                      <w:r><w:t>.</w:t></w:r>
                    </w:p>
                    <w:p>
                      <w:r>
                        <w:drawing>
                          <wp:inline>
                            <wp:extent cx="9525" cy="9525"/>
                            <wp:docPr id="1" name="chart" descr="Revenue chart"/>
                            <a:graphic>
                              <a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/picture">
                                <pic:pic>
                                  <pic:nvPicPr>
                                    <pic:cNvPr id="0" name="chart" descr="Revenue chart"/>
                                    <pic:cNvPicPr/>
                                  </pic:nvPicPr>
                                  <pic:blipFill>
                                    <a:blip r:embed="rIdImg"/>
                                    <a:stretch><a:fillRect/></a:stretch>
                                  </pic:blipFill>
                                  <pic:spPr>
                                    <a:xfrm><a:off x="0" y="0"/><a:ext cx="9525" cy="9525"/></a:xfrm>
                                    <a:prstGeom prst="rect"><a:avLst/></a:prstGeom>
                                  </pic:spPr>
                                </pic:pic>
                              </a:graphicData>
                            </a:graphic>
                          </wp:inline>
                        </w:drawing>
                      </w:r>
                    </w:p>
                  </w:body>
                </w:document>
            """.trimIndent().toByteArray(),
            "word/media/chart.png" to image,
        ),
    )

    private fun emptyDocx(): ByteArray = zip(
        mapOf(
            "[Content_Types].xml" to """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                  <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
                </Types>
            """.trimIndent().toByteArray(),
            "_rels/.rels" to """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
                </Relationships>
            """.trimIndent().toByteArray(),
            "word/document.xml" to """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:body><w:p/></w:body>
                </w:document>
            """.trimIndent().toByteArray(),
        ),
    )

    private fun zip(parts: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in parts) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }
}

private class MapLibrary(private val texts: Map<String, String>) : DocumentLibrary {
    override fun text(docId: String): String? = texts[docId]
}
