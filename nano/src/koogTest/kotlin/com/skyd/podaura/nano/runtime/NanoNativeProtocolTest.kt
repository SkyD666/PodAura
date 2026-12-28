package com.skyd.podaura.nano.runtime

import ai.koog.prompt.dsl.prompt
import com.skyd.podaura.nano.capabilities.articles.RecordingCatalog
import com.skyd.podaura.nano.capabilities.articles.model.repository.LocalArticleSearchRepository
import com.skyd.podaura.nano.core.AssistantConnection
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantProtocol
import com.skyd.podaura.nano.core.AssistantRunEvent
import com.skyd.podaura.nano.core.AssistantTurnRequest
import com.skyd.podaura.nano.core.assistantEndpointPath
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.plugins.HttpTimeoutCapability
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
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
        assertEquals(listOf("/gateway/v1beta/models/native-model:streamGenerateContent"), script.paths)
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
            scripts.map { script ->
                async {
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
                        assertEquals(null, timeout.requestTimeoutMillis)
                    }
                }
            }.awaitAll()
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
                            connection = {
                                AssistantConnection(
                                    baseUrl = "https://example.test/v1/",
                                    modelId = "test",
                                    apiKey = TEST_KEY,
                                    protocol = protocol,
                                )
                            },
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
                    connection = AssistantConnection(
                        baseUrl = "https://example.test/v1/",
                        modelId = "test",
                        apiKey = TEST_KEY,
                        protocol = protocol,
                    ),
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
            baseUrl = script.connection.baseUrl,
            modelId = "model/with?query#fragment",
            apiKey = TEST_KEY,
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
    fun claudeProbeRoundTripsThinkingAndRedactedBlocks() = nativeTest {
        val exact = """[{"type":"thinking","thinking":"private","signature":"signed"},{"type":"redacted_thinking","data":"opaque"},{"type":"tool_use","id":"call-1","name":"nano_echo","input":{"value":"nano-capability"}}]"""
        val script = NativeScript(
            protocol = AssistantProtocol.ANTHROPIC_MESSAGES,
            replies = listOf(
                HttpReply(claude(content = exact, reason = "tool_use")),
                HttpReply(claudeText("Acknowledged")),
            ),
        )
        val result = NanoConnectionProbe(connection = { script.connection }, httpClient = script::client).verify()
        assertTrue(result.success, result.error.toString())
        assertEquals(2, script.requests.size)
        assertTrue(script.paths.all { it == "/gateway/v1/messages" })
        val secondTools = script.requests[1]["tools"] as JsonArray
        assertTrue(secondTools.isNotEmpty(), "Anthropic requires non-empty tools when messages include tool_use/tool_result")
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
                ),
            )
            val result = NanoConnectionProbe(connection = { script.connection }, httpClient = script::client).verify()
            assertTrue(result.success, result.error.toString())
            assertEquals(2, script.requests.size)
            assertEquals(
                listOf(
                    "/gateway/v1beta/models/native-model:generateContent",
                    "/gateway/v1beta/models/native-model:streamGenerateContent",
                ),
                script.paths,
            )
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
                        prompt = prompt("failure") { user("hello") },
                        model = transport.model,
                        tools = emptyList(),
                    )
                }
                assertEquals(AssistantError.INVALID_OUTPUT, error.error)
            }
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
        modelId = "native-model",
        apiKey = TEST_KEY,
        protocol = protocol,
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
        val body = nanoJson.parseToJsonElement(request.body.toByteArray().decodeToString()).jsonObject
        requests += body
        paths += request.url.encodedPath
        val reply = pending.removeFirst()
        val streaming = (protocol == AssistantProtocol.ANTHROPIC_MESSAGES && body["stream"]?.jsonPrimitive?.content == "true") ||
                (protocol == AssistantProtocol.GEMINI_GENERATE_CONTENT && request.url.encodedPath.contains(":streamGenerateContent"))
        if (streaming && reply.status.value in 200..299 && reply.contentType == "application/json") {
            val sse = if (protocol == AssistantProtocol.ANTHROPIC_MESSAGES) {
                toAnthropicSse(reply.body)
            } else {
                "data: ${reply.body}\n\n"
            }
            respond(
                content = sse,
                status = reply.status,
                headers = headersOf(HttpHeaders.ContentType, "text/event-stream"),
            )
        } else {
            respond(
                content = reply.body,
                status = reply.status,
                headers = headersOf(HttpHeaders.ContentType, reply.contentType),
            )
        }
    }) { followRedirects = false }
}

