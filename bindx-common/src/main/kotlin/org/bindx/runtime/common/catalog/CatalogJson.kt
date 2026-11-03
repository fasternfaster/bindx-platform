package org.bindx.runtime.common.catalog

import org.json.JSONException
import org.json.JSONObject

/**
 * Shared header for the starter pack and the model catalog.
 * Callers parse their own model fields after this returns.
 */
fun catalogModelsRoot(json: String, asset: String, schemaVersion: Int): JSONObject {
    val root = try {
        JSONObject(json)
    } catch (e: JSONException) {
        throw IllegalStateException("$asset is not valid JSON: ${e.message}", e)
    }
    val version = root.optInt("schema_version", -1)
    check(version == schemaVersion) { "$asset: schema_version must be $schemaVersion (found $version)" }
    val models = root.optJSONArray("models")
        ?: throw IllegalStateException("$asset: missing \"models\" array")
    check(models.length() > 0) { "$asset: \"models\" is empty" }
    return root
}
