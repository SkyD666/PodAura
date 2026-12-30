package com.skyd.podaura.nano.capabilities.playlists

import ai.koog.agents.core.tools.Tool
import ai.koog.agents.core.tools.fail
import ai.koog.serialization.typeToken
import com.skyd.podaura.api.model.bean.article.ArticleSearchScope
import com.skyd.podaura.api.model.bean.playlist.EpisodeMediaSelection
import com.skyd.podaura.api.model.bean.playlist.MediaFilter
import com.skyd.podaura.api.model.bean.playlist.MediaFormat
import com.skyd.podaura.api.model.bean.playlist.MediaPosition
import com.skyd.podaura.api.model.bean.playlist.Placement
import com.skyd.podaura.api.model.bean.playlist.PlaylistEditOptions
import com.skyd.podaura.api.model.bean.playlist.PlaylistEntry
import com.skyd.podaura.api.model.bean.playlist.PlaylistMediaSort
import com.skyd.podaura.api.model.bean.playlist.PlaylistSort
import com.skyd.podaura.api.model.bean.playlist.PlaylistSortSettings
import com.skyd.podaura.api.model.bean.playlist.SortResolution
import com.skyd.podaura.api.model.repository.IPlaylistRepository
import com.skyd.podaura.nano.capabilities.ArticleTargets
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.runtime.AppActionTool
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

@Serializable
internal data class DisplayedPosition(val position: Int, val reference: String)

@Serializable
internal enum class PlaylistItemAction { CREATE, ADD, REMOVE, MOVE, SORT }

@Serializable
internal data class EditPlaylistItemsArgs(
    val action: PlaylistItemAction,
    val id: String? = null,
    val name: String? = null,
    val queue: Boolean = false,
    val reference: String? = null,
    val newName: String? = null,
    val ifNameAbsent: Boolean = false,
    val articleIds: List<String> = emptyList(),
    val recommendationPositions: List<Int> = emptyList(),
    val format: MediaFormat = MediaFormat.ALL,
    val articleFormats: Map<String, MediaFormat> = emptyMap(),
    val sourceRows: List<DisplayedPosition> = emptyList(),
    val sourcePlaylistId: String? = null,
    val sourceQueue: Boolean = false,
    val urls: List<String> = emptyList(),
    val mediaPositions: List<Int> = emptyList(),
    val filter: MediaFilter? = null,
    val placement: Placement? = null,
    val anchorPosition: Int? = null,
    val anchorUrl: String? = null,
    val order: PlaylistMediaSort? = null,
    val sortResolution: SortResolution? = null,
    val expectedSortOrder: PlaylistMediaSort? = null,
    val expectedShuffleEnabled: Boolean? = null,
    val play: Boolean = false,
    val startArticleId: String? = null,
)

@Serializable
internal enum class PlaylistManageAction { RENAME, PLAY, SORT_LISTS, MOVE_LIST }

@Serializable
internal data class ManagePlaylistArgs(
    val action: PlaylistManageAction,
    val id: String? = null,
    val name: String? = null,
    val reference: String? = null,
    val newName: String? = null,
    val startArticleId: String? = null,
    val startMediaPosition: Int? = null,
    val listSort: PlaylistSort? = null,
    val ascending: Boolean? = null,
    val toId: String? = null,
    val manualFrom: PlaylistSortSettings? = null,
    val sortResolution: SortResolution? = null,
)

@Serializable
internal enum class PlaylistRemovalAction { DELETE, CLEAR }

@Serializable
internal data class PreviewPlaylistRemovalArgs(
    val action: PlaylistRemovalAction,
    val id: String? = null,
    val name: String? = null,
    val queue: Boolean = false,
    val reference: String? = null,
    val expectedSortOrder: PlaylistMediaSort? = null,
    val expectedShuffleEnabled: Boolean? = null,
)

@Serializable
internal data class RespondToPlaylistRemovalArgs(
    val reference: String,
    val confirm: Boolean,
)

