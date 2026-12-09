package org.bindx.runtime.ui.inspector

import org.json.JSONArray
import org.json.JSONObject

internal data class InspectorToolParam(
    val name: String,
    val type: String,
    val required: Boolean,
    val description: String,
)

internal data class InspectorToolDef(
    val name: String,
    val description: String,
    val params: List<InspectorToolParam>,
) {
    fun compactSignature(): String {
        val args = params.joinToString(", ") { param ->
            if (param.required) "${param.name}*" else param.name
        }
        return "$name($args)"
    }
}

internal fun parseInspectorToolDefinitions(toolsJson: String?): List<InspectorToolDef> {
    val raw = toolsJson?.trim().orEmpty()
    if (raw.isEmpty()) return emptyList()
    val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
    return buildList(arr.length()) {
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val fn = item.optJSONObject("function") ?: item
            val name = fn.optString("name", "").trim()
            if (name.isEmpty()) continue
            val description = fn.optString("description", "").trim()
            val paramsObj = fn.optJSONObject("parameters")
            val requiredArr = paramsObj?.optJSONArray("required")
            val requiredSet = buildSet {
                if (requiredArr != null) {
                    for (r in 0 until requiredArr.length()) {
                        val reqName = requiredArr.optString(r, "").trim()
                        if (reqName.isNotEmpty()) add(reqName)
                    }
                }
            }
            val propsObj = paramsObj?.optJSONObject("properties")
            val params = buildList {
                if (propsObj != null) {
                    val keys = propsObj.keys()
                    while (keys.hasNext()) {
                        val paramName = keys.next()
                        val prop = propsObj.optJSONObject(paramName)
                        val type = prop?.optString("type", "").orEmpty().trim().ifEmpty { "any" }
                        val paramDesc = prop?.optString("description", "").orEmpty().trim()
                        add(
                            InspectorToolParam(
                                name = paramName,
                                type = type,
                                required = paramName in requiredSet,
                                description = paramDesc,
                            ),
                        )
                    }
                }
            }
            add(
                InspectorToolDef(
                    name = name,
                    description = description,
                    params = params.sortedWith(
                        compareByDescending<InspectorToolParam> { it.required }.thenBy { it.name },
                    ),
                ),
            )
        }
    }
}

internal fun prettyPrintToolsJson(toolsJson: String): String {
    val trimmed = toolsJson.trim()
    if (trimmed.isEmpty()) return toolsJson
    return runCatching {
        when {
            trimmed.startsWith("[") -> JSONArray(trimmed).toString(2)
            trimmed.startsWith("{") -> JSONObject(trimmed).toString(2)
            else -> toolsJson
        }
    }.getOrDefault(toolsJson)
}
