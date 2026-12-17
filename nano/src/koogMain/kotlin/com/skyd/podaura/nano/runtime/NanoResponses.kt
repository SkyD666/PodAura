package com.skyd.podaura.nano.runtime

import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.AssistantReasoningEffort
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Per-transport state; only this turn's tool exchanges are retained, never chat history. */
internal class NanoResponses(private val reasoningEffort: AssistantReasoningEffort) {
    private data class Exchange(val output: JsonArray, val projected: List<JsonObject>)

    private val exchanges = mutableListOf<Exchange>()

    fun request(body: String): String {
        val request = nanoJson.parseToJsonElement(body).jsonObjectOrFail()
        val input = (request["input"] as? JsonArray)?.toMutableList() ?: invalidResponse()
        // Koog 1.3 drops message phase/id and splits content parts. Restore exact output items,
        // anchored by unique tool call IDs, so reasoning and commentary keep their original order.
        for (exchange in exchanges.asReversed()) {
            val anchor = exchange.projected.indexOfFirst { it.text("type") == "function_call" }
            val callId = exchange.projected[anchor].text("call_id")
            val found = input.indexOfFirst {
                it is JsonObject && it.text("type") == "function_call" && it.text("call_id") == callId
            }
            if (found < 0) continue // Selection/reply prompts intentionally contain fresh snapshots.
            val start = found - anchor
            if (start < 0 || start + exchange.projected.size > input.size ||
                exchange.projected.indices.any {
                    !matches(
                        exchange.projected[it],
                        input[start + it]
                    )
                }
            ) invalidResponse()
            repeat(exchange.projected.size) { input.removeAt(start) }
            input.addAll(start, exchange.output)
        }
        return JsonObject(request.toMutableMap().apply {
            put("input", JsonArray(input))
            put("store", JsonPrimitive(false))
            put("include", buildJsonArray { add(JsonPrimitive("reasoning.encrypted_content")) })
            put("reasoning", buildJsonObject { put("effort", reasoningEffort.id) })
            remove("temperature")
            remove("top_p")
            remove("top_logprobs")
            remove("logprobs")
            (request["tools"] as? JsonArray)?.let { tools ->
                put("tools", JsonArray(tools.map { tool ->
                    val function = tool.jsonObjectOrFail()
                    if (function.text("type") != "function") invalidResponse()
                    JsonObject(function + ("strict" to JsonPrimitive(false)))
                }))
            }
        }).toString()
    }

    fun response(body: String) {
        val response = nanoJson.parseToJsonElement(body).jsonObjectOrFail()
        val output = completedOutput(response)
        if (output.none { (it as? JsonObject)?.text("type") == "function_call" }) return
        if (exchanges.size >= AssistantLimits.MODEL_CALLS) throw AssistantException(AssistantError.BUDGET_EXHAUSTED)
        val projected = output.flatMap { item ->
            val value = item.jsonObjectOrFail()
            when (value.text("type")) {
                "reasoning", "function_call" -> listOf(value)
                "message" -> (value["content"] as? JsonArray)?.map { content ->
                    val part = content.jsonObjectOrFail()
                    val text = part.text("text") ?: part.text("refusal") ?: invalidResponse()
                    buildJsonObject {
                        put("type", "message")
                        put("text", text)
                    }
                } ?: invalidResponse()

                else -> invalidResponse()
            }
        }
        val knownIds = exchanges
            .flatMap { it.projected }
            .filter { it.text("type") == "function_call" }
            .map { it.text("call_id") }
        val newIds = projected
            .filter { it.text("type") == "function_call" }
            .map { it.text("call_id") }
        if (newIds.any { it.isNullOrBlank() || it in knownIds } || newIds.distinct().size != newIds.size) invalidResponse()
        exchanges += Exchange(output, projected)
    }

    private fun matches(expected: JsonObject, actual: JsonElement): Boolean {
        val item = actual as? JsonObject ?: return false
        if (item.text("type") != expected.text("type")) return false
        return when (expected.text("type")) {
            "reasoning" -> item.text("id") == expected.text("id")
            "function_call" -> listOf("call_id", "name", "arguments")
                .all { item[it] == expected[it] }

            "message" -> item.text("role") == "assistant" &&
                    ((item["content"] as? JsonArray)?.singleOrNull() as? JsonObject)?.text("text") == expected.text(
                "text"
            )

            else -> false
        }
    }
}

private fun completedOutput(response: JsonObject): JsonArray {
    if (response.text("status") != "completed" ||
        response["error"].let { it != null && it != JsonNull } ||
        response["incomplete_details"].let { it != null && it != JsonNull }
    ) {
        invalidResponse()
    }
    val output = response["output"] as? JsonArray ?: invalidResponse()
    if (output.isEmpty() || output.any {
            it !is JsonObject || it.text("status")
                .let { status -> status != null && status != "completed" }
        }
    ) {
        invalidResponse()
    }
    return output
}

private fun JsonObject.text(name: String) =
    (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonElement.jsonObjectOrFail() = this as? JsonObject ?: invalidResponse()
private fun invalidResponse(): Nothing = throw AssistantException(AssistantError.INVALID_OUTPUT)
