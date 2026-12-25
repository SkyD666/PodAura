package com.skyd.podaura.model.repository.playlist

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.room3.TransactionScope
import androidx.room3.withReadTransaction
import androidx.room3.withWriteTransaction
import com.skyd.downloader.Status
import com.skyd.podaura.api.model.bean.playlist.EpisodeMediaSelection
import com.skyd.podaura.api.model.bean.playlist.MediaFilter
import com.skyd.podaura.api.model.bean.playlist.MediaFormat
import com.skyd.podaura.api.model.bean.playlist.MediaPosition
import com.skyd.podaura.api.model.bean.playlist.Placement
import com.skyd.podaura.api.model.bean.playlist.Playlist
import com.skyd.podaura.api.model.bean.playlist.PlaylistChanges
import com.skyd.podaura.api.model.bean.playlist.PlaylistContents
import com.skyd.podaura.api.model.bean.playlist.PlaylistEdit
import com.skyd.podaura.api.model.bean.playlist.PlaylistEditOptions
import com.skyd.podaura.api.model.bean.playlist.PlaylistEditResult
import com.skyd.podaura.api.model.bean.playlist.PlaylistEntry
import com.skyd.podaura.api.model.bean.playlist.PlaylistMediaSort
import com.skyd.podaura.api.model.bean.playlist.QueueIdentity
import com.skyd.podaura.api.model.bean.playlist.SortResolution
import com.skyd.podaura.api.model.bean.playlist.playlistMediaFileName
import com.skyd.podaura.ext.flowOf
import com.skyd.podaura.ext.isLocalFile
import com.skyd.podaura.model.bean.article.EnclosureBean
import com.skyd.podaura.model.bean.playlist.MediaUrlWithArticleIdBean
import com.skyd.podaura.model.bean.playlist.PlaylistBean
import com.skyd.podaura.model.bean.playlist.PlaylistMediaBean
import com.skyd.podaura.model.bean.playlist.PlaylistMediaWithArticleBean
import com.skyd.podaura.model.bean.playlist.movePlaylistItems
import com.skyd.podaura.model.db.AppDatabase
import com.skyd.podaura.model.download.DownloadInfoBean
import com.skyd.podaura.model.preference.behavior.playlist.BasePlaylistSortByPreference.Companion.CREATE_TIME
import com.skyd.podaura.model.preference.behavior.playlist.BasePlaylistSortByPreference.Companion.MANUAL
import com.skyd.podaura.model.preference.behavior.playlist.PlaylistMediaSortAscPreference
import com.skyd.podaura.model.preference.behavior.playlist.PlaylistMediaSortByPreference
import com.skyd.podaura.model.repository.player.isPlaybackFinished
import com.skyd.podaura.model.repository.player.playHistory
import com.skyd.podaura.util.media.LocalMediaKind
import com.skyd.podaura.util.media.detectLocalMediaKind
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.path
import kotlinx.coroutines.flow.first
import kotlin.time.Clock

internal suspend fun toPlaylist(
    bean: PlaylistBean,
    count: Int,
    preferences: DataStore<Preferences>
): Playlist {
    // Reading a legacy row must not initialize preferences or write to the library.
    val [by, asc] = bean.mediaSortBy?.let { it to bean.mediaSortAsc } ?: preferences.flowOf(
        PlaylistMediaSortByPreference, PlaylistMediaSortAscPreference,
    ).first()
    val order = when {
        by != CREATE_TIME -> PlaylistMediaSort.MANUAL
        asc -> PlaylistMediaSort.OLDEST_ADDED
        else -> PlaylistMediaSort.NEWEST_ADDED
    }
    return Playlist(
        id = bean.playlistId,
        name = bean.name,
        count = count,
        createdAt = bean.createTime,
        mediaSort = order,
        mediaSortAscending = asc
    )
}

internal data class QueueRows(
    val identity: QueueIdentity,
    /** The saved playlist updated by queue edits, or null for a temporary queue. */
    val sourcePlaylistId: String?,
    val rows: List<PlaylistMediaWithArticleBean>,
    val currentUrl: String?,
    val shuffled: Boolean,
)

