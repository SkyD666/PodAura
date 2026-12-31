package com.skyd.podaura.nano.capabilities.articles

import com.skyd.podaura.api.model.bean.article.ArticleSearchScope
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleSearchContent
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleSearchContext
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleSearchPhase
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleSearchProgress
import com.skyd.podaura.nano.capabilities.articles.model.bean.AssistantArticle
import com.skyd.podaura.nano.capabilities.articles.model.bean.RecommendedArticle
import com.skyd.podaura.nano.capabilities.articles.model.bean.ValidatedAssistantAnswer
import com.skyd.podaura.nano.capabilities.articles.model.repository.LocalArticleSearchRepository
import com.skyd.podaura.nano.runtime.emptyFeedSource
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.AssistantAnswerKind
import com.skyd.podaura.nano.core.AssistantContext
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantHistorySnapshot
import com.skyd.podaura.nano.core.AssistantHistoryTurn
import com.skyd.podaura.nano.core.AssistantPhase
import com.skyd.podaura.nano.core.AssistantRunEvent
import com.skyd.podaura.nano.core.AssistantTurnRequest
import com.skyd.podaura.nano.runtime.HttpReply
import com.skyd.podaura.nano.runtime.HttpScript
import com.skyd.podaura.nano.runtime.testCapabilities
import com.skyd.podaura.nano.runtime.KoogAssistantRuntime
import com.skyd.podaura.nano.runtime.SseMockEngine
import com.skyd.podaura.nano.runtime.TEST_KEY
import com.skyd.podaura.nano.runtime.chatCompletion as completion
import com.skyd.podaura.nano.runtime.chatToolCalls
import com.skyd.podaura.nano.runtime.nanoJson
import com.skyd.podaura.nano.runtime.testConnection
import com.skyd.podaura.nano.core.AssistantConnection
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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

