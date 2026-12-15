package com.skyd.podaura.model.repository.playlist

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.room3.Room
import androidx.room3.useWriterConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.skyd.downloader.DownloadEnqueueResult
import com.skyd.downloader.Status
import com.skyd.downloader.download.DownloadConstraints
import com.skyd.podaura.api.model.bean.playlist.MediaFilter
import com.skyd.podaura.api.model.bean.playlist.MediaFormat
import com.skyd.podaura.api.model.bean.playlist.MediaPosition
import com.skyd.podaura.api.model.bean.playlist.Placement
import com.skyd.podaura.api.model.bean.playlist.PlaylistEdit
import com.skyd.podaura.api.model.bean.playlist.PlaylistEditOptions
import com.skyd.podaura.api.model.bean.playlist.PlaylistEditResult
import com.skyd.podaura.api.model.bean.playlist.PlaylistEntry
import com.skyd.podaura.api.model.bean.playlist.PlaylistMediaSort
import com.skyd.podaura.api.model.bean.playlist.PlaylistSort
import com.skyd.podaura.api.model.bean.playlist.QueueIdentity
import com.skyd.podaura.api.model.bean.playlist.SortResolution
import com.skyd.podaura.api.model.repository.IPlayerController
import com.skyd.podaura.api.model.repository.IPlaylistRepository
import com.skyd.podaura.api.model.repository.PlaylistMoveResult
import com.skyd.podaura.api.model.repository.PlaylistPlayResult
import com.skyd.podaura.di.initKoin
import com.skyd.podaura.model.bean.article.ArticleBean
import com.skyd.podaura.model.bean.article.EnclosureBean
import com.skyd.podaura.model.bean.feed.FeedBean
import com.skyd.podaura.model.bean.history.MediaPlayHistoryBean
import com.skyd.podaura.model.bean.playlist.PlaylistBean
import com.skyd.podaura.model.bean.playlist.PlaylistMediaBean
import com.skyd.podaura.model.bean.playlist.PlaylistMediaWithArticleBean
import com.skyd.podaura.model.db.AppDatabase
import com.skyd.podaura.model.db.instance
import com.skyd.podaura.model.download.ArticleDownloadSource
import com.skyd.podaura.model.download.DownloadInfoBean
import com.skyd.podaura.model.repository.download.IDownloadManager
import com.skyd.podaura.ui.player.AppPlayerController
import com.skyd.podaura.ui.player.PlaybackStartRequests
import com.skyd.podaura.ui.player.PlayerNavDisplay
import com.skyd.podaura.ui.screen.MainRoute
import com.skyd.podaura.ui.screen.playlist.PlaylistRoute
import com.skyd.podaura.ui.window.DesktopAppState
import com.skyd.podaura.ui.window.DesktopWindowManager
import com.skyd.podaura.ui.window.LocalDesktopAppState
import com.skyd.podaura.ui.window.PlayerWindowController
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.koin.core.context.stopKoin
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaylistManagementTest {
    private val dir = Files.createTempDirectory("playlist-management").toFile()
    private val db = AppDatabase.instance(Room.databaseBuilder<AppDatabase>(dir.resolve("library.db").path).setDriver(BundledSQLiteDriver()))
    private val app = initKoin()
    private lateinit var repository: IPlaylistRepository
    private val feed = "https://example.test/feed"
    private val audio = "https://example.test/talk.mp3"
    private val video = "https://example.test/talk.mp4"
    private val other = "https://example.test/other.m4a"
    private var downloads = emptyList<DownloadInfoBean>()

    @BeforeTest
    fun setUp() = runTest {
        val preferences = object : DataStore<Preferences> {
            override val data = MutableStateFlow(emptyPreferences())
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences) =
                transform(data.value).also { data.value = it }
        }
        app.koin.declare(db)
        app.koin.declare<DataStore<Preferences>>(preferences)
        app.koin.declare<IDownloadManager>(object : IDownloadManager {
            override suspend fun getAllDownloadTasks() = downloads
            override suspend fun download(
                url: String,
                path: String,
                fileName: String?,
                articleDownloadSource: ArticleDownloadSource?,
                constraints: DownloadConstraints,
            ): DownloadEnqueueResult = error("Unused")
        })
        repository = app.koin.get()
        db.feedDao().setFeed(FeedBean(url = feed))
        for (id in listOf("ep1", "ep2", "ep3", "note")) {
            db.articleDao().innerUpsertArticle(ArticleBean(articleId = id, feedUrl = feed, title = id))
        }
        for ((id, url, type) in listOf(
            Triple("ep1", audio, "audio/mpeg"), Triple("ep1", video, "video/mp4"),
            Triple("ep2", other, "audio/mp4"), Triple("ep3", audio, "audio/mpeg"),
            Triple("note", "https://example.test/note.pdf", "application/pdf"),
        )) {
            db.enclosureDao().innerUpdateEnclosure(EnclosureBean(articleId = id, url = url, length = 12, type = type))
        }
    }

    @AfterTest
    fun tearDown() = runTest {
        db.close()
        stopKoin()
        dir.deleteRecursively()
    }

    @Test
    fun standaloneRepositoryCreatesAndAppendsOnlyOriginalPlayableSelectionsInOneTransaction() = runTest {
        val episodes = repository.resolveEpisodeMedia(listOf("ep2", "note", "ep1", "ep3"), MediaFormat.ALL)
        val urls = listOf(other, audio, video)
        assertEquals(listOf(video), repository.resolveEpisodeMedia(listOf("ep1"), MediaFormat.VIDEO).single().urls)
        assertEquals(listOf(audio), repository.resolveEpisodeMedia(listOf("ep1"), MediaFormat.AUDIO).single().urls)
        val saved = assertIs<PlaylistEditResult.Applied>(repository.create(id = "id", name = "Weekend", episodes = episodes)).changes
        assertEquals("id", saved.playlistId)
        assertEquals(urls, saved.added)
        assertEquals(listOf("ep2", "ep1"), saved.addedArticleIds)
        assertTrue(saved.existingArticleIds.isEmpty())
        assertEquals(listOf("note", "ep3"), saved.skippedArticleIds)
        assertEquals(listOf("ep2", "ep1", "ep3"), saved.episodes.map { it.articleId })
        assertEquals(listOf("note"), saved.skipped)
        assertEquals(urls, repository.contents("id")!!.media.map { it.url })
        val again = assertIs<PlaylistEditResult.Applied>(repository.edit("id", PlaylistEdit.Add(episodes))).changes
        assertTrue(again.added.isEmpty())
        assertEquals(urls, again.existing)
        assertTrue(again.addedArticleIds.isEmpty())
        assertEquals(listOf("ep2", "ep1"), again.existingArticleIds)
        assertEquals(listOf("note", "ep3"), again.skippedArticleIds)
        val stale = episodes.first().let { it.copy(urls = it.urls + "https://private.test/expired.m4a?token=secret") }
        val partial = assertIs<PlaylistEditResult.Applied>(repository.edit("id", PlaylistEdit.Add(listOf(stale)))).changes
        assertEquals(listOf("ep2 · expired.m4a"), partial.skipped)
        assertEquals(PlaylistEditResult.Changed, repository.create(id = "id", name = "Renamed", episodes = emptyList()))
        assertEquals(PlaylistEditResult.NothingPlayable, repository.create(id = "empty", name = "Empty", episodes = listOf(episodes[1])))
        assertNull(repository.contents("empty"))
        assertEquals("Weekend", repository.playlists().single().name)
        assertEquals(PlaylistEditResult.Changed, repository.create(id = "other", name = "Weekend", episodes = emptyList(), ifNameAbsent = true))
        assertIs<PlaylistEditResult.Applied>(repository.create(id = "other", name = "Weekend", episodes = emptyList()))
        repository.sortPlaylists(PlaylistSort.MEDIA_COUNT, ascending = false)
        assertEquals(listOf("id", "other"), repository.playlists().map { it.id })
        assertEquals(2, repository.playlists().count { it.name == "Weekend" })
        val originalSettings = repository.sortSettings()
        repository.sortPlaylists(PlaylistSort.NAME, ascending = true)
        assertEquals(PlaylistMoveResult.CHANGED, repository.movePlaylist(id = "other", toId = "id", manualFrom = originalSettings))
        assertEquals(PlaylistSort.NAME, repository.sortSettings().sortBy)
        repository.sortPlaylists(PlaylistSort.MANUAL, ascending = true)
        assertEquals(PlaylistMoveResult.MOVED, repository.movePlaylist("other", "id"))
        assertEquals(PlaylistMoveResult.UNCHANGED, repository.movePlaylist("id", "id"))
        assertEquals(PlaylistMoveResult.CHANGED, repository.movePlaylist("id", "gone"))
        assertEquals("other", repository.playlists().first().id)
        db.useWriterConnection { connection ->
            connection.usePrepared("CREATE TRIGGER reject_second BEFORE INSERT ON PlaylistMedia WHEN NEW.url = '$audio' BEGIN SELECT RAISE(ABORT, 'fixture'); END") { it.step() }
        }
        assertFails { repository.create(id = "rollback", name = "Rollback", episodes = episodes) }
        assertNull(repository.contents("rollback"))
        assertEquals(urls, repository.contents("id")!!.media.map { it.url })
    }

    @Test
    fun copyingChecksTheFileAndArticleTogetherForBothCreateAndEdit() = runTest {
        repository.create(id = "source", name = "Source", episodes = emptyList())
        val file = "/downloads/talk.mp3"
        db.playlistItemDao().appendPlaylistMedia(playlistId = "source", url = file, articleId = "ep1", createTime = 1)
        val original = checkNotNull(repository.contents("source")).media.single()
        val mismatched = listOf(
            original.copy(articleId = "ep2"),
            original.copy(articleId = null),
            original.copy(url = other),
        )

        val rejected = repository.create(id = "copy", name = "Copy", episodes = emptyList(), entries = mismatched)
        assertEquals(PlaylistEditResult.NothingPlayable, rejected)
        assertNull(repository.contents("copy"))

        repository.create(id = "copy", name = "Copy", episodes = emptyList())
        val edit = PlaylistEdit.Add(episodes = emptyList(), entries = mismatched)
        assertEquals(PlaylistEditResult.NothingPlayable, repository.edit(id = "copy", edit = edit))
        assertTrue(checkNotNull(repository.contents("copy")).media.isEmpty())

        val mixed = edit.copy(entries = mismatched + original)
        val changes = assertIs<PlaylistEditResult.Applied>(repository.edit(id = "copy", edit = mixed)).changes
        assertEquals(listOf(file), changes.added)
        assertEquals(mismatched.size, changes.skipped.size)
        val saved = checkNotNull(repository.contents("copy")).media.single()
        assertEquals(original.url, saved.url)
        assertEquals(original.articleId, saved.articleId)
    }

    @Test
    fun aCapturedDownloadCanBeCopiedAfterItsQueueIsReplaced() = runTest {
        val file = "/downloads/talk.mp3"
        val history = db.mediaPlayHistoryDao()
        val online = MediaPlayHistoryBean(
            path = audio, duration = 100, lastPlayPosition = 95_000, lastTime = 0, articleId = "ep1",
        )
        history.updateMediaPlayHistory(online)
        val row = PlaylistMediaWithArticleBean(
            playlistMediaBean = PlaylistMediaBean(
                playlistId = "",
                url = file,
                articleId = "ep1",
                orderPosition = 0.0,
                createTime = 1,
            ).apply { historyUrl = audio },
            article = db.articleDao().getArticleWithFeedListByIds(listOf("ep1")).single(),
        )
        val editor = app.koin.get<PlaylistContentsEditor>()
        val queue = QueueRows(
            identity = QueueIdentity(id = "downloads"),
            sourcePlaylistId = null,
            rows = listOf(row),
            currentUrl = file,
            shuffled = false,
        )
        val captured = editor.readQueueContents(queue).media.single()
        val saved = Json.decodeFromString<PlaylistEntry>(Json.encodeToString(captured))
        assertEquals(audio, saved.enclosureUrl)
        assertEquals(true, saved.finished)
        editor.readQueueContents(queue.copy(identity = QueueIdentity(id = "replacement"), rows = emptyList()))
        assertIs<PlaylistEditResult.Applied>(repository.create(
            id = "copy", name = "Copy", episodes = emptyList(), entries = listOf(saved),
        ))
        val firstCopy = repository.contents("copy")!!.media.single()
        assertEquals(file, firstCopy.url)
        assertNull(firstCopy.finished)
        history.updateMediaPlayHistory(online.copy(path = file, lastPlayPosition = 1_000))
        assertEquals(false, repository.contents("copy")!!.media.single().finished)
        repository.create(id = "next", name = "Next", episodes = emptyList())
        assertIs<PlaylistEditResult.Applied>(repository.edit(
            id = "next",
            edit = PlaylistEdit.Add(episodes = emptyList(), entries = repository.contents("copy")!!.media),
        ))
        val copied = repository.contents("next")!!.media.single()
        assertEquals(file, copied.url)
        assertEquals("ep1", copied.articleId)
        history.updateLastPlayPosition(path = audio, lastPlayPosition = 1_000)
        history.updateLastPlayPosition(path = file, lastPlayPosition = 95_000)
        assertEquals(true, repository.contents("copy")!!.media.single().finished)
        assertEquals(true, repository.contents("next")!!.media.single().finished)
        assertEquals(1_000L, history.getMediaPlayHistory(audio)!!.lastPlayPosition)
    }

    @Test
    fun capturedEnclosuresCannotOverrideACurrentFileAssociation() = runTest {
        val file = "/downloads/reused.mp3"
        repository.create(id = "source", name = "Source", episodes = emptyList())
        db.playlistItemDao().appendPlaylistMedia(
            playlistId = "source", url = file, articleId = "ep2", createTime = 1,
        )
        val captured = PlaylistEntry(
            url = file, title = "Episode one", articleId = "ep1", addedAt = 0, finished = true, enclosureUrl = audio,
        )
        assertEquals(PlaylistEditResult.NothingPlayable, repository.create(
            id = "copy", name = "Copy", episodes = emptyList(), entries = listOf(captured),
        ))
        assertNull(repository.contents("copy"))
        repository.create(id = "copy", name = "Copy", episodes = emptyList())
        assertEquals(PlaylistEditResult.NothingPlayable, repository.edit(
            id = "copy", edit = PlaylistEdit.Add(episodes = emptyList(), entries = listOf(captured)),
        ))
        assertTrue(repository.contents("copy")!!.media.isEmpty())
        db.playlistItemDao().deletePlaylistMedia(playlistId = "source", url = file)
        downloads = listOf(DownloadInfoBean(
            id = "download", url = other, path = "/downloads", fileName = "reused.mp3", status = Status.Success,
            totalBytes = 1, downloadedBytes = 1, speedInBytePerMs = 0f, createTime = 0, failureReason = "",
            articleDownloadSource = ArticleDownloadSource(articleId = "ep2", feedUrl = feed),
        ))
        assertEquals(PlaylistEditResult.NothingPlayable, repository.edit(
            id = "copy", edit = PlaylistEdit.Add(episodes = emptyList(), entries = listOf(captured)),
        ))
        downloads = emptyList()
        assertIs<PlaylistEditResult.Applied>(repository.edit(
            id = "copy", edit = PlaylistEdit.Add(episodes = emptyList(), entries = listOf(captured)),
        ))
        val copied = repository.contents("copy")!!.media.single()
        assertEquals(file, copied.url)
        assertEquals("ep1", copied.articleId)
    }

    @Test
    fun downloadUrlsVerifySourcesWhenEpisodeMetadataIsMissing() = runTest {
        val file = "/downloads/reused.mp3"
        repository.create(id = "stale", name = "Stale", episodes = emptyList())
        db.playlistItemDao().appendPlaylistMedia(
            playlistId = "stale", url = file, articleId = "ep1", createTime = 1,
        )
        downloads = listOf(DownloadInfoBean(
            id = "legacy", url = other, path = "/downloads", fileName = "reused.mp3", status = Status.Success,
            totalBytes = 1, downloadedBytes = 1, speedInBytePerMs = 0f, createTime = 0, failureReason = "",
        ))
        val old = PlaylistEntry(
            url = file, title = "Episode one", articleId = "ep1", addedAt = 0, finished = null, enclosureUrl = audio,
        )
        assertEquals(PlaylistEditResult.NothingPlayable, repository.create(
            id = "wrong", name = "Wrong", episodes = emptyList(), entries = listOf(old),
        ))
        assertNull(repository.contents("wrong"))
        repository.create(id = "append", name = "Append", episodes = emptyList())
        assertEquals(PlaylistEditResult.NothingPlayable, repository.edit(
            id = "append", edit = PlaylistEdit.Add(episodes = emptyList(), entries = listOf(old)),
        ))
        assertTrue(repository.contents("append")!!.media.isEmpty())
        assertIs<PlaylistEditResult.Applied>(repository.create(
            id = "verified", name = "Verified", episodes = emptyList(),
            entries = listOf(old.copy(articleId = "ep2", enclosureUrl = other)),
        ))
        assertEquals("ep2", repository.contents("verified")!!.media.single().articleId)
        val current = old.copy(articleId = "ep2", enclosureUrl = other)
        assertIs<PlaylistEditResult.Applied>(repository.edit(
            id = "append", edit = PlaylistEdit.Add(episodes = emptyList(), entries = listOf(current)),
        ))
        assertEquals("ep2", repository.contents("append")!!.media.single().articleId)
        assertEquals("ep1", repository.contents("stale")!!.media.single().articleId)
        downloads = listOf(downloads.single().copy(
            articleDownloadSource = ArticleDownloadSource(articleId = "ep2", feedUrl = feed),
        ))
        assertIs<PlaylistEditResult.Applied>(repository.create(
            id = "metadata", name = "Metadata", episodes = emptyList(), entries = listOf(current),
        ))
        assertEquals("ep2", repository.contents("metadata")!!.media.single().articleId)

        // A URL can belong to several episodes; membership is sufficient, with no arbitrary choice.
        downloads = listOf(downloads.single().copy(url = audio, fileName = "shared.mp3", articleDownloadSource = null))
        assertIs<PlaylistEditResult.Applied>(repository.create(
            id = "shared", name = "Shared", episodes = emptyList(),
            entries = listOf(old.copy(url = "/downloads/shared.mp3")),
        ))
        assertEquals("ep1", repository.contents("shared")!!.media.single().articleId)
    }

    @Test
    fun conflictingCurrentDownloadsDoNotChooseAnEpisodeByTaskOrder() = runTest {
        val file = "/downloads/reused.mp3"
        val second = DownloadInfoBean(
            id = "second", url = other, path = "/downloads", fileName = "reused.mp3", status = Status.Success,
            totalBytes = 1, downloadedBytes = 1, speedInBytePerMs = 0f, createTime = 0, failureReason = "",
        )
        val first = second.copy(id = "first", url = audio)
        for ((order, tasks) in listOf(listOf(first, second), listOf(second, first)).withIndex()) {
            downloads = tasks
            for ((articleId, enclosure) in listOf("ep1" to audio, "ep2" to other)) {
                val id = "$order-$articleId"
                assertEquals(PlaylistEditResult.NothingPlayable, repository.create(
                    id = id, name = id, episodes = emptyList(),
                    entries = listOf(PlaylistEntry(
                        url = file, title = articleId, articleId = articleId, addedAt = 0,
                        finished = null, enclosureUrl = enclosure,
                    )),
                ))
                assertNull(repository.contents(id))
            }
        }
    }

    @Test
    fun anUnknownDownloadSourceDoesNotInventAnEpisodeAssociation() = runTest {
        val file = "/downloads/unlinked.mp3"
        downloads = listOf(DownloadInfoBean(
            id = "unknown", url = "https://outside.test/file.mp3", path = "/downloads",
            fileName = "unlinked.mp3", status = Status.Success, totalBytes = 1, downloadedBytes = 1,
            speedInBytePerMs = 0f, createTime = 0, failureReason = "",
        ))
        val row = PlaylistEntry(url = file, title = "File", articleId = null, addedAt = 0, finished = null)
        assertEquals(PlaylistEditResult.NothingPlayable, repository.create(
            id = "guessed", name = "Guessed", episodes = emptyList(), entries = listOf(row.copy(articleId = "ep1")),
        ))
        assertIs<PlaylistEditResult.Applied>(repository.create(
            id = "unlinked", name = "Unlinked", episodes = emptyList(), entries = listOf(row),
        ))
        assertEquals(file, repository.contents("unlinked")!!.media.single().url)
        assertNull(repository.contents("unlinked")!!.media.single().articleId)
    }

    @Test
    fun readsLegacyRowsWithoutWritesAndRevalidatesSortAndDestructiveSetsAtCommit() = runTest {
        db.playlistDao().createPlaylist(PlaylistBean(
            playlistId = "old", name = "Commute", orderPosition = 10.0, createTime = 10, deleteMediaOnFinish = false, mediaSortBy = null,
        ))
        val local = "/old/library/file.m4a"
        db.playlistItemDao().appendPlaylistMedia(playlistId = "old", url = local, articleId = null, createTime = 100)
        assertEquals(local, repository.contents("old")!!.media.single().url)
        assertEquals(MediaFormat.AUDIO, repository.contents("old")!!.media.single().format)
        repository.playlists()
        assertNull(db.playlistDao().getPlaylist("old")!!.mediaSortBy)
        val newest = PlaylistMediaSort.NEWEST_ADDED
        repository.edit("old", PlaylistEdit.Sort(newest))
        val selection = repository.resolveEpisodeMedia(listOf("ep1"), MediaFormat.AUDIO)
        val edit = PlaylistEdit.Add(selection, MediaPosition(Placement.LAST))
        assertEquals(PlaylistEditResult.SortConflict(newest), repository.edit("old", edit))
        assertEquals(listOf(local), repository.contents("old")!!.media.map { it.url })
        assertEquals(newest, repository.contents("old")!!.playlist!!.mediaSort)
        val editOptions = PlaylistEditOptions(
            expectedName = "Commute",
            expectedSortOrder = newest,
            sortConflictResolution = SortResolution.USE_MANUAL,
        )
        repository.edit("old", PlaylistEdit.Sort(PlaylistMediaSort.OLDEST_ADDED))
        assertEquals(PlaylistEditResult.Changed, repository.edit(id = "old", edit = edit, editOptions = editOptions))
        repository.edit("old", PlaylistEdit.Sort(newest))
        val keep = editOptions.copy(sortConflictResolution = SortResolution.KEEP_SORT)
        assertIs<PlaylistEditResult.Applied>(repository.edit(id = "old", edit = edit, editOptions = keep))
        assertEquals(listOf(audio, local), repository.contents("old")!!.media.map { it.url })
        assertEquals(newest, repository.contents("old")!!.playlist!!.mediaSort)
        repository.edit(id = "old", edit = edit, editOptions = editOptions)
        assertEquals(listOf(local, audio), repository.contents("old")!!.media.map { it.url })
        assertEquals(PlaylistMediaSort.MANUAL, repository.contents("old")!!.playlist!!.mediaSort)
        assertFalse(db.playlistDao().getPlaylist("old")!!.mediaSortAsc)
        repository.edit("old", PlaylistEdit.Sort())
        assertEquals(newest, repository.contents("old")!!.playlist!!.mediaSort)
        val before = repository.contents("old")!!.media.map { it.url }
        repository.edit("old", PlaylistEdit.Remove(listOf(local)))
        repository.edit("old", PlaylistEdit.Add(repository.resolveEpisodeMedia(listOf("ep2"), MediaFormat.ALL)))
        assertEquals(PlaylistEditResult.Changed, repository.edit("old", PlaylistEdit.Remove(before, MediaFilter())))
        assertFalse(repository.delete(id = "old", expectedName = "Commute", expectedUrls = before.toSet()))
        assertTrue(repository.delete(id = "old", expectedName = "Commute", expectedUrls = setOf(audio, other)))
        assertEquals(1, db.articleDao().exists("ep1"))
    }

    @Test
    fun addingAVideoChecksEpisodeMembershipInTheQueueAndItsSourceSeparately() = runTest {
        val audioEpisodes = repository.resolveEpisodeMedia(articleIds = listOf("ep1", "ep2"), format = MediaFormat.AUDIO)
        repository.create(id = "source", name = "Source", episodes = audioEpisodes)
        repository.edit(id = "source", edit = PlaylistEdit.Sort(PlaylistMediaSort.MANUAL))
        val rows = db.playlistItemDao().getPlaylistMediaList("source")
        val videoEpisode = repository.resolveEpisodeMedia(articleIds = listOf("ep1"), format = MediaFormat.VIDEO)
        val editor = app.koin.get<PlaylistContentsEditor>()
        val queue = QueueRows(
            identity = QueueIdentity("queue"),
            sourcePlaylistId = null,
            rows = rows,
            currentUrl = other,
            shuffled = false,
        )
        val temporary = editor.applyMediaEdit(id = null, edit = PlaylistEdit.Add(videoEpisode), editOptions = PlaylistEditOptions(), queue = queue)
        val temporaryChanges = assertIs<PlaylistEditResult.Applied>(temporary.result).changes
        assertEquals(listOf(video), temporaryChanges.added)
        assertTrue(temporaryChanges.addedArticleIds.isEmpty())
        assertEquals(listOf("ep1"), temporaryChanges.existingArticleIds)

        val sourceQueue = queue.copy(sourcePlaylistId = "source", rows = rows.filter { it.playlistMediaBean.url == other })
        val backed = editor.applyMediaEdit(id = "source", edit = PlaylistEdit.Add(videoEpisode), editOptions = PlaylistEditOptions(), queue = sourceQueue)
        val queueChanges = assertIs<PlaylistEditResult.Applied>(backed.result).changes
        assertEquals(listOf("ep1"), queueChanges.addedArticleIds)
        val sourceChanges = checkNotNull(backed.sourceChanges)
        assertTrue(sourceChanges.addedArticleIds.isEmpty())
        assertEquals(listOf("ep1"), sourceChanges.existingArticleIds)
        assertEquals(listOf(video), sourceChanges.added)
    }

    @Test
    fun temporaryQueueMovesSelectedMediaAfterCurrentItemInRequestedOrder() = runTest {
        val last = "https://example.test/last.m4a"
        val queue = QueueRows(
            identity = QueueIdentity(id = "temporary"),
            sourcePlaylistId = null,
            rows = listOf(audio, video, other, last).mapIndexed { index, url ->
                PlaylistMediaWithArticleBean.fromUrl(playlistId = "", url = url, orderPosition = index.toDouble())
            },
            currentUrl = video,
            shuffled = true,
        )
        val edited = app.koin.get<PlaylistContentsEditor>().applyMediaEdit(
            id = null,
            edit = PlaylistEdit.Move(
                urls = listOf(last, video, audio, last),
                position = MediaPosition(placement = Placement.NEXT, relativeToMediaUrl = video),
            ),
            editOptions = PlaylistEditOptions(),
            queue = queue,
        )
        assertIs<PlaylistEditResult.Applied>(edited.result)
        assertEquals(listOf(video, last, audio, other), edited.queueRows?.map { it.playlistMediaBean.url })
    }

    @Test
    fun temporaryQueueSortsByAdditionTimeWithoutASavedPlaylist() = runTest {
        val rows = listOf(audio, video, other).mapIndexed { index, url ->
            PlaylistMediaWithArticleBean(
                playlistMediaBean = PlaylistMediaBean(
                    playlistId = "", url = url, articleId = null,
                    orderPosition = index.toDouble(), createTime = index.toLong(),
                ),
                article = null,
            )
        }
        val queue = QueueRows(
            identity = QueueIdentity(id = "temporary"), sourcePlaylistId = null, rows = rows,
            currentUrl = video, shuffled = false,
        )
        val changed = app.koin.get<PlaylistContentsEditor>().applyMediaEdit(
            id = null, edit = PlaylistEdit.Sort(PlaylistMediaSort.NEWEST_ADDED),
            editOptions = PlaylistEditOptions(expectedShuffleEnabled = false), queue = queue,
        )
        assertIs<PlaylistEditResult.Applied>(changed.result)
        assertEquals(listOf(other, video, audio), changed.queueRows?.map { it.playlistMediaBean.url })
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun playbackFollowsNavigationHostsAcrossRouteChangesAndDisposal() = runDesktopComposeUiTest {
        val player = app.koin.get<IPlayerController>()
        val opened = mutableListOf<Int>()
        val windows = List(2) { index ->
            DesktopAppState(
                windowManager = DesktopWindowManager(),
                playerWindowController = PlayerWindowController(app.koin.get()),
                playerArticleContextViewModel = app.koin.get(),
                // Record the window that receives the request before starting a native player.
                hasAcceptedTerms = {
                    opened.add(index)
                    false
                },
            )
        }
        val routes = mutableStateListOf<NavKey>(MainRoute)
        val windowCount = mutableIntStateOf(1)
        setContent {
            repeat(windowCount.intValue) { index ->
                CompositionLocalProvider(LocalDesktopAppState provides windows[index]) {
                    PlayerNavDisplay(backStack = routes) { key -> NavEntry(key) {} }
                }
            }
        }
        suspend fun play(): PlaylistPlayResult {
            awaitIdle()
            return player.play(playlistId = "commute", url = audio).first()
        }

        assertEquals(PlaylistPlayResult.REQUESTED, play())
        runOnIdle { routes.add(PlaylistRoute) }
        assertEquals(PlaylistPlayResult.REQUESTED, play())
        runOnIdle { windowCount.intValue = 2 }
        assertEquals(PlaylistPlayResult.REQUESTED, play())
        runOnIdle { windowCount.intValue = 1 }
        assertEquals(PlaylistPlayResult.REQUESTED, play())
        runOnIdle { windowCount.intValue = 0 }
        assertEquals(PlaylistPlayResult.UNAVAILABLE, play())
        assertEquals(listOf(0, 0, 1, 0), opened)
    }

    @Test
    fun playbackFeedbackIsRetainedForItsRequestUntilTheCollectorReadsIt() = runTest {
        val first = CompletableDeferred<PlaylistPlayResult?>()
        val second = CompletableDeferred<PlaylistPlayResult?>()
        val third = CompletableDeferred<PlaylistPlayResult?>()
        PlaybackStartRequests.observeStart(request = "first", receipt = first)
        val inFlight = checkNotNull(PlaybackStartRequests.takeStart("first"))
        PlaybackStartRequests.observeStart(request = "second", receipt = second)
        // A's native event is pending in the actor when B is requested.
        inFlight.complete(PlaylistPlayResult.STARTED)
        PlaybackStartRequests.observeStart(request = "third", receipt = third)
        PlaybackStartRequests.finishWaiting(request = "second", result = PlaylistPlayResult.ENDED_BEFORE_START)
        assertFalse(third.isCompleted)
        PlaybackStartRequests.finishWaiting(request = "third", result = PlaylistPlayResult.ENDED_BEFORE_START)
        assertEquals(PlaylistPlayResult.STARTED, first.await())
        assertNull(second.await())
        assertEquals(PlaylistPlayResult.ENDED_BEFORE_START, third.await())
    }

    @Test
    fun historyUsesPerFilePrimaryThenFallbackAndWholeSecondsAtTheResumeBoundary() = runTest {
        val player = app.koin.get<IPlayerController>()
        assertNull(player.currentQueue())
        assertEquals(PlaylistEditResult.EmptyQueue, player.editQueue(
            queue = QueueIdentity(id = "absent"), edit = PlaylistEdit.Remove(emptyList()), editOptions = PlaylistEditOptions(),
        ))
        suspend fun history(path: String, duration: Long, position: Long) {
            db.mediaPlayHistoryDao().updateMediaPlayHistory(MediaPlayHistoryBean(
                path = path, duration = duration, lastPlayPosition = position, lastTime = 0, articleId = null,
            ))
        }
        val rows = (0..5).map { i ->
            PlaylistMediaWithArticleBean.fromUrl(playlistId = "", url = "https://example.test/native-$i", orderPosition = i.toDouble()).also {
                it.playlistMediaBean.sourceUrl = "stable-$i"
                it.playlistMediaBean.historyUrl = "history-$i"
            }
        }
        history(path = "history-0", duration = 100, position = 79999)
        history(path = "history-1", duration = 100, position = 80000)
        history(path = "stable-2", duration = 100, position = 81000)
        history(path = "history-3", duration = 0, position = 90000)
        history(path = "history-4", duration = 1, position = 999)
        history(path = "stable-0", duration = 100, position = 99000)
        val live = QueueRows(
            identity = QueueIdentity(id = "queue"),
            sourcePlaylistId = null,
            rows = rows,
            currentUrl = null,
            shuffled = false,
        )
        val editor = app.koin.get<PlaylistContentsEditor>()
        val signed = "https://example.test/enclosure?key=private"
        db.enclosureDao().innerUpdateEnclosure(EnclosureBean(articleId = "ep1", url = signed, length = 12, type = null))
        val downloaded = PlaylistMediaWithArticleBean(
            playlistMediaBean = PlaylistMediaBean(playlistId = "", url = "/download/local.m4a", articleId = "ep1", orderPosition = 0.0, createTime = 1)
                .apply { historyUrl = signed },
            article = db.articleDao().getArticleWithFeedListByIds(listOf("ep1")).single(),
        )
        assertEquals(MediaFormat.AUDIO, editor.readQueueContents(live.copy(rows = listOf(downloaded))).media.single().format)
        val described = editor.readQueueContents(live).media
        val hits = described.filter(MediaFilter(finished = true)::matches).map { it.url }
        assertEquals(listOf("stable-0", "stable-4"), described.filter(MediaFilter(finished = false)::matches).map { it.url })
        assertEquals(listOf("stable-1", "stable-2"), hits)
        history(path = "history-1", duration = 100, position = 0)
        assertEquals(PlaylistEditResult.Changed, editor.applyMediaEdit(
            id = null,
            edit = PlaylistEdit.Remove(urls = hits, filter = MediaFilter(finished = true)),
            editOptions = PlaylistEditOptions(),
            queue = live,
        ).result)
    }
}
