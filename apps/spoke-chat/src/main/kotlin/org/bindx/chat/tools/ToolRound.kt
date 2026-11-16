package org.bindx.chat.tools

import org.json.JSONObject

/** One tool call on an assistant bubble. [preface] is text the model wrote before the call. */
data class ToolRound(
    val id: String,
    val name: String,
    val arguments: String,
    val result: String,
    val error: Boolean,
    val preface: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("arguments", arguments)
        .put("result", result)
        .put("error", error)
        .put("preface", preface)

    companion object {
        fun fromJson(obj: JSONObject): ToolRound = ToolRound(
            id = obj.optString("id"),
            name = obj.optString("name"),
            arguments = obj.optString("arguments"),
            result = obj.optString("result"),
            error = obj.optBoolean("error", false),
            preface = obj.optString("preface"),
        )
    }
}
