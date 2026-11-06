package org.bindx.runtime.ui.models

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StarterModelsTest {
    private val text = File("src/main/assets/" + StarterModels.ASSET).readText()

    private fun err(mutate: (JSONObject) -> Unit): String = runCatching { StarterModels.parse(JSONObject(text).also(mutate).toString()) }.exceptionOrNull()?.message.orEmpty()

    @Test
    fun shippedStarterPackParsesAndMatchesInstalledByKey() {
        val pack = StarterModels.parse(text)
        assertEquals(4, pack.models.size)
        val first = pack.models[0]
        assertEquals("qwen2.5-0.5b-instruct-q4_k_m", first.id)
        assertTrue(StarterModels.isInstalled(first, listOf("x-" + first.matchKey.uppercase() + "-y" to "Some name")))
        assertFalse(StarterModels.isInstalled(first, listOf("other" to "Other")))
    }

    @Test
    fun malformedStarterPackFailsNamingTheField() {
        assertTrue(runCatching { StarterModels.parse("[") }.exceptionOrNull()!!.message!!.contains("not valid JSON"))
        assertTrue(err { it.put("schema_version", 2) }.contains("schema_version"))
        assertTrue(err { it.getJSONArray("models").getJSONObject(2).remove("match_key") }.contains("models[2].match_key"))
        assertTrue(err { it.getJSONArray("models").getJSONObject(0).put("download_url", "ftp://x") }.contains("https"))
        assertTrue(err { it.remove("title") }.contains("root.title"))
    }

    @Test
    fun noStarterModelNamesInDialogCode() {
        val code = File("src/main/kotlin/org/bindx/runtime/ui/models/StarterModelsDialog.kt").readText()
        StarterModels.parse(text).models.forEach { m ->
            assertFalse(m.name, code.contains(m.name))
            assertFalse(m.downloadUrl, code.contains(m.downloadUrl))
        }
    }
}
