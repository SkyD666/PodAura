package com.skyd.podaura.nano.runtime

import ai.koog.prompt.message.MessagePart
import com.skyd.podaura.nano.core.AssistantConnection
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.plugins.HttpTimeoutCapability
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.sse.DefaultClientSSESession
import io.ktor.client.plugins.sse.SSECapability
import io.ktor.client.plugins.sse.SSEClientContent
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.InternalAPI
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.assertEquals

internal const val TEST_KEY = "synthetic-test-secret"
internal fun testConnection() = AssistantConnection("https://example.test/gateway/v1/", "user-model", TEST_KEY)

internal data class HttpReply(
    val body: String,
    val status: HttpStatusCode = HttpStatusCode.OK,
    val contentType: String = "application/json",
)

internal fun sseReply(vararg dataLines: String): HttpReply = HttpReply(
    body = dataLines.joinToString(separator = "\n\n", postfix = "\n\n") { "data: $it" },
    contentType = "text/event-stream",
)

internal fun chatStreamChunk(
    content: String? = null,
    reasoning: String? = null,
    finishReason: String? = null,
): String = buildJsonObject {
    put("id", "test")
    put("object", "chat.completion.chunk")
    put("created", 0)
    put("model", "user-model")
    put("choices", buildJsonArray {
        add(buildJsonObject {
            put("index", 0)
            put("delta", buildJsonObject {
                if (content != null) put("content", content)
                if (reasoning != null) put("reasoning_content", reasoning)
            })
            if (finishReason != null) put("finish_reason", finishReason)
        })
    })
}.toString()

internal class HttpScript(
    vararg replies: HttpReply,
    private val respondToResult: ((JsonObject) -> HttpReply)? = null,
) {
    private val replies = ArrayDeque(replies.toList())
    val requests = mutableListOf<JsonObject>()
    val paths = mutableListOf<String>()
    val timeouts = mutableListOf<HttpTimeoutConfig?>()
    fun client() = HttpClient(SseMockEngine { request ->
        assertEquals("Bearer $TEST_KEY", request.headers[HttpHeaders.Authorization])
        paths += request.url.encodedPath
        timeouts += request.getCapabilityOrNull(HttpTimeoutCapability)
        val body = nanoJson.parseToJsonElement(request.body.toByteArray().decodeToString()).jsonObject
        requests += body
        val next = replies.removeFirstOrNull() ?: checkNotNull(respondToResult)(requests.last())
        val streaming = body["stream"]?.jsonPrimitive?.content == "true"
        if (streaming && next.status == HttpStatusCode.OK && next.contentType == "application/json") {
            val sse = toOpenAiSse(next.body)
            respond(sse, next.status, headersOf(HttpHeaders.ContentType, "text/event-stream"))
        } else {
            respond(next.body, next.status, headersOf(HttpHeaders.ContentType, next.contentType))
        }
    }) { followRedirects = false }
}

/** MockEngine omits SSECapability; use Ktor's real SSE parser over its scripted byte channel. */
@OptIn(InternalAPI::class)
@Suppress("DEPRECATION")
internal class SseMockEngine(handler: MockRequestHandler) :
    MockEngine(MockEngineConfig().apply { addHandler(handler) }) {
    override val supportedCapabilities = super.supportedCapabilities + SSECapability
    override suspend fun execute(data: HttpRequestData): HttpResponseData {
        val response = super.execute(data)
        if (response.statusCode.value !in 200..299) return response
        val content = data.body as? SSEClientContent ?: return response
        return HttpResponseData(
            statusCode = response.statusCode,
            requestTime = response.requestTime,
            headers = response.headers,
            version = response.version,
            body = DefaultClientSSESession(content, response.body as ByteReadChannel),
            callContext = response.callContext,
        )
    }
}

