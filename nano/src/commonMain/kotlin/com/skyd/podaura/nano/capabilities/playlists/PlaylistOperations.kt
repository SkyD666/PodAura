package com.skyd.podaura.nano.capabilities.playlists

import com.skyd.podaura.api.model.bean.playlist.EpisodeMediaSelection
import com.skyd.podaura.api.model.bean.playlist.MediaFilter
import com.skyd.podaura.api.model.bean.playlist.MediaPosition
import com.skyd.podaura.api.model.bean.playlist.PlaylistChanges
import com.skyd.podaura.api.model.bean.playlist.PlaylistContents
import com.skyd.podaura.api.model.bean.playlist.PlaylistEdit
import com.skyd.podaura.api.model.bean.playlist.PlaylistEditOptions
import com.skyd.podaura.api.model.bean.playlist.PlaylistEditResult
import com.skyd.podaura.api.model.bean.playlist.PlaylistEntry
import com.skyd.podaura.api.model.bean.playlist.PlaylistMediaSort
import com.skyd.podaura.api.model.bean.playlist.PlaylistSort
import com.skyd.podaura.api.model.bean.playlist.SortResolution
import com.skyd.podaura.api.model.repository.IPlayerController
import com.skyd.podaura.api.model.repository.IPlaylistRepository
import com.skyd.podaura.api.model.repository.PlaylistMoveResult
import com.skyd.podaura.api.model.repository.PlaylistPlayResult
import com.skyd.podaura.nano.core.AssistantLimits
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put
import okio.ByteString.Companion.encodeUtf8
import kotlin.time.Duration.Companion.seconds

