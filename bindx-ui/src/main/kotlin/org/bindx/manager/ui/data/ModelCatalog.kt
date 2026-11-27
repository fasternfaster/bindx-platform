package org.bindx.manager.ui.data

import android.content.Context
import androidx.compose.ui.graphics.Color
import org.bindx.manager.ui.model.CatalogModel
import org.bindx.manager.ui.model.ModelBenchmark
import org.bindx.manager.ui.model.OptionalFile
import org.bindx.manager.ui.model.PackageFile
import org.bindx.runtime.common.catalog.catalogModelsRoot
import org.json.JSONArray
import org.json.JSONObject

/** A curated collection of models offered together. */
data class CatalogCuratedSet(
    val id: String,
    val title: String,
    val badge: String,
    val description: String,
    val models: List<CatalogModel>,
    val highlights: List<String> = emptyList(),
    val cardDescription: String? = null,
) {
    val cardSummary: String get() = cardDescription?.takeIf { it.isNotBlank() } ?: description
}

/** The curated catalog: models offered for first-run hydrate/download, plus the curated sets. */
data class CatalogConfig(
    val models: List<CatalogModel>,
    val recipeDefaultModelId: String,
    val curatedSets: List<CatalogCuratedSet> = emptyList(),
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

        val curatedSetsArr = root.optJSONArray("curated_sets")
        val curatedSets = if (curatedSetsArr != null) {
            val list = mutableListOf<CatalogCuratedSet>()
            for (i in 0 until curatedSetsArr.length()) {
                val s = curatedSetsArr.optJSONObject(i) ?: fail("curated_sets[$i] must be an object")
                val setId = s.str("id", "curated_sets[$i]")
                val title = s.str("title", "curated_sets[$i]")
                val badge = s.str("badge", "curated_sets[$i]")
                val description = s.str("description", "curated_sets[$i]")
                val cardDescription = if (s.has("card_description") && !s.isNull("card_description")) {
                    s.str("card_description", "curated_sets[$i]")
                } else {
                    null
                }
                val modelIds = s.strings("model_ids", "curated_sets[$i]")
                val highlights = if (s.has("highlights")) s.strings("highlights", "curated_sets[$i]") else emptyList()
                val setModels = modelIds.mapIndexed { j, mId -> ref(mId, "curated_sets[$i].model_ids[$j]") }
                list.add(CatalogCuratedSet(setId, title, badge, description, setModels, highlights, cardDescription))
            }
            list.groupBy { it.id }.filterValues { it.size > 1 }.keys.firstOrNull()?.let { fail("duplicate curated set id '$it'") }
            list
        } else {
            emptyList()
        }
        val recipeDefault = root.str("recipe_default_model_id", "root")
        ref(recipeDefault, "recipe_default_model_id")
        return CatalogConfig(models, recipeDefault, curatedSets)
    }

    fun parsePackagePayload(payload: String): CatalogModel? = runCatching {
        val o = JSONObject(payload)
        val id = o.optString("id").ifBlank { o.optString("model_id") }
        if (id.isBlank()) return@runCatching null
        val name = o.optString("name").ifBlank { o.optString("display_name", id) }
        val modality = o.optString("modality").ifBlank { "TEXT_LLM" }
        val rawTier = o.optString("tier").ifBlank { "STANDARD" }
        val tier = if (rawTier in TIERS) rawTier else "STANDARD"
        val sizeText = o.optString("size_text").ifBlank { "N/A" }
        val description = o.optString("description").ifBlank { name }
        val targetSoc = o.optString("target_soc").ifBlank { o.optString("soc") }.takeIf { it.isNotBlank() }

        val packageObj = o.optJSONObject("package")
        val packageFiles = mutableListOf<PackageFile>()
        var manifestJson: String? = null

        val filesArr = packageObj?.optJSONArray("files") ?: o.optJSONArray("files")
        if (filesArr != null) {
            for (i in 0 until filesArr.length()) {
                val f = filesArr.optJSONObject(i) ?: continue
                val path = f.optString("path").ifBlank { f.optString("relative_path") }
                val url = f.optString("url").ifBlank { f.optString("download_url") }
                if (path.isNotBlank() && url.isNotBlank()) {
                    val sizeBytes = f.optLong("size_bytes", f.optLong("size", 0L))
                    val fileTargetSoc = f.optString("target_soc").trim().ifBlank { null }
                    packageFiles.add(PackageFile(path, url, sizeBytes, f.optString("sha256"), fileTargetSoc))
                }
            }
        }

        val manifestObj = packageObj?.optJSONObject("manifest") ?: o.optJSONObject("manifest")
        if (manifestObj != null) {
            manifestJson = manifestObj.toString()
        }

        val url = if (packageFiles.isNotEmpty()) {
            o.optString("download_url").ifBlank { packageFiles.first().downloadUrl }
        } else {
            o.optString("download_url")
        }

        CatalogModel(
            id = id,
            name = name,
            modalityCode = modality,
            tier = tier,
            sizeText = sizeText,
            description = description,
            downloadUrl = url,
            packageFiles = packageFiles,
            manifestJson = manifestJson,
            targetSoc = targetSoc,
            modalitiesCsv = o.optString("modalities_csv", ""),
            sha256 = o.optString("sha256"),
        )
    }.getOrNull()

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
                val fileTargetSoc = f.optString("target_soc").trim().ifBlank { null }
                packageFiles.add(PackageFile(path, url, sizeBytes, f.optString("sha256"), fileTargetSoc))
            }
        }

        val (optionalFiles, optionalDescription) = readOptional(packageObj, packageFiles, at)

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

        val modelCuratedSets = if (o.has("curated_sets")) {
            val arr = o.optJSONArray("curated_sets") ?: fail("$at.curated_sets must be an array of strings")
            List(arr.length()) { i ->
                val v = arr.opt(i)
                if (v !is String || v.isBlank()) fail("$at.curated_sets[$i] must be a non-blank string")
                v
            }
        } else {
            emptyList()
        }

        val benchmarks = mutableMapOf<String, ModelBenchmark>()
        val benchmarksObj = o.optJSONObject("benchmarks")
        if (benchmarksObj != null) {
            val keys = benchmarksObj.keys()
            while (keys.hasNext()) {
                val socKey = keys.next()
                val bObj = benchmarksObj.optJSONObject(socKey) ?: fail("$at.benchmarks.$socKey must be an object")
                val tps = if (bObj.has("tokens_per_sec")) bObj.optDouble("tokens_per_sec").takeIf { !it.isNaN() } else null
                val latency = if (bObj.has("latency_ms")) bObj.optDouble("latency_ms").takeIf { !it.isNaN() } else null
                val rtf = if (bObj.has("rtf")) bObj.optDouble("rtf").takeIf { !it.isNaN() } else null
                val isStreaming = bObj.optBoolean("is_streaming", false)
                val secPerImg = if (bObj.has("seconds_per_image")) bObj.optDouble("seconds_per_image").takeIf { !it.isNaN() } else null
                val resolution = bObj.optString("resolution")
                val device = bObj.optString("device")
                val notes = bObj.optString("notes")
                val source = bObj.optString("source")
                benchmarks[socKey] = ModelBenchmark(
                    tokensPerSec = tps,
                    latencyMs = latency,
                    rtf = rtf,
                    isStreaming = isStreaming,
                    secondsPerImage = secPerImg,
                    resolution = resolution,
                    device = device,
                    notes = notes,
                    source = source,
                )
            }
        }

        val manifestSoc = manifestJson?.let {
            runCatching {
                val m = JSONObject(it)
                m.optString("soc").takeIf { s -> s.isNotBlank() }
            }.getOrNull()
        }
        val targetSoc = o.optString("target_soc").ifBlank { o.optString("soc") }.takeIf { it.isNotBlank() } ?: manifestSoc

        val variantsList = mutableListOf<org.bindx.manager.ui.model.ModelVariant>()
        val variantsArr = o.optJSONArray("variants")
        if (variantsArr != null) {
            for (vIdx in 0 until variantsArr.length()) {
                val vObj = variantsArr.optJSONObject(vIdx) ?: continue
                val vQuant = vObj.optString("quant", "Default")
                val vFormat = vObj.optString("format", "")
                val vSizeText = vObj.optString("size_text", "")
                val vSizeBytes = vObj.optLong("size_bytes", 0L)
                val vUrl = vObj.optString("download_url")
                val vDefault = vObj.optBoolean("is_default", vIdx == 0)
                variantsList.add(
                    org.bindx.manager.ui.model.ModelVariant(
                        quant = vQuant,
                        format = vFormat,
                        sizeText = vSizeText,
                        sizeBytes = vSizeBytes,
                        downloadUrl = vUrl,
                        isDefault = vDefault,
                        sha256 = vObj.optString("sha256"),
                    ),
                )
            }
        }

        return CatalogModel(
            id = o.str("id", at),
            name = o.str("name", at),
            modalityCode = o.str("modality", at),
            tier = tier,
            sizeText = o.str("size_text", at),
            description = o.str("description", at),
            downloadUrl = url,
            packageFiles = packageFiles,
            manifestJson = manifestJson,
            curatedSets = modelCuratedSets,
            benchmarks = benchmarks,
            targetSoc = targetSoc,
            verifiedContext = o.optInt("verified_context", 2048),
            cacheOverheadMb = o.optInt("cache_overhead_mb", 0),
            author = o.optString("author"),
            hfRepo = o.optString("hf_repo"),
            variants = variantsList,
            isGated = o.optBoolean("is_gated", false),
            sttMode = o.optString("stt_mode", ""),
            modalitiesCsv = o.optString("modalities_csv", ""),
            sha256 = o.optString("sha256"),
            optionalFiles = optionalFiles,
            optionalDescription = optionalDescription,
        )
    }

    private fun readOptional(
        packageObj: JSONObject?,
        required: List<PackageFile>,
        at: String,
    ): Pair<List<OptionalFile>, String> {
        if (packageObj == null || !packageObj.has("optional")) return emptyList<OptionalFile>() to ""
        val optional = packageObj.optJSONObject("optional") ?: fail("$at.package.optional must be an object")
        val description = optional.str("description", "$at.package.optional")
        val files = optional.optJSONArray("files") ?: fail("$at.package.optional.files must be an array")
        check(files.length() > 0) { "$ASSET: $at.package.optional.files is empty" }
        val seen = required.map { it.path }.toMutableSet()
        val parsed = List(files.length()) { i ->
            val where = "$at.package.optional.files[$i]"
            val f = files.optJSONObject(i) ?: fail("$where must be an object")
            val name = f.optString("name")
            if (name.isBlank()) fail("$where.name must be a non-blank string")
            val path = f.optString("path").ifBlank { f.optString("relative_path") }
            if (path.isBlank()) fail("$where.path must be a non-blank string")
            if (path in seen) fail("$where.path '$path' duplicates another package file")
            seen += path
            val url = f.optString("url").ifBlank { f.optString("download_url") }
            if (url.isBlank()) fail("$where.url must be a non-blank string")
            check(url.startsWith("https://")) { "$ASSET: $where.url must be https" }
            val sizeBytes = f.optLong("size_bytes", f.optLong("size", -1L))
            check(sizeBytes > 0L) { "$ASSET: $where.size_bytes must be a positive number" }
            OptionalFile(name, path, url, sizeBytes, f.optString("sha256"))
        }
        return parsed to description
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
