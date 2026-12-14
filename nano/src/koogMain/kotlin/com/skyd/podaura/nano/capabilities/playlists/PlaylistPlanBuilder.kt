package com.skyd.podaura.nano.capabilities.playlists

import com.skyd.podaura.api.model.bean.article.ArticleSearchScope
import com.skyd.podaura.api.model.bean.playlist.EpisodeMediaSelection
import com.skyd.podaura.api.model.bean.playlist.MediaFilter
import com.skyd.podaura.api.model.bean.playlist.MediaPosition
import com.skyd.podaura.api.model.bean.playlist.Placement
import com.skyd.podaura.api.model.bean.playlist.PlaylistEditOptions
import com.skyd.podaura.api.model.bean.playlist.PlaylistEntry
import com.skyd.podaura.api.model.bean.playlist.SortResolution
import com.skyd.podaura.api.model.repository.IPlaylistRepository
import com.skyd.podaura.nano.capabilities.ArticleTargets
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantLimits
import kotlinx.serialization.json.jsonPrimitive

internal class PlaylistPlanBuilder(
    private val repository: IPlaylistRepository,
    private val tool: ReadPlaylistsTool,
    private val articles: ArticleTargets,
    private val scope: ArticleSearchScope,
) {
    suspend fun build(selection: PlaylistSelection): PlaylistPlan = with(selection) {
        val targetReference = reference ?: pages.firstOrNull()?.reference
        val data = when {
            targetReference != null -> checkNotNull(tool.resolve(targetReference))
            queue -> tool.currentQueueData()
            else -> null
        }
        require(option == null)
        validateTargetReference(data)
        if (queue && data?.queue == null) {
            // An empty queue can answer even a request that refers to a numbered item.
            return PlaylistPlan(operation = operation, queueTarget = true)
        }
        validateSharedArguments()
        resolveTarget(referenced = data, plan = operationPlan())
    }

    private fun PlaylistSelection.operationPlan(): PlaylistPlan {
        val plan = PlaylistPlan(operation = operation)
        return when (operation) {
            PlaylistOperation.CREATE -> plan.copy(
                newName = checkedNewName(),
                ifNameAbsent = ifNameAbsent,
                play = play,
                startArticle = startArticleId,
            )

            PlaylistOperation.ADD -> plan.copy(play = play, startArticle = startArticleId)
            PlaylistOperation.RENAME -> plan.copy(newName = checkedNewName())
            PlaylistOperation.MOVE -> {
                require(placement != null && filter == null)
                require(mediaPositions.isNotEmpty() || urls.isNotEmpty())
                plan.copy(urls = urls)
            }

            PlaylistOperation.REMOVE -> {
                if (filter == null) {
                    require(mediaPositions.isNotEmpty() || urls.isNotEmpty())
                } else {
                    require(mediaPositions.isEmpty() && urls.isEmpty() && filter != MediaFilter())
                    filter.titleContains?.let { require(it.isNotBlank()) }
                }
                plan.copy(urls = urls, filter = filter)
            }

            PlaylistOperation.PLAY -> plan.copy(startArticle = startArticleId)
            PlaylistOperation.SORT -> plan.copy(sort = order)
            PlaylistOperation.SORT_LISTS -> plan.copy(
                listSort = requireNotNull(listSort),
                ascending = ascending
            )

            PlaylistOperation.MOVE_LIST -> plan.copy(
                toList = requireNotNull(toId),
                manualFrom = manualFrom
            )

            PlaylistOperation.CLEAR, PlaylistOperation.DELETE -> plan
            PlaylistOperation.LIST, PlaylistOperation.VIEW, PlaylistOperation.CHOOSE ->
                error("Expected a playlist edit")
        }
    }

    private val PlaylistSelection.addsEpisodes: Boolean
        get() = operation == PlaylistOperation.CREATE || operation == PlaylistOperation.ADD

    private fun PlaylistSelection.checkedNewName(): String {
        val title = newName
        if (title.isNullOrBlank() || title.length > AssistantLimits.INPUT_CHARS) {
            throw AssistantException(PlaylistQueryError.INVALID_NEW_NAME)
        }
        return title
    }

    private fun PlaylistSelection.validateSharedArguments() {
        require(manualFrom == null || operation == PlaylistOperation.MOVE_LIST && sortResolution != SortResolution.KEEP_SORT)
        require(sortResolution == null || placement != null || operation == PlaylistOperation.MOVE_LIST)
        if (expectedSortOrder != null || expectedShuffleEnabled != null) {
            require(
                operation in setOf(
                    PlaylistOperation.ADD, PlaylistOperation.MOVE, PlaylistOperation.SORT,
                    PlaylistOperation.CLEAR, PlaylistOperation.REMOVE,
                )
            )
            require(expectedShuffleEnabled == null || queue)
        }
        require(!ifNameAbsent || operation == PlaylistOperation.CREATE)
        require(newName == null || operation == PlaylistOperation.CREATE || operation == PlaylistOperation.RENAME)
        require(order == null || operation == PlaylistOperation.SORT)
        require(listSort == null || operation == PlaylistOperation.SORT_LISTS)
        require(toId == null || operation == PlaylistOperation.MOVE_LIST)

        if (!addsEpisodes) {
            require(articleIds.isEmpty() && recommendationPositions.isEmpty() && articleFormats.isEmpty())
            require(sourceRows.isEmpty())
        }
        require(sourcePlaylistId == null || sourcePlaylistId.isNotBlank() && !sourceQueue)
        require((sourcePlaylistId != null || sourceQueue) == (addsEpisodes && urls.isNotEmpty()))
        require(urls.all { it.isNotBlank() })
        if (operation != PlaylistOperation.MOVE && operation != PlaylistOperation.REMOVE) {
            require(mediaPositions.isEmpty() && filter == null)
            require(addsEpisodes || urls.isEmpty())
        }
        if (placement != null) {
            require(operation == PlaylistOperation.ADD || operation == PlaylistOperation.MOVE)
            require(placement != Placement.NEXT || queue)
        }
        val needsAnchor = placement == Placement.BEFORE || placement == Placement.AFTER
        require((anchorPosition != null || anchorUrl != null) == needsAnchor)
        require(anchorPosition == null || anchorUrl == null)
        require(anchorUrl == null || anchorUrl.isNotBlank())

        if (play) require(addsEpisodes && !queue)
        if (startArticleId != null || startMediaPosition != null) {
            require(play || operation == PlaylistOperation.PLAY)
            require(startArticleId == null || startMediaPosition == null)
        }
    }

    private fun PlaylistSelection.validateTargetReference(data: PlaylistDataForAssistant?) {
        if (queue) {
            require(id == null && name == null && data?.queueLookup == true)
            require(
                operation in setOf(
                    PlaylistOperation.ADD, PlaylistOperation.MOVE,
                    PlaylistOperation.CLEAR, PlaylistOperation.REMOVE, PlaylistOperation.SORT,
                )
            )
        } else {
            require(data?.queueLookup != true)
        }
    }

    /** A missing or ambiguous target yields its own result before episode or source lookups. */
    private suspend fun PlaylistSelection.resolveTarget(
        referenced: PlaylistDataForAssistant?,
        plan: PlaylistPlan,
    ): PlaylistPlan {
        val displayed = referenced?.playlist
        val savedTarget = referenced?.facts?.lastOrNull {
            it.playlistOperation == PlaylistOperation.CREATE && it.playlistOutcome == PlaylistOutcome.APPLIED
        }?.get("targetId")?.jsonPrimitive?.content
        val referencedId = displayed?.id ?: savedTarget
        require(referencedId == null || id == null || referencedId == id)
        val needsName = !queue && id == null && referencedId == null && operation !in setOf(
            PlaylistOperation.SORT_LISTS, PlaylistOperation.CREATE,
        )
        val matches = if (needsName) {
            val requested = checkNotNull(name)
            repository.playlists().filter { it.name == requested }
        } else emptyList()
        if (needsName && matches.isEmpty()) {
            return PlaylistPlan(operation = operation, targetName = name)
        }
        if (matches.size > 1) {
            return PlaylistPlan(operation = operation, targetName = name, candidates = matches)
        }
        val target = displayed ?: matches.singleOrNull()
        require(name == null || target == null || name == target.name)
        val resolved = resolveMedia(
            referenced = referenced,
            targetId = id ?: target?.id ?: savedTarget,
            plan = plan.copy(targetName = name ?: target?.name),
        )
        return if (addsEpisodes) {
            resolved.copy(episodes = resolveEpisodes(), sourceRows = resolveSourceRows())
        } else {
            resolved
        }
    }

    private suspend fun PlaylistSelection.resolveMedia(
        referenced: PlaylistDataForAssistant?,
        targetId: String?,
        plan: PlaylistPlan,
    ): PlaylistPlan {
        val needsRows =
            mediaPositions.isNotEmpty() || startMediaPosition != null || anchorPosition != null
        val data =
            referenced ?: targetId?.takeIf { needsRows }?.let { tool.currentPlaylistData(it) }
        val pageByPosition = pages.associateBy { it.position }
        require(pageByPosition.size == pages.size)
        require(pageByPosition.keys.all { it in mediaPositions || it == startMediaPosition || it == anchorPosition })

        suspend fun mediaUrlAt(position: Int): String? {
            require(position > 0)
            val ref = pageByPosition[position]?.reference ?: reference
            val page =
                checkNotNull(if (ref == null || ref == reference) data else tool.resolve(ref))
            require(page.queueLookup == queue)
            if (queue) {
                require(page.queue == data?.queue)
            } else {
                require(targetId != null && page.playlist?.id == targetId)
            }
            page.row(position)?.let { return it.url }
            val fact = page.facts.lastOrNull()
            if (fact?.playlistOperation == PlaylistOperation.VIEW &&
                fact.playlistOutcome == PlaylistOutcome.FOUND && position > page.total
            ) {
                return null
            }
            throw AssistantException(PlaylistQueryError.ROW_NOT_IN_REFERENCE)
        }

        val startUrl = startMediaPosition?.let { mediaUrlAt(it) }
        val withStart = plan.copy(
            startUrl = startUrl,
            missingStart = startMediaPosition != null && startUrl == null,
        )
        if (operation == PlaylistOperation.CREATE) {
            if (startMediaPosition != null) {
                require(data != null && data.playlist?.id == targetId)
            }
            return withStart
        }
        val position = placement?.let {
            val anchor = when (it) {
                Placement.NEXT -> checkNotNull(data?.currentUrl)
                Placement.AFTER, Placement.BEFORE ->
                    anchorUrl ?: checkNotNull(mediaUrlAt(checkNotNull(anchorPosition)))

                else -> null
            }
            MediaPosition(placement = it, relativeToMediaUrl = anchor)
        }
        val mediaFilter = plan.filter
        val sourceRef = mediaFilter?.feedUrl?.takeIf { it.startsWith("source-") }
        val resolvedFilter = if (sourceRef != null) {
            mediaFilter.copy(feedUrl = checkNotNull(data?.source(sourceRef)))
        } else {
            mediaFilter
        }
        val usesListedMedia = needsRows || sourceRef != null
        if (usesListedMedia) {
            require(data != null && (queue || data.playlist?.id == targetId))
        }
        return withStart.copy(
            id = targetId,
            mediaOwnerId = data?.playlist?.id?.takeIf { usesListedMedia && !queue },
            queueTarget = queue,
            queue = data?.queue,
            editOptions = PlaylistEditOptions(
                expectedName = plan.targetName,
                expectedSortOrder = expectedSortOrder,
                expectedShuffleEnabled = expectedShuffleEnabled,
                sortConflictResolution = sortResolution,
            ),
            urls = (mediaPositions.map { checkNotNull(mediaUrlAt(it)) } + plan.urls).distinct(),
            position = position,
            filter = resolvedFilter,
        )
    }

    private suspend fun PlaylistSelection.resolveSourceRows(): List<PlaylistEntry> {
        val rows = sourceRows.mapTo(mutableListOf()) { source ->
            tool.resolve(source.reference)?.row(source.position)
                ?: throw AssistantException(PlaylistQueryError.ROW_NOT_IN_REFERENCE)
        }
        if (sourcePlaylistId != null || sourceQueue) {
            val source = if (sourcePlaylistId != null) {
                tool.currentPlaylistData(sourcePlaylistId)
            } else {
                tool.currentQueueData()
            }
            val byUrl = source?.media?.associateBy { it.url }
                ?: throw AssistantException(PlaylistQueryError.SOURCE_PLAYLIST_NOT_FOUND)
            urls.mapTo(rows) {
                byUrl[it] ?: throw AssistantException(PlaylistQueryError.URL_NOT_IN_SOURCE)
            }
        }
        return rows.distinctBy { it.url }
    }

    private suspend fun PlaylistSelection.resolveEpisodes(): List<EpisodeMediaSelection> {
        val restricted = scope as? ArticleSearchScope.Restricted
        val known = articles.candidates(
            restricted?.articleIds.orEmpty().associateWith { it } + tool.verifiedArticles
        )
        val recommended = recommendationPositions.map { position ->
            articles.recentArticleIds.getOrNull(position - 1)
                ?: throw AssistantException(PlaylistQueryError.RECOMMENDATION_POSITION_UNAVAILABLE)
        }
        val ids = (articleIds + recommended).distinct()
        if (operation == PlaylistOperation.ADD) {
            require(ids.isNotEmpty() || sourceRows.isNotEmpty() || urls.isNotEmpty())
        }
        require(articleFormats.keys.all { it in ids })

        val mediaById = ids.groupBy { articleFormats[it] ?: format }.flatMap { (format, group) ->
            repository.resolveEpisodeMedia(articleIds = group, format = format)
        }.associateBy { it.articleId }
        return ids.map { id ->
            val media = mediaById.getValue(id)
            val inScope =
                restricted == null || id in restricted.articleIds || media.feedUrl in restricted.feedUrls
            val title = known[id] ?: if (inScope) media.title else id
            media.copy(title = title, urls = if (inScope) media.urls else emptyList())
        }
    }
}
