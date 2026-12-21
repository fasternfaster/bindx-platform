package org.bindx.chat.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextMarkTest {
    @Test
    fun fullSchemaHasNoMarkAndTheSwitchStays() {
        val settings = SpokeToolSettings(master = true)
        val delivery = mark(SpokeTools.CLOCK, settings)
        assertEquals(SchemaDelivery.FULL, delivery)
        assertFalse(SpokeTools.showsContextMark(delivery!!))
        assertEquals(
            "This model is given the full instructions for how to call this tool.",
            SpokeTools.contextMark(delivery),
        )
        assertTrue(settings.clock)
        val body = SpokeTools.infoWithContext(SpokeTools.CLOCK, delivery)
        assertTrue(body.startsWith(SpokeTools.CLOCK.infoBody()))
        assertTrue(body.endsWith("This model is given the full instructions for how to call this tool."))
        assertEquals(SpokeTools.CLOCK.infoBody(), SpokeTools.infoWithContext(SpokeTools.CLOCK, null))
    }

    @Test
    fun aSmallLocalContextOmitsPythonAndKeepsTheSwitch() {
        val settings = SpokeToolSettings(master = true, codeAccess = true, runPython = true, categoryCode = true)
        val omitted = mark(SpokeTools.RUN_PYTHON, settings, contextTokens = SpokeTools.SMALL_CONTEXT)
        assertEquals(SchemaDelivery.OMITTED, omitted)
        assertTrue(SpokeTools.showsContextMark(omitted!!))
        assertEquals(
            "This model is not offered this tool for the current chat. The switch stays where you set it.",
            SpokeTools.contextMark(omitted),
        )
        assertEquals(
            "This on-device model's context window is 16k or smaller. That is how much text it can hold in one chat. Python is left out so Calculator can stay. A model with a larger context window offers Python instead.",
            SpokeTools.omissionReason(SpokeTools.RUN_PYTHON, settings, contextTokens = SpokeTools.SMALL_CONTEXT, localModel = true),
        )
        assertTrue(settings.runPython)
        assertEquals(SchemaDelivery.FULL, mark(SpokeTools.CALCULATOR, settings, contextTokens = SpokeTools.SMALL_CONTEXT))
        assertEquals(SchemaDelivery.FULL, mark(SpokeTools.RUN_PYTHON, settings, contextTokens = 32_768))
    }

    @Test
    fun javascriptAndCalculatorFollowTheCodeDiet() {
        val settings = SpokeToolSettings(master = true, codeAccess = true, runJavascript = true, runPython = true, categoryCode = true)
        assertEquals(SchemaDelivery.OMITTED, mark(SpokeTools.RUN_JAVASCRIPT, settings, contextTokens = 32_768))
        assertEquals(
            "An on-device model is offered one code tool. Python is turned on, so JavaScript is left out. Turn Python off to offer JavaScript.",
            SpokeTools.omissionReason(SpokeTools.RUN_JAVASCRIPT, settings, contextTokens = 32_768, localModel = true),
        )
        assertEquals(SchemaDelivery.FULL, mark(SpokeTools.RUN_PYTHON, settings, contextTokens = 32_768))
        assertEquals(SchemaDelivery.OMITTED, mark(SpokeTools.CALCULATOR, settings, contextTokens = 32_768))
        assertEquals(
            "Python is offered for this model, and it can do this math, so Calculator is left out. Turn Python off to offer Calculator again.",
            SpokeTools.omissionReason(SpokeTools.CALCULATOR, settings, contextTokens = 32_768, localModel = true),
        )
        assertTrue(settings.calculator)
        assertTrue(settings.runJavascript)
        assertEquals(SchemaDelivery.OMITTED, mark(SpokeTools.CALCULATOR, settings, contextTokens = 8_192, localModel = false))
        assertEquals(SchemaDelivery.FULL, mark(SpokeTools.RUN_JAVASCRIPT, settings, contextTokens = 8_192, localModel = false))
        assertEquals(SchemaDelivery.FULL, mark(SpokeTools.RUN_PYTHON, settings, contextTokens = 8_192, localModel = false))
    }

    @Test
    fun recallToolsAreOmittedWhileFactsSitInThePrompt() {
        val settings = SpokeToolSettings(master = true, remember = true, recallAll = true, recallItem = true, forget = true)
        assertEquals(SchemaDelivery.OMITTED, mark(SpokeTools.RECALL_ALL, settings, factsInPrompt = true))
        assertEquals(SchemaDelivery.OMITTED, mark(SpokeTools.RECALL_ITEM, settings, factsInPrompt = true))
        assertEquals(
            "Your saved facts are short enough to include with every message, so this model already has them and does not need to look them up. Remember can still save a new fact, and Forget can still delete one. If the list grows too long to include, Recall all and Recall item are offered again.",
            SpokeTools.omissionReason(SpokeTools.RECALL_ALL, settings, factsInPrompt = true),
        )
        assertEquals(
            SpokeTools.omissionReason(SpokeTools.RECALL_ALL, settings, factsInPrompt = true),
            SpokeTools.omissionReason(SpokeTools.RECALL_ITEM, settings, factsInPrompt = true),
        )
        assertNull(SpokeTools.omissionReason(SpokeTools.REMEMBER, settings, factsInPrompt = true))
        assertEquals(SchemaDelivery.FULL, mark(SpokeTools.REMEMBER, settings, factsInPrompt = true))
        assertEquals(SchemaDelivery.FULL, mark(SpokeTools.FORGET, settings, factsInPrompt = true))
        assertEquals(SchemaDelivery.FULL, mark(SpokeTools.RECALL_ALL, settings, factsInPrompt = false))
        assertTrue(settings.recallAll)
        assertTrue(settings.recallItem)
    }

    @Test
    fun aCompactSignatureIsMarkedWithoutChangingTheSwitch() {
        val settings = SpokeToolSettings(master = true)
        val delivery = SpokeTools.contextDelivery(
            SpokeTools.CLOCK,
            settings,
            templateSupportsTools = true,
            modelLoaded = true,
            compactNames = setOf("clock"),
        )
        assertEquals(SchemaDelivery.COMPACT, delivery)
        assertTrue(SpokeTools.showsContextMark(delivery!!))
        assertEquals(
            "Deferred (on-demand): this model receives only a one-line summary until it calls load_tools to inspect full parameters.",
            SpokeTools.contextMark(delivery),
        )
        assertTrue(settings.clock)
        val withheld = SpokeToolSettings(master = true, codeAccess = true, runPython = true, categoryCode = true)
        assertEquals(
            SchemaDelivery.OMITTED,
            SpokeTools.contextDelivery(
                SpokeTools.RUN_PYTHON,
                withheld,
                templateSupportsTools = true,
                contextTokens = SpokeTools.SMALL_CONTEXT,
                localModel = true,
                modelLoaded = true,
                compactNames = setOf("run_python"),
            ),
        )
        assertTrue(withheld.runPython)
    }

    @Test
    fun gatesThatAreNotContextStayUnmarked() {
        val staleCategory = SpokeToolSettings(master = true, codeAccess = true, runPython = true, categoryCode = false)
        assertEquals(
            SchemaDelivery.OMITTED,
            mark(SpokeTools.RUN_PYTHON, staleCategory, contextTokens = SpokeTools.SMALL_CONTEXT),
        )
        assertNull(mark(SpokeTools.RUN_PYTHON, SpokeToolSettings(master = true, codeAccess = false, runPython = true)))
        assertNull(mark(SpokeTools.CALCULATOR, SpokeToolSettings(master = true, calculator = false)))
        assertNull(mark(SpokeTools.CLOCK, SpokeToolSettings()))
        assertNull(
            SpokeTools.contextDelivery(
                SpokeTools.CLOCK,
                SpokeToolSettings(master = true),
                templateSupportsTools = true,
                modelLoaded = false,
            ),
        )
        assertNull(
            SpokeTools.contextDelivery(
                SpokeTools.CLOCK,
                SpokeToolSettings(master = true),
                templateSupportsTools = false,
                modelLoaded = true,
            ),
        )
        val web = SpokeToolSettings(master = true, webSearch = true, categoryWeb = true)
        assertNull(mark(SpokeTools.WEB_SEARCH, web))
        val image = SpokeToolSettings(master = true, generateImage = true)
        assertNull(mark(SpokeTools.GENERATE_IMAGE, image))
        assertEquals(
            SchemaDelivery.FULL,
            SpokeTools.contextDelivery(
                SpokeTools.GENERATE_IMAGE,
                image,
                templateSupportsTools = true,
                pictures = PictureAvailability(imageModelInstalled = true),
                modelLoaded = true,
            ),
        )
        val folder = SpokeToolSettings(master = true, workspaceAccess = true, readFile = true, categoryWorkspace = true)
        assertNull(mark(SpokeTools.READ_FILE, folder))
        assertEquals(
            SchemaDelivery.FULL,
            mark(SpokeTools.READ_FILE, folder.copy(workspaceUri = "content://tree")),
        )
        assertTrue(image.generateImage)
        assertTrue(web.webSearch)
    }

    private fun mark(
        tool: SpokeTool,
        settings: SpokeToolSettings,
        contextTokens: Int = 32_768,
        localModel: Boolean = true,
        factsInPrompt: Boolean = false,
    ): SchemaDelivery? = SpokeTools.contextDelivery(
        tool,
        settings,
        templateSupportsTools = true,
        factsInPrompt = factsInPrompt,
        contextTokens = contextTokens,
        localModel = localModel,
        modelLoaded = true,
    )
}
