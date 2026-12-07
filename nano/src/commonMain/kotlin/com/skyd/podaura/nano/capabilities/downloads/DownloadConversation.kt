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
        val recent = conversation.recentTurns(
            limit = AssistantLimits.CAPABILITY_HISTORY_TURNS,
            throughTurnId = currentTurnId - 1,
        )
        val pending = PendingHistory(
            conversation = conversation,
            recent = recent,
            currentTurnId = currentTurnId
        )
        val resumed = tools.resumed.allParts().filterIsInstance<DownloadContent>()
        val batches = resumed.associateBy { it.originTurnId ?: currentTurnId }.toMutableMap()
        pending.update(origin = currentTurnId, cards = resumed)
        return DownloadRequestEvidence(
            pendingSelections = pending.selections,
            loadPendingPage = if (pending.hasOlder) pending::loadPage else null,
            findPending = if (pending.hasOlder) pending::find else null,
            latestMessageId = previous?.downloadOriginId(),
            currentTurnId = currentTurnId,
            userMessage = pending::readMessage,
            localFeeds = recent.asReversed().flatMap { feedEvidence(it.content) }
                .distinctBy { it.feedUrl },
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
                pending.update(origin = origin, cards = choices)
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

    private inner class PendingHistory(
        val conversation: ConversationHistory,
        val recent: List<AssistantSessionTurn>,
        val currentTurnId: Long,
    ) {
        val selections = recent.mapNotNull { it.pendingDownloadSelection() }.toMutableList()
        private var before = recent.firstOrNull()?.id ?: currentTurnId
        var hasOlder = before > 1 && recent.size == AssistantLimits.CAPABILITY_HISTORY_TURNS
            private set

        fun update(origin: Long, cards: List<DownloadContent>) {
            selections.removeAll { it.originTurnId == origin }
            cards.pendingSelection(origin)?.let {
                selections.add(it)
                selections.sortBy(PendingDownloadSelection::originTurnId)
            }
        }

        suspend fun readMessage(id: Long): String? {
            if (id !in 1 until currentTurnId) return null
            recent.firstOrNull { it.id == id }?.let { return it.question }
            val turn = conversation.turn(id) ?: return null
            update(origin = id, cards = turn.content.allParts().filterIsInstance<DownloadContent>())
            return turn.question
        }

        suspend fun loadPage(offset: Int, limit: Int) {
            val needed = offset.toLong() + limit + 1
            while (hasOlder && selections.count { it.originTurnId >= before } < needed) {
                loadNext()
            }
        }

        suspend fun find(ids: Set<String>) {
            fun found(id: String) = selections.any { batch ->
                batch.choices.any { it.id == id } || batch.scopeClarifications.any { it.id == id }
            }
            while (hasOlder && ids.any { !found(it) }) loadNext()
        }

        private suspend fun loadNext() {
            val page = conversation.recentCapabilityTurns(
                capabilityId = DownloadHistoryCodec.capabilityId,
                beforeTurnId = before,
                limit = HISTORY_PAGE_SIZE,
            )
            for (turn in page) {
                val selection = turn.pendingDownloadSelection() ?: continue
                if (selections.none { it.originTurnId == turn.id }) {
                    selections.add(selection)
                }
            }
            selections.sortBy(PendingDownloadSelection::originTurnId)
            before = page.firstOrNull()?.id ?: 0
            hasOlder = before > 1 && page.size == HISTORY_PAGE_SIZE
        }
    }

    private fun AssistantSessionTurn.pendingDownloadSelection() =
        content.allParts().filterIsInstance<DownloadContent>().pendingSelection(id)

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
            origin?.content.allParts().filterIsInstance<DownloadContent>()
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
