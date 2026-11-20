package org.bindx.chat.viewmodel

import java.util.UUID
import org.bindx.chat.data.CompactionSplit
import org.bindx.chat.data.ConversationTree
import org.bindx.chat.ui.components.ModelOption
import org.bindx.chat.ui.statuschrome.HubParkingStatus
import org.bindx.chat.ui.statuschrome.reduceHubParkingOnToken
import org.bindx.chat.ui.statuschrome.reduceHubParkingStatus
import org.bindx.client.BindXClient
import org.bindx.client.InferenceEvent
import org.bindx.core.InferenceRequest
import org.bindx.core.InferenceStatus
import org.bindx.core.InferenceStatusDetail
import org.bindx.core.Modality

/** A compaction request is a normal text turn on the active model. Web API keeps [ModelOption.isCloud]. */
internal object CompactionTurn {
    fun request(
        prompt: String,
        model: ModelOption,
        tree: ConversationTree,
    ): InferenceRequest = InferenceRequest(
        requestId = UUID.randomUUID().toString(),
        sessionId = tree.auditSessionId,
        parentSessionId = tree.parentSessionId,
        branchId = tree.branchId,
        prompt = prompt,
        modality = Modality.TEXT_LLM,
        preferredModelId = model.id,
        allowWebApi = model.isCloud,
        historyInPrompt = true,
    )
}

/**
 * Streams that request. The prompt already holds the lines to summarize, so the
 * daemon must not add the session rows that still contain the preserved messages.
 */
internal suspend fun InferenceCoordinator.runCompaction(
    client: BindXClient,
    request: InferenceRequest,
    onHubParkingStatus: ((HubParkingStatus?) -> Unit)?,
): String {
    val text = StringBuilder()
    var failed: String? = null
    var parking: HubParkingStatus? = null
    val idle = SpokeTurnWatch.idleTimeoutMs(Modality.TEXT_LLM)
    openStream(client, request).timeoutAfterIdle(idle).collect { event ->
        when (event) {
            is InferenceEvent.Token -> {
                text.append(event.text)
                val next = reduceHubParkingOnToken(parking)
                if (next != parking) {
                    parking = next
                    onHubParkingStatus?.invoke(next)
                }
            }
            is InferenceEvent.StatusUpdate -> {
                if (event.statusCode != InferenceStatus.WORKER_ALIVE) {
                    val detail = InferenceStatusDetail.decode(event.detailMessage)
                    val next = reduceHubParkingStatus(parking, event.statusCode, detail)
                    if (next != parking) {
                        parking = next
                        onHubParkingStatus?.invoke(next)
                    }
                }
            }
            is InferenceEvent.Error -> failed = event.message
            else -> Unit
        }
    }
    if (failed != null) error(failed)
    val visible = CompactionSplit.visibleAnswer(text.toString())
    if (visible.isNotBlank()) return visible
    return InferenceTurnText.salvageAnswerFromBuffers(text.toString(), "").second.trim()
}
