package com.skyd.podaura.nano.runtime

import com.skyd.podaura.nano.core.AssistantAnswerKind
import com.skyd.podaura.nano.core.AssistantContent
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.model.bean.AssistantReplyContent
import com.skyd.podaura.nano.model.bean.parts
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

@Serializable
internal data class AssistantOutput(
    val kind: AssistantAnswerKind,
    val text: String,
    val outputs: Map<String, JsonObject> = emptyMap(),
) {
    val isExplanation: Boolean
        get() = kind == AssistantAnswerKind.CLARIFICATION || kind == AssistantAnswerKind.UNSUPPORTED

    fun explanationOrNull(): ValidatedAssistantReply? {
        if (!isExplanation || outputs.isNotEmpty() || text.isBlank() || text.length > AssistantLimits.REPLY_CHARS) {
            return null
        }
        return ValidatedAssistantReply(kind = kind, text = text, results = emptyMap())
    }
}

internal fun modelReply(raw: String, active: List<KoogCapability>): ValidatedAssistantReply {
    val selection = try {
        nanoJson.decodeFromString<AssistantOutput>(raw)
    } catch (_: SerializationException) {
        null
    }
    if (selection != null) return validateOutput(selection, active)
    if (raw.isBlank() || raw.length > AssistantLimits.REPLY_CHARS) throw AssistantException(
        AssistantError.INVALID_OUTPUT
    )
    return ValidatedAssistantReply(
        kind = AssistantAnswerKind.RESULTS,
        text = raw,
        results = emptyMap()
    )
}

internal data class ValidatedAssistantReply(
    val kind: AssistantAnswerKind,
    val text: String,
    val results: Map<String, CapabilityResult>,
    val reference: AssistantContent? = null,
) {
    fun content(): AssistantContent {
        val parts = results.values.flatMap { it.content.parts() }
        return parts.singleOrNull() ?: AssistantReplyContent(
            parts = parts, kind = kind, text = text, reference = reference,
        )
    }
}

/** Combine the registered schemas; the runtime never needs to know their domain fields. */
internal fun outputSchema(capabilities: List<KoogCapability>): JsonObject {
    val definitions = buildMap {
        capabilities.forEach { capability ->
            capability.selectionSchema[$$"$defs"]?.jsonObject?.forEach { (name, schema) ->
                require(name !in this || this[name] == schema) { "Conflicting capability schema: $name" }
                put(name, schema)
            }
        }
    }
    return buildJsonObject {
        put("type", "object")
        put("additionalProperties", false)
        put($$"$defs", JsonObject(definitions))
        put("required", JsonArray(listOf("kind", "text").map(::JsonPrimitive)))
        put("properties", buildJsonObject {
            put("kind", buildJsonObject {
                put("type", "string")
                put("enum", JsonArray(AssistantAnswerKind.entries.map { JsonPrimitive(it.name) }))
            })
            put(
                "text",
                buildJsonObject {
                    put("type", "string")
                    put("maxLength", AssistantLimits.REPLY_CHARS)
                })
            put("outputs", buildJsonObject {
                put("type", "object")
                put("additionalProperties", false)
                put("properties", JsonObject(capabilities.associate { capability ->
                    capability.id to JsonObject(capability.selectionSchema.filterKeys { it != "\$defs" && it != "\$id" })
                }))
            })
        })
    }
}

internal fun validateOutput(
    selection: AssistantOutput,
    capabilities: List<KoogCapability>,
): ValidatedAssistantReply {
    if (selection.isExplanation) {
        return selection.explanationOrNull()
            ?: throw AssistantException(AssistantError.INVALID_OUTPUT)
    }
    val textOnly =
        selection.kind == AssistantAnswerKind.RESULTS && selection.outputs.isEmpty() && selection.text.isNotBlank()
    val invalid = selection.text.length > AssistantLimits.REPLY_CHARS ||
            (selection.outputs.isEmpty() && !textOnly) ||
            selection.outputs.keys.any { id -> capabilities.none { it.id == id } }
    if (invalid) throw AssistantException(AssistantError.INVALID_OUTPUT)

    val results = selection.outputs.mapValues { (id, output) ->
        try {
            capabilities.first { it.id == id }.validate(selection.kind, output)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (expected: AssistantException) {
            throw expected
        } catch (_: Exception) {
            throw AssistantException(AssistantError.INVALID_OUTPUT)
        }
    }
    val count = results.values.sumOf { it.itemCount }
    val invalidCount =
        results.values.any { it.itemCount !in 0..AssistantLimits.RESULT_ITEMS } || count > AssistantLimits.RESULT_ITEMS ||
                (selection.kind == AssistantAnswerKind.RESULTS && count == 0 && !textOnly) ||
                (selection.kind == AssistantAnswerKind.NO_MATCH && count != 0)
    if (invalidCount) {
        throw AssistantException(AssistantError.INVALID_OUTPUT)
    }
    return ValidatedAssistantReply(kind = selection.kind, text = selection.text, results = results)
}
