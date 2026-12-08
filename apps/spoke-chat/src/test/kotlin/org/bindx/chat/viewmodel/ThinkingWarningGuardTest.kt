package org.bindx.chat.viewmodel

import android.content.SharedPreferences
import org.bindx.chat.data.AttachmentItem
import org.bindx.chat.data.ConversationTree
import org.bindx.chat.data.MessageNode
import org.bindx.chat.tools.ToolRound
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThinkingWarningGuardTest {

    @Test
    fun trivialPromptsAreIgnored() {
        assertFalse(ThinkingWarningGuard.isNonTrivialPrompt(""))
        assertFalse(ThinkingWarningGuard.isNonTrivialPrompt("   "))
        assertFalse(ThinkingWarningGuard.isNonTrivialPrompt("hi"))
        assertFalse(ThinkingWarningGuard.isNonTrivialPrompt("hello"))
        assertFalse(ThinkingWarningGuard.isNonTrivialPrompt("hey there"))
        assertFalse(ThinkingWarningGuard.isNonTrivialPrompt("how are you?"))
        assertFalse(ThinkingWarningGuard.isNonTrivialPrompt("thanks so much!"))
        assertFalse(ThinkingWarningGuard.isNonTrivialPrompt("good morning to you"))
        assertFalse(ThinkingWarningGuard.isNonTrivialPrompt("你好"))
    }

    @Test
    fun nonTrivialPromptsAreDetected() {
        assertTrue(ThinkingWarningGuard.isNonTrivialPrompt("Explain how quantum entanglement works"))
        assertTrue(ThinkingWarningGuard.isNonTrivialPrompt("请详细解释一下为什么天空是蓝色的以及瑞利散射的原理是什么"))
        assertTrue(ThinkingWarningGuard.isNonTrivialPrompt("describe", hasAttachments = true))
        assertTrue(ThinkingWarningGuard.isNonTrivialPrompt("", hasAttachments = true))
        assertTrue(ThinkingWarningGuard.isNonTrivialPrompt("check", hasToolRounds = true))
    }

    @Test
    fun firstNonTrivialTurnWithoutThinkingDoesNotWarn() {
        val tree = ConversationTree()
        val (_, ai) = appendTurn(tree, null, "Explain how quantum entanglement works", thinkingExpected = true)

        assertFalse(
            ThinkingWarningGuard.shouldWarnOnBranch(
                tree = tree,
                aiNode = ai,
                currentPrompt = "Explain how quantum entanglement works",
                currentHasAttachments = false,
                turnThinkingExpected = true,
            ),
        )
    }

    @Test
    fun twoConsecutiveNonTrivialTurnsWithoutThinkingWarn() {
        val tree = ConversationTree()
        val (_, ai1) = appendTurn(tree, null, "Explain how quantum entanglement works", thinkingExpected = true)
        val (_, ai2) = appendTurn(tree, ai1.id, "Now compare it with classical correlation", thinkingExpected = true)

        assertTrue(
            ThinkingWarningGuard.shouldWarnOnBranch(
                tree = tree,
                aiNode = ai2,
                currentPrompt = "Now compare it with classical correlation",
                currentHasAttachments = false,
                turnThinkingExpected = true,
            ),
        )
    }

    @Test
    fun trivialTurnDoesNotCountTowardStreak() {
        val tree = ConversationTree()
        val (_, ai1) = appendTurn(tree, null, "hi", thinkingExpected = true)
        val (_, ai2) = appendTurn(tree, ai1.id, "Explain how quantum entanglement works", thinkingExpected = true)

        assertFalse(
            ThinkingWarningGuard.shouldWarnOnBranch(
                tree = tree,
                aiNode = ai2,
                currentPrompt = "Explain how quantum entanglement works",
                currentHasAttachments = false,
                turnThinkingExpected = true,
            ),
        )
    }

    @Test
    fun trivialTurnBetweenNonTrivialTurnsDoesNotResetStreak() {
        val tree = ConversationTree()
        val (_, ai1) = appendTurn(tree, null, "Explain how quantum entanglement works", thinkingExpected = true)
        val (_, ai2) = appendTurn(tree, ai1.id, "ok", thinkingExpected = true)
        val (_, ai3) = appendTurn(tree, ai2.id, "Now compare it with classical correlation", thinkingExpected = true)

        assertTrue(
            ThinkingWarningGuard.shouldWarnOnBranch(
                tree = tree,
                aiNode = ai3,
                currentPrompt = "Now compare it with classical correlation",
                currentHasAttachments = false,
                turnThinkingExpected = true,
            ),
        )
    }

    @Test
    fun reasoningOnPreviousTurnResetsStreak() {
        val tree = ConversationTree()
        val (_, ai1) = appendTurn(
            tree,
            null,
            "Explain how quantum entanglement works",
            thinkingExpected = true,
            thinkingText = "Let me break down entanglement.",
        )
        val (_, ai2) = appendTurn(tree, ai1.id, "Now compare it with classical correlation", thinkingExpected = true)

        assertFalse(
            ThinkingWarningGuard.shouldWarnOnBranch(
                tree = tree,
                aiNode = ai2,
                currentPrompt = "Now compare it with classical correlation",
                currentHasAttachments = false,
                turnThinkingExpected = true,
            ),
        )
    }

    @Test
    fun earlierTurnWithThinkingOffBreaksStreak() {
        val tree = ConversationTree()
        val (_, ai1) = appendTurn(tree, null, "Explain how quantum entanglement works", thinkingExpected = false)
        val (_, ai2) = appendTurn(tree, ai1.id, "Now compare it with classical correlation", thinkingExpected = true)

        assertFalse(
            ThinkingWarningGuard.shouldWarnOnBranch(
                tree = tree,
                aiNode = ai2,
                currentPrompt = "Now compare it with classical correlation",
                currentHasAttachments = false,
                turnThinkingExpected = true,
            ),
        )
    }

    @Test
    fun attachmentPromptCountsAsNonTrivial() {
        val tree = ConversationTree()
        val attachment = AttachmentItem(name = "1.jpg", mimeType = "image/jpeg", uriString = "content://img/1")
        val (_, ai1) = appendTurn(
            tree,
            null,
            "describe",
            attachments = listOf(attachment),
            thinkingExpected = true,
        )
        val (_, ai2) = appendTurn(tree, ai1.id, "Explain what else is in the background", thinkingExpected = true)

        assertTrue(
            ThinkingWarningGuard.shouldWarnOnBranch(
                tree = tree,
                aiNode = ai2,
                currentPrompt = "Explain what else is in the background",
                currentHasAttachments = false,
                turnThinkingExpected = true,
            ),
        )
    }

    @Test
    fun siblingBranchDoesNotAffectActiveBranchStreak() {
        val tree = ConversationTree()
        val (user1, siblingAi) = appendTurn(tree, null, "Explain how quantum entanglement works", thinkingExpected = true)
        assertTrue(siblingAi.parentId == user1.id)
        val branchAi = tree.appendChild(user1.id, "AI", "Branched answer").apply {
            thinkingExpected = true
            thinkingText = "Reasoning on this branch"
        }
        val (_, followUpAi) = appendTurn(
            tree,
            branchAi.id,
            "Now compare it with classical correlation",
            thinkingExpected = true,
        )

        assertFalse(
            ThinkingWarningGuard.shouldWarnOnBranch(
                tree = tree,
                aiNode = followUpAi,
                currentPrompt = "Now compare it with classical correlation",
                currentHasAttachments = false,
                turnThinkingExpected = true,
            ),
        )
    }

    @Test
    fun modelHasEverThoughtSuppressesWarning() {
        val tree = ConversationTree()
        val (_, ai1) = appendTurn(tree, null, "Explain how quantum entanglement works", thinkingExpected = true)
        val (_, ai2) = appendTurn(tree, ai1.id, "Now compare it with classical correlation", thinkingExpected = true)

        assertFalse(
            ThinkingWarningGuard.shouldWarnOnBranch(
                tree = tree,
                aiNode = ai2,
                currentPrompt = "Now compare it with classical correlation",
                currentHasAttachments = false,
                turnThinkingExpected = true,
                modelHasEverThought = true,
            ),
        )
    }

    @Test
    fun everThoughtPrefsTrackPerModelAndIgnoreReadOnlyFailures() {
        val prefs = InMemoryPrefs()
        assertFalse(ThinkingWarningGuard.hasModelEverThought(prefs, "qwen-3"))
        assertFalse(ThinkingWarningGuard.hasModelEverThought(prefs, null))
        assertFalse(ThinkingWarningGuard.hasModelEverThought(prefs, "  "))

        ThinkingWarningGuard.markModelHasThought(prefs, "qwen-3")
        assertTrue(ThinkingWarningGuard.hasModelEverThought(prefs, "qwen-3"))
        assertFalse(ThinkingWarningGuard.hasModelEverThought(prefs, "gemma-4"))

        ThinkingWarningGuard.markModelHasThought(prefs, null)
        ThinkingWarningGuard.markModelHasThought(prefs, "")

        val readOnly = ReadOnlyPrefs()
        ThinkingWarningGuard.markModelHasThought(readOnly, "qwen-3")
        assertFalse(ThinkingWarningGuard.hasModelEverThought(readOnly, "qwen-3"))
    }

    @Test
    fun warningDismissedSuppressesBranchWarning() {
        val tree = ConversationTree()
        val (_, ai1) = appendTurn(tree, null, "Explain how quantum entanglement works", thinkingExpected = true)
        val (_, ai2) = appendTurn(tree, ai1.id, "Now compare it with classical correlation", thinkingExpected = true)

        assertFalse(
            ThinkingWarningGuard.shouldWarnOnBranch(
                tree = tree,
                aiNode = ai2,
                currentPrompt = "Now compare it with classical correlation",
                currentHasAttachments = false,
                turnThinkingExpected = true,
                warningDismissed = true,
            ),
        )
    }

    @Test
    fun dismissWarningPersistsPerModel() {
        val prefs = InMemoryPrefs()
        assertFalse(ThinkingWarningGuard.isWarningDismissed(prefs, "model-a"))
        assertFalse(ThinkingWarningGuard.isWarningDismissed(prefs, "model-b"))
        assertFalse(ThinkingWarningGuard.isWarningDismissed(prefs, ""))
        assertFalse(ThinkingWarningGuard.isWarningDismissed(prefs, null))

        ThinkingWarningGuard.dismissWarningForModel(prefs, "model-a")
        assertTrue(ThinkingWarningGuard.isWarningDismissed(prefs, "model-a"))
        assertFalse(ThinkingWarningGuard.isWarningDismissed(prefs, "model-b"))
    }

    private fun appendTurn(
        tree: ConversationTree,
        parentAiId: String?,
        prompt: String,
        attachments: List<AttachmentItem> = emptyList(),
        thinkingExpected: Boolean,
        thinkingText: String? = null,
        toolRounds: List<ToolRound> = emptyList(),
    ): Pair<MessageNode, MessageNode> {
        val user = if (parentAiId == null) {
            tree.addRootMessage("USER", prompt, attachments = attachments)
        } else {
            tree.appendChild(parentAiId, "USER", prompt, attachments = attachments)
        }
        val ai = tree.appendChild(user.id, "AI", "Answer").apply {
            this.thinkingExpected = thinkingExpected
            this.thinkingText = thinkingText
            this.toolRounds = toolRounds
        }
        return user to ai
    }
}

