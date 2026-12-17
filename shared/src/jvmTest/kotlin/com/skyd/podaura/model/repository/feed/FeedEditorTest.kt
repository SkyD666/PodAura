package com.skyd.podaura.model.repository.feed

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.skyd.podaura.api.model.bean.feed.DEFAULT_FEED_GROUP_ID
import com.skyd.podaura.api.model.bean.feed.FeedChanges
import com.skyd.podaura.api.model.bean.feed.FeedField
import com.skyd.podaura.api.model.bean.feed.FeedOverride
import com.skyd.podaura.api.model.bean.feed.FeedQuery
import com.skyd.podaura.api.model.bean.feed.FeedWriteError
import com.skyd.podaura.model.bean.feed.FeedBean
import com.skyd.podaura.model.bean.feed.FeedWithArticleBean
import com.skyd.podaura.model.bean.group.GroupBean
import com.skyd.podaura.model.bean.group.groupfeed.GroupOrFeedBean
import com.skyd.podaura.model.db.AppDatabase
import com.skyd.podaura.model.db.instance
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FeedEditorTest {
    private val directory = Files.createTempDirectory("feed-management").toFile()
    private val database = AppDatabase.instance(
        Room.databaseBuilder<AppDatabase>(directory.resolve("test.db").path)
            .setDriver(BundledSQLiteDriver())
    )
    private val feedDao = database.feedDao()
    private val queries = FeedQueries(feedDao)
    private val groupRepo = FeedGroupRepository(
        database = database,
        reorder = ReorderGroupRepository(database.groupDao(), PagingConfig(20)),
        preferences = object : DataStore<Preferences> {
            override val data = MutableStateFlow(emptyPreferences())
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences) =
                transform(data.value).also { data.value = it }
        },
    )
    private var beforeFetch: suspend (String) -> Unit = {}
    private val editor = FeedEditor(
        database = database,
        queries = queries,
        reorder = ReorderFeedRepository(feedDao, PagingConfig(20)),
        fetch = { url ->
            beforeFetch(url)
            FeedWithArticleBean(
                feed = FeedBean(
                    url = url,
                    title = "Publisher",
                    description = "Source description",
                    icon = "https://example.com/rss.png",
                ),
                articles = emptyList(),
            )
        },
    )
    private val url = "https://example.com/podcast_1?token=%2F"

    @BeforeTest
    fun setUp() {
        startKoin {
            modules(module {
                single { database.feedDao() }
                single { database.articleDao() }
            })
        }
    }

    @AfterTest
    fun tearDown() {
        stopKoin()
        database.close()
        directory.deleteRecursively()
    }

    @Test
    fun addAppliesSettingsPreservesPublisherDataAndNeverOverwritesExactDuplicates() = runTest {
        feedDao.setFeed(FeedBean(url = url.replace('_', 'a')))
        val group = assertNotNull(groupRepo.createGroup("News").group)
        val added = editor.add(
            url = url,
            changes = FeedChanges(
                nickname = FeedOverride("Morning"),
                customDescription = FeedOverride(""),
                customIcon = FeedOverride("https://example.com/cover.png"),
                groupId = group.id,
                muted = true,
                notificationsEnabled = false,
                sortXmlArticlesOnUpdate = true,
            ),
            allowPartial = false,
        )
        val feed = assertNotNull(added.feed)
        assertEquals("Morning", feed.nickname)
        assertEquals("Publisher", feed.title)
        assertEquals("", feed.customDescription)
        assertEquals("Source description", feed.description)
        assertEquals("https://example.com/cover.png", feed.customIcon)
        assertEquals("News", feed.groupName)
        assertTrue(feed.sortXmlArticlesOnUpdate)
        assertTrue(feed.muted)
        assertFalse(feed.notificationsEnabled)
        assertFalse(feedDao.observeNotificationsEnabled(url).first())
        beforeFetch = { error("Duplicate must be detected before fetching") }
        val duplicate = editor.add(
            url = url,
            changes = FeedChanges(nickname = FeedOverride("Other")),
            allowPartial = false,
        )
        assertEquals(FeedWriteError.ALREADY_SUBSCRIBED, duplicate.error)
        assertEquals(feed, duplicate.feed)
    }

    @Test
    fun fieldErrorsAreExplicitAndPartialWritesRespectTheRequestedPolicy() = runTest {
        val changes = FeedChanges(
            nickname = FeedOverride("Alias"),
            groupId = "missing",
            customIcon = FeedOverride("file:///tmp/private"),
        )
        var fetched = false
        beforeFetch = { fetched = true }
        val rejected = editor.add(url = url, changes = changes, allowPartial = false)
        assertFalse(fetched)
        assertEquals(FeedWriteError.INVALID_FIELDS, rejected.error)
        assertEquals(FeedWriteError.GROUP_NOT_FOUND, rejected.fieldErrors[FeedField.GROUP])
        assertEquals(FeedWriteError.INVALID_URL, rejected.fieldErrors[FeedField.ICON])
        assertNull(feedDao.getFeed(url))

        val accepted = editor.add(url = url, changes = changes, allowPartial = true)
        assertNull(accepted.error)
        assertEquals(rejected.fieldErrors, accepted.fieldErrors)
        val feed = assertNotNull(accepted.feed)
        assertEquals(DEFAULT_FEED_GROUP_ID, feed.groupId)
        assertEquals("Alias", feed.nickname)
        assertNull(feed.customIcon)
        assertTrue(feed.notificationsEnabled)
        assertTrue(feedDao.observeNotificationsEnabled(url).first())

        val result = editor.edit(
            url = url,
            changes = FeedChanges(
                nickname = FeedOverride(" "),
                customDescription = FeedOverride("Only valid update"),
            ),
            allowPartial = true,
        )
        assertEquals(FeedWriteError.INVALID_NAME, result.fieldErrors[FeedField.NICKNAME])
        assertEquals("Alias", result.feed?.nickname)
        assertEquals("Only valid update", result.feed?.customDescription)
        val invalid = editor.edit(url = url, changes = FeedChanges(nickname = FeedOverride(" ")), allowPartial = true)
        assertEquals(FeedWriteError.INVALID_FIELDS, invalid.error)
    }

    @Test
    fun explicitResetsRetainUnrelatedSettingsAndNotificationState() = runTest {
        val headers = FeedBean.RequestHeaders(mapOf("Authorization" to "private"))
        feedDao.setFeed(
            FeedBean(
                url = url,
                nickname = "Original",
                customDescription = "Old",
                customIcon = "https://example.com/image.png",
                mute = true,
                requestHeaders = headers,
                filterMask = 7,
            )
        )
        feedDao.updateFeedNotificationsEnabled(feedUrl = url, enabled = false)
        val edited = editor.edit(
            url = url,
            changes = FeedChanges(nickname = FeedOverride(null), customDescription = FeedOverride("")),
            allowPartial = true,
        )
        val updated = assertNotNull(edited.feed)
        assertNull(updated.nickname)
        assertEquals("", updated.customDescription)
        assertEquals("https://example.com/image.png", updated.customIcon)

        val reset = editor.edit(
            url = url,
            changes = FeedChanges(customDescription = FeedOverride(null), customIcon = FeedOverride(null)),
            allowPartial = true,
        )
        val feed = assertNotNull(reset.feed)
        assertNull(feed.nickname)
        assertNull(feed.customDescription)
        assertNull(feed.customIcon)
        assertTrue(feed.muted)
        assertFalse(feed.notificationsEnabled)
        assertEquals(headers, feedDao.getFeed(url)?.requestHeaders)
        assertEquals(7, feedDao.getFeed(url)?.filterMask)
        assertFalse(feedDao.observeNotificationsEnabled(url).first())

        val enabled = editor.edit(
            url = url,
            changes = FeedChanges(notificationsEnabled = true),
            allowPartial = true,
        )
        assertTrue(assertNotNull(enabled.feed).notificationsEnabled)
        assertTrue(feedDao.observeNotificationsEnabled(url).first())
    }

    @Test
    fun aConcurrentSubscriptionWinsAndFailedFetchesNeverWrite() = runTest {
        assertEquals(FeedWriteError.INVALID_URL, editor.add(url = "file:///no", changes = FeedChanges(), allowPartial = false).error)
        beforeFetch = { error("Network failed") }
        assertEquals(FeedWriteError.FETCH_FAILED, editor.add(url = url, changes = FeedChanges(), allowPartial = false).error)
        beforeFetch = { throw CancellationException() }
        assertFailsWith<CancellationException> { editor.add(url = url, changes = FeedChanges(), allowPartial = false) }
        assertNull(feedDao.getFeed(url))
        beforeFetch = { feedDao.setFeed(FeedBean(url = it, nickname = "Concurrent")) }
        val conflict = editor.add(
            url = url,
            changes = FeedChanges(nickname = FeedOverride("Mine")),
            allowPartial = false,
        )
        assertEquals(FeedWriteError.ALREADY_SUBSCRIBED, conflict.error)
        assertEquals("Concurrent", conflict.feed?.nickname)
    }

    @Test
    fun customGroupsAreOrderedDistinctAndCannotReplaceTheDefaultGroup() = runTest {
        val first = assertNotNull(groupRepo.createGroup("News").group)
        val second = assertNotNull(groupRepo.createGroup("N_ws").group)
        assertTrue(first.expanded)
        assertEquals(FeedWriteError.DUPLICATE_GROUP_NAME, groupRepo.createGroup(" news ").error)
        assertEquals(FeedWriteError.DUPLICATE_GROUP_NAME, groupRepo.renameGroup(second.id, "News").error)
        assertEquals(FeedWriteError.DEFAULT_GROUP, groupRepo.renameGroup(DEFAULT_FEED_GROUP_ID, "Old").error)
        assertEquals(FeedWriteError.DEFAULT_GROUP, groupRepo.reorderGroup(DEFAULT_FEED_GROUP_ID, 1).error)
        assertEquals(FeedWriteError.INVALID_POSITION, groupRepo.reorderGroup(first.id, 3).error)
        assertEquals("New", groupRepo.renameGroup(second.id, "New").group?.name)
        assertEquals(1, groupRepo.reorderGroup(second.id, 1).group?.position)
        groupRepo.setGroupExpanded(DEFAULT_FEED_GROUP_ID, false)
        groupRepo.setGroupExpanded(first.id, false)
        val groups = groupRepo.groups()
        assertEquals(listOf(DEFAULT_FEED_GROUP_ID, second.id, first.id), groups.map { it.id })
        assertEquals(listOf(false, true, false), groups.map { it.expanded })
    }

    @Test
    fun tiedPositionsKeepGroupHeadersAndMembersInQueryOrderBeforeAndAfterMoves() = runTest {
        val groups = database.groupDao()
        for (id in listOf("z", "a")) {
            groups.setGroup(GroupBean(groupId = id, name = id, orderPosition = -10.0))
        }
        // Imported feeds may all start at position zero. Insert them in reverse URL order.
        for (groupId in listOf("z", "a", null)) {
            for (suffix in listOf("3", "2", "1")) {
                feedDao.setFeed(FeedBean(url = "${groupId ?: "d"}$suffix", groupId = groupId))
            }
        }

        suspend fun visibleRows(): List<String> {
            val source = groups.getGroupsAndFeeds(
                defaultGroupIsExpanded = true,
                hideEmptyDefaultGroup = false,
                hideMutedFeed = false,
            )
            try {
                val page = source.load(
                    PagingSource.LoadParams.Refresh(key = null, loadSize = 20, placeholdersEnabled = false)
                )
                val rows = assertIs<PagingSource.LoadResult.Page<Int, GroupOrFeedBean>>(page).data
                return rows.map { it.id.feedUrl ?: it.id.groupId ?: DEFAULT_FEED_GROUP_ID }
            } finally {
                source.invalidate()
            }
        }

        suspend fun queryRows(): List<String> = buildList {
            for (group in groupRepo.groups()) {
                add(group.id)
                val members = queries.query(FeedQuery(groupId = group.id))
                assertEquals(listOf(1, 2, 3), members.map { it.position })
                addAll(members.map { it.url })
            }
        }

        assertEquals(
            listOf(DEFAULT_FEED_GROUP_ID, "d1", "d2", "d3", "a", "a1", "a2", "a3", "z", "z1", "z2", "z3"),
            visibleRows(),
        )
        assertEquals(queryRows(), visibleRows())
        assertEquals(2, editor.reorderFeed(url = "a3", position = 2).feed?.position)
        assertEquals(1, groupRepo.reorderGroup(groupId = "z", position = 1).group?.position)
        assertEquals(
            listOf(DEFAULT_FEED_GROUP_ID, "d1", "d2", "d3", "z", "z1", "z2", "z3", "a", "a1", "a3", "a2"),
            visibleRows(),
        )
        assertEquals(queryRows(), visibleRows())
    }

    @Test
    fun groupedQueriesUseStablePositionsAndMovingPreservesSourceOrder() = runTest {
        val id = assertNotNull(groupRepo.createGroup("Talks").group).id
        val first = "https://example.com/z"
        val second = "https://example.com/y"
        val third = "https://example.com/a"
        editor.add(url = first, changes = FeedChanges(groupId = id), allowPartial = false)
        editor.add(url = second, changes = FeedChanges(), allowPartial = false)
        editor.add(url = third, changes = FeedChanges(), allowPartial = false)
        assertEquals(2, groupRepo.muteGroup(DEFAULT_FEED_GROUP_ID, true).group?.mutedCount)
        assertEquals(FeedWriteError.GROUP_NOT_FOUND, groupRepo.moveGroupFeeds(id, "missing").error)
        val moved = groupRepo.moveGroupFeeds(DEFAULT_FEED_GROUP_ID, id)
        assertEquals(2, moved.affectedCount)
        assertEquals(3, moved.group?.feedCount)
        assertEquals(0, groupRepo.groups().first().feedCount)
        val page = queries.query(FeedQuery(groupId = id, offset = 1, limit = 1)).single()
        assertEquals(second, page.url)
        assertEquals(2, page.position)
        assertEquals(FeedWriteError.INVALID_POSITION, editor.reorderFeed(first, 4).error)
        assertEquals(1, editor.reorderFeed(third, 1).feed?.position)
        assertEquals(listOf(third, first, second), queries.query(FeedQuery(groupId = id)).map { it.url })
        editor.edit(url = first, changes = FeedChanges(groupId = DEFAULT_FEED_GROUP_ID), allowPartial = true)
        assertEquals(first, queries.query(FeedQuery(groupId = DEFAULT_FEED_GROUP_ID)).single().url)
    }
}
