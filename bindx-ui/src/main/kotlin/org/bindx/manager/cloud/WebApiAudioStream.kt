package org.bindx.manager.cloud

import org.json.JSONObject

/**
 * Live speech-in for a Web API row is the provider's `architecture.audio_stream` bit.
 * llama-server sets that from the projector `mtmd_audio_stream` can run. A name match does not.
 */
internal object WebApiAudioStream {
    const val KEY = "audio_stream"

    fun declared(architecture: JSONObject?): Boolean =
        architecture != null && architecture.has(KEY) && architecture.optBoolean(KEY, false)

    fun marked(extra: Map<String, String>): Boolean = extra[KEY] == "true"

    /**
     * [listed] null means this id was absent from the model list, so the stored mark stays.
     * A listed false clears a mark. A listed true sets it.
     */
    fun apply(extra: Map<String, String>, listed: Boolean?): Map<String, String> {
        if (listed == null || listed == marked(extra)) return extra
        val next = extra.toMutableMap()
        if (listed) next[KEY] = "true" else next.remove(KEY)
        return next
    }

    fun flagFor(modelId: String, displayName: String, listed: Map<String, Boolean>): Boolean? {
        listed[modelId]?.let { return it }
        return listed.entries.firstOrNull { (id, _) ->
            id.equals(modelId, ignoreCase = true) || id.equals(displayName, ignoreCase = true)
        }?.value
    }
}
