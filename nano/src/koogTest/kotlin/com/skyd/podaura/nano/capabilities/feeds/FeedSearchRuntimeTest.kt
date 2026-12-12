package com.skyd.podaura.nano.capabilities.feeds

import ai.koog.prompt.message.MessagePart
import com.skyd.podaura.api.model.bean.feed.FeedQuery
import com.skyd.podaura.api.model.bean.feed.FeedRecord
import com.skyd.podaura.api.model.repository.IFeedRepository
import com.skyd.podaura.nano.capabilities.articles.RecordingCatalog
import com.skyd.podaura.nano.capabilities.articles.model.repository.LocalArticleSearchRepository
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
import com.skyd.podaura.nano.model.repository.conversation.ConversationGeneration
import com.skyd.podaura.nano.runtime.*
import com.skyd.podaura.nano.runtime.testConnection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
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
        val script = HttpScript(feedCall(), chatCompletion(""), selection())
        val events = runtime(script, catalog, articles).run(AssistantTurnRequest("找一下我添加的音乐订阅"), com.skyd.podaura.nano.runtime.testConnection()).toList()
        assertEquals(AssistantRunEvent.Completed, events.last())
        assertTrue(articles.queries.isEmpty())
        assertEquals(1, catalog.queries.size)
        assertEquals(null, catalog.queries.single().withinFeedUrls)
        assertEquals(listOf("music"), catalog.queries.single().keywords)
        val content = events.filterIsInstance<AssistantRunEvent.ContentReady>().single().content as FeedSearchContent
        assertEquals("Music feed", content.feeds.single().feed.title)
        assertEquals(URL, content.feeds.single().feedUrl)
        assertEquals(400, content.feeds.single().feed.description.length)
        assertFalse(script.requests.toString().contains(URL))
        assertFalse(script.requests.toString().contains("private-token"))
        assertFalse(content.historySnapshot().payload.contains(URL))
        val tools = script.requests.first().getValue("tools").jsonArray
        assertEquals(setOf("search_articles", "lookup_article_field", "search_feeds"), tools.map {
            it.jsonObject.getValue("function").jsonObject.getValue("name").jsonPrimitive.content
        }.toSet())

        val followup = HttpScript(feedCall(), chatCompletion(""), selection())
        val spoken = "我找到了每周更新的音乐订阅。"
        val previous = AssistantSessionTurn(
            id = 1,
            question = "音乐订阅",
            reply = spoken,
            content = content,
            status = AssistantTurnStatus.COMPLETED,
        )
        val request = ConversationGeneration().request(
            turns = listOf(previous),
            question = "再看看刚才的订阅",
            context = AssistantContext.Empty,
        )
        assertEquals(spoken, request.history.single().reply)
        val next = runtime(followup, catalog).run(request, testConnection()).toList()
        assertEquals(AssistantRunEvent.Completed, next.last())
        assertTrue(followup.requests.first().toString().contains("Music feed"))
        assertFalse(followup.requests.toString().contains(URL))
    } }

    @Test
    fun bothCapabilitiesShareOneToolBudgetAndProduceSeparateCards() = runTest { withContext(Dispatchers.Default) {
        val feeds = Feeds()
        val articles = RecordingCatalog()
        val script = HttpScript(
            chatToolCalls("search_articles", "a" to "{}"),
            chatToolCalls("search_feeds", *(1..AssistantLimits.MODEL_CALLS).map { "feed-$it" to "{}" }.toTypedArray()),
            chatCompletion("""{"kind":"RESULTS","text":"","outputs":{"articles":{"articles":[{"articleId":"a","reason":"Matches"}]},"feeds":{"feeds":[{"feedId":"feed-1","reason":"Matches"}]}}}"""),
        )
        val events = runtime(script, feeds, articles).run(AssistantTurnRequest("查找文章和订阅"), com.skyd.podaura.nano.runtime.testConnection()).toList()
        assertEquals(AssistantRunEvent.Completed, events.last())
        assertEquals(1, articles.queries.size)
        assertEquals(AssistantLimits.MODEL_CALLS - 1, feeds.queries.size)
        val content = events.filterIsInstance<AssistantRunEvent.ContentReady>().single().content as AssistantReplyContent
        assertEquals(2, content.parts.size)
        assertFalse(content.historySnapshot().payload.contains(URL))
    } }

    @Test
    fun aQuestionCanShowAVerifiedFeedCardAfterAnInvalidReference() = runTest {
        withContext(Dispatchers.Default) {
            val kind = "CLARIFICATION"
            fun ask(id: String) = chatCompletion("""{"kind":"$kind","text":"Which feed?","outputs":{"feeds":{"feeds":[{"feedId":"$id"}]}}}""")
            val phantomArticleCard = chatCompletion("""{"kind":"$kind","text":"Unverified empty card","outputs":{"feeds":{"feeds":[{"feedId":"feed-1"}]},"articles":{"articles":[]}}}""")
            val script = HttpScript(feedCall(), ask("unknown"), phantomArticleCard, ask("feed-1"))
            val events = runtime(script, Feeds()).run(request = AssistantTurnRequest("Which one?"), connection = testConnection()).toList()
            assertEquals(AssistantRunEvent.Completed, events.last())
            val reply = events.filterIsInstance<AssistantRunEvent.ContentReady>().single().content as AssistantReplyContent
            assertEquals(AssistantAnswerKind.CLARIFICATION, reply.kind)
            assertEquals("Which feed?", reply.text)
            assertEquals("feed-1", (reply.parts.single() as FeedSearchContent).feeds.single().feed.feedId)
        }
    }

    @Test
    fun invalidCardIdsCanBeDroppedInFavorOfAPlainReply() = runTest { withContext(Dispatchers.Default) {
        val script = HttpScript(feedCall(), selection("not-found"), selection("also-invalid"), chatCompletion("Which feed?"))
        val events = runtime(script, Feeds()).run(request = AssistantTurnRequest("订阅"), connection = testConnection()).toList()
        assertEquals(AssistantRunEvent.Completed, events.last())
        val answer = events.filterIsInstance<AssistantRunEvent.ContentReady>().single().content as AssistantReplyContent
        assertTrue(answer.parts.isEmpty())
        assertEquals("Which feed?", answer.text)
    } }

    @Test
    fun emptySearchesAreNoMatchAndDatabaseFailuresRemainErrors() = runTest { withContext(Dispatchers.Default) {
        val emptyScript = HttpScript(chatToolCalls("search_feeds", "1" to "{}", "2" to "{}", "3" to "{}"),
            chatCompletion("""{"kind":"NO_MATCH","text":"","outputs":{"feeds":{"feeds":[]}}}"""))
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
    fun mutedFilterAndAppScopeCannotBeBroadened() = runTest {
        val feeds = Feeds()
        val tool = SearchFeedsTool(LocalFeedSearchRepository(feeds), listOf(URL))
        val query = FeedSearchQuery(keywords = listOf(" Music "), muted = true)
        assertNull(tool.admit(MessagePart.Tool.Call("1", "search_feeds", nanoJson.encodeToString(query))))
        tool.execute(query)
        assertEquals(listOf(URL), feeds.queries.single().withinFeedUrls)
        assertEquals(listOf("Music"), feeds.queries.single().keywords)
        assertNull(tool.admit(MessagePart.Tool.Call("2", "search_feeds", "{}")))
        tool.execute(FeedSearchQuery())
        assertEquals(listOf(URL), feeds.queries.last().withinFeedUrls)
        assertEquals(null, feeds.queries.last().muted)
    }

    @Test
    fun feedToolAlsoWorksThroughResponsesEndpoint() = runTest { withContext(Dispatchers.Default) {
        val script = HttpScript(
            responsesReply(responsesCall("f", name = "search_feeds")),
            responsesReply(responsesMessage("")),
            responsesReply(responsesMessage("""{"kind":"RESULTS","text":"","outputs":{"feeds":{"feeds":[{"feedId":"feed-1","reason":"Matches"}]}}}""")),
        )
        val runtime = KoogAssistantRuntime(testCapabilities(LocalArticleSearchRepository(RecordingCatalog()),
            LocalFeedSearchRepository(Feeds())), script::client)
        val events = runtime.run(AssistantTurnRequest("音乐订阅"), astra()).toList()
        assertEquals(AssistantRunEvent.Completed, events.last())
        assertTrue(script.paths.all { it == "/v1/responses" })
        assertFalse(script.requests.toString().contains(URL))
    } }

    private fun runtime(script: HttpScript, feeds: Feeds, articles: RecordingCatalog = RecordingCatalog()) =
        KoogAssistantRuntime(testCapabilities(LocalArticleSearchRepository(articles), LocalFeedSearchRepository(feeds)),
            script::client)

    private fun feedCall() = chatToolCalls("search_feeds", "f" to "{\"keywords\":[\"music\"]}")
    private fun selection(id: String = "feed-1") = chatCompletion(
        """{"kind":"RESULTS","text":"","outputs":{"feeds":{"feeds":[{"feedId":"$id","reason":"Music discussions"}]}}}"""
    )

    private class Feeds(val empty: Boolean = false, val fail: Boolean = false) : IFeedRepository {
        val queries = mutableListOf<FeedQuery>()
        override suspend fun query(query: FeedQuery): List<FeedRecord> {
            queries += query
            if (fail) error("private database failure")
            if (empty) return emptyList()
            return listOf(FeedRecord(URL, "Music feed",
                null, "<p>" + "Music description. ".repeat(100) + "</p>", null, query.muted ?: false))
        }
    }

    companion object { private const val URL = "https://example.test/feed?token=private-token" }
}
