package com.skyd.podaura.nano.capabilities.downloads

import com.skyd.podaura.api.model.bean.download.DownloadArticle
import com.skyd.podaura.api.model.bean.download.DownloadArticleScope
import com.skyd.podaura.api.model.bean.download.DownloadReceipt
import com.skyd.podaura.api.model.bean.download.DownloadTarget
import com.skyd.podaura.api.model.repository.IDownloadQueueRepository
import com.skyd.podaura.nano.core.AssistantConnection
import com.skyd.podaura.nano.core.AssistantConnectionResult
import com.skyd.podaura.nano.core.AssistantRunEvent
import com.skyd.podaura.nano.core.AssistantRuntime
import com.skyd.podaura.nano.core.AssistantTurnRequest
import com.skyd.podaura.nano.core.CapabilityRecord
import com.skyd.podaura.nano.core.UnreadableContent
import com.skyd.podaura.nano.model.bean.allParts
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionState
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionTurn
import com.skyd.podaura.nano.model.bean.conversation.AssistantTurnStatus
import com.skyd.podaura.nano.model.db.ConversationRecordCodec
import com.skyd.podaura.nano.model.repository.conversation.AssistantConversationRepository
import com.skyd.podaura.nano.model.repository.conversation.ConversationModelRequests
import com.skyd.podaura.nano.model.repository.conversation.ConversationStore
import com.skyd.podaura.nano.model.repository.conversation.InMemoryConversationStore
import com.skyd.podaura.nano.model.repository.conversation.conversationSettings
import com.skyd.podaura.nano.model.repository.conversation.editDraft
import com.skyd.podaura.nano.model.repository.conversation.retryLast
import com.skyd.podaura.nano.model.repository.conversation.sendDraft
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class DownloadConversationTest {
    @Test
    fun ordinaryQuestionsReadOnlyRecentTurnsWithoutCapabilityPaging() = runTest {
        val memory = InMemoryConversationStore()
        val pages = mutableListOf<Long>()
        val tails = mutableListOf<Int>()
        val store = object : ConversationStore by memory {
            override suspend fun recentCapabilityTurns(
                id: Uuid,
                capabilityId: String,
                beforeTurnId: Long,
                limit: Int,
            ): List<AssistantSessionTurn> {
                pages += beforeTurnId
                return memory.recentCapabilityTurns(
                    id = id,
                    capabilityId = capabilityId,
                    beforeTurnId = beforeTurnId,
                    limit = limit,
                )
            }

            override suspend fun tail(
                id: Uuid,
                limit: Int,
                throughTurnId: Long,
            ): List<AssistantSessionTurn> {
                tails += limit
                return memory.tail(id = id, limit = limit, throughTurnId = throughTurnId)
            }
        }
        val metadata = AssistantSessionState(
            lastTurnId = 60,
            lastStatus = AssistantTurnStatus.COMPLETED,
        )
        val turns = (1L..60L).map { id ->
            AssistantSessionTurn(
                id = id,
                question = "Download $id",
                status = AssistantTurnStatus.COMPLETED,
                content = DownloadContent(),
            )
        }
        memory.commitTurns(id = metadata.id, turns = turns, metadata = metadata)
        val runtime = Runtime {
            emit(AssistantRunEvent.ReplyDelta("Episode title"))
            emit(AssistantRunEvent.Completed)
        }
        val repo = AssistantConversationRepository(
            modelRequests = ConversationModelRequests(
                runtime = runtime,
                settings = conversationSettings(),
            ),
            capabilities = listOf(DownloadConversation(TestDownloadQueue())),
            store = store,
            scope = backgroundScope,
        )
        runCurrent()
        repo.editDraft("What is the title?")
        assertTrue(repo.sendDraft())
        runCurrent()
        assertEquals(emptyList(), pages)
        assertTrue(tails.isNotEmpty() && tails.all { it <= 40 })
        assertEquals(emptyList(), runtime.requests.single().downloadEvidence.resumed)
    }

    @Test
    fun legacyBetaDownloadPayloadDecodesSubmissionsAndUnknownIssueKindFallsBackToUnreadable() {
        val legacyPayload = """
            {
              "preparing": false,
              "originTurnId": 4,
              "choices": [{"id":"c","title":"Episode","options":[]}],
              "resolvedLocally": ["c"],
              "choicesAddedToOrigin": true,
              "submissions": [{
                "id": "sub-1",
                "messageId": 5,
                "requestedCount": 1,
                "choiceIds": ["c"],
                "state": "FINISHED",
                "receipt": {
                  "added": 1,
                  "existing": 0,
                  "failed": 0,
                  "matchedCount": 1,
                  "remainingCount": 127,
                  "limitExceeded": false,
                  "items": [{"articleId": "ep-1", "fileName": "a.mp3", "state": "queued"}]
                }
              }]
            }
        """.trimIndent()
        val record = CapabilityRecord(
            capabilityId = "downloads",
            version = 1,
            payload = legacyPayload,
            fallback = "Download summary",
        )
        val decoded = assertIs<DownloadContent>(DownloadHistoryCodec.decodeContent(record))
        assertEquals(4L, decoded.originTurnId)
        assertEquals(1, decoded.submissions.single().receipt?.added)
        assertEquals(1, decoded.submissions.single().receipt?.items?.size)

        val compacted = assertIs<DownloadContent>(decoded.compactForStorage())
        assertEquals(emptyList(), compacted.submissions.single().receipt?.items)
        assertEquals(1, compacted.submissions.single().receipt?.added)

        val unknownIssue = Json.encodeToString(
            record.copy(
                payload = """{"issues":[{"title":"x","kind":"LEGACY_REMOVED_KIND"}]}"""
            )
        )
        val codec = ConversationRecordCodec(listOf(DownloadHistoryCodec))
        assertEquals(unknownIssue, assertIs<UnreadableContent>(codec.content(unknownIssue)).raw)
    }

    @Test
    fun submittingCheckpointsBeforeQueueingAndMergesMultipleSubmissionsInOneTurn() = runTest {
        val store = InMemoryConversationStore()
        val statesDuringSubmit = mutableListOf<DownloadSubmissionState>()
        val queue = TestDownloadQueue(
            beforeSubmit = {
                val id = store.summaries(offset = 0, limit = 10).single().id
                val saved = store.tail(id = id, limit = 1).single()
                val card = saved.content.allParts().filterIsInstance<DownloadContent>().single()
                statesDuringSubmit += card.submissions.last().state
            },
        )
        val runtime = Runtime { request ->
            val submit = checkNotNull(request.downloadEvidence.submit)
            val first = submit(DownloadPlan(targets = listOf(target), issues = emptyList()))
            val second = submit(
                DownloadPlan(
                    targets = listOf(
                        DownloadTarget.DirectLink("https://example.test/extra.mp3")
                    ),
                    issues = listOf(DownloadIssue("No file", DownloadIssueKind.MISSING_ATTACHMENT)),
                )
            )
            emit(AssistantRunEvent.ContentReady(first.merge(second)))
            emit(AssistantRunEvent.ReplyDelta("Queued both"))
            emit(AssistantRunEvent.Completed)
        }
        val repo = AssistantConversationRepository(
            modelRequests = ConversationModelRequests(
                runtime = runtime,
                settings = conversationSettings(),
            ),
            capabilities = listOf(DownloadConversation(queue)),
            store = store,
            scope = backgroundScope,
        )
        runCurrent()
        repo.editDraft("Download two files")
        assertTrue(repo.sendDraft())
        runCurrent()

        assertEquals(
            listOf(DownloadSubmissionState.SUBMITTING, DownloadSubmissionState.SUBMITTING),
            statesDuringSubmit,
        )
        val card = repo.content()
        assertEquals(2, card.submissions.size)
        assertTrue(card.submissions.all { it.state == DownloadSubmissionState.FINISHED })
        assertEquals(listOf(1, 1), card.submissions.map { it.receipt?.added })
        assertEquals(
            listOf(DownloadIssue("No file", DownloadIssueKind.MISSING_ATTACHMENT)),
            card.issues,
        )
    }

    @Test
    fun restoresCommittedAndMissingReceiptsWithoutSubmitting() = runTest {
        val store = InMemoryConversationStore()
        val queue = TestDownloadQueue()
        val codec = ConversationRecordCodec(listOf(DownloadHistoryCodec))
        val metadata = AssistantSessionState(
            lastTurnId = 1,
            lastStatus = AssistantTurnStatus.COMPLETED,
        )
        val content = DownloadContent(
            submissions = listOf(
                DownloadSubmission(id = "committed", messageId = 1, requestedCount = 1),
                DownloadSubmission(id = "interrupted", messageId = 1, requestedCount = 1),
            ),
        )
        val turn = AssistantSessionTurn(
            id = 1,
            question = "Download this",
            content = content,
            status = AssistantTurnStatus.COMPLETED,
        )
        val persisted = codec.decode(codec.encode(id = metadata.id, value = turn))
        assertEquals(content, persisted.content)
        store.commit(metadata = metadata, turn = persisted)
        queue.submit(batchId = "${metadata.id}:1", submissionId = "committed", targets = listOf(target))
        queue.calls.clear()
        val assistant = Runtime { error("Restoring downloads cannot run the model") }
        val repo = AssistantConversationRepository(
            modelRequests = ConversationModelRequests(
                runtime = assistant,
                settings = conversationSettings(),
            ),
            store = store,
            scope = backgroundScope,
            capabilities = listOf(DownloadConversation(queue)),
        )
        runCurrent()
        assertEquals(1, repo.content().submissions.first().receipt?.added)
        assertEquals(DownloadSubmissionState.INTERRUPTED, repo.content().submissions.last().state)
        assertFalse(repo.retryLast())
        runCurrent()
        assertTrue(queue.calls.isEmpty())
        assertTrue(assistant.requests.isEmpty())
        assertFalse(repo.content().submissions.any { it.state == DownloadSubmissionState.SUBMITTING })
    }

    @Test
    fun failedSubmitMarksSubmissionFailedWhenNoReceiptWasCommitted() = runTest {
        val store = InMemoryConversationStore()
        val failingQueue = object : IDownloadQueueRepository {
            override suspend fun articlesByIds(articleIds: List<String>) = emptyList<DownloadArticle>()
            override suspend fun articlesInFeed(scope: DownloadArticleScope) = emptyList<DownloadArticle>()
            override suspend fun checkDirectLink(url: String) = true
            override suspend fun submit(
                batchId: String,
                submissionId: String,
                targets: List<DownloadTarget>,
            ): DownloadReceipt = error("queue write failed")

            override suspend fun receipt(batchId: String, submissionId: String): DownloadReceipt? = null
        }
        val runtime = Runtime { request ->
            val saved = checkNotNull(request.downloadEvidence.submit)(
                DownloadPlan(targets = listOf(target), issues = emptyList())
            )
            emit(AssistantRunEvent.ContentReady(saved))
            emit(AssistantRunEvent.ReplyDelta("Could not queue"))
            emit(AssistantRunEvent.Completed)
        }
        val repo = AssistantConversationRepository(
            modelRequests = ConversationModelRequests(
                runtime = runtime,
                settings = conversationSettings(),
            ),
            capabilities = listOf(DownloadConversation(failingQueue)),
            store = store,
            scope = backgroundScope,
        )
        runCurrent()
        repo.editDraft("Download episode")
        assertTrue(repo.sendDraft())
        runCurrent()

        assertEquals(DownloadSubmissionState.FAILED, repo.content().submissions.single().state)
    }

    @Test
    fun submitRecoversCommittedReceiptWhenQueueThrowsAfterCommit() = runTest {
        val store = InMemoryConversationStore()
        val delegate = TestDownloadQueue()
        val flakyAfterCommit = object : IDownloadQueueRepository by delegate {
            override suspend fun submit(
                batchId: String,
                submissionId: String,
                targets: List<DownloadTarget>,
            ): DownloadReceipt {
                delegate.submit(batchId = batchId, submissionId = submissionId, targets = targets)
                error("post-commit io failure")
            }
        }
        val runtime = Runtime { request ->
            val saved = checkNotNull(request.downloadEvidence.submit)(
                DownloadPlan(targets = listOf(target), issues = emptyList())
            )
            emit(AssistantRunEvent.ContentReady(saved))
            emit(AssistantRunEvent.ReplyDelta("Queued"))
            emit(AssistantRunEvent.Completed)
        }
        val repo = AssistantConversationRepository(
            modelRequests = ConversationModelRequests(
                runtime = runtime,
                settings = conversationSettings(),
            ),
            capabilities = listOf(DownloadConversation(flakyAfterCommit)),
            store = store,
            scope = backgroundScope,
        )
        runCurrent()
        repo.editDraft("Download episode")
        assertTrue(repo.sendDraft())
        runCurrent()

        val submission = repo.content().submissions.single()
        assertEquals(DownloadSubmissionState.FINISHED, submission.state)
        assertEquals(1, submission.receipt?.added)
    }

    @Test
    fun restorePreservesFailedStateAndDegradesReceiptReadErrorToInterrupted() = runTest {
        val store = InMemoryConversationStore()
        val metadata = AssistantSessionState(
            lastTurnId = 1,
            lastStatus = AssistantTurnStatus.COMPLETED,
        )
        val content = DownloadContent(
            submissions = listOf(
                DownloadSubmission(
                    id = "failed-sub",
                    messageId = 1,
                    requestedCount = 1,
                    state = DownloadSubmissionState.FAILED,
                ),
                DownloadSubmission(
                    id = "throwing-sub",
                    messageId = 1,
                    requestedCount = 1,
                    state = DownloadSubmissionState.SUBMITTING,
                ),
            ),
        )
        store.commit(
            metadata = metadata,
            turn = AssistantSessionTurn(
                id = 1,
                question = "Download",
                content = content,
                status = AssistantTurnStatus.COMPLETED,
            ),
        )
        val queue = object : IDownloadQueueRepository {
            override suspend fun articlesByIds(articleIds: List<String>) = emptyList<DownloadArticle>()
            override suspend fun articlesInFeed(scope: DownloadArticleScope) = emptyList<DownloadArticle>()
            override suspend fun checkDirectLink(url: String) = true
            override suspend fun submit(
                batchId: String,
                submissionId: String,
                targets: List<DownloadTarget>,
            ) = error("must not submit on restore")

            override suspend fun receipt(batchId: String, submissionId: String): DownloadReceipt? {
                if (submissionId == "throwing-sub") error("db read failed")
                return null
            }
        }
        val repo = AssistantConversationRepository(
            modelRequests = ConversationModelRequests(
                runtime = Runtime { error("must not run") },
                settings = conversationSettings(),
            ),
            store = store,
            scope = backgroundScope,
            capabilities = listOf(DownloadConversation(queue)),
        )
        runCurrent()
        assertEquals(
            listOf(DownloadSubmissionState.FAILED, DownloadSubmissionState.INTERRUPTED),
            repo.content().submissions.map { it.state },
        )
    }

    private fun AssistantConversationRepository.content(
        index: Int = state.value.selected.turns.lastIndex,
    ) = assertIs<DownloadContent>(state.value.selected.turns[index].content)

    private val target = DownloadTarget.Attachment(
        articleId = "episode",
        url = "https://example.test/episode.mp3",
    )

    private class Runtime(
        val respond: suspend FlowCollector<AssistantRunEvent>.(AssistantTurnRequest) -> Unit,
    ) : AssistantRuntime {
        val requests = mutableListOf<AssistantTurnRequest>()
        override val available = true
        override fun run(request: AssistantTurnRequest, connection: AssistantConnection) = flow {
            requests += request
            respond(request)
        }

        override suspend fun verify(connection: suspend () -> AssistantConnection) =
            AssistantConnectionResult(true)
    }
}

