package com.skyd.podaura.nano.capabilities.articles

import com.skyd.podaura.api.model.bean.article.ArticleQuery
import com.skyd.podaura.api.model.bean.article.ArticleRecord
import com.skyd.podaura.api.model.bean.article.ArticleSearchScope
import com.skyd.podaura.api.model.repository.IArticleRepository
import com.skyd.podaura.nano.capabilities.articles.model.ArticleHistoryCodec
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleReference
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleReferences
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleSearchContent
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleSearchLimits
import com.skyd.podaura.nano.capabilities.articles.model.repository.LocalArticleSearchRepository
import com.skyd.podaura.nano.runtime.emptyFeedSource
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantHistoryTurn
import com.skyd.podaura.nano.core.AssistantRunEvent
import com.skyd.podaura.nano.core.AssistantTurnRequest
import com.skyd.podaura.nano.runtime.ENCRYPTED
import com.skyd.podaura.nano.runtime.HttpReply
import com.skyd.podaura.nano.runtime.HttpScript
import com.skyd.podaura.nano.runtime.testCapabilities
import com.skyd.podaura.nano.runtime.KoogAssistantRuntime
import com.skyd.podaura.nano.runtime.SseMockEngine
import com.skyd.podaura.nano.runtime.TEST_KEY
import com.skyd.podaura.nano.runtime.astra
import com.skyd.podaura.nano.runtime.nanoJson
import com.skyd.podaura.nano.runtime.responsesCall
import com.skyd.podaura.nano.runtime.responsesMessage as message
import com.skyd.podaura.nano.runtime.responsesObject as responseObject
import com.skyd.podaura.nano.runtime.responsesReasoning as reasoning
import com.skyd.podaura.nano.runtime.responsesReply as response
import com.skyd.podaura.nano.core.AssistantReasoningEffort
import com.skyd.podaura.nano.core.AssistantConnection
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

class ArticleSearchResponsesTest {
    @Test
    fun identityQuestionsAcceptBothPlainAndStructuredAnswers() = runTest {
        withContext(Dispatchers.Default) {
            val introduction = "我是 Nano，PodAura 的播客助手。"
            val reply = response(message("""{"kind":"UNSUPPORTED","text":"$introduction","outputs":{}}"""))
            for (answer in listOf(response(message(introduction)), reply)) {
                val script = HttpScript(answer)
                val catalog = RecordingCatalog()
                val events = script.assistant(catalog)
                    .run(request = AssistantTurnRequest("你是谁？"), connection = astra()).toList()

                assertEquals(1, script.requests.size)
                assertTrue(catalog.queries.isEmpty())
                for (request in script.requests) {
                    assertTrue("You are Nano," in request.developerInstructions())
                }
                assertEquals(listOf(AssistantRunEvent.ReplyDelta(introduction)), events.filterIsInstance<AssistantRunEvent.ReplyDelta>())
                assertEquals(AssistantRunEvent.Completed, events.last())
            }
        }
    }

    @Test
    fun responsesReturnsTheFirstClarificationWithoutPublishingReasoning() = runTest {
        withContext(Dispatchers.Default) {
            val reply = """{"kind":"CLARIFICATION","text":"Which topic?","outputs":{}}"""
            val script = HttpScript(response(reasoning(), message(reply)))
            val events = script.assistant(RecordingCatalog())
                .run(request = AssistantTurnRequest("Find articles"), connection = astra()).toList()

            assertEquals(listOf("/v1/responses"), script.paths)
            assertEquals(listOf(AssistantRunEvent.ReplyDelta("Which topic?")), events.filterIsInstance<AssistantRunEvent.ReplyDelta>())
            assertEquals(AssistantRunEvent.Completed, events.last())
        }
    }

    @Test
    fun aClarificationAfterSearchingUsesTheCheckedTextWithoutAnotherRequest() = runTest {
        withContext(Dispatchers.Default) {
            val clarification = """{"kind":"CLARIFICATION","text":"Which subscription?","outputs":{}}"""
            val script = HttpScript(response(call("s1")), response(message("")), response(message(clarification)))
            val events = script.assistant(RecordingCatalog())
                .run(request = AssistantTurnRequest("Find articles"), connection = astra()).toList()
            assertEquals(3, script.requests.size)
            assertEquals(listOf(AssistantRunEvent.ReplyDelta("Which subscription?")), events.filterIsInstance<AssistantRunEvent.ReplyDelta>())
            assertEquals(AssistantRunEvent.Completed, events.last())
        }
    }

