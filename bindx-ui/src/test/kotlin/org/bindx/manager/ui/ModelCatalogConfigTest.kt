package org.bindx.manager.ui

import java.io.File
import org.bindx.manager.ui.components.suiteTotalText
import org.bindx.manager.ui.data.ModelCatalog
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogConfigTest {
    private val assetText = File("src/main/assets/" + ModelCatalog.ASSET).readText()

    private fun err(mutate: (JSONObject) -> Unit): String {
        val o = JSONObject(assetText).also(mutate)
        return runCatching { ModelCatalog.parse(o.toString()) }.exceptionOrNull()?.message.orEmpty()
    }

    @Test
    fun shippedCatalogParsesWithStarterAndSuite() {
        val c = ModelCatalog.parse(assetText)
        assertTrue(c.models.size >= 4)
        val starter = assertNotNull(c.quickStarter).let { c.quickStarter!! }
        assertTrue(starter.highlights.isNotEmpty())
        assertTrue(c.models.contains(starter.model))
        assertEquals(4, c.suite!!.models.size)
        assertTrue(c.models.any { it.id == c.recipeDefaultModelId })
        assertTrue(suiteTotalText(c.suite!!.models).endsWith("GB"))
    }

    @Test
    fun malformedCatalogFailsNamingTheField() {
        assertTrue(runCatching { ModelCatalog.parse("{") }.exceptionOrNull()!!.message!!.contains("not valid JSON"))
        assertTrue(err { it.put("schema_version", 9) }.contains("schema_version"))
        assertTrue(err { it.remove("models") }.contains("\"models\""))
        assertTrue(err { it.getJSONArray("models").getJSONObject(1).remove("download_url") }.contains("models[1].download_url"))
        assertTrue(err { it.getJSONArray("models").getJSONObject(0).put("download_url", "http://x") }.contains("https"))
        assertTrue(err { it.getJSONArray("models").getJSONObject(0).put("task_color", "orange") }.contains("#RRGGBB"))
        assertTrue(err { it.getJSONArray("models").getJSONObject(0).put("tier", "HUGE") }.contains("tier"))
        assertTrue(err { it.getJSONArray("models").getJSONObject(2).put("featured", "yes") }.contains("featured"))
        assertTrue(err { it.getJSONObject("quick_starter").put("model_id", "nope") }.contains("quick_starter.model_id 'nope'"))
        assertTrue(err { it.getJSONObject("suite").getJSONArray("model_ids").put("ghost") }.contains("suite.model_ids[4] 'ghost'"))
        assertTrue(err { it.put("recipe_default_model_id", "ghost") }.contains("recipe_default_model_id"))
        assertTrue(
            err {
                val m = it.getJSONArray("models")
                m.put(JSONObject(m.getJSONObject(0).toString()))
            }.contains("duplicate model id"),
        )
    }

    @Test
    fun catalogModelNamesAndIdsAreNotHardCodedInManagerKotlin() {
        val c = ModelCatalog.parse(assetText)
        val needles = c.models.flatMap { listOf(it.id, it.name) } + c.models.map { it.downloadUrl }
        val src = File("src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue(src.size > 50)
        src.forEach { f ->
            val text = f.readText()
            needles.forEach { n -> assertFalse("'$n' hard-coded in ${f.name}", text.contains("\"$n\"")) }
        }
    }
}