private fun toAnthropicSse(rawJson: String): String {
    val message = nanoJson.parseToJsonElement(rawJson).jsonObject
    val events = mutableListOf<String>()
    events += buildJsonObject {
        put("type", "message_start")
        put("message", JsonObject(message + ("content" to JsonArray(emptyList()))))
    }.toString()
    val content = message["content"] as? JsonArray ?: JsonArray(emptyList())
    content.forEachIndexed { index, element ->
        val block = element as JsonObject
        val type = block["type"]?.jsonPrimitive?.content
        when (type) {
            "text" -> {
                val text = block["text"]?.jsonPrimitive?.content.orEmpty()
                events += buildJsonObject {
                    put("type", "content_block_start")
                    put("index", index)
                    put("content_block", buildJsonObject {
                        put("type", "text")
                        put("text", "")
                    })
                }.toString()
                if (text.isNotEmpty()) {
                    events += buildJsonObject {
                        put("type", "content_block_delta")
                        put("index", index)
                        put("delta", buildJsonObject {
                            put("type", "text_delta")
                            put("text", text)
                        })
                    }.toString()
                }
            }

            "thinking" -> {
                val thinking = block["thinking"]?.jsonPrimitive?.content.orEmpty()
                val signature = block["signature"]?.jsonPrimitive?.content.orEmpty()
                events += buildJsonObject {
                    put("type", "content_block_start")
                    put("index", index)
                    put("content_block", buildJsonObject {
                        put("type", "thinking")
                        put("thinking", "")
                    })
                }.toString()
                if (thinking.isNotEmpty()) {
                    events += buildJsonObject {
                        put("type", "content_block_delta")
                        put("index", index)
                        put("delta", buildJsonObject {
                            put("type", "thinking_delta")
                            put("thinking", thinking)
                        })
                    }.toString()
                }
                if (signature.isNotEmpty()) {
                    events += buildJsonObject {
                        put("type", "content_block_delta")
                        put("index", index)
                        put("delta", buildJsonObject {
                            put("type", "signature_delta")
                            put("signature", signature)
                        })
                    }.toString()
                }
            }

            "redacted_thinking" -> {
                events += buildJsonObject {
                    put("type", "content_block_start")
                    put("index", index)
                    put("content_block", block)
                }.toString()
            }

            "tool_use" -> {
                val input = block["input"]?.toString().orEmpty()
                events += buildJsonObject {
                    put("type", "content_block_start")
                    put("index", index)
                    put("content_block", buildJsonObject {
                        put("type", "tool_use")
                        put("id", block.getValue("id"))
                        put("name", block.getValue("name"))
                        put("input", JsonObject(emptyMap()))
                    })
                }.toString()
                if (input.isNotEmpty()) {
                    events += buildJsonObject {
                        put("type", "content_block_delta")
                        put("index", index)
                        put("delta", buildJsonObject {
                            put("type", "input_json_delta")
                            put("partial_json", input)
                        })
                    }.toString()
                }
            }
        }
        events += buildJsonObject {
            put("type", "content_block_stop")
            put("index", index)
        }.toString()
    }
    events += buildJsonObject {
        put("type", "message_delta")
        put("delta", buildJsonObject {
            put("stop_reason", message["stop_reason"] ?: JsonPrimitive("end_turn"))
        })
        message["usage"]?.let { put("usage", it) }
    }.toString()
    events += buildJsonObject {
        put("type", "message_stop")
    }.toString()
    return events.joinToString(separator = "\n\n", postfix = "\n\n") { "data: $it" }
}

private fun claude(content: String, reason: String = "end_turn") =
    """{"id":"message","type":"message","role":"assistant","model":"native-model","content":$content,"stop_reason":"$reason","usage":{"input_tokens":1,"output_tokens":1}}"""
private fun claudeText(text: String) = claude("""[{"type":"text","text":${nanoJson.encodeToString(text)}}]""")
internal fun gemini(parts: String, reason: String = "STOP") =
    """{"candidates":[{"content":{"role":"model","parts":$parts},"finishReason":"$reason","index":0}]}"""
private fun geminiText(text: String) = gemini("""[{"text":${nanoJson.encodeToString(text)}}]""")

private fun nativeTest(block: suspend () -> Unit) = runTest {
    withContext(Dispatchers.Default) { block() }
}
