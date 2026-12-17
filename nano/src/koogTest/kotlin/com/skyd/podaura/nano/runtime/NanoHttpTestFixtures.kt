package com.skyd.podaura.nano.runtime

import ai.koog.prompt.message.MessagePart
import com.skyd.podaura.nano.core.AssistantConnection
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.plugins.HttpTimeoutCapability
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.test.assertEquals

internal const val TEST_KEY = "synthetic-test-secret"
internal fun testConnection() = AssistantConnection("https://example.test/gateway/v1/", "user-model", TEST_KEY)

internal data class HttpReply(val body: String, val status: HttpStatusCode = HttpStatusCode.OK)

internal class HttpScript(
    vararg replies: HttpReply,
    private val respondToResult: ((JsonObject) -> HttpReply)? = null,
) {
    private val replies = ArrayDeque(replies.toList())
    val requests = mutableListOf<JsonObject>()
    val paths = mutableListOf<String>()
    val timeouts = mutableListOf<HttpTimeoutConfig?>()
    fun client() = HttpClient(MockEngine { request ->
        assertEquals("Bearer $TEST_KEY", request.headers[HttpHeaders.Authorization])
        paths += request.url.encodedPath
        timeouts += request.getCapabilityOrNull(HttpTimeoutCapability)
        requests += nanoJson.parseToJsonElement(request.body.toByteArray().decodeToString()).jsonObject
        val next = replies.removeFirstOrNull() ?: checkNotNull(respondToResult)(requests.last())
        respond(next.body, next.status, headersOf(HttpHeaders.ContentType, "application/json"))
    }) { followRedirects = false }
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
