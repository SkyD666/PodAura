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
)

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
        kind = null,
        text = raw,
        results = emptyMap()
    )
}

internal data class ValidatedAssistantReply(
    /** Free text does not declare whether the model answered or asked a question. */
    val kind: AssistantAnswerKind?,
    val text: String,
    val results: Map<String, CapabilityResult>,
) {
    fun content(reference: AssistantContent? = null): AssistantContent {
        val parts = results.values.flatMap { it.content.parts() }
        if (reference == null && parts.size == 1 && kind in setOf(
                AssistantAnswerKind.RESULTS,
                AssistantAnswerKind.NO_MATCH
            )
        ) {
            return parts.single()
        }
        return AssistantReplyContent(
            parts = parts,
            kind = kind ?: AssistantAnswerKind.RESULTS,
            text = text,
            reference = reference,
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
    val explanation =
        selection.kind == AssistantAnswerKind.CLARIFICATION || selection.kind == AssistantAnswerKind.UNSUPPORTED
    val cardKind = if (explanation) AssistantAnswerKind.RESULTS else selection.kind
    val textOnly = selection.outputs.isEmpty() && selection.text.isNotBlank()
    val invalid = selection.text.length > AssistantLimits.REPLY_CHARS ||
            (selection.outputs.isEmpty() && !textOnly) ||
            selection.outputs.keys.any { id -> capabilities.none { it.id == id } }
    if (invalid) throw AssistantException(AssistantError.INVALID_OUTPUT)

    val results = selection.outputs.mapValues { (id, output) ->
        try {
            val capability = capabilities.first { it.id == id }
            val checked = capability.validate(cardKind, output)
            if (cardKind == AssistantAnswerKind.RESULTS && checked.itemCount == 0) {
                capability.validate(AssistantAnswerKind.NO_MATCH, output)
            } else {
                checked
            }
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
                (selection.text.isBlank() && results.values.none { it.content != null }) ||
                (selection.kind == AssistantAnswerKind.NO_MATCH && count != 0)
    if (invalidCount) {
        throw AssistantException(AssistantError.INVALID_OUTPUT)
    }
    return ValidatedAssistantReply(kind = selection.kind, text = selection.text, results = results)
}
