from pathlib import Path

path = Path("apps/spoke-chat/src/main/kotlin/org/bindx/chat/viewmodel/coordinators/InferenceOrchestrator.kt")
text = path.read_text(encoding="utf-8")

if "GemmaAudioChunker" not in text:
    text = text.replace(
        "import org.bindx.chat.audio.StreamingSentenceBuffer\n",
        "import org.bindx.chat.audio.GemmaAudioChunker\nimport org.bindx.chat.audio.StreamingSentenceBuffer\n",
    )
    text = text.replace(
        "import org.bindx.chat.data.ConversationTree\n",
        "import org.bindx.chat.data.ConversationTree\nimport org.bindx.chat.engine.ConversationEngine\n",
    )

# Insert expansion helper and call before attachmentsList is finalized
old = '''        val promptBuilder: StringBuilder = StringBuilder()
        for (att in pendingAttachments) {
            if (!att.extractedText.isNullOrBlank()) {
                promptBuilder.append("[Attached Document: ${att.name}]\\n").append(att.extractedText).append("\\n\\n")
            }
        }
        promptBuilder.append(rawPrompt)
        val finalPrompt: String = promptBuilder.toString()
        val attachmentsList: List<AttachmentItem> = pendingAttachments.toList()
        pendingAttachments.clear()'''

# Check exact content
idx = text.find("val promptBuilder")
print(repr(text[idx:idx+450]))