    @Test
    fun sourceLinksStayOnLocalCardsAcrossSearchLookupAndHistory() = runTest {
        withContext(Dispatchers.Default) {
            val link = "https://feed.test/rss?key=private-token&amp;lang=zh"
            val article = ArticleRecord(
                articleId = "a",
                title = "An episode",
                sourceNickname = "<b>My show</b> $link",
                sourceTitle = "Publisher $link",
                content = "Notes at https://notes.test/episode",
            )
            val source = LocalArticleSearchRepository(object : IArticleRepository {
                override suspend fun query(scope: ArticleSearchScope, query: ArticleQuery) =
                    listOf(if (query.withinArticleIds == null) article else article.copy(sourceNickname = null))
            })
            val lookup = responsesCall(
                id = "source",
                name = "lookup_article_field",
                arguments = """{"articleId":"a","articleField":"SOURCE"}""",
            )
            val script = HttpScript(response(call("search")), response(lookup), selection(), response(message("Done")))
            val runtime = KoogAssistantRuntime(
                capabilities = testCapabilities(articles = source, feeds = emptyFeedSource()),
                httpClient = script::client,
            )
            val question = "Find an episode from https://user.test/show"
            val events = runtime.run(request = AssistantTurnRequest(question), connection = astra()).toList()
            assertEquals(AssistantRunEvent.Completed, events.last())
            assertTrue("My show" in script.requests[1].toString())
            assertTrue("Publisher" in script.requests[2].toString())
            assertTrue("https://notes.test/episode" in script.requests[1].toString())
            val card = events.filterIsInstance<AssistantRunEvent.ContentReady>().single().content
            val stored = assertNotNull(ArticleHistoryCodec.encodeContent(card))
            val restored = assertIs<ArticleSearchContent>(ArticleHistoryCodec.decodeContent(stored))
            val localName = assertNotNull(restored.answer).articles.single().article.sourceName
            assertEquals("My show https://feed.test/rss?key=private-token&lang=zh", localName)

            val previous = AssistantHistoryTurn(question = question, reply = "", content = restored.historySnapshot())
            val followUp = AssistantTurnRequest(question = "Tell me more", history = listOf(previous))
            val next = runtime.run(request = followUp, connection = astra()).toList()
            assertEquals(AssistantRunEvent.Completed, next.last())
            val replay = script.requests.last().toString()
            assertTrue("My show" in replay)
            assertTrue("https://user.test/show" in replay)
            assertFalse("private-token" in script.requests.toString())
        }
    }

    @Test
    fun compactPromptKeepsCandidatesAndTheLookupAvailable() = runTest {
        withContext(Dispatchers.Default) {
            val batches = (1..3).associate { batch ->
                batch.toString() to List(ArticleSearchLimits.SEARCH_RESULTS) { index ->
                    ArticleRecord(
                        articleId = "new-$batch-$index",
                        title = "候".repeat(200),
                        sourceTitle = "源".repeat(20) + " https://feed.test?token=private-token",
                    )
                }
            }
            val source = LocalArticleSearchRepository(object : IArticleRepository {
                override suspend fun query(scope: ArticleSearchScope, query: ArticleQuery): List<ArticleRecord> {
                    val ids = query.withinArticleIds ?: return batches.getValue(query.keywords.single())
                    return batches.values.flatten().filter { it.articleId in ids }.take(query.limit)
                }
            })
            val previous = ArticleReferences(
                items = List(ArticleSearchLimits.RECOMMENDATIONS) { index ->
                    ArticleReference(id = "old-$index", title = "旧".repeat(200))
                }
            )
            val calls = batches.keys.map { batch -> call(id = "s$batch", arguments = """{"keywords":["$batch"]}""") }
            val script = HttpScript(response(*calls.toTypedArray()), selection(id = "new-1-0"))
            val runtime = KoogAssistantRuntime(
                capabilities = testCapabilities(articles = source, feeds = emptyFeedSource()),
                httpClient = script::client,
            )
            val events = runtime.run(
                request = AssistantTurnRequest(
                    question = "Find more articles",
                    latestLocalSnapshot = previous.historySnapshot(),
                ),
                connection = astra(),
            ).toList()

            assertEquals(AssistantRunEvent.Completed, events.last(), "requests: ${script.paths}")
            assertEquals(2, script.requests.size)

            val tools = articleSnapshot(script.requests.first())
            val ranking = articleSnapshot(script.requests[1])
            assertFalse("private-token" in ranking.toString())
            assertEquals(ArticleSearchLimits.RECOMMENDATIONS, tools.getValue("lookup").jsonObject.getValue("items").jsonArray.size)
            assertTrue("lookup" in ranking)
            assertEquals(ArticleSearchLimits.CANDIDATES, ranking.getValue("candidates").jsonArray.size)
        }
    }