internal class PlaylistOperations(
    private val repository: IPlaylistRepository,
    private val player: IPlayerController,
) {
    private data class ResultContext(
        val operation: PlaylistOperation,
        val targetId: String? = null,
        val targetName: String? = null,
        val newName: String? = null,
        val queueTarget: Boolean = false,
    ) {
        fun card(
            outcome: PlaylistOutcome,
            details: JsonObjectBuilder.() -> Unit = {},
        ) = playlistResult(
            operation = operation,
            outcome = outcome,
            targetId = targetId,
            targetName = targetName,
            newName = newName,
            queueTarget = queueTarget,
            details = details,
        )
    }

    /** Apply the command and select the track to record before opening the player. */
    suspend fun execute(
        command: PlaylistCommand,
        save: suspend (PlaylistCard) -> Unit,
    ): PlaylistCard = when (command) {
        is PlaylistCommand.SortLists -> {
            repository.sortPlaylists(command.listSort, command.ascending)
            playlistResult(
                operation = PlaylistOperation.SORT_LISTS,
                outcome = PlaylistOutcome.APPLIED,
            ) {
                put("order", command.listSort.name)
                if (command.listSort != PlaylistSort.MANUAL) {
                    command.ascending?.let { put("ascending", it) }
                }
            }.copy(openLibrary = true)
        }

        is PlaylistCommand.Create -> create(command = command, save = save)
        is PlaylistCommand.Targeted -> withTarget(
            operation = command.operation,
            target = command.target,
            editOptions = command.editOptions,
            newName = command.newName,
        ) { ctx, target, contents, options ->
            applyTargeted(
                command = command,
                ctx = ctx,
                target = target,
                contents = contents,
                options = options,
                save = save,
            )
        }
    }

    suspend fun executeRemoval(plan: PlaylistRemovalPlan): PlaylistCard = withTarget(
        operation = plan.operation,
        target = plan.toTarget(),
        editOptions = plan.toEditOptions(),
    ) { ctx, target, contents, options ->
        val urls = contents.media.map { it.url }
        if (plan.confirmedMembership == null || membershipHash(urls) != plan.confirmedMembership) {
            return@withTarget ctx.card(PlaylistOutcome.TARGET_CHANGED)
        }
        if (plan.operation == PlaylistOperation.DELETE) {
            val list = checkNotNull(contents.playlist)
            if (repository.delete(
                    id = checkNotNull(target.id),
                    expectedName = list.name,
                    expectedUrls = urls.toSet(),
                )
            ) {
                ctx.card(PlaylistOutcome.APPLIED) { put("removed", urls.size) }
                    .copy(openLibrary = true)
            } else {
                ctx.card(PlaylistOutcome.TARGET_CHANGED)
            }
        } else {
            removeMedia(
                ctx = ctx,
                target = target,
                contents = contents,
                urls = urls,
                filter = MediaFilter(),
                options = options,
            )
        }
    }

    suspend fun createdPlaylist(id: String) = repository.playlist(id)

    suspend fun awaitPlayback(opening: PlaylistCard): PlaylistCard {
        val start = checkNotNull(opening.playback)
        val result = player.awaitPlaybackStart(
            playlistId = checkNotNull(opening.playlist).id,
            url = start.url,
        )
        return opening.playbackResult(result)
    }

    private suspend fun applyTargeted(
        command: PlaylistCommand.Targeted,
        ctx: ResultContext,
        target: PlaylistTarget,
        contents: PlaylistContents,
        options: PlaylistEditOptions,
        save: suspend (PlaylistCard) -> Unit,
    ): PlaylistCard = when (command) {
        is PlaylistCommand.Add -> applyEdit(
            ctx = ctx,
            target = target,
            contents = contents,
            edit = PlaylistEdit.Add(
                episodes = command.episodes,
                position = command.position,
                entries = command.sourceRows,
            ),
            options = options,
            position = command.position,
            episodes = command.episodes,
            sourceRows = command.sourceRows,
            play = command.play,
            startArticle = command.startArticle,
            save = save,
        )

        is PlaylistCommand.Remove -> {
            val filter = command.filter
            val urls = filter?.let {
                contents.media.filter(it::matches).map { row -> row.url }
            } ?: command.urls
            removeMedia(
                ctx = ctx,
                target = target,
                contents = contents,
                urls = urls,
                filter = filter,
                options = options,
            )
        }

        is PlaylistCommand.Move -> applyEdit(
            ctx = ctx,
            target = target,
            contents = contents,
            edit = PlaylistEdit.Move(urls = command.urls, position = command.position),
            options = options,
            position = command.position,
            movedCount = command.urls.size,
        )

        is PlaylistCommand.Sort -> applyEdit(
            ctx = ctx,
            target = target,
            contents = contents,
            edit = PlaylistEdit.Sort(command.sort),
            options = options,
        )

        is PlaylistCommand.Play -> preparePlayback(
            contents = contents,
            startArticle = command.startArticle,
            startUrl = command.startUrl,
            missingStart = command.missingStart,
        )

        is PlaylistCommand.Rename -> {
            val list = checkNotNull(contents.playlist)
            if (repository.rename(
                    id = checkNotNull(target.id),
                    expectedName = list.name,
                    newName = command.newName,
                )
            ) {
                ctx.card(PlaylistOutcome.APPLIED).copy(playlist = list.copy(name = command.newName))
            } else {
                ctx.card(PlaylistOutcome.TARGET_CHANGED)
            }
        }

        is PlaylistCommand.MoveList -> {
            val useManual = command.sortResolution == SortResolution.USE_MANUAL
            val result = repository.movePlaylist(
                id = checkNotNull(target.id),
                toId = command.toList,
                manualFrom = command.manualFrom
                    ?: if (useManual) repository.sortSettings() else null,
            )
            when (result) {
                PlaylistMoveResult.SORT_CONFLICT -> {
                    val settings = repository.sortSettings()
                    ctx.card(PlaylistOutcome.SORT_CONFLICT) {
                        put("currentSort", settings.sortBy.name)
                        put("ascending", settings.ascending)
                    }
                }

                PlaylistMoveResult.MOVED -> ctx.card(PlaylistOutcome.MOVED) {
                    if (command.manualFrom != null || useManual) {
                        put("currentSort", PlaylistSort.MANUAL.name)
                    }
                }.copy(openLibrary = true)

                PlaylistMoveResult.UNCHANGED ->
                    ctx.card(PlaylistOutcome.UNCHANGED).copy(openLibrary = true)

                PlaylistMoveResult.CHANGED -> ctx.card(PlaylistOutcome.CHANGED)
            }
        }

        is PlaylistCommand.PreviewRemoval -> {
            val urls = contents.media.map { it.url }
            val removalPlan = PlaylistRemovalPlan(
                operation = command.operation,
                id = target.id,
                targetName = target.name,
                queueTarget = target.queueTarget,
                queue = contents.queue,
                expectedSortOrder = options.expectedSortOrder,
                expectedShuffleEnabled = options.expectedShuffleEnabled,
                confirmedMembership = membershipHash(urls),
            )
            ctx.card(PlaylistOutcome.CONFIRMATION_REQUIRED) {
                put("matchingCount", urls.size)
            }.copy(
                confirmation = PlaylistConfirmation(plan = removalPlan),
                playlist = contents.playlist,
                queue = contents.queue,
                shuffled = contents.shuffled,
            )
        }
    }

    private suspend fun create(
        command: PlaylistCommand.Create,
        save: suspend (PlaylistCard) -> Unit,
    ): PlaylistCard {
        val ctx = ResultContext(
            operation = PlaylistOperation.CREATE,
            targetId = command.id,
            newName = command.newName,
        )
        val result = repository.create(
            id = command.id,
            name = command.newName,
            episodes = command.episodes,
            entries = command.sourceRows,
            ifNameAbsent = command.ifNameAbsent,
        )
        if (result !is PlaylistEditResult.Applied) {
            return if (result == PlaylistEditResult.NothingPlayable) {
                unavailable(ctx = ctx, episodes = command.episodes, sourceRows = command.sourceRows)
            } else {
                ctx.card(PlaylistOutcome.TARGET_CHANGED)
            }
        }
        return applied(
            ctx = ctx,
            changes = result.changes,
            contents = null,
            options = PlaylistEditOptions(),
            episodes = command.episodes,
            play = command.play,
            startArticle = command.startArticle,
            save = save,
        )
    }

    private suspend fun currentContents(
        target: PlaylistTarget,
        operation: PlaylistOperation,
    ): PlaylistContents? {
        if (target.queueTarget) return player.currentQueue()
        val id = checkNotNull(target.id)
        return when (operation) {
            PlaylistOperation.RENAME, PlaylistOperation.MOVE_LIST ->
                repository.playlist(id)
                    ?.let { PlaylistContents(playlist = it, media = emptyList()) }

            else -> repository.contents(id)
        }
    }

    private suspend fun withTarget(
        operation: PlaylistOperation,
        target: PlaylistTarget,
        editOptions: PlaylistEditOptions = PlaylistEditOptions(),
        newName: String? = null,
        block: suspend (ResultContext, PlaylistTarget, PlaylistContents, PlaylistEditOptions) -> PlaylistCard,
    ): PlaylistCard {
        val initial = ResultContext(
            operation = operation,
            targetName = target.name,
            newName = newName,
            queueTarget = target.queueTarget,
        )
        if (target.candidates.isNotEmpty()) {
            return initial.card(PlaylistOutcome.MULTIPLE_MATCHES) {
                put("matchingCount", target.candidates.size)
            }.copy(lists = target.candidates, total = target.candidates.size)
        }
        if (!target.queueTarget && target.id == null) {
            return initial.card(PlaylistOutcome.PLAYLIST_MISSING)
        }
        if (target.mediaOwnerId != null && target.id != target.mediaOwnerId) {
            return initial.card(PlaylistOutcome.TARGET_CHANGED)
        }
        val contents = currentContents(target = target, operation = operation)
            ?: return initial.card(if (target.queueTarget) PlaylistOutcome.EMPTY_QUEUE else PlaylistOutcome.TARGET_CHANGED)
        if (target.queueTarget && target.queue != contents.queue) {
            return initial.card(PlaylistOutcome.TARGET_CHANGED)
        }
        val list = contents.playlist
        val sortMismatch = editOptions.expectedSortOrder?.let {
            it != (list?.mediaSort ?: PlaylistMediaSort.MANUAL)
        } == true
        val shuffleMismatch =
            editOptions.expectedShuffleEnabled?.let { it != contents.shuffled } == true
        if (sortMismatch || shuffleMismatch) {
            return initial.card(PlaylistOutcome.TARGET_CHANGED)
        }
        val sortingQueue = target.queueTarget && operation == PlaylistOperation.SORT
        val resolvedName = list?.name ?: target.name
        if (sortingQueue && contents.shuffled) {
            return initial.copy(targetName = resolvedName)
                .card(PlaylistOutcome.UNSUPPORTED_SORT_ORDER) {
                    put("temporaryQueue", list == null)
                    put("shuffle", contents.shuffled)
                }.copy(playlist = list, queue = contents.queue)
        }
        val expectedName = editOptions.expectedName ?: target.name
        if (expectedName != null && expectedName != list?.name) {
            return initial.card(PlaylistOutcome.TARGET_CHANGED)
        }
        val checkedTarget = target.copy(name = resolvedName)
        val checkedOptions = editOptions.copy(
            expectedName = list?.name,
            expectedSortOrder = editOptions.expectedSortOrder
                ?: editOptions.sortConflictResolution?.let {
                    list?.mediaSort ?: PlaylistMediaSort.MANUAL
                },
            expectedShuffleEnabled = when {
                sortingQueue -> false
                target.queueTarget && editOptions.sortConflictResolution != null ->
                    editOptions.expectedShuffleEnabled ?: contents.shuffled

                else -> editOptions.expectedShuffleEnabled
            },
        )
        return block(
            initial.copy(targetName = resolvedName),
            checkedTarget,
            contents,
            checkedOptions
        )
    }

    private suspend fun removeMedia(
        ctx: ResultContext,
        target: PlaylistTarget,
        contents: PlaylistContents,
        urls: List<String>,
        filter: MediaFilter?,
        options: PlaylistEditOptions,
    ): PlaylistCard =
        when (val result = edit(
            target = target,
            edit = PlaylistEdit.Remove(urls = urls, filter = filter),
            options = options
        )) {
            is PlaylistEditResult.Applied -> ctx.card(PlaylistOutcome.APPLIED) {
                counts(result.changes)
            }.copy(
                playlist = contents.playlist?.id?.let { repository.playlist(it) },
                queue = contents.queue,
                shuffled = contents.shuffled,
            )

            else -> failure(ctx = ctx, contents = contents, result = result)
        }

    private suspend fun applyEdit(
        ctx: ResultContext,
        target: PlaylistTarget,
        contents: PlaylistContents,
        edit: PlaylistEdit,
        options: PlaylistEditOptions,
        position: MediaPosition? = null,
        movedCount: Int? = null,
        episodes: List<EpisodeMediaSelection> = emptyList(),
        sourceRows: List<PlaylistEntry> = emptyList(),
        play: Boolean = false,
        startArticle: String? = null,
        save: (suspend (PlaylistCard) -> Unit)? = null,
    ): PlaylistCard = when (val result = edit(target = target, edit = edit, options = options)) {
        is PlaylistEditResult.Applied -> applied(
            ctx = ctx.copy(targetId = target.id),
            changes = result.changes,
            contents = contents,
            position = position,
            movedCount = movedCount,
            options = options,
            episodes = episodes,
            play = play,
            startArticle = startArticle,
            save = save,
        )

        is PlaylistEditResult.SortConflict -> ctx.card(PlaylistOutcome.SORT_CONFLICT) {
            put("currentSort", result.order.name)
            if (target.queueTarget) {
                put("shuffle", contents.shuffled)
            }
        }.copy(playlist = contents.playlist, queue = contents.queue, shuffled = contents.shuffled)

        else -> failure(
            ctx = ctx,
            contents = contents,
            result = result,
            episodes = episodes,
            sourceRows = sourceRows,
        )
    }

    private suspend fun applied(
        ctx: ResultContext,
        changes: PlaylistChanges,
        contents: PlaylistContents?,
        position: MediaPosition? = null,
        movedCount: Int? = null,
        options: PlaylistEditOptions,
        episodes: List<EpisodeMediaSelection> = emptyList(),
        play: Boolean = false,
        startArticle: String? = null,
        save: (suspend (PlaylistCard) -> Unit)? = null,
    ): PlaylistCard {
        val creating = ctx.operation == PlaylistOperation.CREATE
        val facts = ctx.card(PlaylistOutcome.APPLIED) {
            if (creating) {
                put("created", changes.playlistId == ctx.targetId)
            }
            if (creating || ctx.operation == PlaylistOperation.ADD) {
                counts(changes = changes, includeArticleIds = true)
            }
            if (movedCount != null) {
                put("itemCount", movedCount)
            }
            position?.let {
                put("requestedPlacement", it.placement.name)
                put("placementApplied", changes.placementApplied)
            }
            options.sortConflictResolution?.let { put("sortResolution", it.name) }
        }
        if (creating) {
            checkNotNull(save)(
                facts.copy(
                    phase = if (play) PlaylistPhase.SAVED else PlaylistPhase.FINISHED,
                    openLibrary = true,
                )
            )
        }
        val playlistId = if (creating) changes.playlistId else contents?.playlist?.id
        val receipt = facts.copy(
            playlist = playlistId?.let { repository.playlist(it) },
            queue = contents?.queue,
            shuffled = contents?.shuffled == true,
            openLibrary = creating,
        )
        if (!play) return receipt
        checkNotNull(save)(receipt.copy(phase = PlaylistPhase.SAVED))
        val current =
            repository.contents(checkNotNull(changes.playlistId)) ?: return playlistResult(
                operation = PlaylistOperation.PLAY,
                outcome = PlaylistOutcome.TARGET_CHANGED,
                targetName = ctx.targetName,
            ).withPrior(receipt.facts).copy(playlist = receipt.playlist)
        val start =
            changes.episodes.firstOrNull { it.articleId == startArticle }?.urls?.firstOrNull()
        return preparePlayback(
            contents = current,
            startArticle = startArticle,
            startUrl = start,
            unavailableStart = episodes.any { it.articleId == startArticle } && start == null,
        ).withPrior(receipt.facts)
    }

    private suspend fun failure(
        ctx: ResultContext,
        contents: PlaylistContents,
        result: PlaylistEditResult,
        episodes: List<EpisodeMediaSelection> = emptyList(),
        sourceRows: List<PlaylistEntry> = emptyList(),
    ): PlaylistCard = when (result) {
        is PlaylistEditResult.SourceApplied -> ctx.card(PlaylistOutcome.SOURCE_UPDATED) {
            counts(changes = result.changes, includeArticleIds = true)
            put("queueUpdated", false)
        }.copy(
            playlist = result.changes.playlistId?.let { repository.playlist(it) },
            queue = contents.queue,
            shuffled = contents.shuffled,
        )

        PlaylistEditResult.EmptyQueue -> ctx.card(PlaylistOutcome.EMPTY_QUEUE)
        PlaylistEditResult.NothingPlayable ->
            unavailable(ctx = ctx, episodes = episodes, sourceRows = sourceRows)

        PlaylistEditResult.AmbiguousQueue -> ctx.card(PlaylistOutcome.DUPLICATE_QUEUE_ENTRIES)
        PlaylistEditResult.UnsupportedOrder -> ctx.card(PlaylistOutcome.UNSUPPORTED_SORT_ORDER)
        else -> ctx.card(PlaylistOutcome.TARGET_CHANGED)
    }

    private suspend fun edit(
        target: PlaylistTarget,
        edit: PlaylistEdit,
        options: PlaylistEditOptions,
    ) = if (target.queueTarget) {
        player.editQueue(queue = checkNotNull(target.queue), edit = edit, editOptions = options)
    } else {
        repository.edit(id = checkNotNull(target.id), edit = edit, editOptions = options)
    }

    private fun JsonObjectBuilder.counts(
        changes: PlaylistChanges,
        includeArticleIds: Boolean = false,
    ) {
        put("episodes", (changes.addedArticleIds + changes.existingArticleIds).distinct().size)
        put("added", changes.added.size)
        put("alreadyPresent", changes.existing.size)
        put("removed", changes.removed.size)
        put("skippedCount", changes.skipped.size)
        put(
            "skippedTitles",
            buildJsonArray {
                changes.skipped.take(AssistantLimits.RESULT_ITEMS).forEach { add(it.take(160)) }
            },
        )
        if (includeArticleIds) {
            put("addedArticleIds", JsonArray(changes.addedArticleIds.map(::JsonPrimitive)))
            put("existingArticleIds", JsonArray(changes.existingArticleIds.map(::JsonPrimitive)))
            put("skippedArticleIds", JsonArray(changes.skippedArticleIds.map(::JsonPrimitive)))
        }
    }

    private fun unavailable(
        ctx: ResultContext,
        episodes: List<EpisodeMediaSelection>,
        sourceRows: List<PlaylistEntry>,
    ) = ctx.card(PlaylistOutcome.NOTHING_PLAYABLE) {
        val skipped = PlaylistChanges(
            skipped = episodes.map { it.title } + sourceRows.map { it.title },
            skippedArticleIds = (episodes.map { it.articleId } + sourceRows.mapNotNull { it.articleId }).distinct(),
        )
        counts(changes = skipped, includeArticleIds = true)
    }

    private fun membershipHash(urls: List<String>): String = buildString {
        urls.sorted().forEach { append(it.length).append(':').append(it) }
    }.encodeUtf8().sha256().hex()
}

