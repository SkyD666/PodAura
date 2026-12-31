package com.skyd.podaura.nano.capabilities.articles

import ai.koog.prompt.message.MessagePart
import com.skyd.podaura.api.model.bean.article.ArticleQuery
import com.skyd.podaura.api.model.bean.article.ArticleRecord
import com.skyd.podaura.api.model.bean.article.ArticleSearchScope
import com.skyd.podaura.api.model.repository.IArticleRepository
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleSearchContent
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleSearchContext
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleSearchError
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleSearchLimits
import com.skyd.podaura.nano.capabilities.articles.model.bean.AssistantArticle
import com.skyd.podaura.nano.capabilities.articles.model.bean.RecommendedArticle
import com.skyd.podaura.nano.capabilities.articles.model.bean.ValidatedAssistantAnswer
import com.skyd.podaura.nano.capabilities.articles.model.repository.LocalArticleSearchRepository
import com.skyd.podaura.nano.core.AssistantAnswerKind
import com.skyd.podaura.nano.core.AssistantContext
import com.skyd.podaura.nano.core.AssistantProtocol
import com.skyd.podaura.nano.core.AssistantRunEvent
import com.skyd.podaura.nano.core.AssistantTurnRequest
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionTurn
import com.skyd.podaura.nano.model.bean.conversation.AssistantTurnStatus
import com.skyd.podaura.nano.model.repository.conversation.ConversationGeneration
import com.skyd.podaura.nano.runtime.HttpReply
import com.skyd.podaura.nano.runtime.HttpScript
import com.skyd.podaura.nano.runtime.KoogAssistantRuntime
import com.skyd.podaura.nano.runtime.NativeScript
import com.skyd.podaura.nano.runtime.astra
import com.skyd.podaura.nano.runtime.emptyFeedSource
import com.skyd.podaura.nano.runtime.gemini
import com.skyd.podaura.nano.runtime.responsesCall
import com.skyd.podaura.nano.runtime.responsesMessage
import com.skyd.podaura.nano.runtime.responsesReply
import com.skyd.podaura.nano.runtime.testCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class GetArticleDetailsToolTest {
    private val timeZone = TimeZone.UTC
    private val date = Instant.fromEpochMilliseconds(0).toLocalDateTime(timeZone).date.toString()

    @Test
    fun rejectsMalformedEmptyAndOversizedArgumentsBeforeQueryingStorage() = runTest {
        var queries = 0
        val source = LocalArticleSearchRepository(object : IArticleRepository {
            override suspend fun query(scope: ArticleSearchScope, query: ArticleQuery): List<ArticleRecord> {
                queries++
                return emptyList()
            }
        })
        val tool = GetArticleDetailsTool(source = source, scope = ArticleSearchScope.All, timeZone = timeZone)
        val invalidPayloads = listOf(
            "not json",
            "{}",
            """{"articleIds":[]}""",
            """{"articleIds":[" "]}""",
            """{"articleIds":["${"a".repeat(257)}"]}""",
            """{"articleIds":[${(1..21).joinToString { "\"id-$it\"" }}]}""",
            "{\"articleIds\":[\"${"a".repeat(17_000)}\"]}",
        )
        for (payload in invalidPayloads) {
            assertNotNull(tool.admit(MessagePart.Tool.Call("1", "get_article_details", payload)), payload)
        }
        assertNotNull(tool.admit(MessagePart.Tool.Call("2", "other_tool", """{"articleIds":["a"]}""")))
        assertNull(tool.admit(MessagePart.Tool.Call("3", "get_article_details", """{"articleIds":["a","b"]}""")))
        assertEquals(0, queries)
    }

    @Test
    fun readsBatchDetailsSanitizesHtmlAndUrlsAndEnforcesRestrictedScope() = runTest {
        val queries = mutableListOf<ArticleQuery>()
        val rows = mapOf(
            "a" to ArticleRecord(
                articleId = "a",
                title = "<b>Episode A</b>",
                sourceNickname = "<i>My Show</i> https://feed.test/rss?key=private-token",
                sourceTitle = "Unused publisher",
                dateMillis = 0L,
            ),
            "b" to ArticleRecord(
                articleId = "b",
                title = "**Episode B**",
                sourceTitle = "Publisher B",
                dateMillis = null,
            ),
            "outside" to ArticleRecord(
                articleId = "outside",
                title = "Secret outside scope",
                sourceTitle = "Secret feed",
                dateMillis = 0L,
            ),
        )
        val expectedScope = ArticleSearchScope.Restricted(articleIds = setOf("a", "b", "missing"))
        val source = LocalArticleSearchRepository(object : IArticleRepository {
            override suspend fun query(
                scope: ArticleSearchScope,
                query: ArticleQuery,
            ): List<ArticleRecord> {
                assertEquals(expectedScope, scope)
                queries += query
                return query.withinArticleIds.orEmpty().mapNotNull(rows::get)
            }
        })
        val tool = GetArticleDetailsTool(source = source, scope = expectedScope, timeZone = timeZone)
        val result = tool.execute(ArticleDetailsRequest(articleIds = listOf("a", "b", "missing", "outside", "a")))
        assertEquals(1, queries.size)
        assertEquals(listOf("a", "b", "missing"), queries.single().withinArticleIds)
        val items = result.getValue("articles").jsonArray.map { it.jsonObject }
        assertEquals(listOf("a", "b", "missing", "outside"), items.map { it.getValue("articleId").jsonPrimitive.content })

        val a = items[0]
        assertEquals("FOUND", a.getValue("status").jsonPrimitive.content)
        assertEquals("Episode A", a.getValue("title").jsonPrimitive.content)
        assertEquals("My Show [link]", a.getValue("source").jsonPrimitive.content)
        assertEquals(date, a.getValue("date").jsonPrimitive.content)
        assertFalse("private-token" in result.toString())

        val b = items[1]
        assertEquals("FOUND", b.getValue("status").jsonPrimitive.content)
        assertEquals("**Episode B**", b.getValue("title").jsonPrimitive.content)
        assertEquals("Publisher B", b.getValue("source").jsonPrimitive.content)
        assertFalse("date" in b)

        assertEquals("ARTICLE_UNAVAILABLE", items[2].getValue("status").jsonPrimitive.content)
        assertEquals("ARTICLE_UNAVAILABLE", items[3].getValue("status").jsonPrimitive.content)
        assertFalse("Secret outside scope" in result.toString())

        val compact = assertNotNull(tool.snapshot(textLimit = 0))
        assertEquals(4, compact.size)
    }

    @Test
    fun feedRestrictedScopeDelegatesAuthorizationToRepositoryAndMapsStorageFailure() = runTest {
        var shouldFail = false
        val expectedScope = ArticleSearchScope.Restricted(feedUrls = setOf("allowed-feed"))
        val source = LocalArticleSearchRepository(object : IArticleRepository {
            override suspend fun query(
                scope: ArticleSearchScope,
                query: ArticleQuery,
            ): List<ArticleRecord> {
                assertEquals(expectedScope, scope)
                if (shouldFail) error("private database path /tmp/secret.db")
                return listOf(ArticleRecord(articleId = "from-feed", title = "Allowed"))
            }
        })
        val tool = GetArticleDetailsTool(source = source, scope = expectedScope, timeZone = timeZone)
        val ok = tool.execute(ArticleDetailsRequest(articleIds = listOf("from-feed", "other")))
        val articles = ok.getValue("articles").jsonArray.map { it.jsonObject }
        assertEquals("FOUND", articles[0].getValue("status").jsonPrimitive.content)
        assertEquals("ARTICLE_UNAVAILABLE", articles[1].getValue("status").jsonPrimitive.content)

        shouldFail = true
        val script = HttpScript(
            responsesReply(
                responsesCall(
                    id = "details",
                    name = "get_article_details",
                    arguments = """{"articleIds":["from-feed"]}""",
                )
            ),
            responsesReply(responsesMessage("Could not read the database.")),
        )
        val events = withContext(Dispatchers.Default) {
            KoogAssistantRuntime(
                capabilities = testCapabilities(articles = source, feeds = emptyFeedSource()),
                httpClient = script::client,
            ).run(
                request = AssistantTurnRequest(
                    question = "What is the title?",
                    context = ArticleSearchContext(expectedScope),
                ),
                connection = astra(),
            ).toList()
        }
        assertEquals(AssistantRunEvent.Completed, events.last())
        val toolOutput = script.requests[1].toString()
        assertTrue(ArticleSearchError.LOCAL_SEARCH.name in toolOutput)
        assertFalse("/tmp/secret.db" in toolOutput)
    }

    @Test
    fun worksEndToEndOverGeminiAndPreservesLongTitlesWithDistinctEnds() = runTest {
        withContext(Dispatchers.Default) {
            val longTitle = "Prefix-" + "x".repeat(ArticleSearchLimits.TITLE_INPUT_CHARS) + "-DistinctEnd"
            val source = LocalArticleSearchRepository(object : IArticleRepository {
                override suspend fun query(scope: ArticleSearchScope, query: ArticleQuery) =
                    listOf(ArticleRecord(articleId = "b", title = longTitle, sourceTitle = "Fresh podcast", dateMillis = 0L))
            })
            val parts = """[{"functionCall":{"name":"get_article_details","args":{"articleIds":["b"]}}}]"""
            val script = NativeScript(
                protocol = AssistantProtocol.GEMINI_GENERATE_CONTENT,
                replies = listOf(
                    HttpReply(gemini(parts)),
                    HttpReply(gemini("""[{"text":"Fresh podcast"}]""")),
                ),
            )
            val runtime = KoogAssistantRuntime(
                capabilities = testCapabilities(articles = source, feeds = emptyFeedSource()),
                httpClient = script::client,
            )
            val events = runtime.run(
                request = AssistantTurnRequest("Which podcast is b from?"),
                connection = script.connection,
            ).toList()
            assertEquals(AssistantRunEvent.Completed, events.last())
            assertEquals("Fresh podcast", events.filterIsInstance<AssistantRunEvent.ReplyDelta>().joinToString("") { it.text })
            val declarations = script.requests.first().getValue("tools").jsonArray.single().jsonObject
                .getValue("functionDeclarations").jsonArray
            val declaration = declarations.map { it.jsonObject }
                .single { it["name"] == JsonPrimitive("get_article_details") }
            assertTrue("articleIds" in declaration.toString())
            val secondRequest = script.requests[1].toString()
            assertTrue("Prefix-" in secondRequest && "-DistinctEnd" in secondRequest)
            assertTrue("Fresh podcast" in secondRequest)
        }
    }

    @Test
    fun repeatedBatchFetchesBoundSnapshotSizeAndKeepMostRecentEntries() = runTest {
        val source = LocalArticleSearchRepository(object : IArticleRepository {
            override suspend fun query(scope: ArticleSearchScope, query: ArticleQuery): List<ArticleRecord> =
                query.withinArticleIds.orEmpty().map { ArticleRecord(articleId = it, title = "Title $it") }
        })
        val tool = GetArticleDetailsTool(source = source, scope = ArticleSearchScope.All, timeZone = timeZone)
        repeat(4) { batch ->
            val ids = List(ArticleSearchLimits.RECOMMENDATIONS) { idx -> "id-${batch * 20 + idx}" }
            tool.execute(ArticleDetailsRequest(articleIds = ids))
        }
        // Re-fetch id-20 so its recency moves to the end.
        tool.execute(ArticleDetailsRequest(articleIds = listOf("id-20")))

        val full = assertNotNull(tool.snapshot(textLimit = 400))
        assertEquals(ArticleSearchLimits.CANDIDATES, full.size)
        assertEquals("id-20", full.last().jsonObject.getValue("articleId").jsonPrimitive.content)

        val compact = assertNotNull(tool.snapshot(textLimit = 0))
        assertEquals(ArticleSearchLimits.RECOMMENDATIONS, compact.size)
        assertEquals("id-20", compact.last().jsonObject.getValue("articleId").jsonPrimitive.content)
        assertFalse(compact.any { it.jsonObject.getValue("articleId").jsonPrimitive.content == "id-0" })
    }

    @Test
    fun plainTextDetailsFollowUpPreservesPreviousArticleRecommendationsInLatestLocalSnapshot() = runTest {
        withContext(Dispatchers.Default) {
            val source = LocalArticleSearchRepository(object : IArticleRepository {
                override suspend fun query(scope: ArticleSearchScope, query: ArticleQuery) =
                    listOf(ArticleRecord(articleId = "b", title = "Second Episode", sourceTitle = "Pod B", dateMillis = 0L))
            })
            val firstCards = ArticleSearchContent.recommendations(
                ValidatedAssistantAnswer(
                    kind = AssistantAnswerKind.RESULTS,
                    text = "",
                    articles = listOf("a", "b").map { id ->
                        RecommendedArticle(
                            article = AssistantArticle(articleId = id, title = "Title $id", sourceName = "Pod", snippet = ""),
                            reason = "",
                        )
                    },
                )
            )
            val turn1 = AssistantSessionTurn(
                id = 1,
                question = "Find episodes",
                reply = "Here are 2 episodes.",
                content = firstCards,
                status = AssistantTurnStatus.COMPLETED,
            )
            val script = HttpScript(
                responsesReply(responsesCall(id = "d1", name = "get_article_details", arguments = """{"articleIds":["b"]}""")),
                responsesReply(responsesMessage("It is from Pod B.")),
            )
            val turn2Request = ConversationGeneration().request(
                turns = listOf(turn1),
                question = "Which podcast is #2 from?",
                context = AssistantContext.Empty,
            )
            val turn2Events = KoogAssistantRuntime(
                capabilities = testCapabilities(articles = source, feeds = emptyFeedSource()),
                httpClient = script::client,
            ).run(request = turn2Request, connection = astra()).toList()
            val turn2 = AssistantSessionTurn(
                id = 2,
                question = "Which podcast is #2 from?",
                reply = "It is from Pod B.",
                content = turn2Events.filterIsInstance<AssistantRunEvent.ContentReady>().single().content,
                status = AssistantTurnStatus.COMPLETED,
            )
            val turn3Request = ConversationGeneration().request(
                turns = listOf(turn1, turn2),
                question = "Download #2",
                context = AssistantContext.Empty,
            )
            val capability = checkNotNull(ArticleSearchCapability.create(source = source, request = turn3Request))
            assertEquals(listOf("a", "b"), capability.recentArticleIds)
        }
    }
}