    @Test
    fun officialAstraPreservesToolExchangeAndFinalCardText() =
        verifyToolExchangeAndCard(astra())

    @Test
    fun officialTerraPreservesToolExchangeAndFinalCardText() =
        verifyToolExchangeAndCard(
            AssistantConnection(
                baseUrl = "https://api.openai.com/v1/",
                modelId = "gpt-6.1-terra",
                apiKey = TEST_KEY,
                reasoningEffort = AssistantReasoningEffort.MAX,
            )
        )

    private fun verifyToolExchangeAndCard(connection: AssistantConnection) = runTest {
        withContext(Dispatchers.Default) {
            val explanation = """{"kind":"CLARIFICATION","text":"Which topic?","outputs":{}}"""
            val original = listOf(reasoning(), message(text = explanation, phase = "commentary"), call("s1"))
            val finalText = "Found one."
            val script = HttpScript(response(*original.toTypedArray()), response(message("")),
                selection(text = finalText))
            val catalog = RecordingCatalog()
            val events = script.assistant(catalog = catalog)
                .run(AssistantTurnRequest("Find articles"), connection).toList()
            assertEquals(AssistantRunEvent.Completed, events.last())
            assertEquals(3, script.requests.size)
            assertTrue(script.paths.all { it == "/v1/responses" })
            script.requests.forEach {
                assertEquals(JsonPrimitive(connection.modelId), it["model"])
                assertEquals(JsonPrimitive(false), it["store"])
                assertTrue("You are Nano," in it.developerInstructions())
                assertEquals(connection.reasoningEffort!!.id, it["reasoning"]!!.jsonObject["effort"]!!.jsonPrimitive.content)
                assertTrue("reasoning.encrypted_content" in it["include"].toString())
                assertFalse(it.containsKey("temperature") || it.containsKey("top_p") || it.containsKey("previous_response_id"))
                (it["tools"] as? JsonArray)?.forEach { tool -> assertEquals(JsonPrimitive(false), tool.jsonObject["strict"]) }
            }
            val secondInput = script.requests[1]["input"]!!.jsonArray
            val replayStart = secondInput.indexOfFirst { (it as? JsonObject)?.get("id") == JsonPrimitive("rs-test") }
            assertEquals(original, secondInput.subList(replayStart, replayStart + original.size))
            assertTrue(secondInput.any { (it as? JsonObject)?.get("type") == JsonPrimitive("function_call_output") &&
                it["call_id"] == JsonPrimitive("s1") })
            script.requests.drop(2).forEach { assertFalse(it.toString().contains(ENCRYPTED)) }
            val selectionInput = script.requests[2].getValue("input").jsonArray.map { it.jsonObject }
            assertTrue(script.requests[2].getValue("tools").jsonArray.isNotEmpty())
            assertTrue(selectionInput.any { "App capability snapshots" in it.toString() })
            assertFalse(events.toString().contains(ENCRYPTED) || events.toString().contains("hidden reasoning"))
            assertEquals("Found one.", events.filterIsInstance<AssistantRunEvent.ReplyDelta>().joinToString("") { it.text })
            assertEquals(1, catalog.queries.size)
        }
    }

    @Test
    fun rawMalformedArgumentsConsumeTheSameToolBudgetBeforeParsing() = runTest {
        withContext(Dispatchers.Default) {
            val calls = (1..AssistantLimits.MODEL_CALLS - 2).map { call("bad-$it", "not JSON") } +
                    listOf(call("good"), call("last"), call("excess"))
            val script = HttpScript(response(*calls.toTypedArray()), selection())
            val catalog = RecordingCatalog()
            val events = script.assistant(catalog).run(AssistantTurnRequest("Find articles"), com.skyd.podaura.nano.runtime.astra()).toList()
            assertEquals(AssistantRunEvent.Completed, events.last())
            assertEquals(2, catalog.queries.size)
            assertEquals(2, script.requests.size)
        }
    }

