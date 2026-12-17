package com.skyd.podaura.model.repository.feed

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.skyd.downloader.DownloadEnqueueResult
import com.skyd.downloader.Status
import com.skyd.downloader.download.DownloadConstraints
import com.skyd.fundation.config.Const
import com.skyd.fundation.config.FEED_ICON_DIR
import com.skyd.podaura.api.model.bean.feed.ArticleProtection
import com.skyd.podaura.api.model.bean.feed.DEFAULT_FEED_GROUP_ID
import com.skyd.podaura.api.model.bean.feed.FeedChanges
import com.skyd.podaura.api.model.bean.feed.FeedField
import com.skyd.podaura.api.model.bean.feed.FeedOverride
import com.skyd.podaura.api.model.bean.feed.FeedRemovalAction.CLEAR_ARTICLES
import com.skyd.podaura.api.model.bean.feed.FeedRemovalAction.DELETE_FEED
import com.skyd.podaura.api.model.bean.feed.FeedRemovalAction.DELETE_GROUP
import com.skyd.podaura.api.model.bean.feed.FeedRemovalPreview
import com.skyd.podaura.api.model.bean.feed.FeedRemovalRequest
import com.skyd.podaura.api.model.bean.feed.FeedTarget
import com.skyd.podaura.api.model.bean.feed.FeedWriteError
import com.skyd.podaura.api.model.repository.IFeedRepository
import com.skyd.podaura.di.initKoin
import com.skyd.podaura.model.bean.article.ArticleBean
import com.skyd.podaura.model.bean.feed.FeedBean
import com.skyd.podaura.model.bean.group.GroupBean
import com.skyd.podaura.model.bean.playlist.PlaylistBean
import com.skyd.podaura.model.db.AppDatabase
import com.skyd.podaura.model.db.instance
import com.skyd.podaura.model.download.ArticleDownloadSource
import com.skyd.podaura.model.download.DownloadInfoBean
import com.skyd.podaura.model.preference.data.delete.KeepFavoriteArticlesPreference
import com.skyd.podaura.model.repository.article.ArticleRepository
import com.skyd.podaura.model.repository.article.IArticleRepository
import com.skyd.podaura.model.repository.download.IDownloadManager
import com.skyd.podaura.model.repository.feed.sheet.IFeedSheetRepository
import java.io.File
import kotlin.uuid.Uuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.koin.core.context.stopKoin
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FeedRepositoryTest {
    private val directory = createTempDirectory("feed-maintenance").toFile()
    private val database = AppDatabase.instance(
        Room.databaseBuilder<AppDatabase>(directory.resolve("app.db").path)
            .setDriver(BundledSQLiteDriver())
    )
    private val koin = initKoin().koin
    private val feeds = database.feedDao()
    private val articles = database.articleDao()
    private val groups = database.groupDao()
    private val url = "https://example.test/a_b?token=private"
    private val sibling = "https://example.test/axb?token=private"
    private val feed = FeedTarget(feedUrl = url)
    private val group = FeedTarget(groupId = "news")
    private val defaultGroup = FeedTarget(groupId = DEFAULT_FEED_GROUP_ID)
    private val preferences = object : DataStore<Preferences> {
        override val data = MutableStateFlow(emptyPreferences())
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences) =
            transform(data.value).also { data.value = it }
    }
    private var tasks = emptyList<DownloadInfoBean>()
    private val repository by lazy { koin.get<IFeedRepository>() }

    @BeforeTest
    fun setUp() = runTest {
        koin.declare(database)
        koin.declare<DataStore<Preferences>>(preferences)
        koin.declare(RssHelper { error("Unexpected network access") })
        koin.declare<IDownloadManager>(object : IDownloadManager {
            override suspend fun getAllDownloadTasks() = tasks
            override suspend fun download(
                url: String,
                path: String,
                fileName: String?,
                articleDownloadSource: ArticleDownloadSource?,
                constraints: DownloadConstraints,
            ): DownloadEnqueueResult = error("Unexpected download")
        })
        groups.setGroup(GroupBean(groupId = "news", name = "News", orderPosition = 1.0))
        feeds.setFeed(FeedBean(url = url, title = url, groupId = "news", mute = true))
        feeds.setFeed(FeedBean(url = sibling, title = "Sibling", groupId = "news"))
    }

    @AfterTest
    fun tearDown() {
        stopKoin()
        database.close()
        directory.deleteRecursively()
    }

    @Test
    fun invalidSettingsRejectAnAddButAllowOtherEditsByDefault() = runTest {
        val changes = FeedChanges(nickname = FeedOverride("Morning"), groupId = "missing")
        val added = repository.add(url = "https://example.test/new", changes = changes)
        assertEquals(FeedWriteError.INVALID_FIELDS, added.error)
        assertNull(feeds.getFeed("https://example.test/new"))

        val edited = repository.edit(url = url, changes = changes)
        assertNull(edited.error)
        assertEquals(FeedWriteError.GROUP_NOT_FOUND, edited.fieldErrors[FeedField.GROUP])
        val saved = assertNotNull(feeds.getFeed(url))
        assertEquals("Morning", saved.nickname)
        assertEquals("news", saved.groupId)
    }

    @Test
    fun clearUsesExactFeedAndOneTimeProtectionOverridesAndRechecksCurrentSettings() = runTest {
        for (id in listOf("unread", "favorite", "playlist", "download", "other", "plain")) {
            articles.innerUpsertArticle(
                ArticleBean(
                    articleId = id,
                    feedUrl = if (id == "other") sibling else url,
                    isRead = id != "unread",
                    isFavorite = id == "favorite",
                )
            )
        }
        database.playlistDao().createPlaylist(
            PlaylistBean(
                playlistId = "saved",
                name = "Saved",
                orderPosition = 1.0,
                createTime = 1L,
                deleteMediaOnFinish = false,
            )
        )
        database.playlistItemDao().appendPlaylistMedia(
            playlistId = "saved",
            url = "https://example.test/audio",
            articleId = "playlist",
            createTime = 1L,
        )
        tasks = listOf(
            DownloadInfoBean(
                id = "task",
                url = "https://example.test/file",
                path = "/downloads",
                fileName = "file",
                status = Status.Success,
                totalBytes = 1L,
                downloadedBytes = 1L,
                speedInBytePerMs = 0f,
                createTime = 1L,
                failureReason = "",
                articleDownloadSource = ArticleDownloadSource(articleId = "download", feedUrl = url),
            )
        )
        val request = FeedRemovalRequest(action = CLEAR_ARTICLES, target = feed)
        val preview = assertNotNull(repository.previewRemoval(request))
        assertEquals(1, preview.articleCount)
        assertEquals(4, preview.protectedCount)
        assertFalse(preview.targetName.contains("private"))
        preferences.edit { it[KeepFavoriteArticlesPreference.key] = false }
        assertFalse(repository.executeRemoval(preview))
        val overrides = ArticleProtection(keepUnread = false, keepFavorite = true)
        val updated = assertNotNull(repository.previewRemoval(request.copy(keep = overrides)))
        assertEquals(2, updated.articleCount)
        assertEquals(3, updated.protectedCount)
        val stored = Json.decodeFromString<FeedRemovalPreview>(Json.encodeToString(updated))
        assertTrue(repository.executeRemoval(stored))
        assertEquals(false, repository.articleProtection().keepFavorite)
        assertEquals(true, repository.articleProtection().keepUnread)
        assertEquals(3, feeds.getFeedView(url).articleCount)
        assertEquals(1, feeds.getFeedView(sibling).articleCount)
        assertFalse(repository.executeRemoval(stored))
    }

    @Test
    fun sameCountsWithDifferentArticlesOrMembersInvalidateAGroupOperation() = runTest {
        articles.innerUpsertArticle(ArticleBean(articleId = "a", feedUrl = url, isRead = true))
        val request = FeedRemovalRequest(action = CLEAR_ARTICLES, target = group)
        val preview = assertNotNull(repository.previewRemoval(request))
        articles.innerDeleteArticlesByIds(listOf("a"))
        articles.innerUpsertArticle(ArticleBean(articleId = "b", feedUrl = url, isRead = true))
        assertFalse(repository.executeRemoval(preview))
        assertTrue(repository.executeRemoval(assertNotNull(repository.previewRemoval(request))))
        val removal = FeedRemovalRequest(action = DELETE_GROUP, target = group)
        val before = assertNotNull(repository.previewRemoval(removal))
        feeds.updateFeed(assertNotNull(feeds.getFeed(sibling)).copy(groupId = null))
        feeds.setFeed(FeedBean(url = "https://example.test/new", groupId = "news"))
        assertFalse(repository.executeRemoval(before))
        assertNotNull(groups.getGroupByIdOrNull("news"))
        articles.innerUpsertArticle(ArticleBean(articleId = "unread", feedUrl = url))
        val after = assertNotNull(repository.previewRemoval(removal))
        assertEquals(1, after.articleCount)
        assertTrue(repository.executeRemoval(after))
        assertNull(groups.getGroupByIdOrNull("news"))
        assertNull(feeds.getFeed(url))
        assertFalse(feeds.observeNotificationsEnabled(url).first())
        assertNotNull(feeds.getFeed(sibling))
    }

    @Test
    fun groupRemovalCanMoveMembersToDefaultAndRetainNotificationsAndArticles() = runTest {
        articles.innerUpsertArticle(ArticleBean(articleId = "a", feedUrl = url))
        val request = FeedRemovalRequest(
            action = DELETE_GROUP,
            target = group,
            moveToGroupId = DEFAULT_FEED_GROUP_ID,
        )
        assertNull(repository.previewRemoval(request.copy(target = defaultGroup, moveToGroupId = null)))
        assertNull(repository.previewRemoval(request.copy(moveToGroupId = "news")))
        assertNull(repository.previewRemoval(request.copy(moveToGroupId = "missing")))
        assertNull(repository.previewRemoval(request.copy(action = DELETE_FEED)))
        val preview = assertNotNull(repository.previewRemoval(request))
        assertEquals(2, preview.feedCount)
        assertEquals(0, preview.articleCount)
        assertTrue(repository.executeRemoval(preview))
        assertNull(groups.getGroupByIdOrNull("news"))
        assertNull(feeds.getFeedView(url).feed.groupId)
        assertEquals(1, feeds.getFeedView(url).articleCount)
        assertTrue(feeds.observeNotificationsEnabled(url).first())
        assertEquals(1, repository.markRead(defaultGroup))
        assertEquals(0, repository.markRead(feed))
        assertNull(repository.markRead(group))
        assertNull(repository.markRead(FeedTarget()))
        assertNull(repository.markRead(FeedTarget(feedUrl = url, groupId = DEFAULT_FEED_GROUP_ID)))
        val deletion = assertNotNull(repository.previewRemoval(FeedRemovalRequest(action = DELETE_FEED, target = feed)))
        assertTrue(repository.executeRemoval(deletion))
        assertNull(feeds.getFeed(url))
        assertNotNull(feeds.getFeed(sibling))
    }

    @Test
    fun explicitRefreshIncludesMutedAndFullRefreshCannotJoinAnIncrementalRequest() = runTest {
        val calls = mutableListOf<Pair<Set<String>, Boolean>>()
        val reader = object : IArticleRepository by koin.get<ArticleRepository>() {
            override fun refreshArticleList(feedUrls: List<String>, full: Boolean) = flow {
                calls += feedUrls.toSet() to full
                if (url in feedUrls) {
                    throw ArticleRepository.RefreshFeedsException.forFeeds(listOf(url))
                }
                emit(Unit)
            }
        }
        val coordinator = FeedRefreshCoordinator(allFeedUrls = feeds::getAllFeedUrl)
        koin.declare<IArticleRepository>(reader)
        koin.declare(coordinator)
        assertNull(repository.refresh(target = FeedTarget(groupId = "missing")))
        assertEquals(1, repository.refresh()?.feedCount)
        assertEquals(setOf(sibling) to false, calls.last())
        assertEquals(listOf(url), repository.refresh(target = group)?.failedUrls)
        assertEquals(setOf(url, sibling) to false, calls.last())
        assertEquals(1, repository.refresh(target = group, includeMuted = false)?.feedCount)
        assertEquals(setOf(sibling) to false, calls.last())
        assertEquals(0, repository.refresh(target = feed, includeMuted = false)?.feedCount)
        assertEquals(1, repository.refresh(target = feed)?.feedCount)
        assertEquals(setOf(url) to false, calls.last())
        val release = CompletableDeferred<Unit>()
        val active = async(start = CoroutineStart.UNDISPATCHED) {
            coordinator.run(feedUrls = { listOf(url, sibling) }) { release.await() }
        }
        val waiting = async(start = CoroutineStart.UNDISPATCHED) {
            repository.refresh(full = true, includeMuted = true)
        }
        release.complete(Unit)
        assertTrue(active.await())
        assertEquals(listOf(url), waiting.await()?.failedUrls)
        assertEquals(setOf(url, sibling) to true, calls.last())
    }

    @Test
    fun customIconReferenceCountingUsesExactMatchAcrossDeleteAndEdit() = runTest {
        val iconDir = File(Const.FEED_ICON_DIR).apply { mkdirs() }
        val suffix = Uuid.random().toString()
        val wildcardIcon = File(iconDir, "icon_100%_$suffix.png").apply { writeText("a") }
        val similarIcon = File(iconDir, "iconX100extra_$suffix.png").apply { writeText("b") }
        val extraFeedUrl = "https://example.test/extra-$suffix"
        try {
            groups.setGroup(GroupBean(groupId = "other", name = "Other", orderPosition = 2.0))
            feeds.updateFeed(assertNotNull(feeds.getFeed(url)).copy(customIcon = wildcardIcon.path))
            feeds.updateFeed(assertNotNull(feeds.getFeed(sibling)).copy(customIcon = similarIcon.path))
            assertEquals(1, feeds.containsByCustomIcon(wildcardIcon.path))
            assertEquals(1, feeds.containsByCustomIcon(similarIcon.path))

            // Share wildcardIcon across a feed in another group.
            feeds.setFeed(
                FeedBean(
                    url = extraFeedUrl,
                    title = "Extra",
                    groupId = "other",
                    customIcon = wildcardIcon.path,
                )
            )
            assertEquals(2, feeds.containsByCustomIcon(wildcardIcon.path))

            // Deleting group "news" deletes similarIcon (0 refs) but retains shared wildcardIcon (1 ref left).
            val feedRepository = repository as FeedRepository
            val deleted = feedRepository.deleteGroup("news").first()
            assertEquals(2, deleted)
            assertEquals(0, feeds.containsByCustomIcon(similarIcon.path))
            assertFalse(
                similarIcon.exists(),
                "Expected similarIcon deleted: path=${similarIcon.path}, dir=${Const.FEED_ICON_DIR}",
            )
            assertTrue(wildcardIcon.exists())
            assertEquals(1, feeds.containsByCustomIcon(wildcardIcon.path))

            // Add another sharer and exercise FeedSheetRepository.editFeedCustomIcon and removeFeed.
            val secondSharer = "https://example.test/sharer-$suffix"
            feeds.setFeed(
                FeedBean(
                    url = secondSharer,
                    title = "Sharer",
                    groupId = "other",
                    customIcon = wildcardIcon.path,
                )
            )
            val sheet = koin.get<IFeedSheetRepository>()
            sheet.editFeedCustomIcon(url = secondSharer, customIcon = null).first()
            assertTrue(wildcardIcon.exists())
            assertEquals(1, feeds.containsByCustomIcon(wildcardIcon.path))

            sheet.removeFeed(url = extraFeedUrl).first()
            assertFalse(wildcardIcon.exists())
            assertEquals(0, feeds.containsByCustomIcon(wildcardIcon.path))
        } finally {
            wildcardIcon.delete()
            similarIcon.delete()
        }
    }
}
