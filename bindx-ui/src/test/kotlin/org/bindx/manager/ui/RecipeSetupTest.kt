package org.bindx.manager.ui

import androidx.compose.ui.graphics.Color
import org.bindx.manager.ui.components.RecipeSetup
import org.bindx.manager.ui.model.CatalogModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RecipeSetupTest {
    private fun model(id: String) = CatalogModel(id, id, "", Color.White, "", "", "1 GB", "", false, "", "")

    @Test
    fun aRecipeModelOutsideTheCatalogIsNotSwappedForAnother() {
        val catalog = listOf(model("a"), model("b"))
        assertEquals("b", RecipeSetup.match(catalog, "b")?.id)
        assertNull(RecipeSetup.match(catalog, "missing"))
        assertEquals("'missing' is not in the model catalog.", RecipeSetup.missingText("missing"))
        assertEquals("No model was suggested.", RecipeSetup.missingText(""))
    }
}
