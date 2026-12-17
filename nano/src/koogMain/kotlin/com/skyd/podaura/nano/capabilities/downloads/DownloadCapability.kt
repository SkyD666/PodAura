package com.skyd.podaura.nano.capabilities.downloads

import ai.koog.agents.core.tools.Tool
import ai.koog.agents.core.tools.fail
import ai.koog.prompt.message.MessagePart
import ai.koog.serialization.typeToken
import com.skyd.podaura.api.model.bean.article.ArticleSearchScope
import com.skyd.podaura.api.model.bean.feed.FeedQuery
import com.skyd.podaura.api.model.repository.IDownloadQueueRepository
import com.skyd.podaura.api.model.repository.IFeedRepository
import com.skyd.podaura.nano.capabilities.ArticleTargetContext
import com.skyd.podaura.nano.capabilities.ArticleTargetSource
import com.skyd.podaura.nano.capabilities.ArticleTargets
import com.skyd.podaura.nano.capabilities.SubscriptionTargetSource
import com.skyd.podaura.nano.capabilities.agreedTargets
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleSearchLimits
import com.skyd.podaura.nano.capabilities.displayTitle
import com.skyd.podaura.nano.capabilities.downloads.model.DownloadContent
import com.skyd.podaura.nano.capabilities.downloads.model.DownloadFeedReference
import com.skyd.podaura.nano.capabilities.downloads.model.DownloadHistoryCodec
import com.skyd.podaura.nano.capabilities.downloads.model.compactDownloadReceipt
import com.skyd.podaura.nano.capabilities.downloads.model.downloadEvidence
import com.skyd.podaura.nano.capabilities.downloads.model.merge
import com.skyd.podaura.nano.capabilities.downloads.model.page
import com.skyd.podaura.nano.capabilities.downloads.selection.DownloadSelection
import com.skyd.podaura.nano.capabilities.downloads.selection.DownloadSelectionValidator
import com.skyd.podaura.nano.capabilities.downloads.selection.ValidatedDownloadPlan
import com.skyd.podaura.nano.capabilities.filterValuesNotNull
import com.skyd.podaura.nano.capabilities.toModelFeedText
import com.skyd.podaura.nano.core.AssistantAnswerKind
import com.skyd.podaura.nano.core.AssistantContext
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantHistorySnapshot
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.AssistantTurnRequest
import com.skyd.podaura.nano.model.bean.AssistantReplyContent
import com.skyd.podaura.nano.runtime.AppActionTool
import com.skyd.podaura.nano.runtime.CapabilityGuide
import com.skyd.podaura.nano.runtime.CapabilityResult
import com.skyd.podaura.nano.runtime.KoogCapability
import com.skyd.podaura.nano.runtime.KoogPlanFactory
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.TimeZoneContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.koin.core.qualifier.named
import org.koin.dsl.module