internal class PlaylistToolResolver(
    private val repository: IPlaylistRepository,
    private val read: ReadPlaylistsTool,
    private val articles: ArticleTargets,
    private val scope: ArticleSearchScope,
) {
    private fun checkedNewName(title: String?): String {
        if (title.isNullOrBlank() || title.length > AssistantLimits.INPUT_CHARS) {
            throw AssistantException(PlaylistQueryError.INVALID_NEW_NAME)
        }
        return title
    }

    private fun validateItemArgs(args: EditPlaylistItemsArgs) {
        val action = args.action
        val addsItems = action == PlaylistItemAction.CREATE || action == PlaylistItemAction.ADD
        if (action == PlaylistItemAction.CREATE) {
            require(args.id == null && args.name == null && !args.queue && args.reference == null)
            require(args.expectedSortOrder == null && args.expectedShuffleEnabled == null)
        } else {
            require(args.newName == null && !args.ifNameAbsent)
        }
        if (!addsItems) {
            require(
                args.articleIds.isEmpty() &&
                        args.recommendationPositions.isEmpty() &&
                        args.format == MediaFormat.ALL &&
                        args.articleFormats.isEmpty() &&
                        args.sourceRows.isEmpty() &&
                        args.sourcePlaylistId == null &&
                        !args.sourceQueue &&
                        !args.play
            )
        }
        require(args.urls.all { it.isNotBlank() })
        require(args.filter == null || action == PlaylistItemAction.REMOVE)
        require(
            args.mediaPositions.isEmpty() ||
                    action == PlaylistItemAction.REMOVE ||
                    action == PlaylistItemAction.MOVE
        )
        require(args.urls.isEmpty() || action != PlaylistItemAction.SORT)
        require(args.order == null || action == PlaylistItemAction.SORT)
        if (action != PlaylistItemAction.ADD && action != PlaylistItemAction.MOVE) {
            require(args.placement == null && args.anchorPosition == null && args.anchorUrl == null)
        }
        require(args.sortResolution == null || args.placement != null)
        require(args.expectedShuffleEnabled == null || args.queue)
        require(!args.play || !args.queue)
        require(args.startArticleId == null || args.play)
    }

    private fun EditPlaylistItemsArgs.editOptions(includeResolution: Boolean = false) =
        PlaylistEditOptions(
            expectedSortOrder = expectedSortOrder,
            expectedShuffleEnabled = expectedShuffleEnabled,
            sortConflictResolution = sortResolution.takeIf { includeResolution },
        )

    private suspend fun EditPlaylistItemsArgs.resolveTarget(needsRows: Boolean = false) =
        resolveTarget(
            id = id,
            name = name,
            queue = queue,
            reference = reference,
            needsRows = needsRows,
        )

    private suspend fun ManagePlaylistArgs.resolveTarget(needsRows: Boolean = false) =
        resolveTarget(
            id = id,
            name = name,
            queue = false,
            reference = reference,
            needsRows = needsRows,
        )

    private suspend fun EditPlaylistItemsArgs.resolveItems(
        requireNonEmpty: Boolean = false,
    ): Pair<List<EpisodeMediaSelection>, List<PlaylistEntry>> {
        val episodes = resolveEpisodes(
            articleIds = articleIds,
            recommendationPositions = recommendationPositions,
            format = format,
            articleFormats = articleFormats,
            requireNonEmpty = requireNonEmpty,
        )
        val rows = resolveSourceRows(
            sourceRows = sourceRows,
            sourcePlaylistId = sourcePlaylistId,
            sourceQueue = sourceQueue,
            urls = urls,
        )
        return episodes to rows
    }

    private fun resolveMediaUrls(
        data: PlaylistDataForAssistant?,
        mediaPositions: List<Int>,
        urls: List<String>,
    ): List<String> = (mediaPositions.map { requireMediaUrlAt(data, it) } + urls).distinct()

    suspend fun resolveItemEdit(args: EditPlaylistItemsArgs): PlaylistCommand {
        validateItemArgs(args)
        return when (args.action) {
            PlaylistItemAction.CREATE -> {
                val title = checkedNewName(args.newName)
                validateCopySource(args.sourcePlaylistId, args.sourceQueue, args.urls)
                val [episodes, rows] = args.resolveItems()
                PlaylistCommand.Create(
                    newName = title,
                    episodes = episodes,
                    sourceRows = rows,
                    ifNameAbsent = args.ifNameAbsent,
                    play = args.play,
                    startArticle = args.startArticleId,
                )
            }

            PlaylistItemAction.ADD -> {
                validatePlacement(args.placement, args.queue, args.anchorPosition, args.anchorUrl)
                validateCopySource(args.sourcePlaylistId, args.sourceQueue, args.urls)
                val resolved = args.resolveTarget(
                    needsRows = args.anchorPosition != null || args.placement == Placement.NEXT,
                )
                if (!resolved.hasConcreteTarget) {
                    PlaylistCommand.Add(target = resolved.target)
                } else {
                    val position = resolvePlacement(
                        placement = args.placement,
                        anchorPosition = args.anchorPosition,
                        anchorUrl = args.anchorUrl,
                        data = resolved.data,
                    )
                    val (episodes, rows) = args.resolveItems(
                        requireNonEmpty = args.sourceRows.isEmpty() && args.urls.isEmpty(),
                    )
                    PlaylistCommand.Add(
                        target = resolved.target,
                        episodes = episodes,
                        sourceRows = rows,
                        position = position,
                        play = args.play,
                        startArticle = args.startArticleId,
                        editOptions = args.editOptions(includeResolution = true),
                    )
                }
            }

            PlaylistItemAction.REMOVE -> {
                if (args.filter == null) {
                    require(args.mediaPositions.isNotEmpty() || args.urls.isNotEmpty())
                } else {
                    require(
                        args.mediaPositions.isEmpty() &&
                                args.urls.isEmpty() &&
                                args.filter != MediaFilter()
                    )
                    args.filter.titleContains?.let { require(it.isNotBlank()) }
                }
                val sourceRef = args.filter?.feedUrl?.takeIf { it.startsWith("source-") }
                val resolved = args.resolveTarget(
                    needsRows = args.mediaPositions.isNotEmpty() || sourceRef != null,
                )
                if (!resolved.hasConcreteTarget) {
                    PlaylistCommand.Remove(target = resolved.target)
                } else {
                    val filter = if (sourceRef != null) {
                        checkNotNull(args.filter).copy(
                            feedUrl = checkNotNull(resolved.data?.source(sourceRef))
                        )
                    } else {
                        args.filter
                    }
                    PlaylistCommand.Remove(
                        target = resolved.target,
                        urls = resolveMediaUrls(resolved.data, args.mediaPositions, args.urls),
                        filter = filter,
                        editOptions = args.editOptions(),
                    )
                }
            }

            PlaylistItemAction.MOVE -> {
                require(args.mediaPositions.isNotEmpty() || args.urls.isNotEmpty())
                val placement = requireNotNull(args.placement)
                validatePlacement(placement, args.queue, args.anchorPosition, args.anchorUrl)
                val resolved = args.resolveTarget(
                    needsRows = args.mediaPositions.isNotEmpty() ||
                            args.anchorPosition != null ||
                            placement == Placement.NEXT,
                )
                if (!resolved.hasConcreteTarget) {
                    PlaylistCommand.Move(
                        target = resolved.target,
                        urls = emptyList(),
                        position = MediaPosition(placement = placement),
                    )
                } else {
                    val position = checkNotNull(
                        resolvePlacement(
                            placement = placement,
                            anchorPosition = args.anchorPosition,
                            anchorUrl = args.anchorUrl,
                            data = resolved.data,
                        )
                    )
                    PlaylistCommand.Move(
                        target = resolved.target,
                        urls = resolveMediaUrls(resolved.data, args.mediaPositions, args.urls),
                        position = position,
                        editOptions = args.editOptions(includeResolution = true),
                    )
                }
            }

            PlaylistItemAction.SORT -> PlaylistCommand.Sort(
                target = args.resolveTarget().target,
                sort = args.order,
                editOptions = args.editOptions(),
            )
        }
    }

    private fun validateManageArgs(args: ManagePlaylistArgs) {
        val action = args.action
        if (action == PlaylistManageAction.SORT_LISTS) {
            require(args.id == null && args.name == null && args.reference == null)
        } else {
            require(args.listSort == null && args.ascending == null)
        }
        require(args.newName == null || action == PlaylistManageAction.RENAME)
        if (action != PlaylistManageAction.PLAY) {
            require(args.startArticleId == null && args.startMediaPosition == null)
        } else {
            require(args.startArticleId == null || args.startMediaPosition == null)
        }
        if (action != PlaylistManageAction.MOVE_LIST) {
            require(args.toId == null && args.manualFrom == null && args.sortResolution == null)
        } else {
            require(args.manualFrom == null || args.sortResolution != SortResolution.KEEP_SORT)
        }
    }

    suspend fun resolveManage(args: ManagePlaylistArgs): PlaylistCommand {
        validateManageArgs(args)
        return when (args.action) {
            PlaylistManageAction.RENAME -> {
                val title = checkedNewName(args.newName)
                PlaylistCommand.Rename(
                    target = args.resolveTarget().target,
                    newName = title,
                )
            }

            PlaylistManageAction.PLAY -> {
                val resolved = args.resolveTarget(needsRows = args.startMediaPosition != null)
                if (!resolved.hasConcreteTarget) {
                    PlaylistCommand.Play(
                        target = resolved.target,
                        startArticle = args.startArticleId
                    )
                } else {
                    val startUrl =
                        args.startMediaPosition?.let { mediaUrlAtOrNull(resolved.data, it) }
                    PlaylistCommand.Play(
                        target = resolved.target,
                        startArticle = args.startArticleId,
                        startUrl = startUrl,
                        missingStart = args.startMediaPosition != null && startUrl == null,
                    )
                }
            }

            PlaylistManageAction.SORT_LISTS -> PlaylistCommand.SortLists(
                listSort = requireNotNull(args.listSort),
                ascending = args.ascending,
            )

            PlaylistManageAction.MOVE_LIST -> {
                val toList = requireNotNull(args.toId)
                PlaylistCommand.MoveList(
                    target = args.resolveTarget().target,
                    toList = toList,
                    manualFrom = args.manualFrom,
                    sortResolution = args.sortResolution,
                )
            }
        }
    }

    suspend fun resolvePreviewRemoval(args: PreviewPlaylistRemovalArgs): PlaylistCommand.PreviewRemoval {
        val operation = when (args.action) {
            PlaylistRemovalAction.DELETE -> {
                require(!args.queue)
                require(args.expectedSortOrder == null && args.expectedShuffleEnabled == null)
                PlaylistOperation.DELETE
            }

            PlaylistRemovalAction.CLEAR -> {
                require(args.expectedShuffleEnabled == null || args.queue)
                PlaylistOperation.CLEAR
            }
        }
        val resolved = resolveTarget(
            id = args.id,
            name = args.name,
            queue = args.queue,
            reference = args.reference,
            needsRows = false,
        )
        return PlaylistCommand.PreviewRemoval(
            operation = operation,
            target = resolved.target,
            editOptions = PlaylistEditOptions(
                expectedSortOrder = args.expectedSortOrder,
                expectedShuffleEnabled = args.expectedShuffleEnabled,
            ),
        )
    }

    private data class ResolvedTarget(
        val target: PlaylistTarget,
        val data: PlaylistDataForAssistant?,
        val hasConcreteTarget: Boolean,
    )

    private suspend fun resolveTarget(
        id: String?,
        name: String?,
        queue: Boolean,
        reference: String?,
        needsRows: Boolean,
    ): ResolvedTarget {
        val referenced = when {
            reference != null -> checkNotNull(read.resolve(reference))
            queue -> read.currentQueueData()
            else -> null
        }
        if (queue) {
            require(id == null && name == null && referenced?.queueLookup == true)
            if (referenced.queue == null) {
                return ResolvedTarget(
                    target = PlaylistTarget(queueTarget = true),
                    data = referenced,
                    hasConcreteTarget = false,
                )
            }
            return ResolvedTarget(
                target = PlaylistTarget(
                    name = referenced.playlist?.name,
                    queueTarget = true,
                    queue = referenced.queue,
                ),
                data = referenced,
                hasConcreteTarget = true,
            )
        }
        require(referenced?.queueLookup != true)
        val displayed = referenced?.playlist
        val savedTarget = referenced?.facts?.lastOrNull {
            it.playlistOperation == PlaylistOperation.CREATE && it.playlistOutcome == PlaylistOutcome.APPLIED
        }?.get("targetId")?.jsonPrimitive?.content
        val referencedId = displayed?.id ?: savedTarget
        require(referencedId == null || id == null || referencedId == id)
        val targetId = id ?: referencedId
        val (resolvedId, resolvedName) = if (targetId == null) {
            val requested = checkNotNull(name)
            val matches = repository.playlists().filter { it.name == requested }
            if (matches.isEmpty()) {
                return ResolvedTarget(
                    target = PlaylistTarget(name = requested),
                    data = null,
                    hasConcreteTarget = false,
                )
            }
            if (matches.size > 1) {
                return ResolvedTarget(
                    target = PlaylistTarget(name = requested, candidates = matches),
                    data = null,
                    hasConcreteTarget = false,
                )
            }
            val single = matches.single()
            single.id to single.name
        } else {
            require(name == null || displayed == null || name == displayed.name)
            targetId to (name ?: displayed?.name)
        }
        val data = referenced ?: if (needsRows) read.currentPlaylistData(resolvedId) else null
        if (needsRows) {
            if (referenced == null && data == null) {
                return ResolvedTarget(
                    target = PlaylistTarget(id = resolvedId, name = resolvedName),
                    data = null,
                    hasConcreteTarget = false,
                )
            }
            require(data != null && data.playlist?.id == resolvedId)
        }
        return ResolvedTarget(
            target = PlaylistTarget(
                id = resolvedId,
                name = resolvedName,
                mediaOwnerId = data?.playlist?.id?.takeIf { needsRows },
            ),
            data = data,
            hasConcreteTarget = true,
        )
    }

    private fun validateCopySource(
        sourcePlaylistId: String?,
        sourceQueue: Boolean,
        urls: List<String>,
    ) {
        require(sourcePlaylistId == null || (sourcePlaylistId.isNotBlank() && !sourceQueue))
        require((sourcePlaylistId != null || sourceQueue) == urls.isNotEmpty())
        require(urls.all { it.isNotBlank() })
    }

    private fun validatePlacement(
        placement: Placement?,
        queue: Boolean,
        anchorPosition: Int?,
        anchorUrl: String?,
    ) {
        if (placement != null) {
            require(placement != Placement.NEXT || queue)
        }
        val needsAnchor = placement == Placement.BEFORE || placement == Placement.AFTER
        require((anchorPosition != null || anchorUrl != null) == needsAnchor)
        require(anchorPosition == null || anchorUrl == null)
        require(anchorUrl == null || anchorUrl.isNotBlank())
    }

    private fun resolvePlacement(
        placement: Placement?,
        anchorPosition: Int?,
        anchorUrl: String?,
        data: PlaylistDataForAssistant?,
    ): MediaPosition? = placement?.let {
        val anchor = when (it) {
            Placement.NEXT -> checkNotNull(data?.currentUrl)
            Placement.AFTER, Placement.BEFORE ->
                anchorUrl ?: requireMediaUrlAt(data, checkNotNull(anchorPosition))

            else -> null
        }
        MediaPosition(placement = it, relativeToMediaUrl = anchor)
    }

    private fun requireMediaUrlAt(data: PlaylistDataForAssistant?, position: Int): String =
        checkNotNull(mediaUrlAtOrNull(data, position))

    private fun mediaUrlAtOrNull(data: PlaylistDataForAssistant?, position: Int): String? {
        require(position > 0)
        val page = checkNotNull(data)
        page.row(position)?.let { return it.url }
        val fact = page.facts.lastOrNull()
        if (fact?.playlistOperation == PlaylistOperation.VIEW &&
            fact.playlistOutcome == PlaylistOutcome.FOUND &&
            position > page.total
        ) {
            return null
        }
        throw AssistantException(PlaylistQueryError.ROW_NOT_IN_REFERENCE)
    }

    private suspend fun resolveSourceRows(
        sourceRows: List<DisplayedPosition>,
        sourcePlaylistId: String?,
        sourceQueue: Boolean,
        urls: List<String>,
    ): List<PlaylistEntry> {
        val rows = sourceRows.mapTo(mutableListOf()) { source ->
            read.resolve(source.reference)?.row(source.position)
                ?: throw AssistantException(PlaylistQueryError.ROW_NOT_IN_REFERENCE)
        }
        if (sourcePlaylistId != null || sourceQueue) {
            val source = if (sourcePlaylistId != null) {
                read.currentPlaylistData(sourcePlaylistId)
            } else {
                read.currentQueueData()
            }
            val byUrl = source?.media?.associateBy { it.url }
                ?: throw AssistantException(PlaylistQueryError.SOURCE_PLAYLIST_NOT_FOUND)
            urls.mapTo(rows) {
                byUrl[it] ?: throw AssistantException(PlaylistQueryError.URL_NOT_IN_SOURCE)
            }
        }
        return rows.distinctBy { it.url }
    }

    private suspend fun resolveEpisodes(
        articleIds: List<String>,
        recommendationPositions: List<Int>,
        format: MediaFormat,
        articleFormats: Map<String, MediaFormat>,
        requireNonEmpty: Boolean = false,
    ): List<EpisodeMediaSelection> {
        val restricted = scope as? ArticleSearchScope.Restricted
        val known = articles.candidates(
            restricted?.articleIds.orEmpty().associateWith { it } + read.verifiedArticles
        )
        val recommended = recommendationPositions.map { position ->
            articles.recentArticleIds.getOrNull(position - 1)
                ?: throw AssistantException(PlaylistQueryError.RECOMMENDATION_POSITION_UNAVAILABLE)
        }
        val ids = (articleIds + recommended).distinct()
        if (requireNonEmpty) {
            require(ids.isNotEmpty())
        }
        require(articleFormats.keys.all { it in ids })
        val mediaById = ids.groupBy { articleFormats[it] ?: format }.flatMap { (fmt, group) ->
            repository.resolveEpisodeMedia(articleIds = group, format = fmt)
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

internal fun playlistActionTools(
    read: ReadPlaylistsTool,
    resolver: PlaylistToolResolver,
    apply: suspend (PlaylistCommand) -> PlaylistStep,
    choose: suspend (PlaylistChoice) -> PlaylistStep,
): List<Tool<*, *>> {
    fun report(step: PlaylistStep): String {
        val data = step.receipt.toAssistantData().copy(facts = step.receipt.facts.map { fact ->
            if (step.targetId == null || "targetId" in fact) {
                fact
            } else {
                JsonObject(fact + ("targetId" to JsonPrimitive(step.targetId)))
            }
        })
        val ref = read.recordEdit(
            data = data,
            card = step.display,
            articles = step.articles,
        )
        return data.describe(ref = ref, limit = 100, includeFacts = true).toString()
    }

    suspend fun runCommand(build: suspend () -> PlaylistCommand): String {
        val command = try {
            build()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: AssistantException) {
            fail(failure.error.toString())
        } catch (failure: Exception) {
            when (failure) {
                is IllegalArgumentException,
                is IllegalStateException,
                is IndexOutOfBoundsException,
                is NoSuchElementException -> fail(PlaylistQueryError.INVALID_EDIT.name)

                else -> fail(PlaylistQueryError.READ_FAILED.name)
            }
        }
        val step = try {
            apply(command)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: AssistantException) {
            fail(failure.error.toString())
        } catch (_: Exception) {
            fail(AssistantError.UNAVAILABLE.toString())
        }
        return report(step)
    }

    return listOf(
        playlistActionTool<EditPlaylistItemsArgs>(
            name = "edit_playlist_items",
            description = "CREATE a playlist (newName, optional ifNameAbsent) or ADD/REMOVE/MOVE/SORT items in a saved playlist (id/name/reference) or queue (queue=true). " +
                    "CREATE/ADD take articleIds, recommendationPositions, sourceRows, or urls with sourcePlaylistId/sourceQueue, plus optional play/startArticleId.",
        ) { args -> runCommand { resolver.resolveItemEdit(args) } },

        playlistActionTool<ManagePlaylistArgs>(
            name = "manage_playlist",
            description = "RENAME or PLAY a saved playlist (startArticleId or startMediaPosition), or SORT_LISTS / MOVE_LIST in the library.",
        ) { args -> runCommand { resolver.resolveManage(args) } },

        playlistActionTool<PreviewPlaylistRemovalArgs>(
            name = "preview_playlist_removal",
            description = "Preview DELETE (saved playlist) or CLEAR (saved playlist or queue). Returns CONFIRMATION_REQUIRED with reference and matchingCount.",
        ) { args -> runCommand { resolver.resolvePreviewRemoval(args) } },

        playlistActionTool<RespondToPlaylistRemovalArgs>(
            name = "respond_to_playlist_removal",
            description = "Confirm (confirm=true, only after explicit user consent in a later turn) or cancel (confirm=false) a pending DELETE/CLEAR preview by reference.",
        ) { args ->
            val data = read.resolve(args.reference)
            if (data?.turn == null || data.confirmation == null) {
                fail("CHOICE_UNAVAILABLE")
            }
            val choice = data.choice(confirm = args.confirm)
            val step = try {
                choose(choice)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: AssistantException) {
                fail(
                    if (failure.error == AssistantError.STALE_INPUT) {
                        "CHOICE_UNAVAILABLE"
                    } else {
                        failure.error.toString()
                    }
                )
            } catch (_: Exception) {
                fail(AssistantError.UNAVAILABLE.toString())
            }
            report(step)
        },
    )
}

private inline fun <reified A : Any> playlistActionTool(
    name: String,
    description: String,
    crossinline run: suspend (A) -> String,
): Tool<A, String> = object : Tool<A, String>(
    argsType = typeToken<A>(),
    resultType = typeToken<String>(),
    name = name,
    description = description,
), AppActionTool {
    override suspend fun execute(args: A): String = run(args)
}
