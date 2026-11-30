package com.skyd.podaura.nano.capabilities.downloads

import com.skyd.podaura.api.model.bean.download.AssistantDownloadReceipt
import com.skyd.podaura.api.model.bean.download.AssistantDownloadTarget
import com.skyd.podaura.api.model.repository.IAssistantDownloadRepository
import com.skyd.podaura.nano.capabilities.SubscriptionHistory
import com.skyd.podaura.nano.capabilities.downloads.model.DownloadContent
import com.skyd.podaura.nano.capabilities.downloads.model.DownloadFeedReference
import com.skyd.podaura.nano.capabilities.downloads.model.DownloadHistoryCodec
import com.skyd.podaura.nano.capabilities.downloads.model.DownloadIssue
import com.skyd.podaura.nano.capabilities.downloads.model.DownloadIssueKind
import com.skyd.podaura.nano.capabilities.downloads.model.DownloadOutcome
import com.skyd.podaura.nano.capabilities.downloads.model.DownloadRequestEvidence
import com.skyd.podaura.nano.capabilities.downloads.model.DownloadSubmission
import com.skyd.podaura.nano.capabilities.downloads.model.DownloadSubmissionState
import com.skyd.podaura.nano.capabilities.downloads.model.DownloadTargetLabel
import com.skyd.podaura.nano.capabilities.downloads.model.PendingDownloadSelection
import com.skyd.podaura.nano.capabilities.downloads.model.merge
import com.skyd.podaura.nano.capabilities.downloads.selection.ValidatedDownloadPlan
import com.skyd.podaura.nano.capabilities.downloads.selection.downloadLinkLabel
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

