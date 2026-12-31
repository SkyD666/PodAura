package com.skyd.podaura.nano.capabilities.downloads

import ai.koog.agents.core.tools.Tool
import ai.koog.agents.core.tools.fail
import ai.koog.serialization.typeToken
import com.skyd.podaura.api.model.bean.article.ArticleSearchScope
import com.skyd.podaura.api.model.bean.download.AttachmentMediaKind
import com.skyd.podaura.api.model.bean.download.DownloadArticle
import com.skyd.podaura.api.model.bean.download.DownloadArticleScope
import com.skyd.podaura.api.model.bean.download.DownloadAttachment
import com.skyd.podaura.api.model.bean.download.DownloadTarget
import com.skyd.podaura.api.model.repository.IDownloadQueueRepository
import com.skyd.podaura.nano.capabilities.ArticleTargets
import com.skyd.podaura.nano.capabilities.toModelFeedText
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.runtime.AppActionTool
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable
internal data class ListDownloadAttachmentsArgs(
    val articleId: String,
    val offset: Int = 0,
)

@Serializable
internal data class ListFeedEpisodesArgs(
    val feedId: String,
    val publishedFrom: String? = null,
    val publishedBefore: String? = null,
    val latest: Int? = null,
    val offset: Int = 0,
)

@Serializable
internal enum class DownloadMediaKind {
    AUDIO,
    VIDEO,
    PLAYLIST,
    OTHER;

    fun matches(kind: AttachmentMediaKind): Boolean = when (this) {
        AUDIO -> kind == AttachmentMediaKind.Audio
        VIDEO -> kind == AttachmentMediaKind.Video
        PLAYLIST -> kind == AttachmentMediaKind.Playlist
        OTHER -> kind == AttachmentMediaKind.Other
    }
}

@Serializable
internal data class SubmitDownloadArgs(
    val articleIds: List<String> = emptyList(),
    val recommendationPositions: List<Int> = emptyList(),
    val attachmentIds: List<String> = emptyList(),
    val feeds: List<DownloadFeedRange> = emptyList(),
    val directLinks: List<String> = emptyList(),
    val mediaKind: DownloadMediaKind? = null,
    val allAttachments: Boolean = false,
)

@Serializable
internal data class DownloadFeedRange(
    val feedId: String,
    val publishedFrom: String? = null,
    val publishedBefore: String? = null,
    val latest: Int? = null,
    val allEpisodes: Boolean = false,
)

