package org.bindx.manager.ui.data

import android.content.Context
import androidx.compose.ui.graphics.Color
import org.bindx.manager.ui.model.CatalogModel
import org.bindx.manager.ui.model.PackageFile
import org.bindx.runtime.common.catalog.catalogModelsRoot
import org.json.JSONArray
import org.json.JSONObject

/** The "Get Started" quick starter: one catalog model plus short highlight bullets. */
data class CatalogStarter(val badge: String, val model: CatalogModel, val highlights: List<String>)

/** A bundle of catalog models offered together. */
data class CatalogSuite(val badge: String, val title: String, val models: List<CatalogModel>)

/** The curated catalog: models offered for first-run hydrate/download, plus the starter offers. */
data class CatalogConfig(
    val models: List<CatalogModel>,
    val quickStarter: CatalogStarter?,
    val suite: CatalogSuite?,
    val recipeDefaultModelId: String,
)

/**
 * Curated catalog from assets/[ASSET], a static stand-in for the future online config service. Model names and
 * download URLs live in that JSON, not in code. The Catalog tab shows these models plus live search results.
 * Any malformed field fails with an error naming the file and the field.
 */
object ModelCatalog {
    const val ASSET = "catalog/model_catalog.json"
    const val SCHEMA_VERSION = 1
    private val TIERS = setOf("NANO", "SMALL", "MEDIUM", "LARGE")

    fun load(context: Context): CatalogConfig = parse(context.assets.open(ASSET).bufferedReader().use { it.readText() })

    fun parse(json: String): CatalogConfig {
        val root = catalogModelsRoot(json, ASSET, SCHEMA_VERSION)
        val arr = root.getJSONArray("models")
        val models = List(arr.length()) { i -> model(arr.optJSONObject(i) ?: fail("models[$i] must be an object"), "models[$i]") }
        models.groupBy { it.id }.filterValues { it.size > 1 }.keys.firstOrNull()?.let { fail("duplicate model id '$it'") }
        val byId = models.associateBy { it.id }
        fun ref(id: String, where: String) = byId[id] ?: fail("$where '$id' is not in \"models\"")

        val starter = root.optJSONObject("quick_starter")?.let { s ->
            CatalogStarter(
                badge = s.str("badge", "quick_starter"),
                model = ref(s.str("model_id", "quick_starter"), "quick_starter.model_id"),
                highlights = s.strings("highlights", "quick_starter"),
            )
        }
        val suite = root.optJSONObject("suite")?.let { s ->
            val ids = s.strings("model_ids", "suite")
            CatalogSuite(
                badge = s.str("badge", "suite"),
                title = s.str("title", "suite"),
                models = ids.mapIndexed { i, id -> ref(id, "suite.model_ids[$i]") },
            )
        }
        val recipeDefault = root.str("recipe_default_model_id", "root")
        ref(recipeDefault, "recipe_default_model_id")
        return CatalogConfig(models, starter, suite, recipeDefault)
    }

    private fun model(o: JSONObject, at: String): CatalogModel {
        val tier = o.str("tier", at)
        check(tier in TIERS) { "$ASSET: $at.tier must be one of $TIERS (found '$tier')" }

        val packageObj = o.optJSONObject("package")
        val packageFiles = mutableListOf<PackageFile>()
        var manifestJson: String? = null

        val filesArr = packageObj?.optJSONArray("files") ?: o.optJSONArray("files")
        if (filesArr != null) {
            check(filesArr.length() > 0) { "$ASSET: $at.package.files is empty" }
            for (i in 0 until filesArr.length()) {
                val f = filesArr.optJSONObject(i) ?: fail("$at.package.files[$i] must be an object")
                val path = f.optString("path").ifBlank { f.optString("relative_path") }
                if (path.isBlank()) fail("$at.package.files[$i].path must be a non-blank string")
                val url = f.optString("url").ifBlank { f.optString("download_url") }
                if (url.isBlank()) fail("$at.package.files[$i].url must be a non-blank string")
                check(url.startsWith("https://")) { "$ASSET: $at.package.files[$i].url must be https" }
                val sizeBytes = f.optLong("size_bytes", f.optLong("size", 0L))
                packageFiles.add(PackageFile(path, url, sizeBytes))
            }
        }

        val manifestObj = packageObj?.optJSONObject("manifest") ?: o.optJSONObject("manifest")
        if (manifestObj != null) {
            manifestJson = manifestObj.toString()
        }

        val url: String
        if (packageFiles.isNotEmpty()) {
            val declaredUrl = o.optString("download_url")
            if (declaredUrl.isNotBlank()) {
                check(declaredUrl.startsWith("https://")) { "$ASSET: $at.download_url must be https" }
                url = declaredUrl
            } else {
                url = packageFiles.first().downloadUrl
            }
        } else {
            url = o.str("download_url", at)
            check(url.startsWith("https://")) { "$ASSET: $at.download_url must be https" }
        }

        if (!o.has("featured") || o.opt("featured") !is Boolean) fail("$at.featured must be true or false")
        return CatalogModel(
            id = o.str("id", at),
            name = o.str("name", at),
            taskTag = o.str("task_tag", at),
            taskColor = color(o.str("task_color", at), "$at.task_color"),
            modalityCode = o.str("modality", at),
            tier = tier,
            sizeText = o.str("size_text", at),
            compatibilityBadge = o.str("compatibility_badge", at),
            isFeatured = o.getBoolean("featured"),
            description = o.str("description", at),
            downloadUrl = url,
            packageFiles = packageFiles,
            manifestJson = manifestJson,
        )
    }

    /** "#RRGGBB" -> opaque color. */
    internal fun color(hex: String, at: String): Color {
        check(Regex("#[0-9A-Fa-f]{6}").matches(hex)) { "$ASSET: $at must be #RRGGBB (found '$hex')" }
        return Color(0xFF000000 or hex.substring(1).toLong(16))
    }

    private fun JSONObject.str(key: String, at: String): String {
        val v = opt(key)
        if (v !is String || v.isBlank()) fail("$at.$key must be a non-blank string")
        return v
    }

    private fun JSONObject.strings(key: String, at: String): List<String> {
        val a: JSONArray = optJSONArray(key) ?: fail("$at.$key must be an array of strings")
        check(a.length() > 0) { "$ASSET: $at.$key is empty" }
        return List(a.length()) { i ->
            val v = a.opt(i)
            if (v !is String || v.isBlank()) fail("$at.$key[$i] must be a non-blank string")
            v
        }
    }

    private fun fail(msg: String): Nothing = throw IllegalStateException("$ASSET: $msg")
}
