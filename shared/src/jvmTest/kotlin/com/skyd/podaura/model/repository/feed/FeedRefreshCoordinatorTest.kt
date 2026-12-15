package com.skyd.podaura.model.repository.feed

import com.skyd.podaura.model.repository.article.ArticleRepository.RefreshFeedsException
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okio.ByteString.Companion.encodeUtf8

class FeedRefreshCoordinatorTest {
    @Test
    fun narrowerWaiterKeepsEarlierFailuresForEveryOverlappingRequest() = runTest {
        val all = listOf("normal", "muted", "added")
        val coordinator = FeedRefreshCoordinator { all }
        val release = CompletableDeferred<Unit>()
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            assertFailsWith<RefreshFeedsException> {
                coordinator.run(feedUrls = { listOf("normal", "muted") }) {
                    release.await()
                    throw RefreshFeedsException.forFeeds(listOf("muted"))
                }
            }
        }
        var added = emptyList<String>()
        val second = async(start = CoroutineStart.UNDISPATCHED) {
            coordinator.run(feedUrls = { listOf("normal", "added") }) { added = it }
        }
        val third = async(start = CoroutineStart.UNDISPATCHED) {
            assertFailsWith<RefreshFeedsException> {
                coordinator.run(feedUrls = { all }) { error("Duplicate refresh: $it") }
            }
        }
        release.complete(Unit)
        assertEquals(listOf("muted"), first.await().failedUrls)
        assertTrue(second.await())
        assertEquals(listOf("added"), added)
        assertEquals(listOf("muted"), third.await().failedUrls)
        var later = emptyList<String>()
        coordinator.run(feedUrls = { all }) { later = it }
        assertEquals(all, later)
    }

    @Test
    fun otherWindowOnlyFetchesMissingFeedsAndInheritsOverlappingFailures() = runBlocking {
        val directory = createTempDirectory("refresh").toFile()
        val waiting = CompletableDeferred<Unit>()
        val lock = Mutex()
        val storage = FeedRefreshStorage(directory.path) {
            if (!lock.tryLock()) {
                waiting.complete(Unit)
                lock.lock()
            }
            AutoCloseable { lock.unlock() }
        }
        try {
            val file = directory.resolve("refresh.json").apply { writeText("{") }
            val url = "https://example.org/private?token=secret"
            var subscriptions = listOf(url, "muted")
            val scheduled = FeedRefreshCoordinator(storage) { subscriptions }
            val articles = FeedRefreshCoordinator(storage) { subscriptions }
            val started = CompletableDeferred<Unit>()
            withTimeout(10_000) {
                val first = async {
                    assertFailsWith<RefreshFeedsException> {
                        scheduled.run(feedUrls = { listOf(url) }) {
                            started.complete(Unit)
                            waiting.await()
                            throw RefreshFeedsException.forFeeds(it)
                        }
                    }
                }
                started.await()
                var requested = emptyList<String>()
                val failure = assertFailsWith<RefreshFeedsException> {
                    articles.run(feedUrls = { listOf(url, "muted") }) { requested = it }
                }
                assertEquals(listOf("muted"), requested)
                assertEquals(listOf(url), first.await().failedUrls)
                assertEquals(listOf(url), failure.failedUrls)
                assertFalse("secret" in file.readText())
                assertTrue(scheduled.run(feedUrls = { listOf(url) }) { requested = it })
                assertEquals(listOf(url), requested)
                val mutedKey = "muted".encodeUtf8().sha256().hex()
                assertTrue(mutedKey in file.readText())
                subscriptions = listOf(url)
                scheduled.run(feedUrls = { subscriptions }) { assertEquals(subscriptions, it) }
                assertFalse(mutedKey in file.readText())
                subscriptions = emptyList()
                scheduled.run(feedUrls = { subscriptions }) { error("Nothing left to refresh") }
                assertFalse(url.encodeUtf8().sha256().hex() in file.readText())
            }
        } finally {
            directory.deleteRecursively()
        }
    }
}
