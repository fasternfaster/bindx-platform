package org.bindx.chat.tools

import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.bindx.chat.viewmodel.askWorkedMs
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AskUserTest {
    @Test
    fun theSwitchDefaultsOffAndTheCallStaysOnThePhone() {
        assertFalse(SpokeToolSettings().askUser)
        assertFalse(SpokeTools.ASK_USER.defaultEnabled)
        assertFalse(SpokeTools.ASK_USER.leavesPhone)
        assertTrue(SpokeTools.ASK_USER.infoBody().contains("stays on the phone"))
        assertFalse(SpokeTools.ASK_USER.modelDescription.contains("Call this"))
        assertTrue(SpokeTools.ASK_USER.modelDescription.contains("they type"))
        assertTrue(SpokeTools.ASK_USER.userDescription.contains("composer"))
        assertTrue(SpokeTools.ASK_USER.userDescription.contains("your message"))
        assertTrue(SpokeTools.ASK_USER.userDescription.contains("ends the assistant turn"))
        assertFalse(SpokeTools.ASK_USER.userDescription.contains("Decline"))
        assertNull(SpokeTools.toolboxCategory(SpokeToolId.ASK_USER))
        val schema = JSONObject(SpokeTools.ASK_USER.parametersJson)
        assertEquals(
            listOf("question", "choices"),
            (0 until schema.getJSONArray("required").length()).map { schema.getJSONArray("required").getString(it) },
        )
        val choices = schema.getJSONObject("properties").getJSONObject("choices")
        assertEquals("array", choices.getString("type"))
        assertEquals(AskUser.MIN_CHOICES, choices.getInt("minItems"))
        assertEquals(AskUser.MAX_CHOICES, choices.getInt("maxItems"))
        val on = SpokeToolSettings(master = true, askUser = true)
        assertTrue(SpokeTools.offered(on, templateSupportsTools = true).any { it.functionName == "ask_user" })
        assertTrue(SpokeTools.offered(on.copy(master = false), templateSupportsTools = true).isEmpty())
        assertFalse(
            SpokeTools.offered(SpokeToolSettings(master = true), templateSupportsTools = true)
                .any { it.functionName == "ask_user" },
        )
        assertTrue(SpokeTools.withEnabled(SpokeToolSettings(), SpokeToolId.ASK_USER, true).askUser)
    }

    @Test
    fun aQuestionAndTwoChoicesAreReady() {
        val plan = AskUser.propose("""{"question":" Tea or coffee? ","choices":[" Tea ","Coffee"]}""")
        assertTrue(plan is AskUserPlan.Ready)
        val ready = plan as AskUserPlan.Ready
        assertEquals("Tea or coffee?", ready.prompt.question)
        assertEquals(listOf("Tea", "Coffee"), ready.prompt.choices)
    }

    @Test
    fun optionsIsTheSameList() {
        val plan = AskUser.propose("""{"question":"Pick","options":["Yes","No"]}""")
        assertTrue(plan is AskUserPlan.Ready)
        assertEquals(listOf("Yes", "No"), (plan as AskUserPlan.Ready).prompt.choices)
    }

    @Test
    fun aStringifiedChoiceListIsAccepted() {
        val plan = AskUser.propose("""{"question":"Pick","choices":"[\"Yes\",\"No\"]"}""")
        assertTrue(plan is AskUserPlan.Ready)
        assertEquals(listOf("Yes", "No"), (plan as AskUserPlan.Ready).prompt.choices)
    }

    @Test
    fun aBadCallSaysWhatToFix() {
        assertEquals("Say the question.", failed("not json"))
        assertEquals("Say the question.", failed("""{"choices":["Yes","No"]}"""))
        assertEquals("Give two to five choices.", failed("""{"question":"Pick"}"""))
        assertEquals("Give two to five choices.", failed("""{"question":"Pick","choices":["Only"]}"""))
        assertEquals(
            "Give two to five choices.",
            failed("""{"question":"Pick","choices":["1","2","3","4","5","6"]}"""),
        )
        assertEquals("Give two to five choices.", failed("""{"question":"Pick","choices":["Yes",1]}"""))
        assertEquals("Each choice needs a label.", failed("""{"question":"Pick","choices":["Yes"," "]}"""))
        assertEquals("Each choice must be different.", failed("""{"question":"Pick","choices":["Yes","Yes"]}"""))
        assertEquals(
            "The question is longer than ${AskUser.QUESTION_CAP} characters.",
            failed("""{"question":"${"q".repeat(AskUser.QUESTION_CAP + 1)}","choices":["Yes","No"]}"""),
        )
        assertEquals(
            "A choice is longer than ${AskUser.CHOICE_CAP} characters.",
            failed("""{"question":"Pick","choices":["${"y".repeat(AskUser.CHOICE_CAP + 1)}","No"]}"""),
        )
        val edge = AskUser.propose(
            """{"question":"${"q".repeat(AskUser.QUESTION_CAP)}","choices":["${"y".repeat(AskUser.CHOICE_CAP)}","No"]}""",
        )
        assertTrue(edge is AskUserPlan.Ready)
    }

    @Test
    fun theAskEndsTheTurnWhenTheCardShows() {
        assertEquals(500L, askWorkedMs(1_000L, 0L, 1_500L))
        assertEquals(1L, askWorkedMs(1_000L, 0L, 1_000L))
        assertEquals(400L, askWorkedMs(0L, 1_000L, 1_400L))
    }

    @Test
    fun theChosenLabelIsTheResultAndDeclineIsNot() = runBlocking {
        val prompt = AskUserPrompt("Pick", listOf("Yes", "No"))
        val chosen = AskUser.answer(prompt) { "Yes" }
        assertFalse(chosen.error)
        assertEquals("Yes", chosen.text)
        val declined = AskUser.answer(prompt) { null }
        assertTrue(declined.error)
        assertEquals(AskUser.DECLINED, declined.text)
    }

    @Test
    fun aTypedAnswerIsTheResultWhenNoneOfTheChoicesFits() = runBlocking {
        assertNull(AskUser.ownAnswer("   "))
        assertEquals("Neither, use tea", AskUser.ownAnswer("  Neither, use tea  "))
        assertTrue(AskUser.composerSend(waiting = false, text = "hi") is ComposerDuringAsk.NotAsking)
        assertTrue(AskUser.composerSend(waiting = true, text = "  ") is ComposerDuringAsk.Ignore)
        val sent = AskUser.composerSend(waiting = true, text = "  Neither, use tea  ")
        assertTrue(sent is ComposerDuringAsk.Answer)
        assertEquals("Neither, use tea", (sent as ComposerDuringAsk.Answer).text)
        val prompt = AskUserPrompt("Pick", listOf("Yes", "No"))
        val typed = AskUser.answer(prompt) { AskUser.ownAnswer("Neither, use tea") }
        assertFalse(typed.error)
        assertEquals("Neither, use tea", typed.text)
        assertNotNull(AskUser.ownAnswer("Yes"))
    }

    @Test
    fun theRunnerDoesNotAnswerWithoutTheCard() {
        val blocked = SpokeToolRunner.run("ask_user", """{"question":"Pick","choices":["Yes","No"]}""")
        assertTrue(blocked.error)
        assertEquals(AskUser.NEEDS_ANSWER, blocked.text)
        assertEquals("Pick one", ToolRoundText.summary("ask_user", """{"question":"Pick one","choices":["Yes","No"]}"""))
        assertNull(ToolRoundText.statusMark("ask_user", "", false))
        assertEquals("Done", ToolRoundText.statusMark("ask_user", "Yes", false))
        assertEquals("Error", ToolRoundText.statusMark("ask_user", AskUser.DECLINED, true))
        assertEquals("Done", ToolRoundText.statusMark("clock", "", false))
    }

    @Test
    fun stopCancelsTheWaitAndDoesNotDecline() = runBlocking {
        val gate = CompletableDeferred<String?>()
        val result = CompletableDeferred<ToolRun>()
        val job = launch {
            result.complete(
                AskUser.answer(AskUserPrompt("Pick", listOf("Yes", "No"))) { gate.await() },
            )
        }
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertFalse(result.isCompleted)
    }

    @Test
    fun aLateChoiceDoesNotWinOverStop() = runBlocking {
        val result = CompletableDeferred<ToolRun>()
        val job = launch {
            result.complete(
                AskUser.answer(AskUserPrompt("Pick", listOf("Yes", "No"))) {
                    coroutineContext[Job]?.cancel()
                    "Yes"
                },
            )
        }
        job.join()
        assertTrue(job.isCancelled)
        assertFalse(result.isCompleted)
    }

    private fun failed(arguments: String): String {
        val plan = AskUser.propose(arguments)
        assertTrue(plan is AskUserPlan.Failed)
        return (plan as AskUserPlan.Failed).run.text
    }
}