private class InMemoryPrefs : SharedPreferences {
    private val map = mutableMapOf<String, Any?>()

    override fun getAll(): MutableMap<String, *> = map
    override fun getString(key: String?, defValue: String?): String? = (map[key] as? String) ?: defValue
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
    override fun getInt(key: String?, defValue: Int): Int = (map[key] as? Int) ?: defValue
    override fun getLong(key: String?, defValue: Long): Long = (map[key] as? Long) ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float = (map[key] as? Float) ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = (map[key] as? Boolean) ?: defValue
    override fun contains(key: String?): Boolean = map.containsKey(key)
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val pending = mutableMapOf<String, Any?>()
        override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
        override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values }
        override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
        override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
        override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
        override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
        override fun remove(key: String?) = apply { if (key != null) pending[key] = null }
        override fun clear() = apply { map.clear() }
        override fun commit(): Boolean {
            apply()
            return true
        }
        override fun apply() {
            for ((k, v) in pending) {
                if (v == null) map.remove(k) else map[k] = v
            }
        }
    }
}

private class ReadOnlyPrefs : SharedPreferences {
    override fun getAll(): MutableMap<String, *> = mutableMapOf<String, Any>()
    override fun getString(key: String?, defValue: String?): String? = defValue
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
    override fun getInt(key: String?, defValue: Int): Int = defValue
    override fun getLong(key: String?, defValue: Long): Long = defValue
    override fun getFloat(key: String?, defValue: Float): Float = defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = defValue
    override fun contains(key: String?): Boolean = false
    override fun edit(): SharedPreferences.Editor = throw UnsupportedOperationException()
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
}