internal class TestDownloadQueue(
    private val beforeSubmit: suspend () -> Unit = {},
) : IDownloadQueueRepository {
    val calls = mutableListOf<Pair<String, String>>()
    private val receipts = mutableMapOf<Pair<String, String>, DownloadReceipt>()

    override suspend fun articlesByIds(articleIds: List<String>): List<DownloadArticle> = emptyList()
    override suspend fun articlesInFeed(scope: DownloadArticleScope): List<DownloadArticle> = emptyList()
    override suspend fun checkDirectLink(url: String) = true

    override suspend fun submit(
        batchId: String,
        submissionId: String,
        targets: List<DownloadTarget>,
    ): DownloadReceipt {
        val key = batchId to submissionId
        calls += key
        beforeSubmit()
        val previous = receipts.values.filter { it.batchId == batchId }
            .flatMap { it.queued.entries }
            .associate { it.toPair() }
        val remaining = 128 - previous.size
        val matched = targets.associate { it.key to "queued" }
        val existing = previous.filterKeys { it in matched }
        val new = matched - existing.keys
        val overLimit = new.size > remaining
        val queued = if (overLimit) emptyMap() else new
        return DownloadReceipt(
            batchId = batchId,
            submissionId = submissionId,
            queued = queued,
            existing = existing,
            failed = emptySet(),
            matchedCount = matched.size,
            remainingCount = remaining - queued.size,
            limitExceeded = overLimit,
        ).also { receipts[key] = it }
    }

    override suspend fun receipt(batchId: String, submissionId: String): DownloadReceipt? =
        receipts[batchId to submissionId]
}
