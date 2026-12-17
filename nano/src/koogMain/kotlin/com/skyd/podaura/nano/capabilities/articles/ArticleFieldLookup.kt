package com.skyd.podaura.nano.capabilities.articles

import ai.koog.agents.core.tools.Tool
import ai.koog.agents.core.tools.fail
import ai.koog.prompt.message.MessagePart
import ai.koog.serialization.typeToken
import com.skyd.podaura.api.model.bean.article.ArticleQuery
import com.skyd.podaura.api.model.bean.article.ArticleSearchScope
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleField
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleReferences
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleSearchLimits
import com.skyd.podaura.nano.capabilities.articles.model.bean.forArticlePrompt
import com.skyd.podaura.nano.capabilities.articles.model.repository.LocalArticleSearchRepository
import com.skyd.podaura.nano.capabilities.plainFeedText
import com.skyd.podaura.nano.capabilities.toModelFeedText
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantFailure
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.runtime.nanoJson
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.time.Instant

internal class ArticleFieldLookup(
    private val source: LocalArticleSearchRepository,
    private val scope: ArticleSearchScope,
    private val references: ArticleReferences,
) : Tool<ArticleFieldRequest, JsonObject>(
    argsType = typeToken<ArticleFieldRequest>(),
    resultType = typeToken<JsonObject>(),
    name = "lookup_article_field",
    description = "Read TITLE, SOURCE or DATE by articleId in scope. Omit articleId to list candidates. " +
            "The snapshot preserves recommendation positions. KEEP reuses a pending field.",
) {
    var reference: ArticleReferences? = null
        private set
    private val state get() = reference ?: references
    private val readings = mutableListOf<JsonObject>()
    private val requestedIds = mutableSetOf<String>()
    private val items =
        references.items.take(ArticleSearchLimits.RECOMMENDATIONS).withIndex().toList()
    private val restricted = scope as? ArticleSearchScope.Restricted
    private val referenceIds =
        items.map { it.value.id }.toSet() + listOfNotNull(references.selectedId)
    private val visibleIds =
        referenceIds.filterTo(mutableSetOf()) { restricted == null || it in restricted.articleIds }
    private val authorized get() = items.filter { it.value.id in visibleIds }
    private var authorizationFailure: AssistantFailure? = null

    suspend fun prepare() {
        val scope = restricted?.takeIf { it.feedUrls.isNotEmpty() } ?: return
        val unchecked = referenceIds.filterNot { it in scope.articleIds }
        if (unchecked.isEmpty()) return
        val fromFeeds = try {
            source.resolve(scope = scope, articleIds = unchecked, query = ArticleQuery())
                .map { it.articleId }.toSet()
        } catch (error: AssistantException) {
            authorizationFailure = error.error
            return
        }
        visibleIds += fromFeeds
    }

    fun snapshot(titleLimit: Int) = buildJsonObject {
        put("items", buildJsonArray {
            for ((index, item) in authorized) {
                add(buildJsonObject {
                    put("id", item.id)
                    put("position", index + 1)
                    put("title", item.title.forArticlePrompt(titleLimit))
                    item.displayedTitle?.let {
                        put(
                            "displayedTitle",
                            it.forArticlePrompt(titleLimit)
                        )
                    }
                })
            }
        })
        put("selectedId", state.selectedId?.takeIf { it in visibleIds })
        put("pendingField", state.pendingField?.name)
        put("needsSelection", state.needsSelection)
        put("choiceIds", nanoJson.encodeToJsonElement(state.choiceIds.filter { it in visibleIds }))
        put("fields", buildJsonArray {
            readings.forEach { reading ->
                add(buildJsonObject {
                    for (key in listOf("status", "error", "articleId", "field")) {
                        reading[key]?.let { put(key, it) }
                    }
                    reading["value"]?.jsonPrimitive?.contentOrNull?.let {
                        put("value", it.forArticlePrompt(titleLimit))
                    }
                })
            }
        })
    }

    fun admit(call: MessagePart.Tool.Call): MessagePart.Tool.Result? {
        val args = try {
            nanoJson.decodeFromString<ArticleFieldRequest>(call.args)
        } catch (_: SerializationException) {
            null
        }
        return if (args == null) {
            MessagePart.Tool.Result(
                id = call.id,
                tool = call.tool,
                output = """{"error":"INVALID_ARGUMENT"}""",
                isError = true
            )
        } else null
    }

    override suspend fun execute(args: ArticleFieldRequest): JsonObject {
        val result = try {
            lookup(args)
        } catch (error: AssistantException) {
            buildJsonObject {
                put("status", "READ_FAILED")
                put("error", error.error.toString())
                put("articleId", args.articleId)
                put("field", args.articleField?.name)
            }
        }
        if (requestedIds.size > 1 && state.selectedId != null) {
            reference = state.copy(selectedId = null)
        }
        readings += result
        return result
    }

    private suspend fun lookup(args: ArticleFieldRequest): JsonObject {
        val id = args.articleId
        if (id != null && (id.isBlank() || id.length > 256)) fail("INVALID_ARTICLE_ID")
        val field =
            if (args.articleField == LookupField.KEEP) state.pendingField else args.articleField?.field
        val knownOutsideScope =
            (restricted != null && restricted.feedUrls.isEmpty() && id !in restricted.articleIds) ||
                    (authorizationFailure == null && id in referenceIds && id !in visibleIds)
        if (id != null && !knownOutsideScope) requestedIds += id
        val focusedId = id?.takeIf { requestedIds.size == 1 }
        if (args.articleField == LookupField.UNSUPPORTED) {
            reference = state.copy(
                selectedId = focusedId?.takeIf { it in visibleIds },
                pendingField = null,
                needsSelection = false,
                choiceIds = emptyList(),
            )
            return buildJsonObject { put("status", "UNSUPPORTED_FIELD") }
        }
        if (id == null || knownOutsideScope) {
            authorizationFailure?.let { throw AssistantException(it) }
            val choices =
                authorized.filter { it.value.id in state.choiceIds }.ifEmpty { authorized }
            reference = state.copy(
                selectedId = null,
                pendingField = field.takeIf { choices.isNotEmpty() },
                needsSelection = choices.isNotEmpty(),
                choiceIds = choices.map { it.value.id },
            )
            return buildJsonObject {
                put("status", if (id == null) "CANDIDATES" else "ARTICLE_UNAVAILABLE")
                id?.let { put("articleId", it) }
                put("field", field?.name)
                put("candidates", buildJsonArray {
                    for ((index, item) in choices) {
                        add(buildJsonObject {
                            put("id", item.id)
                            put("position", index + 1)
                            put("title", item.title.forArticlePrompt(200))
                        })
                    }
                })
            }
        }
        if (field == null) {
            if (id in visibleIds) {
                reference = state.copy(
                    selectedId = focusedId,
                    pendingField = null,
                    needsSelection = false,
                    choiceIds = emptyList()
                )
            }
            return buildJsonObject {
                put("articleId", id)
                put("status", "FIELD_UNSPECIFIED")
            }
        }
        val row = source.record(scope = scope, articleId = id)
        val value = when (field) {
            ArticleField.TITLE -> row?.title
            ArticleField.SOURCE -> {
                val name = row?.sourceNickname?.takeIf { it.isNotBlank() } ?: row?.sourceTitle
                name?.plainFeedText()?.toModelFeedText(limit = AssistantLimits.REPLY_CHARS)
            }

            ArticleField.DATE -> row?.dateMillis?.let {
                Instant.fromEpochMilliseconds(it)
                    .toLocalDateTime(TimeZoneContext.System.currentTimeZone()).date.toString()
            }
        }?.takeIf { it.isNotBlank() }?.forArticlePrompt(AssistantLimits.REPLY_CHARS)
        if (row != null) {
            visibleIds += id
            reference = state.copy(
                selectedId = focusedId,
                pendingField = null,
                needsSelection = false,
                choiceIds = emptyList(),
                items = state.items.map { item ->
                    if (item.id == id && field == ArticleField.TITLE) {
                        item.copy(displayedTitle = value?.takeUnless { it == item.title })
                    } else item
                },
            )
        } else if (state.selectedId == id) {
            visibleIds.remove(id)
            reference = state.copy(selectedId = null)
        }
        return buildJsonObject {
            put("articleId", id)
            put("field", field.name)
            put(
                "status", when {
                    row == null -> "ARTICLE_UNAVAILABLE"
                    value == null -> "FIELD_MISSING"
                    else -> "FOUND"
                }
            )
            put("value", value)
        }
    }
}