private fun toOpenAiSse(rawJson: String): String {
    val parsed = runCatching { nanoJson.parseToJsonElement(rawJson) as? JsonObject }.getOrNull()
        ?: return "data: $rawJson\n\n"
    if (parsed["object"]?.jsonPrimitive?.content == "response") {
        val status = parsed["status"]?.jsonPrimitive?.content
        if (status != "completed") {
            val eventType = if (status == "incomplete") "response.incomplete" else "response.failed"
            val failedEvent = buildJsonObject {
                put("type", eventType)
                put("sequence_number", 0)
                put("response", parsed)
            }
            return "data: $failedEvent\n\n"
        }
        val events = mutableListOf<String>()
        var seq = 0
        val output = parsed["output"] as? JsonArray ?: JsonArray(emptyList())
        output.forEachIndexed { index, item ->
            val obj = item as? JsonObject ?: return@forEachIndexed
            when (obj["type"]?.jsonPrimitive?.content) {
                "reasoning" -> {
                    events += buildJsonObject {
                        put("type", "response.output_item.done")
                        put("sequence_number", seq++)
                        put("output_index", index)
                        put("item", obj)
                    }.toString()
                }

                "message" -> {
                    val addedItem = JsonObject(
                        obj + mapOf(
                            "content" to JsonArray(emptyList()),
                            "status" to JsonPrimitive("in_progress"),
                        )
                    )
                    events += buildJsonObject {
                        put("type", "response.output_item.added")
                        put("sequence_number", seq++)
                        put("output_index", index)
                        put("item", addedItem)
                    }.toString()
                    val content = obj["content"] as? JsonArray ?: JsonArray(emptyList())
                    content.forEachIndexed { contentIndex, part ->
                        val text = (part as? JsonObject)?.get("text")?.jsonPrimitive?.content
                            ?: return@forEachIndexed
                        events += buildJsonObject {
                            put("type", "response.output_text.delta")
                            put("sequence_number", seq++)
                            put("item_id", obj["id"]?.jsonPrimitive?.content ?: "msg-$index")
                            put("output_index", index)
                            put("content_index", contentIndex)
                            put("delta", text)
                        }.toString()
                    }
                }

                "function_call" -> {
                    events += buildJsonObject {
                        put("type", "response.output_item.done")
                        put("sequence_number", seq++)
                        put("output_index", index)
                        put("item", obj)
                    }.toString()
                }
            }
        }
        events += buildJsonObject {
            put("type", "response.completed")
            put("sequence_number", seq)
            put("response", parsed)
        }.toString()
        return events.joinToString(separator = "\n\n", postfix = "\n\n") { "data: $it" }
    }
    val choice = (parsed["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
        ?: return "data: $rawJson\n\ndata: [DONE]\n\n"
    val message = choice["message"] as? JsonObject
        ?: return "data: $rawJson\n\ndata: [DONE]\n\n"
    val finishReason = choice["finish_reason"]?.jsonPrimitive?.content ?: "stop"
    val chunks = mutableListOf<String>()
    val reasoning = message["reasoning_content"]?.jsonPrimitive?.content
    if (!reasoning.isNullOrEmpty()) {
        chunks += chatStreamChunk(reasoning = reasoning)
    }
    val content = message["content"]?.jsonPrimitive?.content
    if (content != null) {
        chunks += chatStreamChunk(content = content)
    }
    val toolCalls = message["tool_calls"] as? JsonArray
    if (toolCalls != null && toolCalls.isNotEmpty()) {
        val indexedCalls = buildJsonArray {
            toolCalls.forEachIndexed { idx, call ->
                val obj = call as JsonObject
                add(JsonObject(obj + ("index" to JsonPrimitive(idx))))
            }
        }
        chunks += buildJsonObject {
            put("id", "test")
            put("object", "chat.completion.chunk")
            put("created", 0)
            put("model", "user-model")
            put("choices", buildJsonArray {
                add(buildJsonObject {
                    put("index", 0)
                    put("delta", buildJsonObject {
                        put("tool_calls", indexedCalls)
                    })
                })
            })
        }.toString()
    }
    chunks += chatStreamChunk(finishReason = finishReason)
    chunks += "[DONE]"
    return chunks.joinToString(separator = "\n\n", postfix = "\n\n") { "data: $it" }
}

internal fun chatCompletion(text: String) = response(buildJsonObject {
    put("role", "assistant")
    put("content", text)
})

internal fun chatToolCalls(name: String, vararg calls: Pair<String, String>, reasoning: String? = null) = chatToolCalls(
    calls = calls.map { (id, args) -> MessagePart.Tool.Call(id = id, tool = name, args = args) },
    reasoning = reasoning,
)

internal fun chatToolCalls(calls: List<MessagePart.Tool.Call>, reasoning: String? = null) = response(buildJsonObject {
    put("role", "assistant")
    if (reasoning != null) put("reasoning_content", reasoning)
    put("tool_calls", buildJsonArray {
        calls.forEach { call ->
            add(buildJsonObject {
                put("id", call.id)
                put("type", "function")
                put("function", buildJsonObject {
                    put("name", call.tool)
                    put("arguments", call.args)
                })
            })
        }
    })
}, finishReason = "tool_calls")

private fun response(message: JsonObject, finishReason: String = "stop") = HttpReply(buildJsonObject {
    put("id", "test")
    put("object", "chat.completion")
    put("created", 0)
    put("model", "user-model")
    put("choices", buildJsonArray {
        add(buildJsonObject {
            put("index", 0)
            put("finish_reason", finishReason)
            put("message", message)
        })
    })
}.toString())

internal const val ENCRYPTED = "opaque-encrypted-reasoning"
internal fun astra() = AssistantConnection("https://api.openai.com/v1/", "gpt-6-astra", TEST_KEY)
internal fun responsesReasoning() = buildJsonObject {
    put("type", "reasoning")
    put("id", "rs-test")
    put("summary", buildJsonArray {})
    put("encrypted_content", ENCRYPTED)
}
internal fun responsesCall(id: String, arguments: String = "{}", name: String = "nano_echo") = buildJsonObject {
    put("type", "function_call")
    put("id", "fc-$id")
    put("call_id", id)
    put("name", name)
    put("arguments", arguments)
    put("status", "completed")
}
internal fun responsesMessage(text: String, phase: String = "final_answer") = buildJsonObject {
    put("type", "message")
    put("id", "msg-test")
    put("role", "assistant")
    put("phase", phase)
    put("status", "completed")
    put("content", buildJsonArray {
        add(buildJsonObject {
            put("type", "output_text")
            put("text", text)
            put("annotations", buildJsonArray {})
        })
    })
}
internal fun responsesObject(vararg output: JsonObject, status: String = "completed") = buildJsonObject {
    put("id", "resp-test")
    put("object", "response")
    put("created_at", 0)
    put("model", "gpt-6-astra")
    put("parallel_tool_calls", false)
    put("status", status)
    put("output", JsonArray(output.toList()))
    put("text", buildJsonObject { put("format", buildJsonObject { put("type", "text") }) })
}
internal fun responsesReply(vararg output: JsonObject) = HttpReply(responsesObject(*output).toString())