class PlaylistContentsEditor(
    private val database: AppDatabase,
    private val preferences: DataStore<Preferences>,
    private val members: PlaylistMediaRepository,
    private val additions: AddToPlaylistRepository,
    private val getDownloads: suspend () -> List<DownloadInfoBean>,
) {
    private val lists = database.playlistDao()
    private val media = database.playlistItemDao()

    internal suspend fun readPlaylistContents(id: String): PlaylistContents? =
        database.withReadTransaction {
            val list = lists.getPlaylist(id) ?: return@withReadTransaction null
            val rows = media.getPlaylistMediaList(id)
            val playlist = toPlaylist(bean = list, count = rows.size, preferences = preferences)
            PlaylistContents(
                playlist = playlist,
                media = loadPlaylistEntries(rows.sortedByPlaylistSetting(playlist.mediaSort))
            )
        }

    internal suspend fun readQueueContents(queue: QueueRows): PlaylistContents =
        database.withReadTransaction {
            val playlist = queue.sourcePlaylistId?.let {
                lists.getPlaylist(it)?.let { bean ->
                    toPlaylist(bean = bean, count = queue.rows.size, preferences = preferences)
                }
            }
            PlaylistContents(
                playlist = playlist,
                media = loadPlaylistEntries(queue.rows),
                queue = queue.identity,
                currentUrl = queue.currentUrl,
                shuffled = queue.shuffled,
            )
        }

    private suspend fun loadPlaylistEntries(rows: List<PlaylistMediaWithArticleBean>): List<PlaylistEntry> {
        val paths =
            rows.flatMap { listOfNotNull(it.playlistMediaBean.historyUrl, it.key) }.distinct()
        val history = paths.chunked(900).flatMap { database.mediaPlayHistoryDao().histories(it) }
            .associateBy { it.path }
        return rows.map { row ->
            val bean = row.playlistMediaBean
            val saved = history.playHistory(bean.historyUrl ?: row.key, row.key)
            val article = row.article?.articleWithEnclosure
            val enclosure = article?.enclosures?.firstOrNull { it.url == bean.historyUrl }
                ?: article?.enclosures?.firstOrNull { it.url == row.key }
            PlaylistEntry(
                url = row.key,
                title = article?.article?.title ?: bean.title ?: playlistMediaFileName(row.key),
                articleId = bean.articleId,
                addedAt = bean.createTime,
                finished = saved?.takeIf { it.duration > 0 && it.lastPlayPosition >= 0 }?.let {
                    isPlaybackFinished(
                        durationSeconds = it.duration,
                        positionSeconds = it.lastPlayPosition / 1000L
                    )
                },
                format = enclosure?.format?.takeUnless {
                    it == MediaFormat.ALL
                } ?: when (detectLocalMediaKind(
                    fileName = row.key.substringBefore('?'),
                    mimeType = null
                )) {
                    LocalMediaKind.Audio -> MediaFormat.AUDIO
                    LocalMediaKind.Video -> MediaFormat.VIDEO
                    else -> MediaFormat.ALL
                },
                feedUrl = article?.article?.feedUrl,
                feedTitle = row.article?.feed?.title,
                enclosureUrl = enclosure?.url?.takeIf { row.key.isLocalFile() },
            )
        }
    }

    private suspend fun loadArticlesById(ids: List<String>) = ids.distinct().chunked(900)
        .flatMap { database.articleDao().getArticleWithFeedListByIds(it) }
        .associateBy { it.articleWithEnclosure.article.articleId }

    internal suspend fun findEpisodeMedia(
        articleIds: List<String>,
        format: MediaFormat
    ): List<EpisodeMediaSelection> {
        val found = loadArticlesById(articleIds)
        return articleIds.distinct().map { id ->
            val article = found[id]?.articleWithEnclosure
            EpisodeMediaSelection(
                articleId = id,
                title = article?.article?.title ?: id,
                feedUrl = article?.article?.feedUrl,
                format = format,
                urls = article?.enclosures.orEmpty().filter {
                    it.isMedia && it.url.isNotBlank() && (format == MediaFormat.ALL || it.format == format)
                }.map { it.url }.distinct(),
            )
        }
    }

    internal data class Additions(
        val rows: List<PlaylistMediaWithArticleBean>,
        val episodes: List<EpisodeMediaSelection>,
        val skipped: List<String>,
        val requestedArticleIds: List<String>,
    ) {
        fun summarizeAdditions(
            playlistId: String?,
            previousRows: List<PlaylistMediaWithArticleBean>,
            insertedRows: List<PlaylistMediaWithArticleBean>,
        ): PlaylistChanges {
            val previousIds =
                previousRows.mapNotNullTo(mutableSetOf()) { it.playlistMediaBean.articleId }
            val insertedIds =
                insertedRows.mapNotNullTo(mutableSetOf()) { it.playlistMediaBean.articleId }
            val insertedUrls = insertedRows.mapTo(mutableSetOf()) { it.key }
            val playableIds = rows.mapNotNullTo(mutableSetOf()) { it.playlistMediaBean.articleId }
            return PlaylistChanges(
                playlistId = playlistId,
                added = insertedRows.map { it.key },
                existing = rows.map { it.key }.filterNot { it in insertedUrls },
                episodes = episodes,
                skipped = skipped,
                addedArticleIds = requestedArticleIds.filter { it in insertedIds && it !in previousIds },
                existingArticleIds = requestedArticleIds.filter { it in previousIds && it in playableIds },
                skippedArticleIds = requestedArticleIds.filter { it !in playableIds || it !in insertedIds && it !in previousIds },
            )
        }
    }

    /** A null result requests current external sources before any write. Read them outside Room's writer. */
    internal suspend fun <T : Any> writeMedia(
        readQueue: suspend () -> List<MediaUrlWithArticleIdBean>,
        write: suspend TransactionScope<T?>.(
            queue: List<MediaUrlWithArticleIdBean>?,
            downloads: List<DownloadInfoBean>?,
        ) -> T?,
    ): T {
        database.withWriteTransaction { write(null, null) ?: rollback(null) }?.let { return it }
        val queue = readQueue()
        val downloads = getDownloads().filter { it.status == Status.Success }
        return checkNotNull(database.withWriteTransaction { write(queue, downloads) })
    }

    internal suspend fun prepareMediaToAdd(
        id: String,
        episodes: List<EpisodeMediaSelection>,
        entries: List<PlaylistEntry>,
        queueSources: List<MediaUrlWithArticleIdBean>?,
        downloads: List<DownloadInfoBean>?,
    ): Additions? {
        val localUrls = entries.map { it.url }.filter { it.isLocalFile() }.toSet()
        if (downloads == null && localUrls.isNotEmpty()) return null
        val downloadsByPath = if (localUrls.isEmpty()) {
            emptyMap()
        } else {
            downloads.orEmpty().asSequence()
                .map { PlatformFile(PlatformFile(it.path), it.fileName).path to it }
                .filter { it.first in localUrls }
                .groupBy(keySelector = { it.first }, valueTransform = { it.second })
        }
        // Resolve selected download URLs in the same transaction that validates and writes the rows.
        val ownersByUrl =
            downloadsByPath.values.flatten().filter { it.articleDownloadSource == null }
                .map { it.url }.distinct().chunked(900)
                .flatMap { database.enclosureDao().getEnclosuresByUrls(it) }
                .groupBy(keySelector = { it.url }, valueTransform = { it.articleId })
        val downloadOwnersByPath = downloadsByPath.mapValues { (_, tasks) ->
            tasks.map { task ->
                task.articleDownloadSource?.let { setOf(it.articleId) }
                    ?: ownersByUrl[task.url].orEmpty().toSet()
            }.filter { it.isNotEmpty() }
        }
        val found =
            loadArticlesById(episodes.map { it.articleId } + entries.mapNotNull { it.articleId })
        val now = Clock.System.now().toEpochMilliseconds()
        val skipped = mutableListOf<String>()
        val rows = linkedMapOf<String, PlaylistMediaWithArticleBean>()
        fun addRow(url: String, articleId: String?) {
            val _ = rows.getOrPut(url) {
                PlaylistMediaWithArticleBean(
                    playlistMediaBean = PlaylistMediaBean(
                        playlistId = id,
                        url = url,
                        articleId = articleId,
                        orderPosition = 0.0,
                        createTime = now,
                    ),
                    article = found[articleId],
                )
            }
        }

        val accepted = episodes.distinctBy { it.articleId }.mapNotNull { episode ->
            val article = found[episode.articleId]
            val available = article?.articleWithEnclosure?.enclosures.orEmpty()
                .filter { it.isMedia && it.url.isNotBlank() && (episode.format == MediaFormat.ALL || it.format == episode.format) }
                .mapTo(mutableSetOf()) { it.url }
            val urls = episode.urls.distinct().filter { it in available }
            if (urls.isEmpty()) {
                skipped += episode.title
                return@mapNotNull null
            }
            episode.urls.distinct().filterNot { it in available }.forEach { url ->
                skipped += listOf(
                    episode.title,
                    playlistMediaFileName(url)
                ).filter(String::isNotBlank).joinToString(" · ")
            }
            urls.forEach { addRow(url = it, articleId = episode.articleId) }
            episode.copy(urls = urls)
        }
        val fallbackUrls = entries.map { it.url }
            .filter { downloadOwnersByPath[it].isNullOrEmpty() }.toSet()
        val sources = fallbackUrls.toList().chunked(900)
            .flatMap { media.copySources(it) }
            .plus(queueSources.orEmpty().filter { it.url in fallbackUrls })
            .groupBy { it.url }
        for (entry in entries) {
            val articleId = entry.articleId
            if (entry.url.isBlank() || articleId != null && articleId !in found) {
                skipped += entry.title
                continue
            }
            val local = entry.url.isLocalFile()
            val owners = downloadOwnersByPath[entry.url].orEmpty()
            if (local && owners.isNotEmpty()) {
                val preparedId = rows[entry.url]?.playlistMediaBean?.articleId
                if (articleId == null || owners.any { articleId !in it } ||
                    preparedId != null && preparedId != articleId
                ) {
                    skipped += entry.title
                    continue
                }
                addRow(url = entry.url, articleId = articleId)
                continue
            }
            val current = sources[entry.url].orEmpty() + listOfNotNull(
                rows[entry.url]?.playlistMediaBean?.let {
                    MediaUrlWithArticleIdBean(url = it.url, articleId = it.articleId)
                }
            )
            if (local && current.any { it.articleId != null && it.articleId != articleId }) {
                skipped += entry.title
                continue
            }
            val enclosureUrl = entry.enclosureUrl?.takeIf { local } ?: entry.url
            val episodeMatches = found[articleId]?.articleWithEnclosure?.enclosures?.any {
                it.url == enclosureUrl && (it.isMedia || local && entry.enclosureUrl != null)
            } == true
            if (current.any { it.articleId == articleId } ||
                (articleId == null && entry.url in downloadsByPath) || episodeMatches
            ) {
                addRow(url = entry.url, articleId = articleId)
            } else if (queueSources == null) {
                return null
            } else {
                skipped += entry.title
            }
        }
        return Additions(
            rows = rows.values.toList(),
            episodes = accepted,
            skipped = skipped,
            requestedArticleIds = (episodes.map { it.articleId } + entries.mapNotNull { it.articleId }).distinct(),
        )
    }

    internal suspend fun appendToPlaylist(id: String, rows: List<PlaylistMediaWithArticleBean>) {
        rows.forEach { row ->
            check(
                additions.append(
                    playlistId = id,
                    media = MediaUrlWithArticleIdBean(
                        url = row.key,
                        articleId = row.playlistMediaBean.articleId
                    ),
                    addedAt = row.playlistMediaBean.createTime,
                )
            )
        }
    }

    internal data class Edited(
        val result: PlaylistEditResult,
        val queueRows: List<PlaylistMediaWithArticleBean>? = null,
        val sourceChanges: PlaylistChanges? = null,
    )

    /** The player holds its queue while this transaction updates the saved list and prepares the new queue. */
    internal suspend fun applyMediaEdit(
        id: String?,
        edit: PlaylistEdit,
        editOptions: PlaylistEditOptions,
        queue: QueueRows?,
        readQueue: suspend () -> List<MediaUrlWithArticleIdBean> = {
            queue?.rows.orEmpty().map { row ->
                MediaUrlWithArticleIdBean(
                    url = row.key,
                    articleId = row.playlistMediaBean.articleId
                )
            }
        },
        queueStillCurrent: () -> Boolean = { true },
    ): Edited = writeMedia(readQueue) { queueSources, downloads ->
        val changed = Edited(PlaylistEditResult.Changed)
        val target = loadEditTarget(id, queue) ?: return@writeMedia changed
        checkEditTarget(target = target, edit = edit, options = editOptions)?.let {
            return@writeMedia Edited(it)
        }

        val additions = (edit as? PlaylistEdit.Add)?.let {
            prepareMediaToAdd(
                id = id.orEmpty(),
                episodes = it.episodes,
                entries = it.entries,
                queueSources = queueSources,
                downloads = downloads,
            ) ?: return@writeMedia null
        }
        if (additions != null && additions.rows.isEmpty()) {
            return@writeMedia Edited(PlaylistEditResult.NothingPlayable)
        }
        val added = additions?.rows.orEmpty().filterNot { it.key in target.visibleUrls }
        if (added.any { it.key in target.savedUrls }) return@writeMedia changed
        val edited = target.applyChanges(
            edit = edit,
            options = editOptions,
            additions = additions,
            added = added,
            queueStillCurrent = queueStillCurrent,
        )
        if (edited.result is PlaylistEditResult.Applied && !queueStillCurrent()) rollback(changed)
        edited
    }

    private class EditTarget(
        val playlist: Playlist?,
        val manualOrder: List<PlaylistMediaWithArticleBean>,
        val queue: QueueRows?,
    ) {
        val sort = playlist?.mediaSort ?: PlaylistMediaSort.MANUAL
        val playlistOrder = manualOrder.sortedByPlaylistSetting(sort)
        val visibleItems = queue?.rows ?: playlistOrder
        val visibleUrls = visibleItems.mapTo(mutableSetOf()) { it.key }
        val savedUrls = manualOrder.mapTo(mutableSetOf()) { it.key }
    }

    private suspend fun loadEditTarget(id: String?, queue: QueueRows?): EditTarget? {
        if (id == null) return EditTarget(playlist = null, manualOrder = emptyList(), queue = queue)
        val saved = lists.getPlaylist(id) ?: return null
        val rows = media.getPlaylistMediaList(id)
        return EditTarget(
            playlist = toPlaylist(bean = saved, count = rows.size, preferences = preferences),
            manualOrder = rows,
            queue = queue
        )
    }

    private suspend fun checkEditTarget(
        target: EditTarget,
        edit: PlaylistEdit,
        options: PlaylistEditOptions,
    ): PlaylistEditResult? {
        if (options.expectedName != null && options.expectedName != target.playlist?.name ||
            options.expectedSortOrder != null && options.expectedSortOrder != target.sort ||
            options.expectedShuffleEnabled != null && options.expectedShuffleEnabled != target.queue?.shuffled
        ) {
            return PlaylistEditResult.Changed
        }
        // Some items in the saved list may be inaccessible on this device.
        if (target.queue != null && target.playlist != null && !target.savedUrls.containsAll(target.visibleUrls)) {
            return PlaylistEditResult.Changed
        }
        val clearAll = edit is PlaylistEdit.Remove && edit.filter == MediaFilter()
        if (target.visibleUrls.size != target.visibleItems.size && !clearAll) return PlaylistEditResult.AmbiguousQueue
        when (edit) {
            is PlaylistEdit.Sort -> {
                if (target.playlist == null && (edit.order == null || edit.order == PlaylistMediaSort.MANUAL)) {
                    return PlaylistEditResult.UnsupportedOrder
                }
            }

            is PlaylistEdit.Move -> if (!target.visibleUrls.containsAll(edit.urls)) return PlaylistEditResult.Changed
            is PlaylistEdit.Remove -> {
                if (!target.visibleUrls.containsAll(edit.urls)) return PlaylistEditResult.Changed
                val filter = edit.filter ?: return null
                val matches = if (clearAll) {
                    target.visibleItems.map { it.key }
                } else {
                    loadPlaylistEntries(target.visibleItems).filter(filter::matches).map { it.url }
                }
                if (matches.sorted() != edit.urls.sorted()) return PlaylistEditResult.Changed
            }

            is PlaylistEdit.Add -> Unit
        }
        return null
    }

    private suspend fun EditTarget.applyChanges(
        edit: PlaylistEdit,
        options: PlaylistEditOptions,
        additions: Additions?,
        added: List<PlaylistMediaWithArticleBean>,
        queueStillCurrent: () -> Boolean,
    ): Edited {
        val move = requestedMove(edit = edit, additions = additions, added = added)
        var sortConflict = false
        val moved = move?.let { request ->
            if (request.position.placement == Placement.NEXT &&
                (queue?.currentUrl == null || request.position.relativeToMediaUrl != queue.currentUrl)
            ) {
                return Edited(PlaylistEditResult.Changed)
            }
            val items = (if (playlist == null) visibleItems else playlistOrder) + added
            val reordered = items.moveMediaTo(request.urls, request.position) ?: return Edited(
                PlaylistEditResult.Changed
            )
            sortConflict = sort != PlaylistMediaSort.MANUAL &&
                    reordered.map { it.key } != items.sortedByPlaylistSetting(sort).map { it.key }
            if (sortConflict && (options.sortConflictResolution == null || options.expectedSortOrder != sort)) {
                return Edited(PlaylistEditResult.SortConflict(sort))
            }
            reordered
        }
        val appliedMove =
            move.takeUnless { sortConflict && options.sortConflictResolution == SortResolution.KEEP_SORT }
        val nextSort = when {
            edit is PlaylistEdit.Sort -> edit.order ?: if (playlist?.mediaSortAscending == false) {
                PlaylistMediaSort.NEWEST_ADDED
            } else {
                PlaylistMediaSort.OLDEST_ADDED
            }

            sortConflict && options.sortConflictResolution == SortResolution.USE_MANUAL -> PlaylistMediaSort.MANUAL
            else -> sort
        }
        val manualOrderAfterMove =
            moved.takeIf { appliedMove != null && nextSort == PlaylistMediaSort.MANUAL }
        val removed = (edit as? PlaylistEdit.Remove)?.urls.orEmpty().toSet()
        val queueOrder = if (queue == null) {
            null
        } else {
            queueAfterEdit(
                sort = nextSort,
                move = appliedMove,
                manualOrderAfterMove = manualOrderAfterMove,
                added = added,
                removed = removed,
            ) ?: return Edited(PlaylistEditResult.Changed)
        }

        if (!queueStillCurrent()) return Edited(PlaylistEditResult.Changed)
        savePlaylistChanges(
            nextSort = nextSort,
            manualOrderAfterMove = manualOrderAfterMove,
            added = added,
            removed = removed,
        )
        val id = playlist?.id
        val changes = additions?.summarizeAdditions(
            playlistId = id,
            previousRows = visibleItems,
            insertedRows = added
        ) ?: PlaylistChanges(
            playlistId = id,
            removed = visibleItems.map { it.key }.filter { it in removed }
        )
        return Edited(
            result = PlaylistEditResult.Applied(changes.copy(placementApplied = move == null || appliedMove != null)),
            queueRows = queueOrder,
            sourceChanges = if (id != null && queue != null && additions != null) {
                additions.summarizeAdditions(
                    playlistId = id,
                    previousRows = playlistOrder,
                    insertedRows = added
                )
            } else {
                null
            },
        )
    }

    private fun EditTarget.requestedMove(
        edit: PlaylistEdit,
        additions: Additions?,
        added: List<PlaylistMediaWithArticleBean>,
    ): PlaylistEdit.Move? {
        if (edit is PlaylistEdit.Move) return edit
        if (edit !is PlaylistEdit.Add || additions == null) return null
        edit.position?.let { position ->
            return PlaylistEdit.Move(urls = additions.rows.map { it.key }, position = position)
        }
        if (queue == null || added.isEmpty()) return null
        return PlaylistEdit.Move(
            urls = added.map { it.key },
            position = MediaPosition(Placement.LAST)
        )
    }

    private fun EditTarget.queueAfterEdit(
        sort: PlaylistMediaSort,
        move: PlaylistEdit.Move?,
        manualOrderAfterMove: List<PlaylistMediaWithArticleBean>?,
        added: List<PlaylistMediaWithArticleBean>,
        removed: Set<String>,
    ): List<PlaylistMediaWithArticleBean>? {
        if (playlist != null && queue?.shuffled == true) {
            return if (move != null) {
                (visibleItems + added).moveMediaTo(move.urls, move.position)
            } else {
                visibleItems.filterNot { it.key in removed } + added
            }
        }
        if (manualOrderAfterMove != null) {
            if (playlist == null) return manualOrderAfterMove
            val liveUrls = visibleUrls + added.map { it.key }
            return manualOrderAfterMove.filter { it.key in liveUrls }
        }
        val remaining = if (playlist == null) {
            visibleItems.filterNot { it.key in removed }
        } else {
            manualOrder.filter { it.key in visibleUrls && it.key !in removed }
        }
        return (remaining + added).sortedByPlaylistSetting(sort)
    }

    private suspend fun EditTarget.savePlaylistChanges(
        nextSort: PlaylistMediaSort,
        manualOrderAfterMove: List<PlaylistMediaWithArticleBean>?,
        added: List<PlaylistMediaWithArticleBean>,
        removed: Set<String>,
    ) {
        val id = playlist?.id ?: return
        if (removed.isNotEmpty()) members.removeMedia(id, removed.toList())
        appendToPlaylist(id, added)
        if (manualOrderAfterMove != null && manualOrderAfterMove != manualOrder + added) {
            members.saveOrder(id, manualOrderAfterMove.map { it.key })
        }
        if (nextSort != sort) {
            lists.setMediaSort(
                playlistId = id,
                sortBy = if (nextSort == PlaylistMediaSort.MANUAL) MANUAL else CREATE_TIME,
                ascending = when (nextSort) {
                    PlaylistMediaSort.MANUAL -> sort != PlaylistMediaSort.NEWEST_ADDED
                    else -> nextSort != PlaylistMediaSort.NEWEST_ADDED
                },
            )
        }
    }
}