/** Validates selections against local evidence before the conversation submits them. */
internal class DownloadCapability(
    private val repository: IDownloadQueueRepository,
    private val request: AssistantTurnRequest,
    private val scope: ArticleSearchScope,
    private val articleTargets: ArticleTargets,
    private val feedCandidates: () -> Map<String, DownloadFeedReference>,
    private val findSubscriptions: suspend (List<String>) -> List<DownloadFeedReference>,
) : KoogCapability {
    override val id = DownloadHistoryCodec.capabilityId
    private val evidence = request.downloadEvidence
    private val historyTool = DownloadHistoryTool(evidence)
    private val attachmentTool = DownloadAttachmentsTool { id ->
        repository.articlesByIds(listOf(id))
            .singleOrNull { it.articleId == id && selectionValidator.authorized(it) }
    }
    private val submitted = evidence.resumed.toMutableList()

    override val guide = CapabilityGuide(
        summary = "Download episodes, subscriptions or file links and resolve pending choices.",
        details = """
            Group candidate article IDs in articleAlternatives. For feeds use feedId with latest, allEpisodes or local dates [publishedFrom, publishedBefore) in YYYY-MM-DD.
            Use attachmentFormat (extension, MIME type or category), allAttachments or attachmentIds (listed IDs or exact URLs with articleIds).
            Exclusions take EPISODE (title), FORMAT or FILENAME with optional episodeTitle.
            A feed with scopeClarificationId keeps the original range and exclusions.
        """.trimIndent(),
        initiallyLoaded = submitted.isNotEmpty(),
    )

    override val tools = buildList<Tool<*, *>> {
        add(attachmentTool)
        add(object : Tool<DownloadSelection, String>(
            argsType = typeToken<DownloadSelection>(),
            resultType = typeToken<String>(),
            name = "submit_download",
            description = """
                Queue downloads by articleIds, one-based recommendationPositions, feeds or directLinks (HTTP(S) files as {"url":"…"}).
                Resolve choices with choiceId and optionIds or allOptions. For feed ranges, exclusions, attachments or alternatives, load downloads with details=true.
            """.trimIndent(),
        ), AppActionTool {
            override suspend fun execute(args: DownloadSelection): String {
                val plan = try {
                    downloadPlan(args)
                } catch (e: AssistantException) {
                    fail(e.error.toString())
                }
                val submit = evidence.submit ?: fail(AssistantError.UNAVAILABLE.name)
                val result = try {
                    submit(plan)
                } catch (e: AssistantException) {
                    fail(e.error.toString())
                }
                submitted += result
                return result.receipt().toString()
            }
        })
        if (evidence.submit != null || (evidence.currentTurnId ?: 0) > 1 ||
            evidence.pendingSelections.isNotEmpty()
        ) {
            add(historyTool)
        }
    }
    override val selectionSchema = buildJsonObject {
        put("type", "object")
        put("additionalProperties", false)
    }

    override val instructions = "Use submit_download for new requests and follow-up choices."

    override val selectionInstructions = """
        Distinguish queued files, existing downloads, issues and pending choices. Show only saved receipts.
        {"kind":"RESULTS","text":"","outputs":{"$id":{}}}
    """.trimIndent()

    private var contextArticles = emptyMap<String, String>()
    private var contextFeeds = emptyList<DownloadFeedReference>()
    private val selectionValidator = DownloadSelectionValidator(
        repository = repository,
        scope = scope,
        timeZone = TimeZoneContext.System.currentTimeZone(),
    )

    override suspend fun prepare() {
        val restricted = scope as? ArticleSearchScope.Restricted
        val contextIds = restricted?.articleIds
            .orEmpty()
            .take(ArticleSearchLimits.CANDIDATES)
            .toSet()
        val recentIds =
            articleTargets.focusedArticleId?.let(::listOf) ?: articleTargets.recentArticleIds
        val articles = availableEvidence {
            if (contextIds.isEmpty() && recentIds.isEmpty()) emptyList()
            else repository.articlesByIds((contextIds + recentIds).toList())
        }.orEmpty()
        contextArticles = articles
            .filter { it.articleId in contextIds }
            .associate { it.articleId to it.title }
        val recentFeeds = articles.filter { it.articleId in recentIds }.map { it.feedUrl }
        val feedUrls = restricted?.feedUrls?.toList() ?: recentFeeds
        val wanted = feedUrls.distinct().take(AssistantLimits.RESULT_ITEMS)
        contextFeeds = if (wanted.isEmpty()) {
            emptyList()
        } else {
            availableEvidence { findSubscriptions(wanted) }.orEmpty()
        }
    }

    private suspend fun <T> availableEvidence(read: suspend () -> T): T? = try {
        read()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // A failed enrichment is unavailable evidence. It does not invalidate unrelated targets.
        null
    }

    private fun feeds(): Map<String, DownloadFeedReference> {
        val restricted = scope as? ArticleSearchScope.Restricted
        val pending = evidence.pendingSelections
            .flatMap { it.scopeClarifications }
            .mapNotNull { entry -> entry.feed?.let { "scope-${entry.id}" to it } }
        val identifying = pending +
                contextFeeds.mapIndexed { index, feed -> "context-feed-${index + 1}" to feed } +
                evidence.localFeeds.mapIndexed { index, feed -> "remembered-feed-${index + 1}" to feed } +
                feedCandidates().toList()
        return identifying
            .filter { (_, feed) -> restricted == null || feed.feedUrl in restricted.feedUrls }
            .toMap()
    }

    override fun admit(call: MessagePart.Tool.Call) = null
    override fun history(snapshot: AssistantHistorySnapshot, textLimit: Int) =
        JsonPrimitive(snapshot.summary.take(AssistantLimits.HISTORY_REPLY_CHARS))

    override fun snapshot(textLimit: Int) = buildJsonObject {
        if (submitted.isNotEmpty()) {
            put("submitted", buildJsonArray {
                submitted.forEach { content ->
                    val receipt = content.receipt()
                    add(if (textLimit == 0) receipt.compactDownloadReceipt() else receipt)
                }
            })
        }
        val labelChars = textLimit.coerceIn(32, 150)
        val entries = when {
            textLimit == 0 -> 8
            textLimit <= 160 -> 16
            else -> 24
        }
        attachmentTool.snapshot(labelLimit = labelChars, compact = textLimit == 0)
            .takeIf { it.isNotEmpty() }
            ?.let { put("listedAttachments", it) }
        articleTargets.focusedArticleId?.let { put("focusedArticleId", it) }
        evidence.latestMessageId?.let { put("lastDownloadTurnId", it) }
        put("recommendations", buildJsonArray {
            articleTargets.recentArticleIds.take(entries).forEachIndexed { index, id ->
                add(buildJsonObject {
                    put("position", index + 1)
                    put("articleId", id)
                })
            }
        })
        put("contextArticles", articleEntries(contextArticles, labelChars, entries))
        put(
            "rememberedArticles",
            articleEntries(articleTargets.rememberedArticles, labelChars, entries)
        )
        put("subscriptions", buildJsonArray {
            feeds().entries.take(entries).forEach { (id, feed) ->
                add(buildJsonObject {
                    put("feedId", id)
                    put("title", feed.title.toModelFeedText(labelChars))
                })
            }
        })
        evidence.currentTurnId?.let { put("currentTurnId", it) }
        if (evidence.loadPendingPage != null) put("earlierDownloadHistoryAvailable", true)
        val pending = evidence.pendingSelections.asReversed()
        put(
            "pendingTurnIds",
            buildJsonArray {
                pending.take(AssistantLimits.RESULT_ITEMS)
                    .forEach { add(JsonPrimitive(it.originTurnId)) }
            }
        )
        put("pendingDownloads", buildJsonArray {
            var remaining = if (textLimit > 160) AssistantLimits.RESULT_ITEMS * 4 else entries
            for (batch in pending) {
                if (remaining <= 0) break
                add(batch.page(offset = 0, limit = remaining, textLimit = textLimit))
                remaining -= batch.scopeClarifications.size + batch.choices.sumOf { it.options.size }
            }
        })
        if (historyTool.messages.isNotEmpty()) {
            put("requestedUserMessages", buildJsonObject {
                historyTool.messages.forEach { (turn, message) -> put(turn.toString(), message) }
            })
        }
        if (historyTool.pages.isNotEmpty()) {
            put("requestedHistory", buildJsonArray {
                historyTool.pages.forEach { (reference, batch) ->
                    add(
                        batch.page(
                            offset = reference.offset,
                            limit = AssistantLimits.RESULT_ITEMS,
                            textLimit = textLimit
                        )
                    )
                }
            })
        }
    }

    private fun articleEntries(articles: Map<String, String>, labelChars: Int, entries: Int) =
        buildJsonArray {
            articles.entries.take(entries).forEach { (id, title) ->
                add(buildJsonObject {
                    put("articleId", id)
                    put("title", title.take(labelChars))
                })
            }
        }

    override fun validate(kind: AssistantAnswerKind, output: JsonObject): CapabilityResult {
        require(kind == AssistantAnswerKind.RESULTS && output.isEmpty() && submitted.isNotEmpty())
        val cards = submitted.groupBy { it.originTurnId ?: evidence.currentTurnId }
            .values.map { it.reduce(DownloadContent::merge) }
        return CapabilityResult(
            content = cards.singleOrNull() ?: AssistantReplyContent(
                parts = cards,
                kind = kind,
                text = "",
            ),
            itemCount = cards.size,
        )
    }

    private fun DownloadContent.receipt() =
        receipt(currentTurnId = evidence.currentTurnId, earlier = evidence.pendingSelections)

    private suspend fun downloadPlan(selection: DownloadSelection): ValidatedDownloadPlan {
        val selectedIds = selection.choices.mapTo(mutableSetOf()) { it.choiceId }
        selection.scopeClarificationId?.let(selectedIds::add)
        if (selectedIds.isNotEmpty()) {
            evidence.findPending?.invoke(selectedIds)
        }
        val current = articleTargets.currentArticles()
        return selectionValidator.validate(
            selection = selection,
            request = request,
            knownArticles = articleTargets.candidates(contextArticles, current),
            listedAttachments = attachmentTool.targets,
            feeds = feeds(),
            recentArticleIds = articleTargets.recentArticleIds,
        )
    }
}

