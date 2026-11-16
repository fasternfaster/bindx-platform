package org.bindx.chat.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

data class SessionSummary(
    val id: String,
    val title: String,
    val updatedAt: Long,
)

class ChatSessionManager(
    private val context: Context,
) {
    private val prefs: SharedPreferences = context.getSharedPreferences("spoke_chat_sessions", Context.MODE_PRIVATE)

    fun getSessions(): List<SessionSummary> {
        val jsonStr = prefs.getString("session_list", null) ?: return emptyList()
        val list = mutableListOf<SessionSummary>()
        try {
            val array = JSONArray(jsonStr)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                list.add(
                    SessionSummary(
                        id = obj.getString("id"),
                        title = obj.getString("title"),
                        updatedAt = obj.getLong("updatedAt"),
                    ),
                )
            }
        } catch (_: Exception) {
        }
        return list.sortedByDescending { it.updatedAt }
    }

    fun saveSession(tree: ConversationTree) {
        saveSessionSnapshot(tree.sessionId, tree.title, tree.toJson())
    }

    fun saveSessionSnapshot(
        sessionId: String,
        title: String,
        treeJson: String,
    ): List<SessionSummary> {
        val sessions = getSessions().toMutableList()
        val existingIdx = sessions.indexOfFirst { it.id == sessionId }
        val summary =
            SessionSummary(
                id = sessionId,
                title = title,
                updatedAt = System.currentTimeMillis(),
            )
        if (existingIdx >= 0) {
            sessions[existingIdx] = summary
        } else {
            sessions.add(0, summary)
        }

        val array = JSONArray()
        for (s in sessions) {
            val obj =
                JSONObject().apply {
                    put("id", s.id)
                    put("title", s.title)
                    put("updatedAt", s.updatedAt)
                }
            array.put(obj)
        }
        prefs
            .edit()
            .putString("session_list", array.toString())
            .putString("tree_" + sessionId, treeJson)
            .apply()
        return sessions.sortedByDescending { it.updatedAt }
    }

    fun loadSessionTree(sessionId: String): ConversationTree? {
        val jsonStr = prefs.getString("tree_$sessionId", null) ?: return null
        return ConversationTree.fromJson(jsonStr)
    }

    fun renameSession(
        sessionId: String,
        newTitle: String,
    ) {
        val sessions = getSessions().toMutableList()
        val idx = sessions.indexOfFirst { it.id == sessionId }
        if (idx >= 0) {
            sessions[idx] = sessions[idx].copy(title = newTitle, updatedAt = System.currentTimeMillis())
            val array = JSONArray()
            for (s in sessions) {
                val obj =
                    JSONObject().apply {
                        put("id", s.id)
                        put("title", s.title)
                        put("updatedAt", s.updatedAt)
                    }
                array.put(obj)
            }
            // Update tree title if stored
            val tree = loadSessionTree(sessionId)
            val editor = prefs.edit().putString("session_list", array.toString())
            if (tree != null) {
                tree.title = newTitle
                editor.putString("tree_$sessionId", tree.toJson())
            }
            editor.apply()
        }
    }

    fun deleteSession(sessionId: String) {
        val sessions = getSessions().filter { it.id != sessionId }
        val array = JSONArray()
        for (s in sessions) {
            val obj =
                JSONObject().apply {
                    put("id", s.id)
                    put("title", s.title)
                    put("updatedAt", s.updatedAt)
                }
            array.put(obj)
        }
        prefs
            .edit()
            .putString("session_list", array.toString())
            .remove("tree_$sessionId")
            .apply()
    }
}
