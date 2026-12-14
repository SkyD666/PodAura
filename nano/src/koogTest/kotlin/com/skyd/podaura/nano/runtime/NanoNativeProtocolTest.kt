package com.skyd.podaura.nano.runtime

import ai.koog.prompt.dsl.prompt
import com.skyd.podaura.nano.capabilities.articles.RecordingCatalog
import com.skyd.podaura.nano.capabilities.articles.model.repository.LocalArticleSearchRepository
import com.skyd.podaura.nano.core.AssistantRunEvent
import com.skyd.podaura.nano.core.AssistantTurnRequest
import com.skyd.podaura.nano.core.assistantEndpointPath
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.plugins.HttpTimeoutCapability
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.engine.mock.MockEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.toList
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantConnection
import com.skyd.podaura.nano.core.AssistantProtocol
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NanoNativeProtocolTest {
    @Test
    fun loadingToolsKeepsNativeCallIdsAndSignatures() = nativeTest {
        val args = """{"ids":["feeds"]}"""
        val claudeCall = """[{"type":"thinking","thinking":"private","signature":"signed"},{"type":"tool_use","id":"load","name":"load_capabilities","input":$args}]"""
        val geminiCall = """[{"functionCall":{"id":"load","name":"load_capabilities","args":$args},"thoughtSignature":"signed"}]"""
        val scripts = listOf(
            NativeScript(
                protocol = AssistantProtocol.ANTHROPIC_MESSAGES,
                replies = listOf(HttpReply(claude(content = claudeCall, reason = "tool_use")), HttpReply(claudeText("OK"))),
            ),
            NativeScript(
                protocol = AssistantProtocol.GEMINI_GENERATE_CONTENT,
                replies = listOf(HttpReply(gemini(geminiCall)), HttpReply(geminiText("OK"))),
            ),
        )
        val sources = testCapabilities(LocalArticleSearchRepository(RecordingCatalog()), emptyFeedSource())
        for (script in scripts) {
            val runtime = KoogAssistantRuntime(
                capabilities = { request ->
                    val feeds = sources(request).single { it.id == "feeds" }
                    listOf(object : KoogCapability by feeds {
                        override val guide = CapabilityGuide(summary = "Search shows.", details = "More help.")
                    })
                },
                httpClient = script::client,
            )
            val events = runtime.run(request = AssistantTurnRequest("Find shows"), connection = script.connection).toList()
            assertEquals(AssistantRunEvent.Completed, events.last())
            assertFalse("search_feeds" in script.requests.first().toString())
            val expanded = script.requests[1]
            assertTrue("search_feeds" in expanded.getValue("tools").toString())
            if (script.protocol == AssistantProtocol.ANTHROPIC_MESSAGES) {
                val messages = expanded.getValue("messages") as JsonArray
                assertEquals(nanoJson.parseToJsonElement(claudeCall), messages[messages.lastIndex - 1].jsonObject["content"])
            } else {
                val contents = expanded.getValue("contents") as JsonArray
                assertEquals(nanoJson.parseToJsonElement(geminiCall), contents[contents.lastIndex - 1].jsonObject["parts"])
            }
        }
    }

    @Test
    fun geminiReturnsAnExplanationInOneRequestAndKeepsThoughtsPrivate() = nativeTest {
        val answer = """{"kind":"UNSUPPORTED","text":"I can help you find podcasts.","outputs":{}}"""
        val parts = """[{"text":"private","thought":true},{"text":${nanoJson.encodeToString(answer)}}]"""
        val script = NativeScript(
            protocol = AssistantProtocol.GEMINI_GENERATE_CONTENT,
            replies = listOf(HttpReply(gemini(parts))),
        )
        val runtime = KoogAssistantRuntime(
            capabilities = testCapabilities(LocalArticleSearchRepository(RecordingCatalog()), emptyFeedSource()),
            httpClient = script::client,
        )
        val events = runtime.run(request = AssistantTurnRequest("Order lunch"), connection = script.connection).toList()
        assertEquals(listOf("/gateway/v1beta/models/native-model:generateContent"), script.paths)
        assertEquals(
            listOf(AssistantRunEvent.ReplyDelta("I can help you find podcasts.")),
            events.filterIsInstance<AssistantRunEvent.ReplyDelta>(),
        )
        assertEquals(AssistantRunEvent.Completed, events.last())
    }

    @Test
    fun nativeRunsUseIndependentFixedConnectionsAndTheSameTransportAsProbes() = nativeTest {
        val clarification = """{"kind":"CLARIFICATION","text":"What topic?","outputs":{}}"""
        val scripts = listOf(
            NativeScript(
                protocol = AssistantProtocol.ANTHROPIC_MESSAGES,
                replies = listOf(HttpReply(claudeText("What topic?"))),
            ),
            NativeScript(
                protocol = AssistantProtocol.GEMINI_GENERATE_CONTENT,
                replies = listOf(HttpReply(geminiText(clarification))),
            ),
        )
        coroutineScope {
            scripts.map { script -> async {
                val runtime = KoogAssistantRuntime(
                    capabilities = testCapabilities(LocalArticleSearchRepository(RecordingCatalog()), emptyFeedSource()),

                    httpClient = script::client,
                )
                val events = runtime.run(request = AssistantTurnRequest("Find something"), connection = script.connection).toList()
                assertEquals(AssistantRunEvent.Completed, events.last())
                assertEquals(listOf(AssistantRunEvent.ReplyDelta("What topic?")), events.filterIsInstance<AssistantRunEvent.ReplyDelta>())
                assertEquals(1, script.requests.size)
                val expected = script.connection.timeouts
                for (timeout in script.timeouts) {
                    assertEquals(expected.connectMillis, timeout.connectTimeoutMillis)
                    assertEquals(expected.idleMillis, timeout.socketTimeoutMillis)
                    assertEquals(expected.requestMillis, timeout.requestTimeoutMillis)
                }
            } }.awaitAll()
        }
    }

    @Test
    fun cancellationAndExceptionsReleaseClientAndOwnedEngineForEveryProtocol() = nativeTest {
        for (protocol in AssistantProtocol.entries) {
            for (cancel in listOf(true, false)) {
                val entered = CompletableDeferred<Unit>()
                val client = HttpClient(MockEngine) {
                    engine {
                        addHandler {
                            entered.complete(Unit)
                            if (cancel) awaitCancellation() else error("Synthetic network failure")
                        }
                    }
                }
                val engineJob = requireNotNull(client.engine.coroutineContext[Job])
                coroutineScope {
                    val job = launch {
                        NanoConnectionProbe(
                            connection = { AssistantConnection(baseUrl = "https://example.test/v1/", modelId = "test", apiKey = TEST_KEY, protocol = protocol) },
                            httpClient = { client },
                        ).verify()
                    }
                    withTimeout(5_000) { entered.await() }
                    if (cancel) job.cancelAndJoin() else job.join()
                    withTimeout(5_000) { engineJob.join() }
                    assertTrue(client.coroutineContext[Job]!!.isCompleted)
                    assertTrue(engineJob.isCompleted)
                }
            }
        }
    }

    @Test
    fun constructionFailureClosesTheOriginalEngine() = nativeTest {
        for (protocol in AssistantProtocol.entries) {
            var installations = 0
            val failClone = createClientPlugin("FailConfiguredClone") {
                check(++installations == 1) { "Synthetic configured-client construction failure" }
            }
            val client = HttpClient(MockEngine) {
                install(failClone)
                engine { addHandler { error("No request expected") } }
            }
            val engineJob = requireNotNull(client.engine.coroutineContext[Job])
            assertFailsWith<Exception> {
                NanoTransport(
                    connection = AssistantConnection(baseUrl = "https://example.test/v1/", modelId = "test", apiKey = TEST_KEY, protocol = protocol),
                    baseClient = client,
                )
            }
            withTimeout(5_000) { engineJob.join() }
            assertTrue(client.coroutineContext[Job]!!.isCompleted)
        }
    }

    @Test
    fun geminiManualModelCannotChangeTheRequestPathOrQuery() = nativeTest {
        val script = NativeScript(protocol = AssistantProtocol.GEMINI_GENERATE_CONTENT, replies = listOf(HttpReply(geminiText("OK"))))
        val connection = AssistantConnection(
            baseUrl = script.connection.baseUrl, modelId = "model/with?query#fragment", apiKey = TEST_KEY,
            protocol = AssistantProtocol.GEMINI_GENERATE_CONTENT,
        )
        NanoTransport(connection = connection, baseClient = script.client()).use { transport ->
            transport.executor.execute(prompt = prompt("manual") { user("hello") }, model = transport.model, tools = emptyList())
        }
        assertEquals(
            "/gateway/v1beta/" + assistantEndpointPath(baseUrl = connection.baseUrl, modelId = connection.modelId, protocol = connection.protocol),
            script.paths.single(),
        )
    }

    @Test
    fun claudeProbeRoundTripsThinkingAndRedactedBlocksBeforeStructureAndStream() = nativeTest {
        val exact = """[{"type":"thinking","thinking":"private","signature":"signed"},{"type":"redacted_thinking","data":"opaque"},{"type":"tool_use","id":"call-1","name":"nano_echo","input":{"value":"nano-capability"}}]"""
        val script = NativeScript(
            protocol = AssistantProtocol.ANTHROPIC_MESSAGES,
            replies = listOf(
                HttpReply(claude(content = exact, reason = "tool_use")),
                HttpReply(claudeText("Acknowledged")),
                HttpReply(claudeText("{\"value\":\"nano-capability\"}")),
                HttpReply(body = claudeStream(), sse = true),
            ),
        )
        val result = NanoConnectionProbe(connection = { script.connection }, httpClient = script::client).verify()
        assertTrue(result.success, result.error.toString())
        assertEquals(4, script.requests.size)
        assertTrue(script.paths.all { it == "/gateway/v1/messages" })
        val messages = script.requests[1]["messages"] as JsonArray
        val assistant = messages.map { it.jsonObject }.first { it["role"].toString() == "\"assistant\"" }
        assertEquals(nanoJson.parseToJsonElement(exact), assistant["content"])
        assertTrue(messages.last().toString().contains("call-1"))
    }

    @Test
    fun geminiProbePreservesNativeToolIdAndSignaturesWithoutQueryCredentials() = nativeTest {
        for (withId in listOf(true, false)) {
            val exactWithId = """[{"text":"private","thought":true,"thoughtSignature":"thinking-sig"},{"functionCall":{"id":"native-call","name":"nano_echo","args":{"value":"nano-capability"}},"thoughtSignature":"call-sig"},{"text":"Calling tool","thoughtSignature":"text-sig"}]"""
            val exact = if (withId) exactWithId else exactWithId.replace("\"id\":\"native-call\",", "")
            val script = NativeScript(
                protocol = AssistantProtocol.GEMINI_GENERATE_CONTENT,
                replies = listOf(
                    HttpReply(gemini(parts = exact)),
                    HttpReply(geminiText("Acknowledged")),
                    HttpReply(geminiText("{\"value\":\"nano-capability\"}")),
                    HttpReply(body = geminiStream(), sse = true),
                ),
            )
            val result = NanoConnectionProbe(connection = { script.connection }, httpClient = script::client).verify()
            assertTrue(result.success, result.error.toString())
            assertEquals(4, script.requests.size)
            assertEquals("/gateway/v1beta/models/native-model:generateContent", script.paths.first())
            assertEquals("/gateway/v1beta/models/native-model:streamGenerateContent", script.paths.last())
            val contents = script.requests[1]["contents"] as JsonArray
            val model = contents.map { it.jsonObject }.first { it["role"].toString() == "\"model\"" }
            assertEquals(nanoJson.parseToJsonElement(exact), model["parts"])
            if (withId) {
                assertTrue(contents.last().toString().contains("native-call"))
            } else {
                assertFalse(contents.last().toString().contains("\"id\""))
            }
            assertFalse(script.requests[1].toString().contains("context_engineering_is_the_way_to_go"))
        }
    }

    @Test
    fun nativeNonStreamingFailuresCannotBecomeSuccessfulToolOrStructuredResults() = nativeTest {
        val failures = listOf(
            AssistantProtocol.ANTHROPIC_MESSAGES to claude(content = "[]", reason = "max_tokens"),
            AssistantProtocol.ANTHROPIC_MESSAGES to claude(content = "[]", reason = "refusal"),
            AssistantProtocol.ANTHROPIC_MESSAGES to claude(content = "[]", reason = "pause_turn"),
            AssistantProtocol.GEMINI_GENERATE_CONTENT to gemini(parts = "[]", reason = "MAX_TOKENS"),
            AssistantProtocol.GEMINI_GENERATE_CONTENT to gemini(parts = "[]", reason = "SAFETY"),
            AssistantProtocol.GEMINI_GENERATE_CONTENT to """{"candidates":[],"promptFeedback":{"blockReason":"SAFETY"}}""",
        )
        for ((protocol, body) in failures) {
            val script = NativeScript(protocol = protocol, replies = listOf(HttpReply(body)))
            NanoTransport(connection = script.connection, baseClient = script.client()).use { transport ->
                val error = assertFailsWith<AssistantException> {
                    BudgetedExecutor(transport.executor).execute(
                        prompt = prompt("failure") { user("hello") }, model = transport.model, tools = emptyList(),
                    )
                }
                assertEquals(AssistantError.INVALID_OUTPUT, error.error)
            }
        }
    }

    @Test
    fun nativeStreamsRejectMissingTerminalTruncationRefusalAndErrorsAfterTerminal() = nativeTest {
        val claude = claudeStream()
        val gemini = geminiStream()
        val failures = listOf(
            AssistantProtocol.ANTHROPIC_MESSAGES to claude.substringBefore("data: {\"type\":\"message_stop\"}"),
            AssistantProtocol.ANTHROPIC_MESSAGES to claude.replace("end_turn", "max_tokens"),
            AssistantProtocol.ANTHROPIC_MESSAGES to claude.replace("end_turn", "refusal"),
            AssistantProtocol.ANTHROPIC_MESSAGES to (claude + event("""{"type":"error","error":{"type":"overloaded_error"}}""")),
            AssistantProtocol.GEMINI_GENERATE_CONTENT to gemini.replace(",\"finishReason\":\"STOP\"", ""),
            AssistantProtocol.GEMINI_GENERATE_CONTENT to gemini.replace("STOP", "MAX_TOKENS"),
            AssistantProtocol.GEMINI_GENERATE_CONTENT to gemini.replace("STOP", "SAFETY"),
            AssistantProtocol.GEMINI_GENERATE_CONTENT to (gemini + event("""{"error":{"code":500}}""")),
        )
        for ((protocol, body) in failures) {
            val script = NativeScript(protocol = protocol, replies = listOf(HttpReply(body = body, sse = true)))
            NanoTransport(connection = script.connection, baseClient = script.client()).use { transport ->
                val error = assertFailsWith<AssistantException> {
                    collectReply(BudgetedExecutor(transport.executor).executeStreaming(
                        prompt = prompt("failure") { user("hello") }, model = transport.model, tools = emptyList(),
                    )) {}
                }
                assertEquals(AssistantError.STREAM_INTERRUPTED, error.error)
            }
        }
    }

    @Test
    fun nativeStreamsRequireProtocolTerminationAndExcludeThoughts() = nativeTest {
        for ((protocol, body) in listOf(
            AssistantProtocol.ANTHROPIC_MESSAGES to claudeStream(),
            AssistantProtocol.ANTHROPIC_MESSAGES to claudeStream()
                .replace("\"index\":0", "\"index\":1")
                .replace(
                    event("""{"type":"content_block_start","index":1,"content_block":{"type":"text","text":""}}"""),
                    event("""{"type":"content_block_start","index":0,"content_block":{"type":"redacted_thinking","data":"opaque"}}""") +
                        event("""{"type":"content_block_stop","index":0}""") +
                        event("""{"type":"content_block_start","index":1,"content_block":{"type":"text","text":""}}"""),
                ).replace(
                    event("""{"type":"message_stop"}"""),
                    event("""{"type":"message_delta","delta":{},"usage":{"output_tokens":2}}""") +
                        event("""{"type":"message_stop"}"""),
                ),
            AssistantProtocol.GEMINI_GENERATE_CONTENT to geminiStream(),
        )) {
            val script = NativeScript(protocol = protocol, replies = listOf(HttpReply(body = body, sse = true)))
            val text = StringBuilder()
            NanoTransport(connection = script.connection, baseClient = script.client()).use { transport ->
                collectReply(transport.executor.executeStreaming(
                    prompt = prompt("native-stream") { user("hello") }, model = transport.model, tools = emptyList(),
                )) { text.append(it) }
            }
            assertEquals("OK", text.toString())
        }
    }
}