private val EnclosureBean.format: MediaFormat
    get() = when {
        isAudio -> MediaFormat.AUDIO
        isVideo -> MediaFormat.VIDEO
        else -> MediaFormat.ALL
    }

private val PlaylistMediaWithArticleBean.key get() = playlistMediaBean.stableUrl

private fun List<PlaylistMediaWithArticleBean>.sortedByPlaylistSetting(sort: PlaylistMediaSort) =
    when (sort) {
        PlaylistMediaSort.MANUAL -> this
        PlaylistMediaSort.OLDEST_ADDED -> sortedBy { it.playlistMediaBean.createTime }
        PlaylistMediaSort.NEWEST_ADDED -> sortedByDescending { it.playlistMediaBean.createTime }
    }

private fun List<PlaylistMediaWithArticleBean>.moveMediaTo(
    urls: List<String>,
    at: MediaPosition,
): List<PlaylistMediaWithArticleBean>? {
    val moving =
        if (at.placement == Placement.NEXT) urls.filterNot { it == at.relativeToMediaUrl } else urls
    return movePlaylistItems(
        order = this,
        urls = moving,
        mediaUrl = { it.key },
        insertionIndex = { remaining ->
            when (at.placement) {
                Placement.FIRST -> 0
                Placement.LAST -> remaining.size
                Placement.BEFORE, Placement.AFTER, Placement.NEXT -> {
                    val anchor = remaining.indexOfFirst { it.key == at.relativeToMediaUrl }
                    if (anchor < 0) return null
                    if (at.placement == Placement.BEFORE) anchor else anchor + 1
                }
            }
        },
    )
}