    @Test
    fun incompleteOrFailedNonstreamResponsesNeverExecuteTools() = runTest {
        withContext(Dispatchers.Default) {
            val valid = responseObject(call("1"))
            val invalid = listOf(
                valid + ("status" to JsonPrimitive("incomplete")),
                valid + ("status" to JsonPrimitive("failed")),
                valid + ("error" to buildJsonObject { put("code", "server_error"); put("message", TEST_KEY) }),
                valid + ("incomplete_details" to buildJsonObject { put("reason", "max_output_tokens") }),
            )
            invalid.forEach { body ->
                val catalog = RecordingCatalog()
                val script = HttpScript(HttpReply(JsonObject(body).toString()), response(message("Unable to verify.")))
                val events = script.assistant(catalog).run(AssistantTurnRequest("Find articles"), com.skyd.podaura.nano.runtime.astra()).toList()
                assertEquals(AssistantRunEvent.Completed, events.last())
                assertTrue(catalog.queries.isEmpty())
                assertEquals(2, script.requests.size)
                assertFalse(events.toString().contains(TEST_KEY))
            }
        }
    }

    @Test
    fun replayedProviderOutputCannotBypassTheWireBudget() = runTest {
        withContext(Dispatchers.Default) {
            // SDK conversion omits this field; exact item replay must still respect the byte limit.
            val large = JsonObject(call("1") + ("provider_metadata" to JsonPrimitive("x".repeat(65_536))))
            val script = HttpScript(response(large), selection())
            val catalog = RecordingCatalog()
            val events = script.assistant(catalog).run(AssistantTurnRequest("Find articles"), com.skyd.podaura.nano.runtime.astra()).toList()
            assertEquals(AssistantRunEvent.Completed, events.last())
            assertEquals(2, script.requests.size)
            val fallback = script.requests.last().getValue("input").jsonArray.map { it.jsonObject }
            val candidates = articleSnapshot(script.requests.last()).getValue("candidates").jsonArray
            val hit = candidates.single().jsonObject.getValue("hit").jsonObject
            assertEquals(JsonPrimitive("a"), hit["articleId"])
            assertFalse(fallback.any { it["call_id"] == JsonPrimitive("1") || "provider_metadata" in it })
            assertEquals(1, catalog.queries.size)
        }
    }

    @Test
    fun cancellationStopsResponsesWithoutStartingAnotherRequest() = runTest {
        withContext(Dispatchers.Default) {
            val entered = CompletableDeferred<Unit>()
            var requests = 0
            val assistant = KoogAssistantRuntime(testCapabilities(LocalArticleSearchRepository(RecordingCatalog()), emptyFeedSource()), {
                HttpClient(SseMockEngine {
                    requests++
                    entered.complete(Unit)
                    awaitCancellation()
                })
            })
            val events = mutableListOf<AssistantRunEvent>()
            val job = launch { assistant.run(AssistantTurnRequest("Find articles"), com.skyd.podaura.nano.runtime.astra()).toList(events) }
            withTimeout(5_000) { entered.await() }
            job.cancelAndJoin()
            assertEquals(1, requests)
            assertFalse(events.any { it is AssistantRunEvent.Failed || it is AssistantRunEvent.Completed })
        }
    }
}

private fun articleSnapshot(request: JsonObject): JsonObject {
    val snapshot = request.getValue("input").jsonArray
        .map { it.jsonObject }
        .filter { it["role"] == JsonPrimitive("user") }
        .flatMap { it.getValue("content").jsonArray }
        .map { it.jsonObject.getValue("text").jsonPrimitive.content }
        .single { it.startsWith("App capability snapshots:") }
    return nanoJson.parseToJsonElement(snapshot.substringAfter('\n')).jsonObject.getValue("articles").jsonObject
}

private fun JsonObject.developerInstructions(): String = getValue("input").jsonArray
    .map { it.jsonObject }
    .filter { it["role"] == JsonPrimitive("developer") }
    .joinToString()

private fun call(id: String, arguments: String = "{}") = responsesCall(id, arguments, "search_articles")

private fun selection(id: String = "a", text: String = "") = response(message(buildJsonObject {
    put("kind", "RESULTS"); put("text", text)
    put("outputs", buildJsonObject { put("articles", buildJsonObject {
        put("articles", buildJsonArray { add(buildJsonObject { put("articleId", id); put("reason", "Matches the request.") }) })
    }) })
}.toString()))

