package com.skyd.podaura.nano.capabilities.feeds

import com.skyd.podaura.api.model.bean.feed.ArticleProtection
import com.skyd.podaura.api.model.bean.feed.FeedRemovalAction
import com.skyd.podaura.api.model.bean.feed.FeedRemovalPreview
import com.skyd.podaura.api.model.bean.feed.FeedRemovalRequest
import com.skyd.podaura.api.model.bean.feed.FeedTarget
import com.skyd.podaura.nano.capabilities.SubscriptionReference
import com.skyd.podaura.nano.capabilities.feeds.model.FeedHistoryCodec
import com.skyd.podaura.nano.capabilities.feeds.model.bean.AssistantFeed
import com.skyd.podaura.nano.capabilities.feeds.model.bean.FeedSearchContent
import com.skyd.podaura.nano.capabilities.feeds.model.bean.RecommendedFeed
import com.skyd.podaura.nano.core.AssistantAnswerKind
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.model.bean.AssistantReplyContent
import com.skyd.podaura.nano.model.bean.TurnAttachments
import com.skyd.podaura.nano.model.bean.allParts
import com.skyd.podaura.nano.model.bean.capabilityIdOrNull
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionTurn
import com.skyd.podaura.nano.model.bean.conversation.AssistantTurnStatus
import com.skyd.podaura.nano.model.bean.conversation.ConversationCardView
import com.skyd.podaura.nano.model.bean.parts
import com.skyd.podaura.nano.model.db.ConversationRecordCodec
import com.skyd.podaura.nano.model.repository.conversation.ConversationHistory
import com.skyd.podaura.nano.model.repository.conversation.ConversationToolTurn
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class FeedManagementConversationTest {
    private val privateUrl = "https://private.example/feed?key=secret"
    private val removal = FeedRemovalRequest(
        action = FeedRemovalAction.CLEAR_ARTICLES,
        target = FeedTarget(feedUrl = privateUrl),
        keep = ArticleProtection(keepUnread = false),
    )

    @Test
    fun visiblePositionsAndHiddenResultsRemainDistinctAcrossTurns() = runTest {
        val chat = Chat()
        val first = chat.evidence(1)
        val added = first.record("add_feed") {
            FeedActionResult(
                data = buildJsonObject { put("outcome", "APPLIED") },
                subscription = SubscriptionReference(title = "New", feedUrl = privateUrl),
            )
        }
        val id = added.string("feedId")
        assertNotEquals(added.string("reference"), id)
        assertEquals(privateUrl, first.currentSubscriptions()[id]?.feedUrl)
        val card = FeedSearchContent(
            feeds = listOf("B", "A").map { feedId ->
                RecommendedFeed(
                    feed = AssistantFeed(
                        feedId = feedId,
                        title = "$feedId $privateUrl，周五更新",
                        description = "",
                        muted = false,
                    ),
                    reason = "",
                    feedUrl = "https://example.test/$feedId",
                )
            },
            hadCandidates = true,
        )
        val turn = chat.turns.getValue(1)
        val content = turn.content as AssistantReplyContent
        assertTrue(content.parts.isEmpty())
        chat.turns[1] = turn.copy(content = content.copy(parts = listOf(card)))
        val next = chat.evidence(2)
        val snapshot = next.snapshot(textLimit = 400)
        val displayed = snapshot.getValue("displayedFeeds").jsonArray
        assertEquals(listOf("B [link]", "A [link]"), displayed.map { it.jsonObject.string("title") })
        val second = displayed[1].jsonObject.string("feedId")
        assertEquals("A $privateUrl，周五更新", next.subscriptions[second]?.title)
        assertEquals("https://example.test/A", next.subscriptions[second]?.feedUrl)
        assertEquals(privateUrl, next.subscriptions[id]?.feedUrl)
        assertFalse("https://" in snapshot.toString())
    }

    @Test
    fun plainTextConfirmationUsesOnlyTheSavedScopeAndConsumesItOnce() = runTest {
        val chat = Chat()
        val first = chat.evidence(1)
        val preview = first.previewRemoval(removal)
        val reference = preview.string("reference")
        assertEquals("CONFIRMATION_REQUIRED", preview.string("outcome"))
        assertEquals("false", preview.getValue("keep").jsonObject.string("keepUnread"))
        assertFalse("secret" in preview.toString())
        assertFalse("fingerprint" in preview)
        val origin = chat.turns.getValue(1)
        assertTrue(origin.reply.isNotBlank())
        assertTrue(origin.content.parts().isEmpty())
        assertEquals("CHOICE_UNAVAILABLE", first.choose(reference, true).string("outcome"))
        assertTrue(chat.executed.isEmpty())
        val next = chat.evidence(2)
        val stale = chat.evidence(3)
        assertFalse("secret" in next.snapshot(textLimit = 400).toString())
        assertEquals("APPLIED", next.choose(reference, true).string("outcome"))
        assertEquals("CHOICE_UNAVAILABLE", stale.choose(reference, true).string("outcome"))
        assertEquals("CHOICE_UNAVAILABLE", chat.evidence(4).choose(reference, true).string("outcome"))
        assertEquals(removal, chat.executed.single().request)
    }

    @Test
    fun olderConfirmationsAndRefreshFailuresRemainRecoverableBeyondRecentHistoryWindow() = runTest {
        val chat = Chat()
        val previewRef = chat.evidence(1).previewRemoval(removal).string("reference")
        val refreshRef = chat.evidence(2).record("refresh_feeds") {
            FeedActionResult(
                data = buildJsonObject {
                    put("outcome", "PARTIAL")
                    put("failed", 1)
                },
                failedUrls = listOf(privateUrl),
            )
        }.string("reference")
        for (turnId in 3L..5L) {
            chat.turns[turnId] = AssistantSessionTurn(
                id = turnId,
                question = "Chat $turnId",
                reply = "Reply $turnId",
                status = AssistantTurnStatus.COMPLETED,
            )
        }
        for (turnId in 6L..10L) {
            chat.evidence(turnId).record("mark_feed_articles_read") {
                FeedActionResult(data = buildJsonObject { put("outcome", "APPLIED") })
            }
        }
        // Only the recent 6 turns (5..10) are passed directly; turns 1 and 2 must be fetched on demand.
        val later = chat.evidence(turn = 11, recentWindow = AssistantLimits.HISTORY_TURNS)
        val failures = later.refreshFailures(reference = refreshRef, offset = 0)
        val failedId = failures.getValue("failedFeeds").jsonArray.single().jsonObject.string("feedId")
        assertEquals(privateUrl, later.resolveSubscription(failedId)?.feedUrl)
        assertEquals("APPLIED", later.choose(reference = previewRef, confirm = true).string("outcome"))
        assertEquals(removal, chat.executed.single().request)
        val compactTurns = later.snapshot(textLimit = 0)
            .getValue("operations")
            .jsonArray
            .map { it.jsonObject.string("turnId").toLong() }
        assertEquals(listOf(7L, 8L, 9L, 10L, 11L), compactTurns)
    }

    @Test
    fun aCardWithoutConfirmationTextIsRejectedOnLoadAndAtConsumption() = runTest {
        val chat = Chat()
        val reference = chat.evidence(1).previewRemoval(removal).string("reference")
        val beforeChange = chat.evidence(2)
        val origin = chat.turns.getValue(1)
        val card = FeedSearchContent(
            feeds = listOf(
                RecommendedFeed(
                    feed = AssistantFeed(feedId = "feed-1", title = "News", description = "", muted = false),
                    reason = "",
                    feedUrl = privateUrl,
                )
            ),
            hadCandidates = true,
        )
        chat.turns[1] = origin.copy(
            reply = " ",
            content = (origin.content as AssistantReplyContent).copy(parts = listOf(card)),
        )
        val afterChange = chat.evidence(2)
        assertFalse(reference in afterChange.snapshot(textLimit = 400).toString())
        assertEquals("CHOICE_UNAVAILABLE", afterChange.choose(reference, true).string("outcome"))
        assertEquals("CHOICE_UNAVAILABLE", beforeChange.choose(reference, true).string("outcome"))
        assertTrue(chat.executed.isEmpty())
    }

    @Test
    fun groupMigrationNeverProjectsLinksFromEitherGroupName() = runTest {
        val chat = Chat()
        val preview = chat.evidence(1).previewRemoval(
            FeedRemovalRequest(
                action = FeedRemovalAction.DELETE_GROUP,
                target = FeedTarget(groupId = "from"),
                moveToGroupId = "to",
            )
        )
        assertTrue(preview.string("moveToGroupName").startsWith("Destination"))
        assertFalse("secret" in preview.toString())
        assertFalse("https://" in chat.evidence(2).snapshot(textLimit = 400).toString())
        assertEquals("APPLIED", chat.evidence(2).choose(preview.string("reference"), true).string("outcome"))
        assertEquals("Destination https://ex.test/?token=secret&amp;x=1", chat.executed.single().moveToGroupName)
    }

    @Test
    fun failedRefreshTargetsAreAddressableAndPageFromPrivateStorage() = runTest {
        val chat = Chat()
        val urls = List(AssistantLimits.RESULT_ITEMS + 1) { "$privateUrl&n=$it" }
        val first = chat.evidence(1)
        val reply = first.record("refresh_feeds") {
            FeedActionResult(
                data = buildJsonObject {
                    put("outcome", "PARTIAL")
                    put("failed", urls.size)
                },
                failedUrls = urls,
            )
        }
        val reference = reply.string("reference")
        val firstId = reply.getValue("failedFeeds").jsonArray.first().jsonObject.string("feedId")
        assertEquals(urls.first(), first.subscriptions[firstId]?.feedUrl)
        assertFalse("secret" in reply.toString())
        val offset = reply.string("nextOffset").toInt()
        assertEquals(AssistantLimits.RESULT_ITEMS, offset)

        val savedReceipt = chat.turns.getValue(1).content.allParts().single() as FeedManagementReceipt
        val compacted = savedReceipt.compactForStorage()
        assertTrue(compacted.result.failedUrls.isEmpty())
        assertEquals(savedReceipt.attachmentId, compacted.attachmentId)

        val next = chat.evidence(2)
        assertEquals(urls.first(), next.subscriptions[firstId]?.feedUrl)
        val page = next.refreshFailures(reference = reference, offset = offset)
        val lastId = page.getValue("failedFeeds").jsonArray.single().jsonObject.string("feedId")
        assertEquals(urls.last(), next.currentSubscriptions()[lastId]?.feedUrl)
        assertFalse("nextOffset" in page)
        assertFalse("secret" in page.toString())
        assertFalse("secret" in next.snapshot(textLimit = 400).toString())
        assertEquals("INVALID_OFFSET", next.refreshFailures(reference, Int.MAX_VALUE).string("outcome"))
        assertEquals("FAILURES_UNAVAILABLE", next.refreshFailures("missing").string("outcome"))

        // Persist the compacted receipt and verify direct ID resolution + page-0 recovery from attachment.
        chat.replaceReceipt(turnId = 1, receipt = compacted)
        val afterCompact = chat.evidence(3)
        val operation = afterCompact.snapshot(textLimit = 400)
            .getValue("operations")
            .jsonArray
            .single()
            .jsonObject
        assertTrue(operation.getValue("failedFeeds").jsonArray.isEmpty())
        assertEquals("0", operation.string("nextOffset"))
        assertEquals(urls.first(), afterCompact.resolveSubscription(firstId)?.feedUrl)
        assertEquals(urls.last(), afterCompact.resolveSubscription(lastId)?.feedUrl)
        val restored = afterCompact.refreshFailures(reference = reference, offset = 0)
        assertEquals(
            firstId,
            restored.getValue("failedFeeds").jsonArray.first().jsonObject.string("feedId"),
        )
        assertEquals(offset, restored.string("nextOffset").toInt())
    }

    @Test
    fun cancelledChangedAndUnansweredPreviewsDoNotAuthorizeFurtherWrites() = runTest {
        val chat = Chat()
        val first = chat.evidence(1)
        val cancelled = first.previewRemoval(removal).string("reference")
        val changed = first.previewRemoval(removal).string("reference")
        val unanswered = chat.evidence(2).previewRemoval(removal).string("reference")
        chat.turns[2] = chat.turns.getValue(2).copy(status = AssistantTurnStatus.INTERRUPTED)
        val next = chat.evidence(3)
        assertEquals("CHOICE_UNAVAILABLE", next.choose(unanswered, true).string("outcome"))
        assertEquals("CANCELLED", next.choose(cancelled, false).string("outcome"))
        assertEquals("CHOICE_UNAVAILABLE", next.choose(cancelled, true).string("outcome"))
        assertTrue(chat.executed.isEmpty())
        chat.changed = true
        assertEquals("TARGET_CHANGED", next.choose(changed, true).string("outcome"))
        assertEquals("CHOICE_UNAVAILABLE", next.choose(changed, true).string("outcome"))
        assertEquals(1, chat.executed.size)
    }

    @Test
    fun failureKeepsAnOpaqueRecoveryReceipt() = runTest {
        val chat = Chat()
        val reply = chat.evidence(1).record("edit_feed") { error(privateUrl) }
        assertEquals("OUTCOME_UNKNOWN", reply.string("outcome"))
        assertFalse("secret" in reply.toString())
        val saved = chat.turns.getValue(1).content.allParts().single() as FeedManagementReceipt
        assertEquals(reply, saved.savedToolReceipt(turnId = 1, compact = false))
    }

    private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.content

    private inner class Chat : StubFeedRepository(), ConversationHistory {
        private val codec = ConversationRecordCodec(listOf(FeedManagementHistoryCodec, FeedHistoryCodec))
        private val id = Uuid.random()
        private val attachments = mutableMapOf<String, String>()
        val turns = mutableMapOf<Long, AssistantSessionTurn>()
        val executed = mutableListOf<FeedRemovalPreview>()
        var changed = false

        override suspend fun attachment(attachmentId: String): String? = attachments[attachmentId]

        override suspend fun turn(turnId: Long, allowCached: Boolean): AssistantSessionTurn? = turns[turnId]

        override suspend fun recentTurns(limit: Int, throughTurnId: Long): List<AssistantSessionTurn> =
            turns.values.filter { it.id <= throughTurnId }.sortedBy { it.id }.takeLast(limit)

        override suspend fun cardViewsByTurn(
            throughTurnId: Long,
            limit: Int,
            afterTurnId: Long,
        ): Map<Long, List<ConversationCardView>> = emptyMap()

        override suspend fun recentCapabilityTurns(
            capabilityId: String,
            beforeTurnId: Long,
            limit: Int,
        ): List<AssistantSessionTurn> = turns.values
            .filter { turn ->
                turn.id < beforeTurnId &&
                        turn.content.allParts().any { it.capabilityIdOrNull() == capabilityId }
            }
            .sortedBy { it.id }
            .takeLast(limit)

        fun replaceReceipt(turnId: Long, receipt: FeedManagementReceipt) {
            val turn = turns.getValue(turnId)
            val reply = AssistantReplyContent(
                parts = turn.content.parts(),
                kind = AssistantAnswerKind.RESULTS,
                text = "",
                savedResults = listOf(receipt),
            )
            turns[turnId] = turn.copy(content = codec.content(codec.content(reply)))
        }

        fun evidence(turn: Long, recentWindow: Int = Int.MAX_VALUE) = FeedManagementEvidence(
            feeds = { this },
            conversation = this,
            history = turns.values.filter { it.id < turn }.sortedBy { it.id }.takeLast(recentWindow),
            currentTurnId = turn,
            tools = ConversationToolTurn(conversationId = id) { slot, content, originId, updateOrigin ->
                if (originId != null) turns[originId] = updateOrigin(turns.getValue(originId))
                val previous = turns[turn]?.content
                val saved = previous.allParts().filterIsInstance<FeedManagementReceipt>()
                    .filterNot { it.toolSlot == slot }
                val reply = AssistantReplyContent(
                    parts = previous.parts(),
                    kind = AssistantAnswerKind.RESULTS,
                    text = "",
                    savedResults = saved + content,
                )
                TurnAttachments(reply).entries.forEach { (key, encode) ->
                    if (encode != null) attachments[key] = encode()
                }
                turns[turn] = AssistantSessionTurn(
                    id = turn,
                    question = "Request",
                    reply = "Clear seven articles in this subscription?",
                    content = codec.content(codec.content(reply)),
                    status = AssistantTurnStatus.COMPLETED,
                )
            },
        )

        override suspend fun previewRemoval(request: FeedRemovalRequest) = FeedRemovalPreview(
            request = request,
            targetName = "Show $privateUrl",
            feedCount = 1,
            articleCount = 7,
            protectedCount = 3,
            moveToGroupName = request.moveToGroupId?.let { "Destination https://ex.test/?token=secret&amp;x=1" },
            keep = request.keep,
            fingerprint = "secret",
        )

        override suspend fun executeRemoval(preview: FeedRemovalPreview): Boolean {
            executed += preview
            return !changed
        }
    }
}
