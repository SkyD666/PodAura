package com.skyd.podaura.nano.capabilities.feeds

import ai.koog.prompt.message.MessagePart
import com.skyd.podaura.api.model.bean.feed.FeedQuery
import com.skyd.podaura.api.model.bean.feed.FeedRecord
import com.skyd.podaura.api.model.repository.IFeedRepository
import com.skyd.podaura.nano.capabilities.articles.RecordingCatalog
import com.skyd.podaura.nano.capabilities.articles.model.repository.LocalArticleSearchRepository
import com.skyd.podaura.nano.capabilities.feeds.model.FeedHistoryCodec
import com.skyd.podaura.nano.capabilities.feeds.model.bean.FeedSearchContent
import com.skyd.podaura.nano.capabilities.feeds.model.bean.FeedSearchError
import com.skyd.podaura.nano.capabilities.feeds.model.bean.FeedSearchQuery
import com.skyd.podaura.nano.capabilities.feeds.model.repository.LocalFeedSearchRepository
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantContext
import com.skyd.podaura.nano.core.AssistantAnswerKind
import com.skyd.podaura.nano.core.AssistantRunEvent
import com.skyd.podaura.nano.core.AssistantTurnRequest
import com.skyd.podaura.nano.model.bean.AssistantReplyContent
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionTurn
import com.skyd.podaura.nano.model.bean.conversation.AssistantTurnStatus
import com.skyd.podaura.nano.model.db.ConversationRecordCodec
import com.skyd.podaura.nano.model.repository.conversation.ConversationGeneration
import com.skyd.podaura.nano.runtime.*
import com.skyd.podaura.nano.runtime.testConnection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class FeedSearchRuntimeTest {
    @Test
    fun displaysTheSearchSnapshotWithoutSendingSubscriptionUrls() = runTest { withContext(Dispatchers.Default) {
        val catalog = Feeds()
        val articles = RecordingCatalog()
        val script = HttpScript(feedCall(), showFeedCardsCall("show-1"), chatCompletion(""))
        val events = runtime(script, catalog, articles).run(AssistantTurnRequest("找一下我添加的音乐订阅"), com.skyd.podaura.nano.runtime.testConnection()).toList()
        assertEquals(AssistantRunEvent.Completed, events.last())
        assertTrue(articles.queries.isEmpty())
        assertEquals(1, catalog.queries.size)
        assertEquals(null, catalog.queries.single().withinFeedUrls)
        assertEquals(listOf("music"), catalog.queries.single().keywords)
        val content = events.filterIsInstance<AssistantRunEvent.ContentReady>().single().content as FeedSearchContent
        val card = content.feeds.single()
        assertEquals(TITLE, card.feed.title)
        assertEquals(URL, card.feedUrl)
        assertTrue(card.feed.description.startsWith(DESCRIPTION))
        val tool = script.requests[1].getValue("messages").jsonArray.map { it.jsonObject }
            .single { it["role"]?.jsonPrimitive?.content == "tool" }
        val result = nanoJson.parseToJsonElement(tool.getValue("content").jsonPrimitive.content)
            .jsonObject.getValue("feeds").jsonArray.single().jsonObject
        assertEquals(400, result.getValue("description").jsonPrimitive.content.length)
        assertFalse("settings" in result)
        fun assertModelText(messages: String) {
            assertTrue("Music feed [link] 周一更新" in messages)
            assertTrue("节目单 [link] 本周访谈 [link] 周五更新 [link] 附录" in messages)
            assertFalse("hidden-title" in messages)
            assertFalse("hidden-text" in messages)
        }
        assertModelText(script.requests[1].getValue("messages").toString())
        assertFalse("metadata.test" in script.requests.toString())
        assertFalse(script.requests.toString().contains(URL))
        assertFalse(script.requests.toString().contains("private-token"))
        assertFalse(content.historySnapshot().payload.contains(URL))
        val tools = script.requests.first().getValue("tools").jsonArray
        assertEquals(
            setOf("search_articles", "get_article_details", "show_article_cards", "search_feeds", "show_feed_cards"),
            tools.map { it.jsonObject.getValue("function").jsonObject.getValue("name").jsonPrimitive.content }.toSet(),
        )

        val followup = HttpScript(feedCall(), showFeedCardsCall("show-2"), chatCompletion(""))
        val spoken = "我找到了每周更新的音乐订阅。"
        val request = ConversationGeneration().request(
            turns = listOf(restore(content, spoken)),
            question = "再看看刚才的订阅",
            context = AssistantContext.Empty,
        )
        assertEquals(spoken, request.history.single().reply)
        val next = runtime(followup, catalog).run(request, testConnection()).toList()
        assertEquals(AssistantRunEvent.Completed, next.last())
        assertModelText(followup.requests.first().getValue("messages").toString())
        assertFalse("metadata.test" in followup.requests.toString())
        assertFalse(followup.requests.toString().contains(URL))
    } }

    @Test
    fun longSignedLinksStayOnCardsButDoNotDisplaceTheTurnFromPromptHistory() = runTest {
        withContext(Dispatchers.Default) {
            val signed = "https://signed.test/media?expires=1893456000&signature=" + "aB09Xy7k".repeat(224)
            val title = "Music $signed 每周更新"
            val description = "$signed 本期访谈"
            val catalog = object : StubFeedRepository() {
                override suspend fun query(query: FeedQuery) = List(20) { index ->
                    FeedRecord(
                        url = "$URL&index=$index",
                        title = title,
                        nickname = null,
                        description = if (index == 19) "Music ".repeat(100) else description,
                        customDescription = null,
                        muted = false,
                    )
                }
            }
            val cards = (1..20).joinToString { """{"feedId":"feed-$it"}""" }
            val script = HttpScript(
                feedCall(),
                chatToolCalls("show_feed_cards", "show" to """{"feeds":[$cards]}"""),
                chatCompletion(""),
            )
            val events = runtime(script, catalog)
                .run(request = AssistantTurnRequest("音乐订阅"), connection = testConnection()).toList()
            assertEquals(AssistantRunEvent.Completed, events.last())
            val content = events.filterIsInstance<AssistantRunEvent.ContentReady>().single().content as FeedSearchContent
            assertEquals(title, content.feeds.first().feed.title)
            assertEquals(description, content.feeds.first().feed.description)
            assertEquals(400, content.feeds.last().feed.description.length)
            assertTrue(content.retainedBytes > AssistantLimits.PROMPT_BYTES)

            val request = ConversationGeneration().request(
                turns = listOf(restore(content, "找到了这些音乐订阅。")),
                question = "刚才的节目多久更新一次？",
                context = AssistantContext.Empty,
            )
            fun assertRedacted(text: String) {
                assertTrue("Music [link] 每周更新" in text)
                assertTrue("[link] 本期访谈" in text)
                assertFalse("signed.test" in text)
            }
            assertRedacted(script.requests[1].getValue("messages").toString())
            assertRedacted(assertNotNull(request.history.single().content).payload)
            val followup = HttpScript(chatCompletion("每周更新。"))
            val next = runtime(followup, catalog).run(request = request, connection = testConnection()).toList()
            assertEquals(AssistantRunEvent.Completed, next.last())
            assertRedacted(followup.requests.first().getValue("messages").toString())
        }
    }

    @Test
    fun bothCapabilitiesShareOneToolBudgetAndProduceSeparateCards() = runTest { withContext(Dispatchers.Default) {
        val feeds = Feeds()
        val articles = RecordingCatalog()
        val script = HttpScript(
            chatToolCalls("search_articles", "a" to "{}"),
            chatToolCalls("search_feeds", "f" to "{}"),
            chatToolCalls("show_article_cards", "sa" to """{"articles":[{"articleId":"a","reason":"Matches"}]}"""),
            chatToolCalls("show_feed_cards", "sf" to """{"feeds":[{"feedId":"feed-1","reason":"Matches"}]}"""),
            chatCompletion("Found both."),
        )
        val events = runtime(script, feeds, articles).run(AssistantTurnRequest("查找文章和订阅"), com.skyd.podaura.nano.runtime.testConnection()).toList()
        assertEquals(AssistantRunEvent.Completed, events.last())
        assertEquals(1, articles.queries.size)
        assertEquals(1, feeds.queries.size)
        val content = events.filterIsInstance<AssistantRunEvent.ContentReady>().single().content as AssistantReplyContent
        assertEquals(2, content.parts.size)
        assertFalse(content.historySnapshot().payload.contains(URL))

        // Shared budget across search_articles and search_feeds caps total calls at MODEL_CALLS.
        val budgetedFeeds = Feeds()
        val budgetedArticles = RecordingCatalog()
        val budgetScript = HttpScript(
            chatToolCalls("search_articles", "a" to "{}"),
            chatToolCalls("search_feeds", *(1..AssistantLimits.MODEL_CALLS).map { "feed-$it" to "{}" }.toTypedArray()),
            chatCompletion("Done."),
        )
        val budgetEvents = runtime(budgetScript, budgetedFeeds, budgetedArticles)
            .run(AssistantTurnRequest("查找文章和订阅"), testConnection()).toList()
        assertEquals(AssistantRunEvent.Completed, budgetEvents.last())
        assertEquals(1, budgetedArticles.queries.size)
        assertEquals(AssistantLimits.MODEL_CALLS - 1, budgetedFeeds.queries.size)
    } }

    @Test
    fun aQuestionCanShowAVerifiedFeedCardAfterAnInvalidReference() = runTest {
        withContext(Dispatchers.Default) {
            val script = HttpScript(
                feedCall(),
                showFeedCardsCall("bad-feed", "unknown"),
                chatToolCalls("show_article_cards", "phantom-article" to """{"articles":[]}"""),
                showFeedCardsCall("ok-feed", "feed-1"),
                chatCompletion("Which feed?"),
            )
            val events = runtime(script, Feeds()).run(request = AssistantTurnRequest("Which one?"), connection = testConnection()).toList()
            assertEquals(AssistantRunEvent.Completed, events.last())
            assertTrue("UNKNOWN_FEED_ID" in script.requests[2].toString())
            assertTrue("SEARCH_REQUIRED" in script.requests[3].toString())
            assertEquals("Which feed?", events.filterIsInstance<AssistantRunEvent.ReplyDelta>().joinToString("") { it.text })
            val feedCard = events.filterIsInstance<AssistantRunEvent.ContentReady>().single().content as FeedSearchContent
            assertEquals("feed-1", feedCard.feeds.single().feed.feedId)
        }
    }

    @Test
    fun invalidCardIdsCanBeDroppedInFavorOfAPlainReply() = runTest { withContext(Dispatchers.Default) {
        val script = HttpScript(
            feedCall(),
            showFeedCardsCall("bad-1", "not-found"),
            showFeedCardsCall("bad-2", "also-invalid"),
            chatCompletion("Which feed?"),
        )
        val events = runtime(script, Feeds()).run(request = AssistantTurnRequest("订阅"), connection = testConnection()).toList()
        assertEquals(AssistantRunEvent.Completed, events.last())
        val answer = events.filterIsInstance<AssistantRunEvent.ContentReady>().single().content as AssistantReplyContent
        assertTrue(answer.parts.isEmpty())
        assertEquals("Which feed?", answer.text)
    } }

    @Test
    fun emptySearchesAreNoMatchAndDatabaseFailuresRemainErrors() = runTest { withContext(Dispatchers.Default) {
        val emptyScript = HttpScript(
            chatToolCalls("search_feeds", "1" to "{}", "2" to "{}", "3" to "{}"),
            chatToolCalls("show_feed_cards", "show" to """{"feeds":[]}"""),
            chatCompletion(""),
        )
        val events = runtime(emptyScript, Feeds(empty = true)).run(AssistantTurnRequest("订阅"), com.skyd.podaura.nano.runtime.testConnection()).toList()
        assertEquals(AssistantRunEvent.Completed, events.last())
        val empty = events.filterIsInstance<AssistantRunEvent.ContentReady>().single().content as FeedSearchContent
        assertFalse(empty.hadCandidates)
        assertTrue(empty.feeds.isEmpty())

        val failureScript = HttpScript(feedCall(), chatCompletion("读取订阅失败。"))
        val failed = runtime(failureScript, Feeds(fail = true))
            .run(AssistantTurnRequest("订阅"), com.skyd.podaura.nano.runtime.testConnection()).toList()
        assertTrue(FeedSearchError.LOCAL_SEARCH.name in failureScript.requests.last().toString())
        assertEquals(AssistantRunEvent.Completed, failed.last())

        val tooMany = (1..21).joinToString { """{"feedId":"feed-$it"}""" }
        val longReason = "r".repeat(121)
        val boundsScript = HttpScript(
            chatToolCalls("show_feed_cards", "before-search" to """{"feeds":[]}"""),
            feedCall(),
            chatToolCalls(
                "show_feed_cards",
                "malformed" to "{",
                "too-many" to """{"feeds":[$tooMany]}""",
                "long-reason" to """{"feeds":[{"feedId":"feed-1","reason":"$longReason"}]}""",
            ),
            chatCompletion("Done."),
        )
        val boundsEvents = runtime(boundsScript, Feeds())
            .run(AssistantTurnRequest("订阅"), testConnection()).toList()
        assertEquals(AssistantRunEvent.Completed, boundsEvents.last())
        assertTrue("SEARCH_REQUIRED" in boundsScript.requests[1].toString())
        val lastPrompt = boundsScript.requests[3].toString()
        assertTrue("INVALID_ARGUMENT" in lastPrompt)
        assertTrue("TOO_MANY_ITEMS" in lastPrompt)
        assertTrue("REASON_TOO_LONG" in lastPrompt)
    } }

    @Test
    fun malformedArgumentsCountBeforeDecodeAndNeverReadTheDatabase() = runTest { withContext(Dispatchers.Default) {
        val feeds = Feeds()
        val calls = (1..AssistantLimits.MODEL_CALLS).map { it.toString() to """{"limit":"invalid"}""" } + ("excess" to "{}")
        val script = HttpScript(chatToolCalls("search_feeds", *calls.toTypedArray()), chatCompletion("未能完成查询。"))
        val events = runtime(script, feeds).run(AssistantTurnRequest("订阅"), com.skyd.podaura.nano.runtime.testConnection()).toList()
        assertEquals(AssistantRunEvent.Completed, events.last())
        assertEquals(2, script.requests.size)
        assertTrue(feeds.queries.isEmpty())
    } }

    @Test
    fun mutedFilterAndOptionalSettingsAreRespected() = runTest {
        val feeds = Feeds()
        val tool = SearchFeedsTool(LocalFeedSearchRepository(feeds))
        val query = FeedSearchQuery(keywords = listOf(" Music "), muted = true)
        assertNull(tool.admit(MessagePart.Tool.Call("1", "search_feeds", nanoJson.encodeToString(query))))
        val defaultReply = tool.execute(query).toString()
        assertFalse("notificationsEnabled" in defaultReply)
        assertEquals(listOf("Music"), feeds.queries.single().keywords)
        assertEquals(true, feeds.queries.single().muted)
        val detailed = FeedSearchQuery(includeSettings = true)
        assertNull(tool.admit(MessagePart.Tool.Call("2", "search_feeds", nanoJson.encodeToString(detailed))))
        val detailedReply = tool.execute(detailed).toString()
        assertTrue("notificationsEnabled" in detailedReply)
        assertEquals(null, feeds.queries.last().muted)
    }

    @Test
    fun feedToolAlsoWorksThroughResponsesEndpoint() = runTest { withContext(Dispatchers.Default) {
        val script = HttpScript(
            responsesReply(responsesCall("f", name = "search_feeds")),
            responsesReply(responsesCall("s", """{"feeds":[{"feedId":"feed-1","reason":"Matches"}]}""", "show_feed_cards")),
            responsesReply(responsesMessage("Found your music feed.")),
        )
        val runtime = KoogAssistantRuntime(testCapabilities(LocalArticleSearchRepository(RecordingCatalog()),
            LocalFeedSearchRepository(Feeds())), script::client)
        val events = runtime.run(AssistantTurnRequest("音乐订阅"), astra()).toList()
        assertEquals(AssistantRunEvent.Completed, events.last())
        assertTrue(script.paths.all { it == "/v1/responses" })
        assertFalse(script.requests.toString().contains(URL))
        val content = events.filterIsInstance<AssistantRunEvent.ContentReady>().single().content as FeedSearchContent
        assertEquals("feed-1", content.feeds.single().feed.feedId)
    } }

    private fun restore(content: FeedSearchContent, reply: String): AssistantSessionTurn {
        val previous = AssistantSessionTurn(
            id = 1,
            question = "音乐订阅",
            reply = reply,
            content = content,
            status = AssistantTurnStatus.COMPLETED,
        )
        val codec = ConversationRecordCodec(listOf(FeedHistoryCodec))
        val restored = codec.decode(codec.encode(id = Uuid.random(), value = previous))
        assertEquals(content, restored.content)
        return restored
    }

    private fun runtime(script: HttpScript, feeds: IFeedRepository, articles: RecordingCatalog = RecordingCatalog()) =
        KoogAssistantRuntime(testCapabilities(LocalArticleSearchRepository(articles), LocalFeedSearchRepository(feeds)),
            script::client)

    private fun feedCall() = chatToolCalls("search_feeds", "f" to "{\"keywords\":[\"music\"]}")
    private fun showFeedCardsCall(callId: String, id: String = "feed-1") = chatToolCalls(
        "show_feed_cards",
        callId to """{"feeds":[{"feedId":"$id","reason":"Music discussions"}]}""",
    )

    private class Feeds(val empty: Boolean = false, val fail: Boolean = false) : StubFeedRepository() {
        val queries = mutableListOf<FeedQuery>()
        override suspend fun query(query: FeedQuery): List<FeedRecord> {
            queries += query
            if (fail) error("private database failure")
            if (empty) return emptyList()
            return listOf(
                FeedRecord(
                    url = URL,
                    title = TITLE,
                    nickname = null,
                    description = "<p>$DESCRIPTION " + "Music description. ".repeat(100) + "</p>",
                    customDescription = null,
                    muted = query.muted ?: false,
                )
            )
        }
    }

    companion object {
        private const val URL = "https://example.test/feed?token=private-token"
        private const val TITLE = "Music feed https://metadata.test/节目（新版）/rss?token=前缀，hidden-title 周一更新"
        private const val DESCRIPTION = "节目单 http://metadata.test/播客，特辑?token=前缀。hidden-text 本周访谈 " +
                "https://metadata.test/news 周五更新 https://metadata.test/archive 附录"
    }
}
