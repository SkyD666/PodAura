package com.skyd.podaura.nano.capabilities.downloads

import com.skyd.podaura.api.model.bean.download.DownloadArticle
import com.skyd.podaura.api.model.bean.download.DownloadReceipt
import com.skyd.podaura.api.model.bean.download.DownloadArticleScope
import com.skyd.podaura.api.model.bean.download.DownloadTarget
import com.skyd.podaura.api.model.repository.IDownloadQueueRepository
import com.skyd.podaura.nano.capabilities.downloads.model.DownloadChoice
import com.skyd.podaura.nano.capabilities.downloads.model.DownloadContent
import com.skyd.podaura.nano.capabilities.downloads.model.DownloadOption
import com.skyd.podaura.nano.capabilities.downloads.model.downloadEvidence
import com.skyd.podaura.nano.capabilities.downloads.model.DownloadHistoryCodec
import com.skyd.podaura.nano.capabilities.downloads.model.DownloadSubmission
import com.skyd.podaura.nano.capabilities.downloads.model.DownloadSubmissionState
import com.skyd.podaura.nano.core.AssistantConnection
import com.skyd.podaura.nano.core.AssistantConnectionResult
import com.skyd.podaura.nano.core.AssistantRunEvent
import com.skyd.podaura.nano.core.AssistantRuntime
import com.skyd.podaura.nano.core.AssistantTurnRequest
import com.skyd.podaura.nano.core.CapabilityRecord
import com.skyd.podaura.nano.core.UnreadableContent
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
    fun ordinaryQuestionsReadOnlyRecentDownloadsAndCanStillRecoverOldChoices() = runTest {
        val memory = InMemoryConversationStore()
        val pages = mutableListOf<Long>()
        val tails = mutableListOf<Int>()
        val reads = mutableListOf<Long>()
        val store = object : ConversationStore by memory {
            override suspend fun recentCapabilityTurns(id: Uuid, capabilityId: String, beforeTurnId: Long, limit: Int): List<AssistantSessionTurn> {
                pages += beforeTurnId
                return memory.recentCapabilityTurns(id = id, capabilityId = capabilityId, beforeTurnId = beforeTurnId, limit = limit)
            }

            override suspend fun tail(id: Uuid, limit: Int, throughTurnId: Long): List<AssistantSessionTurn> {
                tails += limit
                return memory.tail(id = id, limit = limit, throughTurnId = throughTurnId)
            }

            override suspend fun turn(id: Uuid, turnId: Long): AssistantSessionTurn? {
                reads += turnId
                return memory.turn(id = id, turnId = turnId)
            }
        }
        val metadata = AssistantSessionState(lastTurnId = 120, lastStatus = AssistantTurnStatus.COMPLETED)
        val turns = (1L..120L).map { id ->
            val choices = if (id in setOf(1L, 35L, 119L)) {
                listOf(DownloadChoice(
                    id = "choose-$id",
                    title = "File $id",
                    options = listOf(DownloadOption(id = "audio", title = "Audio", targets = listOf(target))),
                ))
            } else emptyList()
            AssistantSessionTurn(
                id = id,
                question = "Download $id",
                status = AssistantTurnStatus.COMPLETED,
                content = DownloadContent(choices = choices),
            )
        }
        memory.commitTurns(id = metadata.id, turns = turns, metadata = metadata)
        val runtime = Runtime {
            emit(AssistantRunEvent.ReplyDelta("Episode title"))
            emit(AssistantRunEvent.Completed)
        }
        val repo = AssistantConversationRepository(
            modelRequests = ConversationModelRequests(runtime = runtime, settings = conversationSettings()),
            capabilities = listOf(DownloadConversation(TestDownloadQueue())),
            store = store,
            scope = backgroundScope,
        )
        runCurrent()
        repo.editDraft("What is the title?")
        assertTrue(repo.sendDraft())
        runCurrent()
        val evidence = runtime.requests.single().downloadEvidence
        assertEquals(emptyList(), pages)
        assertTrue(tails.isNotEmpty() && tails.all { it <= 40 })
        assertEquals(listOf(119L), evidence.pendingSelections.map { it.originTurnId })
        val loadPage = checkNotNull(evidence.loadPendingPage)
        reads.clear()
        assertEquals("Download 1", checkNotNull(evidence.userMessage)(1L))
        assertEquals(listOf(1L), reads)
        assertTrue(pages.isEmpty())
        assertEquals(listOf(target), evidence.pendingSelections.first().choices.single().options.single().targets)
        loadPage(0, 20)
        assertEquals(listOf(1L, 35L, 119L), evidence.pendingSelections.map { it.originTurnId })
        val fetched = pages.toList()
        assertTrue(fetched.isNotEmpty())
        loadPage(0, 20)
        assertEquals(fetched, pages)
    }

    @Test
    fun historyWritesShortTargetNamesAndPreservesUnknownTargets() {
        val payload = """
            {"choices":[{"id":"c","title":"Episode","options":[{"id":"1","title":"Audio","targets":[
              {"type":"Attachment","articleId":"a","url":"https://media.test/a.mp3"},
              {"type":"DirectLink","url":"https://media.test/b.mp3"}
            ]}]}]}
        """.trimIndent()
        val record = CapabilityRecord(capabilityId = "downloads", version = 1, payload = payload, fallback = "Episode")
        val content = DownloadHistoryCodec.decodeContent(record)
        val encoded = checkNotNull(DownloadHistoryCodec.encodeContent(content))
        assertEquals(Json.parseToJsonElement(payload), Json.parseToJsonElement(encoded.payload))

        val unknown = Json.encodeToString(record.copy(payload = payload.replace("\"DirectLink\"", "\"Other\"")))
        val codec = ConversationRecordCodec(listOf(DownloadHistoryCodec))
        assertEquals(unknown, assertIs<UnreadableContent>(codec.content(unknown)).raw)
    }

    @Test
    fun restoresCommittedAndMissingReceiptsWithoutSubmitting() = runTest {
        val store = InMemoryConversationStore()
        val queue = TestDownloadQueue()
        val codec = ConversationRecordCodec(listOf(DownloadHistoryCodec))
        val metadata = AssistantSessionState(lastTurnId = 1, lastStatus = AssistantTurnStatus.COMPLETED)
        val content = DownloadContent(
            submissions = listOf(
                DownloadSubmission(id = "committed", messageId = 1, requestedCount = 1),
                DownloadSubmission(id = "interrupted", messageId = 1, requestedCount = 1),
            ),
        )
        val turn = AssistantSessionTurn(
            id = 1, question = "Download this", content = content, status = AssistantTurnStatus.COMPLETED,
        )
        val persisted = codec.decode(codec.encode(id = metadata.id, value = turn))
        assertEquals(content, persisted.content)
        store.commit(metadata = metadata, turn = persisted)
        queue.submit(batchId = "${metadata.id}:1", submissionId = "committed", targets = listOf(target))
        queue.calls.clear()
        val assistant = Runtime { error("Restoring downloads cannot run the model") }
        val repo = AssistantConversationRepository(
            modelRequests = ConversationModelRequests(runtime = assistant, settings = conversationSettings()), store = store, scope = backgroundScope, capabilities = listOf(DownloadConversation(queue)),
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
    fun restoresLegacyPreparingTurnAsStoppedWithoutSubmitting() = runTest {
        val store = InMemoryConversationStore()
        val queue = TestDownloadQueue()
        val codec = ConversationRecordCodec(listOf(DownloadHistoryCodec))
        val metadata = AssistantSessionState(lastTurnId = 1, lastStatus = AssistantTurnStatus.INTERRUPTED)
        val turn = AssistantSessionTurn(
            id = 1,
            question = "Download this",
            content = DownloadContent(preparing = true),
            status = AssistantTurnStatus.INTERRUPTED,
        )
        store.commit(metadata = metadata, turn = codec.decode(codec.encode(id = metadata.id, value = turn)))
        val assistant = Runtime { error("Restoring downloads cannot run the model") }
        val repo = AssistantConversationRepository(
            modelRequests = ConversationModelRequests(runtime = assistant, settings = conversationSettings()),
            store = store,
            scope = backgroundScope,
            capabilities = listOf(DownloadConversation(queue)),
        )
        runCurrent()
        val restored = repo.state.value.selected.turns.single()
        assertEquals(AssistantTurnStatus.STOPPED, restored.status)
        assertEquals(null, restored.content)
        assertTrue(queue.calls.isEmpty())
        assertTrue(assistant.requests.isEmpty())
    }

    private fun AssistantConversationRepository.content(index: Int = state.value.selected.turns.lastIndex) =
        assertIs<DownloadContent>(state.value.selected.turns[index].content)

    private val target = DownloadTarget.Attachment(articleId = "episode", url = "https://example.test/episode.mp3")

    private class Runtime(
        val respond: suspend FlowCollector<AssistantRunEvent>.(AssistantTurnRequest) -> Unit,
    ) : AssistantRuntime {
        val requests = mutableListOf<AssistantTurnRequest>()
        override val available = true
        override fun run(request: AssistantTurnRequest, connection: AssistantConnection) = flow {
            requests += request
            respond(request)
        }
        override suspend fun verify(connection: suspend () -> AssistantConnection) = AssistantConnectionResult(true)
    }
}

internal class TestDownloadQueue(private val beforeSubmit: suspend () -> Unit = {}) : IDownloadQueueRepository {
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
        val previous = receipts.values.filter { it.batchId == batchId }.flatMap { it.queued.entries }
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

    override suspend fun receipt(batchId: String, submissionId: String) = receipts[batchId to submissionId]
}