internal class NativeScript(val protocol: AssistantProtocol, replies: List<HttpReply>) {
    private val pending = ArrayDeque(replies)
    val requests = mutableListOf<JsonObject>()
    val paths = mutableListOf<String>()
    val timeouts = mutableListOf<HttpTimeoutConfig>()
    val connection = AssistantConnection(
        baseUrl = if (protocol == AssistantProtocol.ANTHROPIC_MESSAGES) "https://example.test/gateway/v1/" else "https://example.test/gateway/v1beta/",
        modelId = "native-model", apiKey = TEST_KEY, protocol = protocol,
    )
    fun client() = HttpClient(SseMockEngine { request ->
        timeouts += requireNotNull(request.getCapabilityOrNull(HttpTimeoutCapability))
        assertFalse(request.url.toString().contains(TEST_KEY))
        if (protocol == AssistantProtocol.ANTHROPIC_MESSAGES) {
            assertEquals(TEST_KEY, request.headers["x-api-key"])
            assertEquals("2023-06-01", request.headers["anthropic-version"])
        } else {
            assertEquals(TEST_KEY, request.headers["x-goog-api-key"])
        }
        requests += nanoJson.parseToJsonElement(request.body.toByteArray().decodeToString()).jsonObject
        paths += request.url.encodedPath
        val reply = pending.removeFirst()
        respond(
            content = reply.body, status = reply.status,
            headers = headersOf(HttpHeaders.ContentType, if (reply.sse) "text/event-stream" else "application/json"),
        )
    }) { followRedirects = false }
}

