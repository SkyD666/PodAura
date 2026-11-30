package com.skyd.podaura.nano.capabilities.playlists

import com.skyd.podaura.api.model.bean.playlist.MediaFilter
import com.skyd.podaura.api.model.bean.playlist.PlaylistChanges
import com.skyd.podaura.api.model.bean.playlist.PlaylistContents
import com.skyd.podaura.api.model.bean.playlist.PlaylistEdit
import com.skyd.podaura.api.model.bean.playlist.PlaylistEditResult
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
    /** Apply the edit and select the track to record before opening the player. */
    suspend fun prepare(
        plan: PlaylistPlan,
        save: suspend (PlaylistCard) -> Boolean,
    ): PlaylistCard =
        when (plan.operation) {
            PlaylistOperation.LIST, PlaylistOperation.VIEW -> error("Expected a playlist edit")
            PlaylistOperation.SORT_LISTS -> {
                repository.sortPlaylists(checkNotNull(plan.listSort), plan.ascending)
                plan.result("applied") {
                    put("order", plan.listSort.name)
                    if (plan.listSort != PlaylistSort.MANUAL) {
                        plan.ascending?.let { put("ascending", it) }
                    }
                }.copy(openLibrary = true)
            }

            PlaylistOperation.CREATE -> create(plan = plan, save = save)
            else -> withTarget(plan = plan, save = save)
        }

    private suspend fun currentContents(plan: PlaylistPlan): PlaylistContents? {
        if (plan.queueTarget) return player.currentQueue()
        val id = checkNotNull(plan.id)
        return when (plan.operation) {
            PlaylistOperation.RENAME, PlaylistOperation.MOVE_LIST ->
                repository.playlist(id)
                    ?.let { PlaylistContents(playlist = it, media = emptyList()) }

            else -> repository.contents(id)
        }
    }

    private suspend fun withTarget(
        plan: PlaylistPlan,
        save: suspend (PlaylistCard) -> Boolean,
    ): PlaylistCard {
        if (plan.candidates.isNotEmpty()) {
            return plan.result("multipleMatches") { put("matchingCount", plan.candidates.size) }
                .copy(lists = plan.candidates)
        }
        if (!plan.queueTarget && plan.id == null) {
            return plan.result("playlistMissing")
        }
        if (plan.mediaOwnerId != null && plan.id != plan.mediaOwnerId) {
            return plan.result("targetChanged")
        }
        val contents = currentContents(plan)
            ?: return plan.result(if (plan.queueTarget) "emptyQueue" else "targetChanged")
        if (plan.queueTarget && plan.queue != contents.queue) {
            return plan.result("targetChanged")
        }
        val list = contents.playlist
        if (plan.editOptions.expectedSortOrder?.let {
                it != (list?.mediaSort ?: PlaylistMediaSort.MANUAL)
            } == true ||
            plan.editOptions.expectedShuffleEnabled?.let { it != contents.shuffled } == true
        ) {
            return plan.result("targetChanged")
        }
        val sortingQueue = plan.queueTarget && plan.operation == PlaylistOperation.SORT
        if (sortingQueue && contents.shuffled) {
            return plan.result("unsupportedSortOrder") {
                put("temporaryQueue", list == null)
                put("shuffle", contents.shuffled)
            }.copy(playlist = list, queue = contents.queue)
        }
        val renamed =
            plan.editOptions.expectedName != null && plan.editOptions.expectedName != list?.name
        if (renamed) {
            return plan.result("targetChanged")
        }
        val checked = plan.copy(
            targetName = list?.name ?: plan.targetName,
            editOptions = plan.editOptions.copy(
                expectedName = list?.name,
                expectedSortOrder = plan.editOptions.expectedSortOrder
                    ?: plan.editOptions.sortConflictResolution?.let {
                        list?.mediaSort ?: PlaylistMediaSort.MANUAL
                    },
                expectedShuffleEnabled = when {
                    sortingQueue -> false
                    plan.queueTarget && plan.editOptions.sortConflictResolution != null ->
                        plan.editOptions.expectedShuffleEnabled ?: contents.shuffled

                    else -> plan.editOptions.expectedShuffleEnabled
                },
            ),
        )
        return applyToTarget(plan = checked, contents = contents, save = save)
    }

    private suspend fun applyToTarget(
        plan: PlaylistPlan,
        contents: PlaylistContents,
        save: suspend (PlaylistCard) -> Boolean,
    ): PlaylistCard {
        val list = contents.playlist
        suspend fun apply(edit: PlaylistEdit) = when (val result = edit(plan, edit)) {
            is PlaylistEditResult.Applied -> applied(
                plan = plan,
                changes = result.changes,
                contents = contents,
                save = save
            )

            is PlaylistEditResult.SortConflict -> plan.result("sortConflict") {
                put("currentSort", result.order.name)
                if (plan.queueTarget) {
                    put("shuffle", contents.shuffled)
                }
            }.copy(playlist = list, queue = contents.queue, shuffled = contents.shuffled)

            else -> failure(plan = plan, contents = contents, result = result)
        }
        return when (plan.operation) {
            PlaylistOperation.PLAY -> plan.preparePlayback(contents = contents)
            PlaylistOperation.RENAME -> {
                if (repository.rename(
                        id = checkNotNull(plan.id),
                        expectedName = checkNotNull(list).name,
                        newName = checkNotNull(plan.newName)
                    )
                ) {
                    plan.result("applied").copy(playlist = list.copy(name = plan.newName))
                } else {
                    plan.result("targetChanged")
                }
            }

            PlaylistOperation.MOVE_LIST -> {
                val result = repository.movePlaylist(
                    id = checkNotNull(plan.id), toId = checkNotNull(plan.toList),
                    manualFrom = plan.manualFrom
                        ?: if (plan.editOptions.sortConflictResolution == SortResolution.USE_MANUAL) {
                            repository.sortSettings()
                        } else null,
                )
                if (result == PlaylistMoveResult.SORT_CONFLICT) {
                    val settings = repository.sortSettings()
                    plan.result("sortConflict") {
                        put("currentSort", settings.sortBy.name)
                        put("ascending", settings.ascending)
                    }
                } else {
                    plan.result(result.name) {
                        if (result == PlaylistMoveResult.MOVED && (plan.manualFrom != null || plan.editOptions.sortConflictResolution == SortResolution.USE_MANUAL)) {
                            put("currentSort", PlaylistSort.MANUAL.name)
                        }
                    }.copy(openLibrary = result != PlaylistMoveResult.CHANGED)
                }
            }

            PlaylistOperation.DELETE, PlaylistOperation.CLEAR, PlaylistOperation.REMOVE ->
                remove(plan = plan, contents = contents)

            PlaylistOperation.ADD -> apply(
                PlaylistEdit.Add(
                    episodes = plan.episodes,
                    position = plan.position,
                    entries = plan.sourceRows
                )
            )

            PlaylistOperation.MOVE -> apply(
                PlaylistEdit.Move(
                    urls = plan.urls,
                    position = checkNotNull(plan.position)
                )
            )

            PlaylistOperation.SORT -> apply(PlaylistEdit.Sort(plan.sort))
            else -> error("Unsupported playlist operation")
        }
    }

    private suspend fun create(
        plan: PlaylistPlan,
        save: suspend (PlaylistCard) -> Boolean,
    ): PlaylistCard {
        val id = checkNotNull(plan.id)
        val result = repository.create(
            id = id,
            name = checkNotNull(plan.newName),
            episodes = plan.episodes,
            entries = plan.sourceRows,
            ifNameAbsent = plan.ifNameAbsent
        )
        if (result !is PlaylistEditResult.Applied) {
            return if (result == PlaylistEditResult.NothingPlayable) {
                unavailable(plan)
            } else {
                plan.result("targetChanged")
            }
        }
        return applied(plan = plan, changes = result.changes, contents = null, save = save)
    }

    private suspend fun applied(
        plan: PlaylistPlan,
        changes: PlaylistChanges,
        contents: PlaylistContents?,
        save: suspend (PlaylistCard) -> Boolean,
    ): PlaylistCard {
        val creating = plan.operation == PlaylistOperation.CREATE
        val receipt = plan.result("applied") {
            if (creating) {
                put("created", changes.playlistId == plan.id)
            }
            if (creating || plan.operation == PlaylistOperation.ADD) {
                counts(changes, includeArticleIds = true)
            }
            if (plan.operation == PlaylistOperation.MOVE) {
                put("itemCount", plan.urls.size)
            }
            plan.position?.let {
                put("requestedPlacement", it.placement.name)
                put("placementApplied", changes.placementApplied)
            }
            plan.editOptions.sortConflictResolution?.let { put("sortResolution", it.name) }
        }.copy(
            playlist = (if (creating) changes.playlistId else contents?.playlist?.id)?.let {
                repository.playlist(it)
            },
            queue = contents?.queue,
            shuffled = contents?.shuffled == true,
            openLibrary = creating,
        )
        if (!plan.play) {
            return receipt
        }
        val playback =
            plan.copy(operation = PlaylistOperation.PLAY, id = checkNotNull(changes.playlistId))
        val saved = save(receipt.copy(phase = PlaylistPhase.SAVED))
        val current = if (saved) repository.contents(checkNotNull(playback.id)) else null
        if (current == null) {
            val outcome = if (saved) "targetChanged" else "playbackNotRequested"
            return playback.result(outcome).withPrior(receipt.facts)
                .copy(playlist = receipt.playlist)
        }
        val start =
            changes.episodes.firstOrNull { it.articleId == plan.startArticle }?.urls?.firstOrNull()
        return playback.copy(startUrl = start ?: plan.startUrl).preparePlayback(
            contents = current,
            unavailableStart = plan.episodes.any { it.articleId == plan.startArticle } && start == null,
        ).withPrior(receipt.facts)
    }

    private suspend fun remove(plan: PlaylistPlan, contents: PlaylistContents): PlaylistCard {
        val list = contents.playlist
        val filter = if (plan.operation == PlaylistOperation.REMOVE) plan.filter else MediaFilter()
        val urls =
            filter?.let { contents.media.filter(it::matches).map { row -> row.url } } ?: plan.urls
        if (plan.operation != PlaylistOperation.REMOVE) {
            val membership = buildString {
                urls.sorted().forEach { append(it.length).append(':').append(it) }
            }.encodeUtf8().sha256().hex()
            if (plan.confirmedMembership != membership) {
                if (plan.confirmedMembership != null) return plan.result("targetChanged")
                val guarded = plan.copy(confirmedMembership = membership)
                return guarded.result("confirmationRequired") {
                    put("matchingCount", urls.size)
                    filter?.finished?.let { put("finished", it) }
                    filter?.titleContains?.let { put("titleContains", it.take(200)) }
                    filter?.format?.let { put("format", it.name) }
                    filter?.addedFrom?.let { put("addedFrom", it) }
                    filter?.addedBefore?.let { put("addedBefore", it) }
                    filter?.feedUrl?.let { url ->
                        contents.media.firstOrNull { it.feedUrl == url }?.feedTitle?.let {
                            put("sourceTitle", it.take(200))
                        }
                    }
                }.copy(
                    confirmation = PlaylistConfirmation(plan = guarded),
                    playlist = list,
                    queue = contents.queue,
                    shuffled = contents.shuffled,
                )
            }
        }
        if (plan.operation == PlaylistOperation.DELETE) {
            if (repository.delete(
                    id = checkNotNull(plan.id),
                    expectedName = checkNotNull(list).name,
                    expectedUrls = urls.toSet()
                )
            ) {
                return plan.result("applied") { put("removed", urls.size) }.copy(openLibrary = true)
            }
        } else {
            when (val result = edit(plan, PlaylistEdit.Remove(urls = urls, filter = filter))) {
                is PlaylistEditResult.Applied -> return plan.result("applied") { counts(result.changes) }
                    .copy(
                        playlist = list?.id?.let { repository.playlist(it) },
                        queue = contents.queue,
                        shuffled = contents.shuffled,
                    )

                PlaylistEditResult.Changed -> Unit
                else -> return failure(plan = plan, contents = contents, result = result)
            }
        }
        return plan.result("targetChanged")
    }

    private suspend fun failure(
        plan: PlaylistPlan,
        contents: PlaylistContents,
        result: PlaylistEditResult
    ): PlaylistCard = when (result) {
        is PlaylistEditResult.SourceApplied -> plan.result("sourceUpdated") {
            counts(changes = result.changes, includeArticleIds = true)
            put("queueUpdated", false)
        }.copy(
            playlist = result.changes.playlistId?.let { repository.playlist(it) },
            queue = contents.queue,
            shuffled = contents.shuffled
        )

        PlaylistEditResult.EmptyQueue -> plan.result("emptyQueue")
        PlaylistEditResult.NothingPlayable -> unavailable(plan)
        PlaylistEditResult.AmbiguousQueue -> plan.result("duplicateQueueEntries")
        PlaylistEditResult.UnsupportedOrder -> plan.result("unsupportedSortOrder")
        else -> plan.result("targetChanged")
    }

    private suspend fun edit(plan: PlaylistPlan, edit: PlaylistEdit) = if (plan.queueTarget) {
        player.editQueue(
            queue = checkNotNull(plan.queue),
            edit = edit,
            editOptions = plan.editOptions
        )
    } else {
        repository.edit(id = checkNotNull(plan.id), edit = edit, editOptions = plan.editOptions)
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
            }
        )
        if (includeArticleIds) {
            put("addedArticleIds", JsonArray(changes.addedArticleIds.map(::JsonPrimitive)))
            put("existingArticleIds", JsonArray(changes.existingArticleIds.map(::JsonPrimitive)))
            put("skippedArticleIds", JsonArray(changes.skippedArticleIds.map(::JsonPrimitive)))
        }
    }

    private fun unavailable(plan: PlaylistPlan) = plan.result("nothingPlayable") {
        val skipped = PlaylistChanges(
            skipped = plan.episodes.map { it.title } + plan.sourceRows.map { it.title },
            skippedArticleIds = (plan.episodes.map { it.articleId } + plan.sourceRows.mapNotNull { it.articleId }).distinct(),
        )
        counts(changes = skipped, includeArticleIds = true)
    }

    suspend fun awaitPlayback(opening: PlaylistCard): PlaylistCard {
        val start = checkNotNull(opening.playback)
        val result = player.awaitPlaybackStart(
            playlistId = checkNotNull(opening.playlist).id,
            url = start.url
        )
        return opening.playbackResult(result)
    }


}

internal fun PlaylistContents.listing(
    plan: PlaylistPlan = PlaylistPlan(
        operation = PlaylistOperation.VIEW,
        targetName = playlist?.name,
        queueTarget = queue != null,
    ),
) = plan.result("found") { put("count", media.size) }.copy(
    playlist = playlist,
    queue = queue,
    media = media,
    currentUrl = currentUrl,
    shuffled = shuffled,
)

internal fun PlaylistPlan.preparePlayback(
    contents: PlaylistContents,
    unavailableStart: Boolean = false,
): PlaylistCard {
    val list = checkNotNull(contents.playlist)
    if (contents.media.isEmpty() && !unavailableStart && !missingStart && startUrl == null && startArticle == null) {
        return result("emptyPlaylist").copy(playlist = list)
    }
    val row = when {
        unavailableStart || missingStart -> null
        startUrl != null -> contents.media.firstOrNull { it.url == startUrl }
        startArticle != null -> contents.media.firstOrNull { it.articleId == startArticle }
        else -> contents.media.first()
    }
    if (row == null) {
        return result("requestedStartUnavailable") {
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
    url: String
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