class KoogArticleSearchRuntimeTest {
    @Test
    fun chatCompletionsPresentsTheSelectedSearchSnapshot() = runTest { withContext(Dispatchers.Default) {
        val catalog = RecordingCatalog()
        val script = HttpScript(
            toolCalls("s1" to "{}"),
            showCardsCall("c1", "a"),
            completion("Found one."),
        )
        val events = script.assistant(catalog).run(AssistantTurnRequest("Find local articles"), com.skyd.podaura.nano.runtime.testConnection()).toList()
        assertEquals(1, catalog.queries.size)
        assertEquals(ArticleSearchScope.All, catalog.scope)
        assertEquals(null, catalog.queries.single().withinArticleIds)
        assertTrue(catalog.queries.last().keywords.isEmpty())
        assertEquals(3, script.requests.size)
        assertTrue(script.paths.all { it == "/gateway/v1/chat/completions" })
        assertTrue(script.requests.all { it["response_format"] == null })
        assertTrue(script.requests.first().containsKey("tools"))
        assertTrue(script.requests.last().getValue("tools").jsonArray.isNotEmpty())
        val toolResult = script.requests[1].getValue("messages").jsonArray.map { it.jsonObject }
            .single { it["role"]?.jsonPrimitive?.content == "tool" }
        assertEquals("s1", toolResult["tool_call_id"]!!.jsonPrimitive.content)
        assertTrue(toolResult.toString().contains("Local snippet"))
        val candidate = nanoJson.parseToJsonElement(toolResult.getValue("content").jsonPrimitive.content)
            .jsonObject.getValue("page").jsonObject.getValue("items").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive(0L), candidate["dateMillis"])
        assertFalse(candidate.containsKey("publishedAt"))
        val ready = events.filterIsInstance<AssistantRunEvent.ContentReady>().single()
        val recommended = (ready.content as ArticleSearchContent).answer!!.articles.single().article
        assertEquals("Local title", recommended.title)
        assertEquals(0L, recommended.dateMillis)
        assertEquals("Found one.", events.filterIsInstance<AssistantRunEvent.ReplyDelta>().joinToString("") { it.text })
        assertTrue(events.indexOfFirst { it is AssistantRunEvent.ReplyDelta } < events.indexOf(ready))
        assertTrue(events.indexOf(ready) < events.lastIndex)
        assertEquals(AssistantRunEvent.Completed, events.last())
        assertFalse(script.requests.any { it.toString().contains(TEST_KEY) })
    } }

    @Test
    fun genericContextAndHistoryPreserveArticleScopeAndKnownIdsWithoutDecodingOtherCapabilities() = runTest {
        withContext(Dispatchers.Default) {
            val historyContent = ArticleSearchContent.recommendations(ValidatedAssistantAnswer(
                AssistantAnswerKind.RESULTS, "", listOf(RecommendedArticle(
                    AssistantArticle("a", "Previous article title", "Previous catalog", snippet = "Prior snippet"),
                    "Previous reason",
                )),
            )).historySnapshot()!!
            val foreign = AssistantHistorySnapshot("other-capability", "Other summary", "foreign private payload")
            val scope = ArticleSearchScope.Restricted(feedUrls = setOf("authorized"))
            val script = HttpScript(
                toolCalls("1" to "{\"withinArticleIds\":[\"a\"]}"),
                showCardsCall("2", "a"),
                completion("Found one."),
            )
            val catalog = RecordingCatalog()
            val events = script.assistant(catalog).run(AssistantTurnRequest(
                "Search these articles again", context = ArticleSearchContext(scope), history = listOf(
                    AssistantHistoryTurn("Earlier question", "Earlier reply", historyContent),
                    AssistantHistoryTurn("Other question", "Other reply", foreign),
                ),
            ), com.skyd.podaura.nano.runtime.testConnection()).toList()
            assertEquals(AssistantRunEvent.Completed, events.last())
            assertEquals(scope, catalog.scope)
            assertEquals(listOf("a"), catalog.queries.first().withinArticleIds)
            val initial = script.requests.first().getValue("messages").jsonArray.map { it.jsonObject }
            val history = initial.first { it["role"] == JsonPrimitive("assistant") }
                .getValue("content").jsonPrimitive.content.let { nanoJson.parseToJsonElement(it).jsonObject }
            assertEquals(setOf("reply", "outputs"), history.keys)
            assertEquals("Earlier reply", history.getValue("reply").jsonPrimitive.content)
            assertTrue(history.toString().contains("Previous article title"))
            assertFalse(script.requests.any { it.toString().contains(foreign.payload) })
            val progress = events.filterIsInstance<AssistantRunEvent.Progress>().map { it.progress }
            assertEquals(AssistantPhase.PREPARING, progress.first())
            assertTrue(progress.contains(AssistantPhase.PROCESSING))
            assertFalse(AssistantPhase.STREAMING in progress)
            val ready = events.filterIsInstance<AssistantRunEvent.ContentReady>().single().content as ArticleSearchContent
            assertEquals("Local title", ready.answer!!.articles.single().article.title)
        }
    }

    @Test
    fun aContextWithoutToolsCanAnswerWithoutArticleAccess() = runTest {
        withContext(Dispatchers.Default) {
            val context = object : AssistantContext {
                override fun snapshot(): AssistantContext = this
            }
            val catalog = RecordingCatalog()
            val script = HttpScript(completion("Which article do you mean?"))
            val events = script.assistant(catalog).run(
                request = AssistantTurnRequest(question = "Find articles", context = context),
                connection = testConnection(),
            ).toList()
            assertEquals(AssistantRunEvent.Completed, events.last())
            assertEquals("Which article do you mean?", events.filterIsInstance<AssistantRunEvent.ReplyDelta>().single().text)
            assertTrue(script.requests.single()["tools"]?.jsonArray.isNullOrEmpty())
            assertTrue(catalog.queries.isEmpty())
        }
    }

    @Test
    fun cardOnlyReplyAcceptsEmptyProseAfterShowArticleCards() = runTest { withContext(Dispatchers.Default) {
        val catalog = RecordingCatalog()
        val script = HttpScript(toolCalls("1" to "{}"), showCardsCall("2", "a"), completion(""))
        val events = script.assistant(catalog).run(AssistantTurnRequest("Show the card"), testConnection()).toList()
        val content = events.filterIsInstance<AssistantRunEvent.ContentReady>().single().content as ArticleSearchContent
        assertEquals("Local title", content.answer!!.articles.single().article.title)
        assertEquals(1, catalog.queries.size)
        assertEquals(3, script.requests.size)
        assertTrue(events.none { it is AssistantRunEvent.ReplyDelta })
        assertEquals(AssistantRunEvent.Completed, events.last())
    } }

    @Test
    fun reasoningIsRetainedInToolExchangeButExcludedFromFinalPromptsAndUi() = runTest { withContext(Dispatchers.Default) {
        val reasoning = "Internal reasoning required by the compatible service"
        val script = HttpScript(
            toolCalls("s1" to "{}", reasoning = reasoning),
            completion(""),
            showCardsCall("c1", "a"),
            completion("Found one."),
        )
        val events = script.assistant(RecordingCatalog()).run(AssistantTurnRequest("Find local articles"), com.skyd.podaura.nano.runtime.testConnection()).toList()
        val assistantMessage = script.requests[1].getValue("messages").jsonArray.map { it.jsonObject }
            .single { it["role"] == JsonPrimitive("assistant") }
        assertEquals(reasoning, assistantMessage.getValue("reasoning_content").jsonPrimitive.content)
        assertEquals("s1", assistantMessage.getValue("tool_calls").jsonArray.single().jsonObject
            .getValue("id").jsonPrimitive.content)
        assertFalse(script.requests.last().toString().contains(reasoning))
        assertFalse(events.toString().contains(reasoning))
        assertEquals("Found one.", events.filterIsInstance<AssistantRunEvent.ReplyDelta>().joinToString("") { it.text })
        assertEquals(AssistantRunEvent.Completed, events.last())
    } }

    @Test
    fun multipleCallsInOneResponseAreSequentialAndCannotBypassBudget() = runTest { withContext(Dispatchers.Default) {
        val catalog = RecordingCatalog()
        val script = HttpScript(
            toolCalls(*((1 until AssistantLimits.MODEL_CALLS).map { "bad-$it" to "{" } + listOf("valid" to "{}", "excess" to "{}")).toTypedArray()),
            completion("Found one."),
        )
        val events = script.assistant(catalog).run(AssistantTurnRequest("Find articles"), com.skyd.podaura.nano.runtime.testConnection()).toList()
        assertEquals(1, catalog.queries.size)
        assertEquals(2, script.requests.size)
        assertEquals(AssistantRunEvent.Completed, events.last())
        // Finalization rebuilds a complete snapshot, with no orphan tool calls or results.
        val finalMessages = script.requests[1].getValue("messages").jsonArray
        assertFalse(finalMessages.any { "tool_calls" in it.jsonObject || it.jsonObject["role"] == JsonPrimitive("tool") })
        assertTrue(finalMessages.toString().contains("successfulSearches"))
        assertTrue(finalMessages.toString().contains("queryIndex"))
    } }

    @Test
    fun exactlyThreeCallsInOneResponseReachSourceAndThenFinalize() = runTest { withContext(Dispatchers.Default) {
        val catalog = RecordingCatalog()
        val script = HttpScript(toolCalls("a" to "{}", "b" to "{}", "c" to "{}"), completion("[]"))
        val events = script.assistant(catalog).run(
            request = AssistantTurnRequest("Find articles and reply with a JSON array"),
            connection = testConnection(),
        ).toList()
        assertEquals(AssistantRunEvent.Completed, events.last())
        assertEquals(listOf(AssistantRunEvent.ReplyDelta("[]")), events.filterIsInstance<AssistantRunEvent.ReplyDelta>())
        assertEquals(3, catalog.queries.size)
        assertEquals(2, script.requests.size)
    } }

    @Test
    fun invalidCardSelectionReturnsToolErrorAndAllowsAnotherSearchOrRetry() = runTest { withContext(Dispatchers.Default) {
        val repaired = HttpScript(
            toolCalls("1" to "{}"),
            showCardsCall("2", "invented"),
            showCardsCall("3", "a"),
            completion("Found one."),
        )
        val good = repaired.assistant(RecordingCatalog()).run(AssistantTurnRequest("Find articles"), com.skyd.podaura.nano.runtime.testConnection()).toList()
        assertEquals(AssistantRunEvent.Completed, good.last())
        assertEquals(4, repaired.requests.size)
        assertTrue("UNKNOWN_ARTICLE_ID" in repaired.requests[2].toString())
        val content = good.filterIsInstance<AssistantRunEvent.ContentReady>().single().content as ArticleSearchContent
        assertEquals("a", content.answer!!.articles.single().article.articleId)

        val retry = HttpScript(
            toolCalls("1" to "{}"),
            showCardsCall("2", "invented"),
            toolCalls("3" to "{}"),
            showCardsCall("4", "a"),
            completion("Checked again."),
        )
        val catalog = RecordingCatalog()
        val result = retry.assistant(catalog).run(request = AssistantTurnRequest("Find articles"), connection = testConnection()).toList()
        assertEquals(2, catalog.queries.size)
        assertEquals("Checked again.", result.filterIsInstance<AssistantRunEvent.ReplyDelta>().single().text)
        assertEquals(AssistantRunEvent.Completed, result.last())
    } }

    @Test
    fun showArticleCardsEnforcesBoundsAndSupportsNoMatchAfterSearch() = runTest {
        withContext(Dispatchers.Default) {
            val tooMany = (1..21).joinToString { """{"articleId":"a$it"}""" }
            val longReason = "r".repeat(121)
            val script = HttpScript(
                toolCalls("search" to "{}"),
                chatToolCalls(
                    "show_article_cards",
                    "malformed" to "{",
                    "too-many" to """{"articles":[$tooMany]}""",
                    "long-reason" to """{"articles":[{"articleId":"a","reason":"$longReason"}]}""",
                    "no-match" to """{"articles":[]}""",
                ),
                completion("No matching episodes found."),
            )
            val events = script.assistant(RecordingCatalog())
                .run(AssistantTurnRequest("Find non-existent topic"), testConnection())
                .toList()
            assertEquals(AssistantRunEvent.Completed, events.last())
            val toolResults = script.requests[2].toString()
            assertTrue("INVALID_ARGUMENT" in toolResults)
            assertTrue("TOO_MANY_ITEMS" in toolResults)
            assertTrue("REASON_TOO_LONG" in toolResults)
            val card = events.filterIsInstance<AssistantRunEvent.ContentReady>().single().content as ArticleSearchContent
            assertEquals(AssistantAnswerKind.NO_MATCH, card.answer?.kind)
            assertTrue(card.answer?.articles.orEmpty().isEmpty())
            assertTrue(card.answer?.hadCandidates == true)
        }
    }

    @Test
    fun authenticationErrorIsSanitizedAndNeverRetried() = runTest { withContext(Dispatchers.Default) {
        val script = HttpScript(HttpReply("secret server response $TEST_KEY", status = HttpStatusCode.Unauthorized))
        val events = script.assistant(RecordingCatalog()).run(AssistantTurnRequest("Find articles"), com.skyd.podaura.nano.runtime.testConnection()).toList()
        assertEquals(AssistantRunEvent.Failed(AssistantError.AUTHENTICATION), events.last())
        assertEquals(1, script.requests.size)
        assertFalse(events.toString().contains(TEST_KEY))
    } }

    @Test
    fun quotaRateAndUnknown429ErrorsStayDistinctForChatAndVerificationWithoutRetries() = runTest {
        withContext(Dispatchers.Default) {
            fun body(code: String? = null, type: String? = null) = buildJsonObject {
                put("error", buildJsonObject {
                    code?.let { put("code", it) }
                    type?.let { put("type", it) }
                    put("message", "Private server message with insufficient_quota and $TEST_KEY")
                })
            }.toString()
            val cases = buildList {
                listOf("insufficient_quota", "credit_balance_exhausted", "organization_spend_limit_exceeded",
                    "project_spend_limit_exceeded", "organization_usage_limit_exceeded").forEach {
                    add(body(code = it, type = "rate_limit_error") to AssistantError.QUOTA_EXCEEDED)
                }
                add(body(type = "insufficient_quota") to AssistantError.QUOTA_EXCEEDED)
                listOf("rate_limit_exceeded", "rate_limit_error", "slow_down").forEach {
                    add(body(code = it) to AssistantError.RATE_LIMIT)
                }
                add(body(type = "rate_limit_error") to AssistantError.RATE_LIMIT)
                // Messages alone must not invent a quota diagnosis; malformed bodies stay safe.
                listOf(body(), body(code = "unknown_provider_code"), "[]", "{\"error\":[]}",
                    "{\"error\":{\"code\":{},\"type\":42}}", "invalid JSON $TEST_KEY",
                    body(code = "insufficient_quota") + " ".repeat(16_384)).forEach {
                    add(it to AssistantError.REQUEST_LIMITED)
                }
            }
            for ((body, expected) in cases) {
                val reply = HttpReply(body, status = HttpStatusCode.TooManyRequests)
                val script = HttpScript(reply, reply)
                val catalog = RecordingCatalog()
                val assistant = script.assistant(catalog)
                val events = assistant.run(AssistantTurnRequest("Find articles"), com.skyd.podaura.nano.runtime.testConnection()).toList()
                assertEquals(AssistantRunEvent.Failed(expected), events.last())
                assertEquals(1, script.requests.size)
                val verification = assistant.verify { testConnection() }
                assertFalse(verification.success)
                assertEquals(expected, verification.error)
                assertEquals(2, script.requests.size)
                assertTrue(catalog.queries.isEmpty())
                assertFalse(events.toString().contains(TEST_KEY))
                assertFalse(verification.toString().contains(TEST_KEY))
            }
        }
    }

    @Test
    fun cancellationStopsTheRequestAndDoesNotStartSelection() = runTest { withContext(Dispatchers.Default) {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        var requests = 0
        val client = HttpClient(SseMockEngine {
            requests++
            started.complete(Unit)
            try { awaitCancellation() } finally { cancelled.complete(Unit) }
        }) { followRedirects = false }
        val assistant = KoogAssistantRuntime(testCapabilities(LocalArticleSearchRepository(RecordingCatalog()), emptyFeedSource()), { client })
        val events = mutableListOf<AssistantRunEvent>()
        val job = launch { assistant.run(AssistantTurnRequest("Find articles"), com.skyd.podaura.nano.runtime.testConnection()).toList(events) }
        withTimeout(5_000) { started.await() }
        job.cancelAndJoin()
        withTimeout(5_000) { cancelled.await() }
        assertEquals(1, requests)
        assertFalse(events.any { it is AssistantRunEvent.Failed || it is AssistantRunEvent.Completed })
    } }
}

internal fun HttpScript.assistant(catalog: RecordingCatalog) =
    KoogAssistantRuntime(testCapabilities(LocalArticleSearchRepository(catalog), emptyFeedSource()), ::client)

private fun toolCalls(vararg calls: Pair<String, String>, reasoning: String? = null) =
    chatToolCalls("search_articles", *calls, reasoning = reasoning)

private fun showCardsCall(callId: String, vararg ids: String) = chatToolCalls(
    "show_article_cards",
    callId to buildJsonObject {
        put("articles", buildJsonArray {
            ids.forEach { id ->
                add(buildJsonObject {
                    put("articleId", id)
                    put("reason", "Matches the request.")
                })
            }
        })
    }.toString(),
)

