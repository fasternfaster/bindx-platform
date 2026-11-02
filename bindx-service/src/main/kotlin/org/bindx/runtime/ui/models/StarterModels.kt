package org.bindx.runtime.ui.models

import android.content.Context
import org.json.JSONException
import org.json.JSONObject

/** One starter download. [matchKey] marks it installed when a local model's id or name contains it. */
data class StarterModel(val name: String, val summary: String, val matchKey: String, val downloadUrl: String)

data class StarterPack(val title: String, val intro: String, val models: List<StarterModel>)

/**
 * Runtime starter pack from assets/[ASSET] (static stand-in for the online catalog config service), so no model
 * names live in code. A malformed file fails with an error naming the file and the field.
 */
object StarterModels {
    const val ASSET = "catalog/starter_models.json"
    const val SCHEMA_VERSION = 1

    fun load(context: Context): StarterPack =
        parse(context.assets.open(ASSET).bufferedReader().use { it.readText() })

    fun parse(json: String): StarterPack {
        val root = try {
            JSONObject(json)
        } catch (e: JSONException) {
            throw IllegalStateException("$ASSET is not valid JSON: ${e.message}", e)
        }
        val version = root.optInt("schema_version", -1)
        check(version == SCHEMA_VERSION) { "$ASSET: schema_version must be $SCHEMA_VERSION (found $version)" }
        val arr = root.optJSONArray("models") ?: fail("missing \"models\" array")
        check(arr.length() > 0) { "$ASSET: \"models\" is empty" }
        val models = List(arr.length()) { i ->
            val o = arr.optJSONObject(i) ?: fail("models[$i] must be an object")
            val url = o.str("download_url", "models[$i]")
            check(url.startsWith("https://")) { "$ASSET: models[$i].download_url must be https" }
            StarterModel(o.str("name", "models[$i]"), o.str("summary", "models[$i]"), o.str("match_key", "models[$i]"), url)
        }
        models.groupBy { it.name }.filterValues { it.size > 1 }.keys.firstOrNull()?.let { fail("duplicate model name '$it'") }
        return StarterPack(root.str("title", "root"), root.str("intro", "root"), models)
    }

    /** Installed when a local model id or display name contains the entry's match key. */
    fun isInstalled(entry: StarterModel, localIdsAndNames: List<Pair<String, String>>): Boolean =
        localIdsAndNames.any { (id, name) -> id.contains(entry.matchKey, ignoreCase = true) || name.contains(entry.matchKey, ignoreCase = true) }

    private fun JSONObject.str(key: String, at: String): String {
        val v = opt(key)
        if (v !is String || v.isBlank()) fail("$at.$key must be a non-blank string")
        return v
    }

    private fun fail(msg: String): Nothing = throw IllegalStateException("$ASSET: $msg")
}
