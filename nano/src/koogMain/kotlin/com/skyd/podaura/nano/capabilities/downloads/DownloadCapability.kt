package com.skyd.podaura.nano.capabilities.downloads

import ai.koog.agents.core.tools.Tool
import ai.koog.prompt.message.MessagePart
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
import com.skyd.podaura.nano.capabilities.filterValuesNotNull
import com.skyd.podaura.nano.capabilities.toModelFeedText
import com.skyd.podaura.nano.core.AssistantAnswerKind
import com.skyd.podaura.nano.core.AssistantContext
import com.skyd.podaura.nano.core.AssistantHistorySnapshot
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.AssistantTurnRequest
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

/** Exposes download inspection and submission tools with scope and URL validation. */
internal class DownloadCapability(
    private val repository: IDownloadQueueRepository,
    request: AssistantTurnRequest,
    private val scope: ArticleSearchScope,
    private val articleTargets: ArticleTargets,
    private val feedCandidates: () -> Map<String, DownloadFeedReference>,
    private val findSubscriptions: suspend (List<String>) -> List<DownloadFeedReference>,
) : KoogCapability {
    override val id = DownloadHistoryCodec.capabilityId
    private val evidence = request.downloadEvidence
    private val submitted = evidence.resumed.toMutableList()
    private var contextArticles = emptyMap<String, String>()
    private var contextFeeds = emptyList<DownloadFeedReference>()

    private val downloadTools = DownloadTools(
        repository = repository,
        scope = scope,
        timeZone = TimeZoneContext.System.currentTimeZone(),
        feeds = ::feeds,
        articleTargets = articleTargets,
        contextArticles = { contextArticles },
        submit = evidence.submit,
        onSubmitted = { submitted += it },
    )

    override val guide = CapabilityGuide(
        summary = "Inspect episode files or subscription episodes and queue downloads.",
        details = """
            Use list_feed_episodes to inspect or filter episodes in a subscription and list_download_attachments to inspect files for an episode.
            Use submit_download with articleIds, 1-based recommendationPositions, attachmentIds (include articleIds across turns or re-list attachments), feeds ranges (latest, allEpisodes or YYYY-MM-DD [publishedFrom, publishedBefore)), or HTTP(S) directLinks.
            Optional mediaKind (AUDIO, VIDEO, PLAYLIST, OTHER) filters episode files; set allAttachments=true to download all matching files, or pick specific attachmentIds.
        """.trimIndent(),
        initiallyLoaded = submitted.isNotEmpty(),
    )

    override val tools: List<Tool<*, *>> = downloadTools.allTools()

    override val selectionSchema = buildJsonObject {
        put("type", "object")
        put("additionalProperties", false)
    }

    override val instructions =
        "Use list_feed_episodes or list_download_attachments to inspect or filter episodes and files. Use submit_download to queue downloads. When targets or ranges are unclear, ask the user in your reply."

    override val selectionInstructions = """
        Distinguish queued files, existing downloads, issues, and any episodes needing file selection. Show only saved receipts.
        {"kind":"RESULTS","text":"","outputs":{"$id":{}}}
    """.trimIndent()

    override suspend fun prepare() {
        val restricted = scope as? ArticleSearchScope.Restricted
        val contextIds = restricted?.articleIds
            .orEmpty()
            .take(ArticleSearchLimits.CANDIDATES)
            .toSet()
        val recentIds =
            articleTargets.focusedArticleId?.let(::listOf) ?: articleTargets.recentArticleIds
        val articles = availableEvidence {
            if (contextIds.isEmpty() && recentIds.isEmpty()) {
                emptyList()
            } else {
                repository.articlesByIds((contextIds + recentIds).toList())
            }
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
        val identifying =
            contextFeeds.mapIndexed { index, feed -> "context-feed-${index + 1}" to feed } +
                    evidence.localFeeds.mapIndexed { index, feed ->
                        "remembered-feed-${index + 1}" to feed
                    } +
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
                    add(content.receipt(compact = textLimit == 0))
                }
            })
        }
        val labelChars = textLimit.coerceIn(32, 150)
        val entries = when {
            textLimit == 0 -> 8
            textLimit <= 160 -> 16
            else -> 24
        }
        downloadTools.lastFeedPageSnapshot(labelLimit = labelChars, maxEntries = entries)
            ?.let { put("lastFeedPage", it) }
        downloadTools.attachmentsSnapshot(labelLimit = labelChars, maxEntries = entries)
            .takeIf { it.isNotEmpty() }
            ?.let { put("listedAttachments", it) }
        articleTargets.focusedArticleId?.let { put("focusedArticleId", it) }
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
            articleEntries(articleTargets.rememberedArticles, labelChars, entries),
        )
        put("subscriptions", buildJsonArray {
            feeds().entries.take(entries).forEach { (id, feed) ->
                add(buildJsonObject {
                    put("feedId", id)
                    put("title", feed.title.toModelFeedText(labelChars))
                })
            }
        })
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
        val card = submitted.reduce(DownloadContent::merge)
        return CapabilityResult(
            content = card,
            itemCount = 1,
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
            val articles = ArticleTargets(
                sources.filterIsInstance<ArticleTargetSource>() +
                        request.evidence.filterIsInstance<ArticleTargetSource>()
            )
            val feeds = sources.filterIsInstance<SubscriptionTargetSource>() +
                    request.evidence.filterIsInstance<SubscriptionTargetSource>()
            DownloadCapability(
                repository = downloads,
                request = request,
                scope = scope,
                articleTargets = articles,
                feedCandidates = {
                    agreedTargets(feeds.map { it.currentSubscriptions() }).filterValuesNotNull()
                },
                findSubscriptions = { urls ->
                    subscriptions.query(FeedQuery(withinFeedUrls = urls, limit = urls.size))
                        .filter { it.url in urls }
                        .map { DownloadFeedReference(title = it.displayTitle(), feedUrl = it.url) }
                },
            )
        }
    }
}
