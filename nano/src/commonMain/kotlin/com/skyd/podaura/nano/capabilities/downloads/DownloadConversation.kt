package com.skyd.podaura.nano.capabilities.downloads

import com.skyd.podaura.api.model.bean.download.DownloadReceipt
import com.skyd.podaura.api.model.bean.download.DownloadTarget
import com.skyd.podaura.api.model.repository.IDownloadQueueRepository
import com.skyd.podaura.nano.capabilities.SubscriptionHistory
import com.skyd.podaura.nano.core.AssistantAction
import com.skyd.podaura.nano.core.AssistantContent
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.model.bean.AssistantReplyContent
import com.skyd.podaura.nano.model.bean.allParts
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionTurn
import com.skyd.podaura.nano.model.bean.conversation.AssistantTurnStatus
import com.skyd.podaura.nano.model.bean.replacePart
import com.skyd.podaura.nano.model.repository.conversation.ConversationAccess
import com.skyd.podaura.nano.model.repository.conversation.ConversationCapability
import com.skyd.podaura.nano.model.repository.conversation.ConversationHistory
import com.skyd.podaura.nano.model.repository.conversation.ConversationToolTurn
import kotlinx.coroutines.CancellationException
import kotlin.uuid.Uuid

data class OpenDownloads(
    val originTurnId: Long,
    val submissionIds: List<String>,
) : AssistantAction {
    fun batchId(conversationId: Uuid): String = downloadBatchId(conversationId, originTurnId)
}

private fun downloadBatchId(conversationId: Uuid, originTurnId: Long): String =
    "$conversationId:$originTurnId"

/** Owns durable download submissions and receipt recovery in conversation history. */
internal class DownloadConversation(
    private val downloads: IDownloadQueueRepository,
) : ConversationCapability {
    override suspend fun evidence(
        conversation: ConversationHistory,
        history: List<AssistantSessionTurn>,
        currentTurnId: Long,
        tools: ConversationToolTurn,
    ): DownloadRequestEvidence {
        val recent = conversation.recentTurns(
            limit = AssistantLimits.CAPABILITY_HISTORY_TURNS,
            throughTurnId = currentTurnId - 1,
        )
        val resumed = tools.resumed.allParts().filterIsInstance<DownloadContent>()
        var currentCard = resumed.reduceOrNull(DownloadContent::merge)
        return DownloadRequestEvidence(
            localFeeds = recent.asReversed()
                .flatMap { feedEvidence(it.content) }
                .distinctBy { it.feedUrl },
            resumed = resumed,
            submit = { plan ->
                submitTool(
                    plan = plan,
                    messageId = currentTurnId,
                    tools = tools,
                    existing = currentCard,
                    onCardUpdated = { currentCard = it },
                )
            },
        )
    }

    private fun feedEvidence(content: AssistantContent?): List<DownloadFeedReference> =
        when (content) {
            is SubscriptionHistory -> content.subscriptions()
            is AssistantReplyContent -> content.allParts().flatMap(::feedEvidence)
            else -> emptyList()
        }

    private suspend fun submitTool(
        plan: DownloadPlan,
        messageId: Long,
        tools: ConversationToolTurn,
        existing: DownloadContent?,
        onCardUpdated: (DownloadContent) -> Unit,
    ): DownloadContent {
        val attempt = if (plan.targets.isEmpty()) {
            null
        } else {
            DownloadSubmission(
                id = Uuid.random().toString(),
                messageId = messageId,
                requestedCount = plan.targets.distinctBy { it.key }.size,
                labelsByKey = plan.targets.labelsByKey(),
            )
        }
        val part = DownloadContent(
            issues = plan.issues,
            submissions = listOfNotNull(attempt),
        )
        var card = existing?.merge(part) ?: part
        checkContent(card)
        tools.checkpoint(slot = card.toolSlot, content = card)
        onCardUpdated(card)
        if (attempt == null) return part

        val result = submit(
            batch = downloadBatchId(tools.conversationId, card.originTurnId ?: messageId),
            attempt = attempt,
            targets = plan.targets,
        )
        card = card.withReceipt(result)
        tools.checkpoint(slot = card.toolSlot, content = card)
        onCardUpdated(card)
        return part.copy(submissions = listOf(result))
    }

    private fun DownloadContent.withReceipt(result: DownloadSubmission) =
        copy(submissions = submissions.map { if (it.id == result.id) result else it })

    override suspend fun restore(
        conversation: ConversationAccess,
        turn: AssistantSessionTurn,
    ): AssistantSessionTurn {
        if (turn.status == AssistantTurnStatus.RUNNING) return turn
        var restored = turn
        for (content in turn.content.allParts().filterIsInstance<DownloadContent>()) {
            val batch = downloadBatchId(conversation.id, content.originTurnId ?: turn.id)
            val submissions = content.submissions.map { attempt ->
                if (attempt.receipt != null) {
                    attempt
                } else {
                    val missing = if (attempt.state == DownloadSubmissionState.FAILED) {
                        DownloadSubmissionState.FAILED
                    } else {
                        DownloadSubmissionState.INTERRUPTED
                    }
                    readReceipt(batch = batch, attempt = attempt, missingState = missing)
                }
            }
            if (submissions != content.submissions) {
                restored = restored.replacePart(content, content.copy(submissions = submissions))
            }
        }
        return restored
    }

    private suspend fun submit(
        batch: String,
        attempt: DownloadSubmission,
        targets: List<DownloadTarget>,
    ): DownloadSubmission = try {
        val receipt =
            downloads.submit(batchId = batch, submissionId = attempt.id, targets = targets)
        attempt.completed(receipt)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        readReceipt(batch = batch, attempt = attempt, missingState = DownloadSubmissionState.FAILED)
    }

    private suspend fun readReceipt(
        batch: String,
        attempt: DownloadSubmission,
        missingState: DownloadSubmissionState,
    ): DownloadSubmission = try {
        val receipt = downloads.receipt(batchId = batch, submissionId = attempt.id)
        if (receipt == null) attempt.copy(state = missingState) else attempt.completed(receipt)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        attempt.copy(state = DownloadSubmissionState.INTERRUPTED)
    }

    private fun DownloadSubmission.completed(receipt: DownloadReceipt) = copy(
        receipt = DownloadOutcome(receipt = receipt, labelsByKey = labelsByKey),
        labelsByKey = emptyMap(),
        state = DownloadSubmissionState.FINISHED,
    )

    private fun List<DownloadTarget>.labelsByKey() = associate { target ->
        target.key to DownloadTargetLabel(
            articleId = (target as? DownloadTarget.Attachment)?.articleId,
            fileName = downloadLinkLabel(target.url, maxLength = AssistantLimits.TITLE_CHARS),
        )
    }

    private fun checkContent(content: DownloadContent) {
        // Leave space for receipts written after the submission marker.
        if (content.retainedBytes > AssistantLimits.CONTENT_BYTES - 32 * 1024) {
            throw AssistantException(AssistantError.BUDGET_EXHAUSTED)
        }
    }
}
