package com.skyd.podaura.model.repository.feed

import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.PagingDataEvent
import androidx.paging.PagingDataPresenter
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.skyd.podaura.api.model.repository.IFeedRepository
import com.skyd.podaura.di.initKoin
import com.skyd.podaura.model.bean.article.ArticleBean
import com.skyd.podaura.model.bean.feed.FeedBean
import com.skyd.podaura.model.bean.feed.FeedViewBean
import com.skyd.podaura.model.db.AppDatabase
import com.skyd.podaura.model.db.instance
import com.skyd.podaura.model.preference.createDataStore
import com.skyd.podaura.model.preference.dataStoreFileName
import com.skyd.podaura.model.repository.article.ArticleRepository
import com.skyd.podaura.model.repository.article.DownloadArticleProtectionResolver
import com.skyd.podaura.model.repository.article.IArticleRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.produce
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.koin.core.context.stopKoin
import java.lang.reflect.Proxy
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class FeedRepositoryRefreshTest {
    @Test
    fun joiningAnotherWindowReloadsBothOpenListsWithoutAnotherRequest() = runBlocking {
        val directory = createTempDirectory("feed-windows").toFile()
        fun openDatabase() = AppDatabase.instance(
            Room.databaseBuilder<AppDatabase>(directory.resolve("app.db").path)
                .setDriver(BundledSQLiteDriver())
        )
        val writer = openDatabase()
        val reader = openDatabase()
        val koin = initKoin().koin
        try {
            val url = "https://example.org/feed"
            writer.feedDao().setFeed(FeedBean(url = url))
            val waiting = Channel<Unit>()
            val lock = Mutex()
            val storage = FeedRefreshStorage(directory.path) {
                if (!lock.tryLock()) {
                    waiting.send(Unit)
                    lock.lock()
                }
                AutoCloseable { lock.unlock() }
            }
            val owner = FeedRefreshCoordinator(storage) { listOf(url) }
            koin.declare(reader)
            koin.declare(storage)
            koin.declare(createDataStore { directory.resolve(dataStoreFileName).path })
            koin.declare(DownloadArticleProtectionResolver(unused(), reader.enclosureDao()))
            koin.declare(RssHelper { error("Unexpected network access") })
            val feeds = koin.get<FeedRepository>()
            assertSame(feeds, koin.get<IFeedRepository>())
            val articles = koin.get<ArticleRepository>()
            withTimeout(10_000) {
                val feedPages = watchPages(feeds.requestGroupAnyPaging())
                val articlePages = watchPages(
                    articles.requestArticleList(
                        feedUrls = emptyList(),
                        groupIds = emptyList(),
                        articleIds = emptyList(),
                    )
                )
                assertEquals(0, feedPages.receive().filterIsInstance<FeedViewBean>().single().unreadArticleCount)
                assertTrue(articlePages.receive().isEmpty())
                for (count in 1..2) {
                    // Force the second receipt to restart at the same sequence as the first.
                    if (count == 2) directory.resolve("refresh.json").writeText("{")
                    val started = CompletableDeferred<Unit>()
                    val refresh = launch {
                        owner.run(feedUrls = { listOf(url) }) {
                            started.complete(Unit)
                            waiting.receive()
                            writer.articleDao().innerUpsertArticle(
                                ArticleBean(articleId = "new-$count", feedUrl = url)
                            )
                        }
                    }
                    started.await()
                    feeds.refreshAllOrJoin { error("Already refreshed by the other window") }
                    refresh.join()
                    val feed = feedPages.receive().filterIsInstance<FeedViewBean>().single()
                    assertEquals(count, feed.unreadArticleCount)
                    val items = articlePages.receive()
                    assertEquals(count, items.size)
                    assertTrue(items.any { it.articleWithEnclosure.article.articleId == "new-$count" })
                }
                feedPages.cancel()
                articlePages.cancel()
            }
        } finally {
            stopKoin()
            reader.close()
            writer.close()
            directory.deleteRecursively()
        }
    }

    private fun <T : Any> CoroutineScope.watchPages(pages: Flow<PagingData<T>>) = produce {
        val presenter = object : PagingDataPresenter<T>(Dispatchers.Default) {
            override suspend fun presentPagingDataEvent(event: PagingDataEvent<T>) {
                send(snapshot().items)
            }
        }
        pages.collectLatest(presenter::collectFrom)
    }

    @Test
    fun simultaneousEntryPointsShareProgressAndOnlyRefreshUnmutedFeedsOnce() = runTest {
        val finish = CompletableDeferred<Unit>()
        val requestStarted = CompletableDeferred<Unit>()
        var requests = 0
        var started = 0
        val repository = repository { urls, full ->
            assertEquals(listOf("active"), urls)
            assertFalse(full)
            flow {
                requests++
                requestStarted.complete(Unit)
                finish.await()
                emit(Unit)
            }
        }
        val first = launch(start = CoroutineStart.UNDISPATCHED) {
            assertTrue(repository.refreshAll { started++ })
        }
        requestStarted.await()
        assertTrue(repository.refreshing.value)
        assertFalse(repository.refreshAll { error("Duplicate start event") })
        val scheduled = async(start = CoroutineStart.UNDISPATCHED) {
            repository.refreshAllOrJoin { error("Overlapping scheduled refresh must not rotate feeds") }
        }
        assertFalse(scheduled.isCompleted)
        assertEquals(1, requests)
        assertEquals(1, started)
        finish.complete(Unit)
        first.join()
        scheduled.await()
        assertEquals(1, requests)
        assertFalse(repository.refreshing.value)
    }

    @Test
    fun failureAndCancellationReleaseTheSharedRefreshForRetry() = runTest {
        val finish = CompletableDeferred<Unit>()
        val requestStarted = CompletableDeferred<Unit>()
        var requests = 0
        var fail = false
        val repository = repository { _, _ -> flow {
            requests++
            requestStarted.complete(Unit)
            if (fail) error("network error")
            finish.await()
            emit(Unit)
        } }
        val first = launch(start = CoroutineStart.UNDISPATCHED) { repository.refreshAll {} }
        requestStarted.await()
        assertTrue(repository.refreshing.value)
        val scheduled = async(start = CoroutineStart.UNDISPATCHED) { repository.refreshAllOrJoin() }
        first.cancelAndJoin()
        finish.complete(Unit)
        scheduled.await()
        assertEquals(2, requests)
        assertFalse(repository.refreshing.value)
        fail = true
        assertFailsWith<IllegalStateException> { repository.refreshAll {} }
        assertFalse(repository.refreshing.value)
        fail = false
        assertTrue(repository.refreshAll {})
        assertFalse(repository.refreshing.value)
    }

    private var database: AppDatabase? = null

    @AfterTest
    fun closeDatabase() {
        database?.close()
    }

    private suspend fun repository(refresh: (List<String>, Boolean) -> Flow<Unit>): FeedRepository {
        val db = AppDatabase.instance(
            Room.inMemoryDatabaseBuilder<AppDatabase>().setDriver(BundledSQLiteDriver())
        )
        database = db
        db.feedDao().innerSetFeed(FeedBean(url = "active"))
        db.feedDao().innerSetFeed(FeedBean(url = "muted", mute = true))
        @Suppress("UNCHECKED_CAST")
        val articles = Proxy.newProxyInstance(
            IArticleRepository::class.java.classLoader, arrayOf(IArticleRepository::class.java),
        ) { _, method, args ->
            check(method.name == "refreshArticleList") { "Unexpected call: ${method.name}" }
            refresh(args[0] as List<String>, args[1] as Boolean)
        } as IArticleRepository
        return FeedRepository(
            database = db,
            dataStore = unused(),
            rssHelper = RssHelper {},
            pagingConfig = PagingConfig(pageSize = 10),
            feedSheetRepository = unused(),
            reorder = ReorderFeedRepository(db.feedDao(), PagingConfig(pageSize = 10)),
            downloadArticleProtectionResolver = DownloadArticleProtectionResolver(unused(), unused()),
            articleRepo = articles,
            refreshes = FeedRefreshCoordinator(allFeedUrls = db.feedDao()::getAllFeedUrl),
        )
    }

    private inline fun <reified T> unused(): T = Proxy.newProxyInstance(
        T::class.java.classLoader, arrayOf(T::class.java),
    ) { _, method, _ -> error("Unexpected access: ${method.name}") } as T
}