internal actual val downloadRuntimeModule = module {
    single<KoogPlanFactory>(named(DownloadHistoryCodec.capabilityId)) {
        val downloads = get<IDownloadQueueRepository>()
        val subscriptions = get<IFeedRepository>()
        KoogPlanFactory { request, sources ->
            val scope = when (val context = request.context) {
                AssistantContext.Empty -> ArticleSearchScope.All
                is ArticleTargetContext -> context.scope
                else -> return@KoogPlanFactory null
            }
            val articles =
                ArticleTargets(sources.filterIsInstance<ArticleTargetSource>() + request.evidence.filterIsInstance<ArticleTargetSource>())
            val feeds = sources.filterIsInstance<SubscriptionTargetSource>() +
                    request.evidence.filterIsInstance<SubscriptionTargetSource>()
            DownloadCapability(
                repository = downloads,
                request = request,
                scope = scope,
                articleTargets = articles,
                feedCandidates = { agreedTargets(feeds.map { it.currentSubscriptions() }).filterValuesNotNull() },
                findSubscriptions = { urls ->
                    subscriptions.query(FeedQuery(withinFeedUrls = urls, limit = urls.size))
                        .filter { it.url in urls }
                        .map { DownloadFeedReference(title = it.displayTitle(), feedUrl = it.url) }
                },
            )
        }
    }
}