internal fun PlaylistContents.listing() = playlistResult(
    operation = PlaylistOperation.VIEW,
    outcome = PlaylistOutcome.FOUND,
    targetName = playlist?.name,
    queueTarget = queue != null,
) {
    put(PlaylistFactKey.COUNT, media.size)
}.copy(
    playlist = playlist,
    queue = queue,
    media = media,
    currentUrl = currentUrl,
    shuffled = shuffled,
    total = media.size,
)

internal fun preparePlayback(
    contents: PlaylistContents,
    startArticle: String? = null,
    startUrl: String? = null,
    missingStart: Boolean = false,
    unavailableStart: Boolean = false,
): PlaylistCard {
    val list = checkNotNull(contents.playlist)
    if (contents.media.isEmpty() && !unavailableStart && !missingStart && startUrl == null && startArticle == null) {
        return playlistResult(
            operation = PlaylistOperation.PLAY,
            outcome = PlaylistOutcome.EMPTY_PLAYLIST,
            targetName = list.name,
        ).copy(playlist = list)
    }
    val row = when {
        unavailableStart || missingStart -> null
        startUrl != null -> contents.media.firstOrNull { it.url == startUrl }
        startArticle != null -> contents.media.firstOrNull { it.articleId == startArticle }
        else -> contents.media.first()
    }
    if (row == null) {
        return playlistResult(
            operation = PlaylistOperation.PLAY,
            outcome = PlaylistOutcome.REQUESTED_START_UNAVAILABLE,
            targetName = list.name,
        ) {
            put("availableStartCount", contents.media.size)
        }.copy(playlist = list)
    }
    return PlaylistCard(
        phase = PlaylistPhase.OPENING,
        playlist = list,
        playback = PlaylistStart(url = row.url, title = row.title),
    )
}

internal suspend fun IPlayerController.awaitPlaybackStart(
    playlistId: String,
    url: String,
): PlaylistPlayResult? = try {
    withTimeoutOrNull(15.seconds) {
        play(playlistId = playlistId, url = url).firstOrNull { it != PlaylistPlayResult.REQUESTED }
    }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    // The player may already have opened before reporting an error to this collector.
    null
}
