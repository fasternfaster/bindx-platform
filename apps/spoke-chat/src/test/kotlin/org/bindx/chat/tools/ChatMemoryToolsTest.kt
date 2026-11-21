package org.bindx.chat.tools

import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import java.time.ZonedDateTime
import org.bindx.chat.data.ConversationTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMemoryToolsTest {
    @Test
    fun searchFindsEarlierTurnsAndSkipsTheReplyBeingWritten() {
        val tree = ConversationTree()
        val user = tree.addRootMessage("USER", "The passphrase is blue heron.")
        val reply = tree.appendChild(user.id, "AI", "I worked it out.")
        reply.toolRounds = listOf(
            ToolRound("c1", "calculator", """{"expression":"2+2"}""", "product 15241578750190521", false, ""),
        )
        val again = tree.appendChild(reply.id, "USER", "What was it?")
        val live = tree.appendChild(again.id, "AI", "15241578750190521 is only in this reply")
        val turns = ChatSearch.earlierTurns(tree, live.id)
        val found = ChatSearch.run(turns, """{"query":"Blue Heron"}""")
        assertFalse(found.error)
        assertTrue(found.text.contains("1. User:"))
        assertTrue(found.text.contains("blue heron"))
        val product = ChatSearch.run(turns, """{"query":"15241578750190521"}""")
        assertTrue(product.text.contains("2. Assistant:"))
        assertFalse(product.text.contains("only in this reply"))
    }

    @Test
    fun searchReadsTurnsAMemoryAnchorSummarizedAndIgnoresTheOtherBranch() {
        val tree = ConversationTree()
        val old = tree.addRootMessage("USER", "alpha secret stays on the other branch")
        val kept = tree.branchMessage(old.id, "The code word is lantern.")
        val anchor = tree.appendChild(kept.id, "AI", "Summary so far.", route = "Context Memory Anchor")
        val recent = tree.appendChild(anchor.id, "USER", "What was the code word?")
        val live = tree.appendChild(recent.id, "AI", "")
        val turns = ChatSearch.earlierTurns(tree, live.id)
        val found = ChatSearch.run(turns, "lantern")
        assertTrue(found.text.contains("lantern"))
        val other = ChatSearch.run(turns, """{"query":"alpha secret"}""")
        assertEquals("No earlier turn contains \"alpha secret\".", other.text)
        assertFalse(other.error)
    }

    @Test
    fun searchRequiresWordsAndCapsTheHits() {
        val empty = ChatSearch.run(emptyList(), """{"query":"  "}""")
        assertTrue(empty.error)
        assertEquals("Say what to look for.", empty.text)
        val turns = (1..9).map { ChatSearch.Turn("User", "needle $it") }
        val found = ChatSearch.run(turns, """{"query":"needle"}""")
        assertFalse(found.error)
        assertEquals(8, found.text.lineSequence().count { it.first().isDigit() })
        assertTrue(found.text.endsWith("More turns match. Narrow the words."))
    }

    @Test
    fun rememberSavesAndRecallsInTheAppFile() {
        val file = tempFile()
        val facts = RememberedFacts(file)
        val now = ZonedDateTime.of(2026, 11, 16, 15, 4, 2, 0, ZoneId.of("America/New_York"))
        val context = ToolTurnContext(now = now, facts = facts)
        val saved = SpokeToolRunner.run(
            "remember",
            """{"name":"cat","text":"The cat is named Miso"}""",
            context,
        )
        assertFalse(saved.error)
        assertEquals("Saved.", saved.text)
        val again = SpokeToolRunner.run(
            "remember",
            """{"name":" cat ","text":" the   cat is named miso "}""",
            context,
        )
        assertEquals("Already saved.", again.text)
        val one = SpokeToolRunner.run("recall_item", """{"name":"cat"}""", context)
        assertEquals("cat: The cat is named Miso (2026-11-16)", one.text)
        val all = SpokeToolRunner.run("recall_all", "{}", context)
        assertEquals("1. cat: The cat is named Miso (2026-11-16)", all.text)
        assertEquals("cat\tThe cat is named Miso\t2026-11-16", file.readText())
        val none = SpokeToolRunner.run("recall_item", """{"name":"dog"}""", context)
        assertEquals("No fact is saved under \"dog\".", none.text)
        assertFalse(none.error)
        val missing = SpokeToolRunner.run("recall_all", "{}")
        assertTrue(missing.error)
        assertEquals("Error: Saved facts are not available.", missing.text)
    }

    @Test
    fun savingTheSameNameUpdatesTheFactAndTheDay() {
        val facts = RememberedFacts(tempFile())
        assertEquals("Saved.", facts.save("cat", "Miso", "2026-11-16").text)
        val updated = facts.save("Cat", "Miso the kitten", "2026-11-17")
        assertEquals("Updated.", updated.text)
        val row = facts.readRows().single()
        assertEquals("Cat", row.name)
        assertEquals("Miso the kitten", row.fact)
        assertEquals("2026-11-17", row.savedOn)
    }

    @Test
    fun rememberRejectsABlankOrLongFieldAndKeepsEveryRow() {
        val facts = RememberedFacts(tempFile())
        assertEquals("A row needs a name.", facts.save("  ", "Miso", "2026-11-16").text)
        assertEquals("A row needs a fact.", facts.save("cat", "  ", "2026-11-16").text)
        assertTrue(facts.save("n", "a".repeat(241), "2026-11-16").error)
        assertTrue(facts.save("a".repeat(81), "Miso", "2026-11-16").error)
        repeat(50) { index ->
            assertEquals("Saved.", facts.save("n$index", "fact $index", "2026-11-16").text)
        }
        val stored = facts.readRows()
        assertEquals(50, stored.size)
        assertEquals("n0", stored.first().name)
        assertEquals("n49", stored.last().name)
    }

    @Test
    fun anEditKeepsTheDayUntilTheNameOrFactChanges() {
        val facts = RememberedFacts(tempFile())
        facts.save("cat", "Miso", "2026-11-01")
        facts.save("city", "Boston", "2026-11-02")
        facts.replaceAll(
            listOf(
                RememberedFactDraft("cat", "Miso", "2026-11-01", "cat", "Miso"),
                RememberedFactDraft("city", "Cambridge", "2026-11-02", "city", "Boston"),
                RememberedFactDraft("color", "blue"),
            ),
            "2026-11-18",
        )
        val rows = facts.readRows()
        assertEquals("2026-11-01", rows[0].savedOn)
        assertEquals("Cambridge", rows[1].fact)
        assertEquals("2026-11-18", rows[1].savedOn)
        assertEquals("2026-11-18", rows[2].savedOn)
        facts.replaceAll(
            listOf(RememberedFactDraft("cat", "Miso", "2026-11-01", "cat", "Miso")),
            "2026-11-18",
        )
        assertEquals(listOf("cat"), facts.readRows().map { it.name })
        val duplicate = runCatching {
            facts.replaceAll(
                listOf(
                    RememberedFactDraft("cat", "Miso", "2026-11-01", "cat", "Miso"),
                    RememberedFactDraft("Cat", "Other"),
                ),
                "2026-11-18",
            )
        }
        assertEquals("The name \"Cat\" is already used.", duplicate.exceptionOrNull()?.message)
        assertEquals(1, facts.readRows().size)
    }

    @Test
    fun recallItemMatchesTheWholeName() {
        val facts = RememberedFacts(tempFile())
        facts.save("cat", "Miso", "2026-11-16")
        facts.save("category", "pets", "2026-11-16")
        assertEquals("cat: Miso (2026-11-16)", facts.recallItem("Cat").text)
        assertEquals("No fact is saved under \"ca\".", facts.recallItem("ca").text)
        assertEquals("Say the name to look up.", RecallTool.item("{}", facts).text)
    }

    @Test
    fun rememberNeedsANameAndAFact() {
        val ran = RememberTool.save("{}", RememberedFacts(tempFile()), "2026-11-16")
        assertTrue(ran.error)
        assertEquals("A row needs a name.", ran.text)
    }

    @Test
    fun forgetDeletesOneName() {
        val facts = RememberedFacts(tempFile())
        val context = ToolTurnContext(facts = facts)
        SpokeToolRunner.run("remember", """{"name":"cat","text":"Miso"}""", context)
        SpokeToolRunner.run("remember", """{"name":"job","text":"baker"}""", context)
        val forgot = SpokeToolRunner.run("forget", """{"name":" Cat "}""", context)
        assertFalse(forgot.error)
        assertEquals("Forgot.", forgot.text)
        assertEquals(listOf("job"), facts.readRows().map { it.name })
        assertEquals("No fact is saved under \"cat\".", facts.forget("cat").text)
        assertEquals("Say the name to forget.", facts.forget("  ").text)
        assertFalse(SpokeToolSettings().forget)
    }

    @Test
    fun aShortFactListGoesInThePromptAndDropsRecall() {
        val facts = RememberedFacts(tempFile())
        facts.save("cat", "Miso", "2026-11-16")
        val block = facts.promptBlock()
        assertEquals("Saved facts:\ncat: Miso (2026-11-16)", block)
        assertEquals("Be brief.\n\nSaved facts:\ncat: Miso (2026-11-16)", facts.appendPrompt("Be brief."))
        assertEquals("Saved facts:\ncat: Miso", facts.promptBlock(includeDates = false))
        assertEquals("Be brief.\n\nSaved facts:\ncat: Miso", facts.appendPrompt("Be brief.", includeDates = false))
        val settings = SpokeToolSettings(master = true, remember = true, recallAll = true, recallItem = true, forget = true)
        val names = SpokeTools.offered(settings, templateSupportsTools = true, factsInPrompt = true).map { it.functionName }
        assertTrue(names.contains("remember"))
        assertTrue(names.contains("forget"))
        assertFalse(names.contains("recall_all"))
        assertFalse(names.contains("recall_item"))
        val kept = SpokeTools.offered(settings, templateSupportsTools = true).map { it.functionName }
        assertTrue(kept.contains("recall_all"))
        assertTrue(kept.contains("recall_item"))
    }

    @Test
    fun aLongFactListStaysOutOfThePrompt() {
        val facts = RememberedFacts(tempFile())
        repeat(8) { index ->
            facts.save("name$index", "x".repeat(RememberedFacts.MAX_FACT), "2026-11-16")
        }
        assertEquals(null, facts.promptBlock())
        assertEquals("Be brief.", facts.appendPrompt("Be brief."))
    }

    private fun tempFile(): File {
        val dir = Files.createTempDirectory("spoke-remember").toFile()
        dir.deleteOnExit()
        return File(dir, RememberedFacts.FILE_NAME).apply { deleteOnExit() }
    }
}