internal class DownloadTools(
    private val repository: IDownloadQueueRepository,
    private val scope: ArticleSearchScope,
    private val timeZone: TimeZone,
    private val feeds: () -> Map<String, DownloadFeedReference>,
    private val articleTargets: ArticleTargets,
    private val contextArticles: () -> Map<String, String>,
    private val submit: (suspend (DownloadPlan) -> DownloadContent)?,
    private val onSubmitted: (DownloadContent) -> Unit,
) {
    private data class ListedAttachment(
        val target: DownloadTarget.Attachment,
        val file: DownloadAttachment,
        val position: Int,
    )

    private data class AmbiguousArticle(
        val articleId: String,
        val title: String,
        val totalFiles: Int,
        val matchingFiles: Int,
        val filteredByKind: Boolean,
        val files: List<ListedAttachment>,
    )

    private data class ListedFeedEpisode(
        val articleId: String,
        val title: String,
        val totalFiles: Int,
    )

    private data class ListedFeedPage(
        val feedId: String,
        val feedTitle: String,
        val offset: Int,
        val totalEpisodes: Int,
        val nextOffset: Int?,
        val episodes: List<ListedFeedEpisode>,
    )

    private class DownloadToolError(val code: String) : IllegalArgumentException(code)

    private data class DateBounds(
        val fromMillis: Long?,
        val beforeMillis: Long?,
    )

    private val listedById = linkedMapOf<String, ListedAttachment>()
    private val listedByArticle = linkedMapOf<String, MutableList<ListedAttachment>>()
    private val totalsByArticle = linkedMapOf<String, Int>()
    private val listedEpisodeTitles = mutableMapOf<String, String>()
    private var lastFeedPage: ListedFeedPage? = null

    fun authorized(article: DownloadArticle): Boolean = when (scope) {
        ArticleSearchScope.All -> true
        is ArticleSearchScope.Restricted ->
            article.articleId in scope.articleIds || article.feedUrl in scope.feedUrls
    }

    fun allTools(): List<Tool<*, *>> = listOf(
        listAttachmentsTool(),
        listFeedEpisodesTool(),
        submitDownloadTool(),
    )

    fun lastFeedPageSnapshot(labelLimit: Int, maxEntries: Int): JsonObject? {
        val page = lastFeedPage ?: return null
        return buildJsonObject {
            put("feedId", page.feedId)
            put("feedTitle", page.feedTitle.take(labelLimit))
            put("offset", page.offset)
            put("totalEpisodes", page.totalEpisodes)
            page.nextOffset?.let { put("nextOffset", it) }
            put("episodes", buildJsonArray {
                page.episodes.take(maxEntries).forEach { episode ->
                    add(buildJsonObject {
                        put("articleId", episode.articleId)
                        put("title", episode.title.take(labelLimit))
                        put("totalFiles", episode.totalFiles)
                    })
                }
            })
        }
    }

    fun attachmentsSnapshot(labelLimit: Int, maxEntries: Int): JsonArray = buildJsonArray {
        var remaining = maxEntries
        for ((articleId, entries) in listedByArticle.entries.toList().asReversed()) {
            if (remaining <= 0) break
            val shown = entries.sortedBy { it.position }.take(remaining)
            if (shown.isEmpty()) continue
            remaining -= shown.size
            add(buildJsonObject {
                put("articleId", articleId)
                listedEpisodeTitles[articleId]?.let { put("title", it.take(labelLimit)) }
                totalsByArticle[articleId]?.let { put("totalFiles", it) }
                put("files", buildJsonArray {
                    shown.forEach { entry ->
                        add(entry.describe(labelLimit = labelLimit))
                    }
                })
            })
        }
    }

    private fun listAttachmentsTool(): Tool<ListDownloadAttachmentsArgs, JsonObject> =
        object : Tool<ListDownloadAttachmentsArgs, JsonObject>(
            argsType = typeToken<ListDownloadAttachmentsArgs>(),
            resultType = typeToken<JsonObject>(),
            name = "list_download_attachments",
            description = "List downloadable files for an articleId. Use nextOffset for more files.",
        ) {
            override suspend fun execute(args: ListDownloadAttachmentsArgs): JsonObject =
                runReadTool {
                    if (args.offset < 0) throw DownloadToolError("INVALID_OFFSET")
                    val article = readRepository {
                        repository.articlesByIds(listOf(args.articleId))
                    }.singleOrNull { it.articleId == args.articleId && authorized(it) }
                        ?: throw DownloadToolError("ARTICLE_UNAVAILABLE")
                    val files = article.attachments.distinctBy { it.url }
                    if (args.offset > files.size || (args.offset == files.size && files.isNotEmpty())) {
                        throw DownloadToolError("INVALID_OFFSET")
                    }
                    listedEpisodeTitles[article.articleId] = article.title
                    totalsByArticle[article.articleId] = files.size
                    pruneStaleAttachments(article.articleId, files)
                    val page = files.drop(args.offset).take(AssistantLimits.RESULT_ITEMS)
                    val entries = page.mapIndexed { index, file ->
                        registerAttachment(
                            articleId = article.articleId,
                            file = file,
                            position = args.offset + index + 1,
                        )
                    }
                    touchListedArticle(article.articleId)
                    buildJsonObject {
                        put("articleId", article.articleId)
                        put("title", article.title.take(TITLE_LABEL_LIMIT))
                        put("totalFiles", files.size)
                        put("files", buildJsonArray {
                            entries.forEach { add(it.describe(labelLimit = FILE_LABEL_LIMIT)) }
                        })
                        if (args.offset + page.size < files.size) {
                            put("nextOffset", args.offset + page.size)
                        }
                    }
                }
        }

    private fun listFeedEpisodesTool(): Tool<ListFeedEpisodesArgs, JsonObject> =
        object : Tool<ListFeedEpisodesArgs, JsonObject>(
            argsType = typeToken<ListFeedEpisodesArgs>(),
            resultType = typeToken<JsonObject>(),
            name = "list_feed_episodes",
            description = "List episodes and their files for a feedId with optional latest or YYYY-MM-DD [publishedFrom, publishedBefore) filters. Use nextOffset for more episodes.",
        ) {
            override suspend fun execute(args: ListFeedEpisodesArgs): JsonObject = runReadTool {
                if (args.offset < 0) throw DownloadToolError("INVALID_OFFSET")
                if (args.latest != null && args.latest <= 0) {
                    throw DownloadToolError("INVALID_LIMIT")
                }
                val bounds = parseDateBounds(
                    publishedFrom = args.publishedFrom,
                    publishedBefore = args.publishedBefore,
                ) ?: throw DownloadToolError("INVALID_DATE_RANGE")
                val feed = authorizedFeed(args.feedId)
                    ?: throw DownloadToolError("UNKNOWN_FEED_ID")
                val rows = readRepository {
                    repository.articlesInFeed(
                        DownloadArticleScope(
                            feedUrl = feed.feedUrl,
                            publishedFromMillis = bounds.fromMillis,
                            publishedBeforeMillis = bounds.beforeMillis,
                            limit = args.latest,
                        )
                    )
                }.filter { it.feedUrl == feed.feedUrl && authorized(it) }
                if (args.offset > rows.size || (args.offset == rows.size && rows.isNotEmpty())) {
                    throw DownloadToolError("INVALID_OFFSET")
                }
                val page = rows.drop(args.offset).take(AssistantLimits.RESULT_ITEMS)
                val sanitizedTitle = feed.title.toModelFeedText()
                val nextOffset = (args.offset + page.size).takeIf { it < rows.size }
                val episodeSummaries = mutableListOf<ListedFeedEpisode>()
                val response = buildJsonObject {
                    put("feedId", args.feedId)
                    put("feedTitle", sanitizedTitle)
                    put("totalEpisodes", rows.size)
                    put("episodes", buildJsonArray {
                        page.forEach { row ->
                            listedEpisodeTitles[row.articleId] = row.title
                            val files = row.attachments.distinctBy { it.url }
                            totalsByArticle[row.articleId] = files.size
                            pruneStaleAttachments(row.articleId, files)
                            val inlineFiles =
                                files.take(MAX_INLINE_ATTACHMENTS).mapIndexed { i, file ->
                                    registerAttachment(
                                        articleId = row.articleId,
                                        file = file,
                                        position = i + 1,
                                    )
                                }
                            if (inlineFiles.isNotEmpty()) {
                                touchListedArticle(row.articleId)
                            }
                            episodeSummaries += ListedFeedEpisode(
                                articleId = row.articleId,
                                title = row.title,
                                totalFiles = files.size,
                            )
                            add(buildJsonObject {
                                put("articleId", row.articleId)
                                put("title", row.title.take(TITLE_LABEL_LIMIT))
                                put("totalFiles", files.size)
                                put("files", buildJsonArray {
                                    inlineFiles.forEach { add(it.describe(labelLimit = FILE_LABEL_LIMIT)) }
                                })
                                if (files.size > inlineFiles.size) {
                                    put("moreFiles", true)
                                }
                            })
                        }
                    })
                    nextOffset?.let { put("nextOffset", it) }
                }
                lastFeedPage = ListedFeedPage(
                    feedId = args.feedId,
                    feedTitle = sanitizedTitle,
                    offset = args.offset,
                    totalEpisodes = rows.size,
                    nextOffset = nextOffset,
                    episodes = episodeSummaries,
                )
                response
            }
        }

    private fun submitDownloadTool(): Tool<SubmitDownloadArgs, JsonObject> =
        object : Tool<SubmitDownloadArgs, JsonObject>(
            argsType = typeToken<SubmitDownloadArgs>(),
            resultType = typeToken<JsonObject>(),
            name = "submit_download",
            description = "Queue downloads by articleIds, 1-based recommendationPositions, attachmentIds (include articleIds across turns), feeds ranges (latest, allEpisodes, or YYYY-MM-DD dates), or HTTP(S) directLinks. Optional mediaKind filters episode files; set allAttachments=true to download all matching files.",
        ), AppActionTool {
            override suspend fun execute(args: SubmitDownloadArgs): JsonObject =
                runActionTool { executeSubmit(args) }
        }

    private suspend fun executeSubmit(args: SubmitDownloadArgs): JsonObject {
        if (args.articleIds.isEmpty() &&
            args.recommendationPositions.isEmpty() &&
            args.attachmentIds.isEmpty() &&
            args.feeds.isEmpty() &&
            args.directLinks.isEmpty()
        ) {
            throw DownloadToolError("EMPTY_REQUEST")
        }
        if (args.attachmentIds.isNotEmpty() && args.allAttachments) {
            throw DownloadToolError("CONFLICTING_ATTACHMENT_SELECTION")
        }
        if (args.attachmentIds.isNotEmpty() &&
            args.mediaKind != null &&
            args.articleIds.isEmpty() &&
            args.recommendationPositions.isEmpty() &&
            args.feeds.isEmpty()
        ) {
            throw DownloadToolError("CONFLICTING_ATTACHMENT_SELECTION")
        }
        val positioned = args.recommendationPositions.map { position ->
            articleTargets.recentArticleIds.getOrNull(position - 1)
                ?: throw DownloadToolError("INVALID_RECOMMENDATION_POSITION")
        }
        val explicitArticleIds = (args.articleIds + positioned).distinct()
        val distinctAttachmentIds = args.attachmentIds.distinct()
        val preListedTargets = distinctAttachmentIds.mapNotNull { id -> listedById[id]?.target }
        val idsToFetch = (explicitArticleIds + preListedTargets.map { it.articleId }).distinct()

        val liveArticles = if (idsToFetch.isEmpty()) {
            emptyMap()
        } else {
            readRepository { repository.articlesByIds(idsToFetch) }
                .filter { it.articleId in idsToFetch && authorized(it) }
                .associateBy { it.articleId }
        }
        val knownTitles = articleTargets.candidates(
            context = contextArticles(),
            current = articleTargets.currentArticles(),
        ) + listedEpisodeTitles + liveArticles.mapValues { it.value.title }

        val pickedTargets = resolvePickedAttachments(
            attachmentIds = distinctAttachmentIds,
            explicitArticleIds = explicitArticleIds,
            liveArticles = liveArticles,
        )
        val issues = mutableListOf<DownloadIssue>()
        val targets = mutableListOf<DownloadTarget>()
        val ambiguous = mutableListOf<AmbiguousArticle>()
        val handledArticleIds = mutableSetOf<String>()

        for (id in idsToFetch) {
            if (id !in liveArticles) {
                issues += DownloadIssue(
                    title = knownTitles[id] ?: id,
                    kind = DownloadIssueKind.ARTICLE_UNAVAILABLE,
                )
                handledArticleIds += id
            }
        }

        val pickedByArticle = pickedTargets.groupBy { it.articleId }
        for ((articleId, picked) in pickedByArticle) {
            val article = liveArticles[articleId] ?: continue
            val liveUrls = article.attachments.mapTo(mutableSetOf()) { it.url }
            if (picked.any { it.url !in liveUrls }) {
                throw DownloadToolError("ATTACHMENT_UNAVAILABLE")
            }
            targets += picked
            handledArticleIds += articleId
        }

        fun collectArticle(article: DownloadArticle) {
            if (!handledArticleIds.add(article.articleId)) return
            val allFiles = article.attachments.distinctBy { it.url }
            val files = if (args.mediaKind == null) {
                allFiles
            } else {
                allFiles.filter { args.mediaKind.matches(it.mediaKind) }
            }
            when {
                files.isEmpty() -> {
                    issues += DownloadIssue(
                        title = article.title,
                        kind = DownloadIssueKind.MISSING_ATTACHMENT,
                    )
                }

                files.size == 1 || args.allAttachments -> {
                    files.forEach { file ->
                        targets += DownloadTarget.Attachment(
                            articleId = article.articleId,
                            url = file.url,
                        )
                    }
                }

                else -> {
                    listedEpisodeTitles[article.articleId] = article.title
                    totalsByArticle[article.articleId] = allFiles.size
                    pruneStaleAttachments(article.articleId, allFiles)
                    val inlineFiles = files.take(MAX_INLINE_ATTACHMENTS).map { file ->
                        registerAttachment(
                            articleId = article.articleId,
                            file = file,
                            position = allFiles.indexOf(file) + 1,
                        )
                    }
                    touchListedArticle(article.articleId)
                    ambiguous += AmbiguousArticle(
                        articleId = article.articleId,
                        title = article.title,
                        totalFiles = allFiles.size,
                        matchingFiles = files.size,
                        filteredByKind = args.mediaKind != null,
                        files = inlineFiles,
                    )
                }
            }
        }

        explicitArticleIds.mapNotNull(liveArticles::get).forEach(::collectArticle)

        for (range in args.feeds.distinct()) {
            val feed = authorizedFeed(range.feedId) ?: throw DownloadToolError("UNKNOWN_FEED_ID")
            if (range.latest != null && range.latest <= 0) {
                throw DownloadToolError("INVALID_FEED_RANGE")
            }
            val bounds = parseDateBounds(
                publishedFrom = range.publishedFrom,
                publishedBefore = range.publishedBefore,
            ) ?: throw DownloadToolError("INVALID_DATE_RANGE")
            if (!range.allEpisodes &&
                bounds.fromMillis == null &&
                bounds.beforeMillis == null &&
                range.latest == null
            ) {
                throw DownloadToolError("RANGE_REQUIRED")
            }
            val rows = readRepository {
                repository.articlesInFeed(
                    DownloadArticleScope(
                        feedUrl = feed.feedUrl,
                        publishedFromMillis = bounds.fromMillis,
                        publishedBeforeMillis = bounds.beforeMillis,
                        limit = if (args.mediaKind == null) range.latest else null,
                    )
                )
            }.filter { it.feedUrl == feed.feedUrl && authorized(it) }
            val matching = if (args.mediaKind == null) {
                rows
            } else {
                rows.filter { row ->
                    row.attachments.any { args.mediaKind.matches(it.mediaKind) }
                }.let { filtered ->
                    range.latest?.let { filtered.take(it) } ?: filtered
                }
            }
            if (matching.isEmpty()) {
                issues += DownloadIssue(
                    title = feed.title.toModelFeedText(),
                    kind = DownloadIssueKind.NO_MATCH,
                )
            } else {
                matching.forEach(::collectArticle)
            }
        }

        val validLinks = args.directLinks.map { url ->
            if (!isValidDirectLink(url)) throw DownloadToolError("INVALID_DIRECT_LINK")
            url
        }.distinct()
        for ([url, failure] in checkLinks(validLinks)) {
            if (failure == null) {
                targets += DownloadTarget.DirectLink(url)
            } else {
                issues += DownloadIssue(
                    title = downloadLinkLabel(url),
                    kind = failure,
                )
            }
        }

        val distinctTargets = targets.distinctBy { it.key }
        val distinctIssues = issues.distinct()

        if (distinctTargets.isEmpty() && distinctIssues.isEmpty()) {
            return buildJsonObject {
                putAmbiguousAttachments(ambiguous)
            }
        }

        val submitAction = submit ?: throw DownloadToolError(AssistantError.UNAVAILABLE.name)
        val saved = submitAction(DownloadPlan(targets = distinctTargets, issues = distinctIssues))
        onSubmitted(saved)

        val receipt = saved.receipt()
        if (ambiguous.isEmpty()) return receipt
        return buildJsonObject {
            receipt.forEach { (key, value) -> put(key, value) }
            putAmbiguousAttachments(ambiguous)
        }
    }

    private fun resolvePickedAttachments(
        attachmentIds: List<String>,
        explicitArticleIds: List<String>,
        liveArticles: Map<String, DownloadArticle>,
    ): List<DownloadTarget.Attachment> {
        if (attachmentIds.isEmpty()) return emptyList()
        val explicitFiles = explicitArticleIds.mapNotNull(liveArticles::get)
            .flatMap { row ->
                row.attachments.map { file ->
                    DownloadTarget.Attachment(articleId = row.articleId, url = file.url)
                }
            }
            .distinct()
        val byKey = explicitFiles.associateBy { it.key }
        val byUrl = explicitFiles.groupBy { it.url }
        return attachmentIds.map { id ->
            listedById[id]?.target
                ?: byKey[id]
                ?: byUrl[id]?.singleOrNull()
                ?: throw DownloadToolError("UNKNOWN_ATTACHMENT_ID")
        }.distinct()
    }

    private fun JsonObjectBuilder.putAmbiguousAttachments(
        ambiguous: List<AmbiguousArticle>,
    ) {
        val shown = ambiguous.take(AssistantLimits.RESULT_ITEMS)
        put("ambiguousAttachments", buildJsonArray {
            shown.forEach { item ->
                add(buildJsonObject {
                    put("articleId", item.articleId)
                    put("title", item.title.take(TITLE_LABEL_LIMIT))
                    put("totalFiles", item.totalFiles)
                    if (item.filteredByKind) {
                        put("matchingFiles", item.matchingFiles)
                    }
                    put("files", buildJsonArray {
                        item.files.forEach { add(it.describe(labelLimit = FILE_LABEL_LIMIT)) }
                    })
                    if (item.matchingFiles > item.files.size) {
                        put("moreFiles", true)
                    }
                })
            }
        })
        if (ambiguous.size > shown.size) {
            put("omittedAmbiguousCount", ambiguous.size - shown.size)
        }
    }

    private fun authorizedFeed(feedId: String): DownloadFeedReference? {
        val feed = feeds()[feedId] ?: return null
        if (scope is ArticleSearchScope.Restricted && feed.feedUrl !in scope.feedUrls) {
            return null
        }
        return feed
    }

    private fun parseDateBounds(publishedFrom: String?, publishedBefore: String?): DateBounds? {
        val from = publishedFrom?.let {
            runCatching { LocalDate.parse(it).atStartOfDayIn(timeZone).toEpochMilliseconds() }
                .getOrNull() ?: return null
        }
        val before = publishedBefore?.let {
            runCatching { LocalDate.parse(it).atStartOfDayIn(timeZone).toEpochMilliseconds() }
                .getOrNull() ?: return null
        }
        if (from != null && before != null && from >= before) return null
        return DateBounds(fromMillis = from, beforeMillis = before)
    }

    private fun pruneStaleAttachments(articleId: String, liveFiles: List<DownloadAttachment>) {
        val urls = liveFiles.mapTo(mutableSetOf()) { it.url }
        val existing = listedByArticle[articleId] ?: return
        val removed = existing.filter { it.target.url !in urls }
        existing.removeAll(removed)
        removed.forEach { listedById.remove(it.target.key) }
    }

    private fun registerAttachment(
        articleId: String,
        file: DownloadAttachment,
        position: Int,
    ): ListedAttachment {
        val target = DownloadTarget.Attachment(articleId = articleId, url = file.url)
        val entry = ListedAttachment(target = target, file = file, position = position)
        listedById[target.key] = entry
        val bucket = listedByArticle.getOrPut(articleId) { mutableListOf() }
        bucket.removeAll { it.target == target }
        bucket += entry
        return entry
    }

    private fun ListedAttachment.describe(labelLimit: Int): JsonObject = buildJsonObject {
        put("articleId", target.articleId)
        put("attachmentId", target.key)
        put("position", position)
        val name = downloadLinkLabel(file.url, maxLength = Int.MAX_VALUE)
        val prefix = labelLimit / 2
        put(
            "fileName",
            if (name.length <= labelLimit) {
                name
            } else {
                name.take(prefix) + "…" + name.takeLast(labelLimit - prefix - 1)
            },
        )
        file.type?.let { put("mimeType", it.take(100)) }
        if (file.length > 0) put("bytes", file.length)
        put("mediaKind", file.mediaKind.name.uppercase())
    }

    private suspend fun checkLinks(urls: List<String>): List<Pair<String, DownloadIssueKind?>> =
        coroutineScope {
            val probes = Semaphore(8)
            urls.map { url ->
                async {
                    val failure = probes.withPermit {
                        try {
                            if (repository.checkDirectLink(url)) {
                                null
                            } else {
                                DownloadIssueKind.FILE_LINK_REQUIRED
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            DownloadIssueKind.LINK_CHECK_FAILED
                        }
                    }
                    url to failure
                }
            }.awaitAll()
        }

    private fun touchListedArticle(articleId: String) {
        val existing = listedByArticle.remove(articleId) ?: return
        listedByArticle[articleId] = existing
    }

    private suspend inline fun <T> readRepository(block: suspend () -> T): T = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        throw DownloadToolError("READ_FAILED")
    }

    private suspend inline fun runReadTool(block: suspend () -> JsonObject): JsonObject = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: DownloadToolError) {
        errorJson(e.code)
    } catch (e: AssistantException) {
        errorJson(e.error.toString())
    } catch (_: Exception) {
        errorJson("READ_FAILED")
    }

    private suspend inline fun runActionTool(block: suspend () -> JsonObject): JsonObject = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: DownloadToolError) {
        fail(e.code)
    } catch (e: AssistantException) {
        fail(e.error.toString())
    } catch (_: Exception) {
        fail(AssistantError.UNAVAILABLE.name)
    }

    private fun isValidDirectLink(raw: String): Boolean {
        if (!raw.startsWith("http://", ignoreCase = true) &&
            !raw.startsWith("https://", ignoreCase = true)
        ) {
            return false
        }
        if (raw.any { it.isWhitespace() || it.isISOControl() }) return false
        // Ktor can supply a default host for URLs missing an authority.
        val authority = raw.substringAfter("://")
            .takeWhile { it != '/' && it != '?' && it != '#' }
        if (authority.isBlank() || authority.startsWith(':') || '\\' in authority) return false
        val parsed = runCatching { Url(raw) }.getOrNull() ?: return false
        return parsed.host.isNotBlank() &&
                parsed.user == null &&
                parsed.password == null &&
                (parsed.protocol == URLProtocol.HTTP || parsed.protocol == URLProtocol.HTTPS)
    }

    private fun errorJson(code: String): JsonObject = buildJsonObject { put("error", code) }

    private companion object {
        const val MAX_INLINE_ATTACHMENTS = 5
        const val FILE_LABEL_LIMIT = 150
        const val TITLE_LABEL_LIMIT = 150
    }
}