/** Owns download choices, batch submissions and the receipt projection into conversation history. */
internal class DownloadConversation(
    private val downloads: IAssistantDownloadRepository,
) : ConversationCapability {
    override suspend fun evidence(
        conversation: ConversationHistory,
        history: List<AssistantSessionTurn>,
        currentTurnId: Long,
        tools: ConversationToolTurn,
    ): DownloadRequestEvidence {
        val previous = history.lastOrNull { it.id != currentTurnId }
        val pending = pendingSelections(conversation, currentTurnId).toMutableList()
        val resumed = tools.resumed.allParts().filterIsInstance<DownloadContent>()
        val batches = resumed.associateBy { it.originTurnId ?: currentTurnId }.toMutableMap()
        fun refresh(origin: Long, cards: List<DownloadContent>) {
            pending.removeAll { it.originTurnId == origin }
            cards.pendingSelection(origin)?.let(pending::add)
        }
        refresh(currentTurnId, resumed)
        val recent = conversation.recentTurns(
            limit = HISTORY_PAGE_SIZE,
            throughTurnId = currentTurnId - 1
        ).asReversed()
        return DownloadRequestEvidence(
            pendingSelections = pending,
            latestMessageId = previous?.downloadOriginId(),
            currentTurnId = currentTurnId,
            userMessage = { id -> if (id in 1 until currentTurnId) conversation.turn(id)?.question else null },
            localFeeds = recent.flatMap { feedEvidence(it.content) }.distinctBy { it.feedUrl },
            resumed = resumed,
            submit = { plan ->
                val card = submitTool(
                    plan = plan,
                    history = conversation,
                    messageId = currentTurnId,
                    tools = tools,
                    batches = batches,
                )
                val origin = plan.originTurnId ?: currentTurnId
                val choices = if (origin == currentTurnId) {
                    listOfNotNull(batches[origin])
                } else {
                    conversation.turn(origin)?.content.allParts()
                        .filterIsInstance<DownloadContent>()
                }
                refresh(origin, choices)
                card
            },
        )
    }

    private fun feedEvidence(content: AssistantContent?): List<DownloadFeedReference> =
        when (content) {
            is SubscriptionHistory -> content.subscriptions()
            is AssistantReplyContent -> content.allParts().flatMap(::feedEvidence)
            else -> emptyList()
        }

    private fun AssistantSessionTurn.downloadOriginId(): Long? =
        content.allParts().filterIsInstance<DownloadContent>().lastOrNull()
            ?.let { it.originTurnId ?: id }

    private suspend fun pendingSelections(
        conversation: ConversationHistory,
        currentTurnId: Long,
    ): List<PendingDownloadSelection> {
        val pending = mutableListOf<PendingDownloadSelection>()
        var before = currentTurnId
        do {
            val page = conversation.recentCapabilityTurns(
                capabilityId = DownloadHistoryCodec.capabilityId,
                beforeTurnId = before,
                limit = HISTORY_PAGE_SIZE,
            )
            for (message in page.asReversed()) {
                val cards = message.content.allParts().filterIsInstance<DownloadContent>()
                cards.pendingSelection(message.id)?.let(pending::add)
            }
            before = page.firstOrNull()?.id ?: break
        } while (page.size == HISTORY_PAGE_SIZE)
        return pending.sortedBy { it.originTurnId }
    }

    private fun List<DownloadContent>.pendingSelection(origin: Long): PendingDownloadSelection? {
        val choices = flatMap { it.availableChoices }
        val scopes = flatMap { it.availableScopeClarifications }
        if (choices.isEmpty() && scopes.isEmpty()) return null
        return PendingDownloadSelection(
            originTurnId = origin,
            choices = choices,
            scopeClarifications = scopes
        )
    }

    private fun List<DownloadContent>.matching(plan: ValidatedDownloadPlan) = filter { card ->
        plan.resolvedChoiceIds.isEmpty() || card.availablePendingIds.any { it in plan.resolvedChoiceIds }
    }

    private fun prepare(
        plan: ValidatedDownloadPlan,
        origins: List<DownloadContent>,
        messageId: Long,
        submissionId: String,
    ): Pair<DownloadContent, DownloadContent?> {
        val originContent = origins.reduceOrNull { left, right -> left.merge(right) }
        val stale = plan.originTurnId != null && originContent?.availablePendingIds
            ?.containsAll(plan.resolvedChoiceIds) != true
        val targets = if (stale) emptyList() else plan.targets
        val attempt = if (targets.isEmpty()) null else DownloadSubmission(
            id = submissionId,
            messageId = messageId,
            requestedCount = targets.distinctBy { it.key }.size,
            labelsByKey = targets.labelsByKey(),
            choiceIds = plan.resolvedChoiceIds,
        )
        val visibleIssues = if (stale || originContent != null) {
            plan.issues.map { it.copy(scopeClarification = null) }
        } else plan.issues
        val content = DownloadContent(
            originTurnId = plan.originTurnId.takeUnless { stale },
            choices = if (stale || originContent != null) emptyList() else plan.choices,
            issues = if (stale && visibleIssues.none { it.kind == DownloadIssueKind.STALE_CHOICE }) {
                visibleIssues + DownloadIssue(title = "", kind = DownloadIssueKind.STALE_CHOICE)
            } else {
                visibleIssues
            },
            submissions = listOfNotNull(attempt),
            choicesAddedToOrigin = !stale && originContent != null && plan.choices.isNotEmpty(),
        )
        val updatedOrigin =
            if (!stale && originContent != null && plan.resolvedChoiceIds.isNotEmpty()) {
                val updated = originContent.copy(
                    choices = originContent.choices + plan.choices,
                    issues = originContent.issues + plan.issues.filter { it.scopeClarification != null },
                    submissions = originContent.submissions + listOfNotNull(attempt),
                    resolvedLocally = if (attempt == null) {
                        originContent.resolvedLocally + plan.resolvedChoiceIds
                    } else originContent.resolvedLocally,
                )
                checkContent(updated)
                updated
            } else null
        checkContent(content)
        return content to updatedOrigin
    }

    private suspend fun submitTool(
        plan: ValidatedDownloadPlan,
        history: ConversationHistory,
        messageId: Long,
        tools: ConversationToolTurn,
        batches: MutableMap<Long, DownloadContent>,
    ): DownloadContent {
        val batchId = plan.originTurnId ?: messageId
        val local = batches[batchId]
        val sameTurnChoice = plan.originTurnId == messageId
        val origin =
            if (!sameTurnChoice && plan.originTurnId != null) history.turn(batchId) else null
        val origins = (if (sameTurnChoice) listOfNotNull(local) else {
            origin?.content.allParts().filterIsInstance<DownloadContent>().orEmpty()
        }).matching(plan)
        val submissionId = Uuid.random().toString()
        val (part, updatedOrigin) = prepare(
            plan = plan, origins = origins, messageId = messageId, submissionId = submissionId,
        )
        var card = when {
            sameTurnChoice && updatedOrigin != null -> updatedOrigin
            local == null -> part
            else -> local.merge(part)
        }
        val slot = card.toolSlot
        checkContent(card)
        val earlier = origin?.id?.takeIf { updatedOrigin != null }
        tools.save(slot, card, earlier) { current ->
            val currentOrigins =
                current.content.allParts().filterIsInstance<DownloadContent>().matching(plan)
            val updated = prepare(
                plan = plan,
                origins = currentOrigins,
                messageId = messageId,
                submissionId = submissionId,
            ).second ?: throw AssistantException(AssistantError.STALE_INPUT)
            val turn = current.replacePart(currentOrigins.first(), updated)
            val reply = turn.content as? AssistantReplyContent
            if (currentOrigins.size == 1 || reply == null) turn else {
                turn.copy(
                    content = reply.copy(
                        parts = reply.parts.filterNot { it in currentOrigins.drop(1) },
                        savedResults = reply.savedResults.filterNot { it in currentOrigins.drop(1) },
                    )
                )
            }
        }
        batches[batchId] = card
        val attempt = part.submissions.singleOrNull() ?: return part
        val result = submit(
            batch = downloadBatchId(tools.conversationId, batchId),
            attempt = attempt,
            targets = plan.targets,
        )
        card = card.withReceipt(result)
        tools.save(slot, card, earlier) { current -> current.withReceipt(result) }
        batches[batchId] = card
        return part.copy(submissions = listOf(result))
    }

    private fun DownloadContent.withReceipt(result: DownloadSubmission) =
        copy(submissions = submissions.map { if (it.id == result.id) result else it })

    private fun AssistantSessionTurn.withReceipt(result: DownloadSubmission): AssistantSessionTurn {
        val card = content.allParts().filterIsInstance<DownloadContent>()
            .singleOrNull { it.submissions.any { attempt -> attempt.id == result.id } }
            ?: return this
        return replacePart(card, card.withReceipt(result))
    }

    override suspend fun restore(
        conversation: ConversationAccess,
        turn: AssistantSessionTurn
    ): AssistantSessionTurn {
        if (turn.status == AssistantTurnStatus.RUNNING) return turn
        var restored = turn
        for (content in turn.content.allParts().filterIsInstance<DownloadContent>()) {
            if (content.preparing) {
                // A legacy final selection was interrupted before its durable submission record.
                val value = restored.content
                val remaining = if (value is AssistantReplyContent) {
                    value.copy(
                        parts = value.parts.filterNot { it === content },
                        savedResults = value.savedResults.filterNot { it === content },
                    )
                } else {
                    null
                }
                restored = restored.copy(
                    content = remaining,
                    status = AssistantTurnStatus.STOPPED,
                    progress = null,
                    error = null,
                    rawError = null,
                )
                continue
            }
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
            if (submissions != content.submissions) restored =
                restored.replacePart(content, content.copy(submissions = submissions))
        }
        return restored
    }

    private suspend fun submit(
        batch: String,
        attempt: DownloadSubmission,
        targets: List<AssistantDownloadTarget>,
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

    private fun DownloadSubmission.completed(
        receipt: AssistantDownloadReceipt,
    ) = copy(
        receipt = DownloadOutcome(receipt = receipt, labelsByKey = labelsByKey),
        labelsByKey = emptyMap(),
        state = DownloadSubmissionState.FINISHED,
    )

    private fun List<AssistantDownloadTarget>.labelsByKey() = associate { target ->
        target.key to DownloadTargetLabel(
            articleId = (target as? AssistantDownloadTarget.Attachment)?.articleId,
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

private const val HISTORY_PAGE_SIZE = 40