private fun claude(content: String, reason: String = "end_turn") =
    """{"id":"message","type":"message","role":"assistant","model":"native-model","content":$content,"stop_reason":"$reason","usage":{"input_tokens":1,"output_tokens":1}}"""
private fun claudeText(text: String) = claude("""[{"type":"text","text":${nanoJson.encodeToString(text)}}]""")
internal fun gemini(parts: String, reason: String = "STOP") =
    """{"candidates":[{"content":{"role":"model","parts":$parts},"finishReason":"$reason","index":0}]}"""
private fun geminiText(text: String) = gemini("""[{"text":${nanoJson.encodeToString(text)}}]""")
private fun event(raw: String) = "data: $raw\n\n"
private fun claudeStream() = listOf(
    """{"type":"message_start","message":{"id":"message","type":"message","role":"assistant","model":"native-model","content":[],"usage":{"input_tokens":1,"output_tokens":0}}}""",
    """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
    """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"OK"}}""",
    """{"type":"content_block_stop","index":0}""",
    """{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":1}}""",
    """{"type":"message_stop"}""",
).joinToString(separator = "", transform = ::event)
private fun geminiStream() = event("""{"candidates":[{"content":{"role":"model","parts":[{"text":"private","thought":true}]},"index":0}]}""") +
    event(geminiText("OK"))

private fun nativeTest(block: suspend () -> Unit) = runTest {
    withContext(Dispatchers.Default) { block() }
}
