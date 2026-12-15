package com.skyd.podaura.model.worker.rsssync.desktop

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.core.edit
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.skyd.downloader.Downloader
import com.skyd.downloader.Status
import com.skyd.downloader.db.DownloadDatabase
import com.skyd.downloader.db.instance
import com.skyd.downloader.download.DownloadConstraints
import com.skyd.podaura.DesktopSession
import com.skyd.podaura.di.initKoin
import com.skyd.podaura.model.bean.download.autorule.AutoDownloadRuleBean
import com.skyd.podaura.model.bean.feed.FeedBean
import com.skyd.podaura.model.db.AppDatabase
import com.skyd.podaura.model.db.SearchDomainDatabase
import com.skyd.podaura.model.db.dao.FeedDao
import com.skyd.podaura.model.db.instance
import com.skyd.podaura.model.preference.createDataStore
import com.skyd.podaura.model.preference.data.medialib.MediaLibLocationPreference
import com.skyd.podaura.model.preference.dataStoreFileName
import com.skyd.podaura.model.preference.rss.RssSyncFrequencyPreference
import com.skyd.podaura.model.repository.article.ArticleRepository
import com.skyd.podaura.model.repository.feed.FeedRefreshStorage
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okio.FileSystem
import okio.Path.Companion.toPath
import org.koin.core.context.stopKoin
import org.koin.mp.KoinPlatform

class DesktopSyncIntegrationTest {
    @Test
    fun desktopSessionReleasesOwnershipAfterStartupFailureAndEarlyShutdown() = runBlocking {
        val root = createTempDirectory("desktop-session").toFile()
        val locks = mutableSetOf<String>()
        val host = object : DesktopSyncHost by JvmSyncHost {
            override val dataStoreDirectory = root.path
            override fun canClaim() = true
            override fun tryLock(name: String): AutoCloseable? {
                if (!locks.add(name)) return null
                return AutoCloseable { locks.remove(name) }
            }
        }
        try {
            assertFailsWith<IllegalStateException> {
                DesktopSession.open(host) { error("Failed to install app modules") }
            }
            assertTrue(locks.isEmpty())
            assertNull(KoinPlatform.getKoinOrNull())

            val session = DesktopSession.open(host) {}
            try {
                val storage = KoinPlatform.getKoin().getOrNull<FeedRefreshStorage>()
                if (supportsDesktopSync) {
                    assertNotNull(storage).lock().use {
                        assertEquals(setOf("worker", "refresh"), locks)
                    }
                } else {
                    assertNull(storage)
                    assertTrue(locks.isEmpty())
                }
                DesktopSession.runHeadless(host) { error("A background wake must not open a second session") }
            } finally {
                session.shutdown()
            }
            assertTrue(locks.isEmpty())
            assertNull(KoinPlatform.getKoinOrNull())
        } finally {
            stopKoin()
            root.deleteRecursively()
        }
    }

    @Test
    fun headlessSyncDownloadsWhenPowerReturnsEvenAfterSwitchingToManual() = runBlocking {
        if (!supportsDesktopSync) return@runBlocking
        val root = createTempDirectory("desktop-sync").toFile()
        val media = root.resolve("media").apply { mkdirs() }
        val articles = AppDatabase.instance(
            Room.databaseBuilder<AppDatabase>(root.resolve("articles.db").path).setDriver(BundledSQLiteDriver())
        )
        val domains = SearchDomainDatabase.instance(
            Room.databaseBuilder<SearchDomainDatabase>(root.resolve("domains.db").path).setDriver(BundledSQLiteDriver())
        )
        val downloads = DownloadDatabase.instance(
            Room.databaseBuilder<DownloadDatabase>(root.resolve("downloads.db").path).setDriver(BundledSQLiteDriver())
        )
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val url = "http://127.0.0.1:${server.address.port}"
        val feed = "$url/rss"
        val xml = """
            <rss version="2.0"><channel><title>Podcast</title><link>$url</link>
            <description>Test</description><item><title>New</title><guid>one</guid>
            <link>$url/latest</link>
            <enclosure url="$url/image.png" type="image/png" length="40"/>
            <enclosure url="$url/episode.mp3" type="audio/mpeg" length="5"/>
            <enclosure url="$url/another.mp3" type="audio/mpeg" length="5"/>
            </item></channel></rss>
        """.trimIndent()
        val firstRequest = AtomicReference<DesktopSyncHistory>()
        val requests = ConcurrentHashMap<String, AtomicInteger>()
        server.createContext("/") { exchange ->
            exchange.use {
                val path = it.requestURI.path
                if (path == "/rss" && firstRequest.get() == null) {
                    firstRequest.compareAndSet(null, runBlocking { DesktopSyncHistory.read(root.path) })
                }
                requests.computeIfAbsent(path) { AtomicInteger() }.incrementAndGet()
                val (type, body) = when (path) {
                    "/rss", "/muted" -> "application/rss+xml" to xml
                    "/episode.mp3", "/resumed.mp3" -> "audio/mpeg" to "audio"
                    else -> {
                        it.sendResponseHeaders(404, -1)
                        return@use
                    }
                }
                it.responseHeaders.add("Content-Type", type)
                it.sendResponseHeaders(200, body.length.toLong())
                it.responseBody.write(body.encodeToByteArray())
            }
        }
        server.start()
        val store = createDataStore { root.resolve(dataStoreFileName).path }
        val koin = initKoin().koin
        try {
            koin.declare(articles)
            koin.declare(domains)
            koin.declare(downloads)
            koin.declare<DataStore<Preferences>>(store)
            val downloader = koin.get<Downloader>()
            store.edit {
                it[checkNotNull(MediaLibLocationPreference.key)] = media.path
                it[RssSyncFrequencyPreference.key] = RssSyncFrequencyPreference.EVERY_15_MINUTE
            }
            articles.feedDao().setFeed(FeedBean(url = feed))
            articles.feedDao().updateFeedNotificationsEnabled(feed, false)
            articles.feedDao().setFeed(FeedBean(url = "$url/muted", mute = true))
            articles.autoDownloadRuleDao().upsert(
                AutoDownloadRuleBean(
                    feedUrl = feed,
                    requireWifi = true,
                    requireCharging = true,
                    requireBatteryNotLow = true,
                    enabled = true,
                    maxDownloadCount = 0,
                    filterPattern = null,
                )
            )

            val registrations = CopyOnWriteArrayList<Boolean>()
            val claims = AtomicInteger()
            val permissionGranted = AtomicBoolean()
            val updatedSchedule = CompletableDeferred<Unit>()
            val installed = AtomicBoolean(true)
            val nextWorker = AtomicReference<CompletableDeferred<Unit>>()
            val host = object : DesktopSyncHost {
                var power = false
                val conditionChecks = AtomicInteger()
                val locks = ConcurrentHashMap.newKeySet<String>()
                override fun tryLock(name: String): AutoCloseable? {
                    if (!locks.add(name)) return null
                    if (name == "worker") nextWorker.getAndSet(null)?.complete(Unit)
                    return AutoCloseable { locks.remove(name) }
                }

                override val dataStoreDirectory = root.path
                override fun canClaim() = installed.get()
                override fun configure(schedule: DesktopWakeSchedule, claim: Boolean): SyncRegistration {
                    if (claim) claims.incrementAndGet()
                    val enabled = schedule.enabled
                    registrations += enabled
                    if (enabled && !permissionGranted.get()) return SyncRegistration.Disabled
                    if (schedule.intervalMinutes == 30) updatedSchedule.complete(Unit)
                    return SyncRegistration.Available
                }

                override fun conditions(): DesktopConditions {
                    conditionChecks.incrementAndGet()
                    return DesktopConditions(
                        connected = true,
                        unmetered = true,
                        onExternalPower = power,
                        batteryPercent = 80,
                    )
                }
            }
            koin.declare(FeedRefreshStorage(root.path) { host.awaitLock("refresh") })
            suspend fun wake() = withTimeout(20_000) {
                assertNotNull(DesktopSync.acquire(host = host, background = true)).use { it.runBackground() }
                assertTrue(host.locks.isEmpty())
            }
            // A failure before the first request leaves the same slot due for the next wake.
            val feedDao = articles.feedDao()
            val nextFeedRead = AtomicReference<suspend () -> Unit>()
            nextFeedRead.set { error("Feed list unavailable") }
            koin.declare<FeedDao>(object : FeedDao by feedDao {
                override suspend fun getAllUnmutedFeedUrl(): List<String> {
                    nextFeedRead.getAndSet(null)?.invoke()
                    return feedDao.getAllUnmutedFeedUrl()
                }
            })
            wake()
            assertNull(nextFeedRead.get())
            assertTrue("/rss" !in requests.keys)
            assertEquals(DesktopSyncHistory(), DesktopSyncHistory.read(root.path))
            wake()
            val recorded = DesktopSyncHistory.read(root.path)
            assertEquals(DesktopSyncHistory(lastStartingFeed = feed), firstRequest.get())
            assertNotNull(recorded.lastRun)
            assertEquals(feed, recorded.lastStartingFeed)
            assertTrue(root.resolve("refresh.json").isFile)
            val queued = downloader.getAllDownloads().single()
            assertEquals(Status.Queued.name, queued.status)
            assertEquals("$url/episode.mp3", queued.url)
            assertTrue(queued.automatic && queued.requiresCharging)
            assertTrue("/episode.mp3" !in requests.keys && "/muted" !in requests.keys)
            val initialCount = requests.getValue("/rss").get()
            wake()
            assertEquals(initialCount, requests.getValue("/rss").get())
            // Another window switches to manual while this process still caches the enabled plan.
            val file = root.resolve(dataStoreFileName).resolve(dataStoreFileName)
            val manual = store.data.first().toMutablePreferences()
            manual[RssSyncFrequencyPreference.key] = RssSyncFrequencyPreference.MANUAL
            FileSystem.SYSTEM.write(file.path.toPath()) { PreferencesSerializer.writeTo(manual, this) }
            val settings = file.readBytes()
            recorded.copy(lastRun = 0).save(root.path)
            assertContentEquals(settings, file.readBytes())
            articles.autoDownloadRuleDao().deleteByFeedUrl(feed)
            wake()
            assertEquals(null, DesktopSyncHistory.read(root.path).lastRun)
            assertContentEquals(settings, file.readBytes())
            assertEquals(initialCount, requests.getValue("/rss").get())
            assertTrue(registrations.isNotEmpty() && registrations.all { it })
            store.edit { it[RssSyncFrequencyPreference.key] = RssSyncFrequencyPreference.MANUAL }
            host.power = true
            wake()
            val done = downloader.getAllDownloads().single()
            assertEquals(Status.Success.name, done.status)
            assertTrue(done.completionHandled)
            assertEquals("audio", File(done.path, done.fileName).readText())
            assertEquals(1, requests.getValue("/episode.mp3").get())
            assertEquals(initialCount, requests.getValue("/rss").get())
            assertEquals(false, registrations.last())

            // Permission changes outside PodAura. No downloads or preference changes wake the scheduler.
            recorded.save(root.path)
            store.edit { it[RssSyncFrequencyPreference.key] = RssSyncFrequencyPreference.EVERY_15_MINUTE }
            val denied = CompletableDeferred<DesktopWakeSchedule>()
            var restored: DesktopWakeSchedule? = null
            val restricted = object : DesktopSyncHost by host {
                override fun configure(schedule: DesktopWakeSchedule, claim: Boolean): SyncRegistration {
                    if (denied.complete(schedule)) return SyncRegistration.Disabled
                    restored = schedule
                    return SyncRegistration.Available
                }
            }
            withTimeout(5_000) {
                val scheduler = DesktopSyncScheduler(host = restricted, background = false, claim = false)
                val running = launch { scheduler.run() }
                val plan = denied.await()
                assertEquals(15, plan.intervalMinutes)
                running.cancelAndJoin()
                assertEquals(plan, restored)
            }

            // Re-enable sync while the cancelled refresh is still cleaning up.
            recorded.copy(lastRun = 0).save(root.path)
            var checksAtCancellation = 0
            nextFeedRead.set {
                try {
                    store.edit { it[RssSyncFrequencyPreference.key] = RssSyncFrequencyPreference.MANUAL }
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) {
                        checksAtCancellation = host.conditionChecks.get()
                        store.edit { it[RssSyncFrequencyPreference.key] = RssSyncFrequencyPreference.EVERY_1_DAY }
                    }
                }
            }
            wake()
            assertNull(nextFeedRead.get())
            assertEquals(
                expected = checksAtCancellation,
                actual = host.conditionChecks.get(),
                message = "Cancelled wake must end without polling again",
            )
            assertNull(DesktopSyncHistory.read(root.path).lastRun)
            assertEquals(initialCount, requests.getValue("/rss").get())
            registrations.clear()

            // System denial must not suppress a foreground refresh or allow a parallel wake.
            store.edit { it[RssSyncFrequencyPreference.key] = RssSyncFrequencyPreference.EVERY_15_MINUTE }
            val foreground = assertNotNull(DesktopSync.acquire(host = host, background = false))
            foreground.start()
            try {
                withTimeout(10_000) {
                    while (requests.getValue("/rss").get() == initialCount) delay(20)
                    assertTrue(registrations.first())
                    assertEquals(null, DesktopSync.acquire(host = host, background = true))
                    permissionGranted.set(true)
                    store.edit {
                        it[RssSyncFrequencyPreference.key] = RssSyncFrequencyPreference.EVERY_30_MINUTE
                    }
                    updatedSchedule.await()
                    installed.set(false)
                    assertNotNull(DesktopSync.acquire(host = host, background = false)).use {
                        assertTrue("worker" in host.locks)
                        assertTrue("interactive" !in host.locks)
                    }
                    installed.set(true)
                    // Simulate a normal handoff and a new automatic request in the older window.
                    assertNotNull(DesktopSync.acquire(host = host, background = false)).use {
                        store.edit { prefs -> prefs[RssSyncFrequencyPreference.key] = RssSyncFrequencyPreference.MANUAL }
                    }
                    val id = downloader.enqueueAutomatic(
                        url = "$url/resumed.mp3",
                        path = media.path,
                        metadata = "resumed",
                        constraints = DownloadConstraints(requiresCharging = true),
                    )
                    downloader.observeDownloads().first { tasks ->
                        tasks.any { it.id == id && it.status == Status.Success.name && it.publicationDigest == null }
                    }
                    while (registrations.last() != false) delay(20)
                    assertEquals(1, requests.getValue("/resumed.mp3").get())
                    assertEquals(1, claims.get())
                }
            } finally {
                foreground.stop()
                foreground.close()
            }
            assertEquals(false, registrations.last())
            assertTrue("/muted" !in requests.keys)
            koin.get<ArticleRepository>().refreshArticles(
                feedUrls = emptyList(),
                groupIds = emptyList(),
                articleIds = emptyList(),
            ).collect()
            // Each refresh fetches both the feed and its icon.
            assertEquals(initialCount, requests.getValue("/muted").get())

            // The newer owner exits in manual mode. The old window queues a transfer
            // and quits just as it reacquires the worker lease.
            installed.set(false)
            host.power = false
            val owner = assertNotNull(DesktopSync.acquire(host = host, background = false))
            val standby = assertNotNull(DesktopSync.acquire(host = host, background = false))
            owner.close()
            downloader.enqueueAutomatic(
                url = "$url/waiting.mp3",
                path = media.path,
                metadata = "waiting",
                constraints = DownloadConstraints(requiresCharging = true),
            )
            val acquired = CompletableDeferred<Unit>()
            nextWorker.set(acquired)
            standby.start()
            withTimeout(5_000) { acquired.await() }
            standby.stop()
            standby.close()
            assertTrue(registrations.last())
            assertEquals(1, claims.get())
            assertTrue("/waiting.mp3" !in requests.keys)
            assertTrue(host.locks.isEmpty())
        } finally {
            server.stop(0)
            stopKoin()
            articles.close()
            domains.close()
            downloads.close()
            root.deleteRecursively()
        }
    }
}
