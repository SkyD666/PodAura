package com.skyd.downloader

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.skyd.downloader.db.DownloadDao
import com.skyd.downloader.db.DownloadDatabase
import com.skyd.downloader.db.DownloadEntity
import com.skyd.downloader.db.instance
import com.skyd.downloader.download.DownloadExecutor
import com.skyd.downloader.download.DownloadFailureCode
import com.skyd.downloader.download.DownloadManager
import com.skyd.downloader.download.DownloadTransferEngine
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ManualDownloadTest {
    @Test
    fun redirectedEpisodesKeepSeparateFilesAndOldConflictsCanRetry() = runTest {
        val engine = MockEngine { request ->
            if (request.url.host == "feed.example") {
                val episode = request.url.segments.last().substringBefore('.')
                respond(
                    content = "",
                    status = HttpStatusCode.TemporaryRedirect,
                    headers = headersOf(
                        HttpHeaders.Location,
                        "https://cdn.example/$episode/transcoded.mp3?token=abc",
                    ),
                )
            } else {
                respond(request.url.encodedPath)
            }
        }
        withDownloader(engine) { downloader, dao, path ->
            val first = downloader.download(url = "https://feed.example/one.mp3", path = path)
            assertEquals("transcoded.mp3", downloader.awaitSuccess(first).fileName)
            val url = "https://feed.example/two.mp3"
            val second = downloader.download(url = url, path = path)
            assertEquals("two.mp3", downloader.awaitSuccess(second).fileName)
            assertEquals(
                DownloadEnqueueResult(id = second, queued = false),
                downloader.enqueueManual(url = url, path = path),
            )

            val failed = DownloadEntity(
                id = "old-conflict",
                url = "https://feed.example/three.mp3",
                path = path,
                fileName = "three.mp3",
                fileNameResolved = false,
                status = Status.Failed.name,
                failureCode = DownloadFailureCode.DestinationConflict.name,
            )
            dao.insert(failed)
            downloader.retry(failed.id)
            assertEquals("three.mp3", downloader.awaitSuccess(failed.id).fileName)

            val extensionless = failed.copy(id = "old-link", url = "https://feed.example/four", fileName = "four")
            dao.insert(extensionless)
            val fourth = downloader.download(url = extensionless.url, path = path)
            assertEquals(extensionless.id, fourth)
            val name = downloader.awaitSuccess(fourth).fileName
            assertTrue(name.startsWith("transcoded-") && name.endsWith(".mp3"))
            assertEquals("/four/transcoded.mp3", File(path, name).readText())

            val longUrl = "https://feed.example/${"音".repeat(84)}.mp3"
            val longId = downloader.download(url = longUrl, path = path)
            val fallback = downloader.awaitSuccess(longId).fileName
            assertTrue(fallback.startsWith("transcoded-") && fallback.endsWith(".mp3"))
            assertEquals("/one/transcoded.mp3", File(path, "transcoded.mp3").readText())
            assertEquals("/two/transcoded.mp3", File(path, "two.mp3").readText())
            assertEquals("/three/transcoded.mp3", File(path, "three.mp3").readText())
        }
    }

    @Test
    fun explicitNameOverridesAnUnresolvedRequestForTheSameDestination() = runTest {
        val engine = MockEngine {
            respond(
                content = "new audio",
                headers = headersOf(HttpHeaders.ContentDisposition, "attachment; filename=transcoded.mp3"),
            )
        }
        withDownloader(engine) { downloader, dao, path ->
            val failed = DownloadEntity(
                id = "old-conflict",
                url = "https://example.com/four",
                path = path,
                fileName = "four",
                fileNameResolved = false,
                status = Status.Failed.name,
                failureCode = DownloadFailureCode.DestinationConflict.name,
            )
            dao.insert(failed)
            val kept = File(path, "transcoded.mp3").apply { writeText("original audio") }
            val id = downloader.download(url = failed.url, path = path, fileName = "four")
            assertEquals(failed.id, id)
            val completed = downloader.awaitSuccess(id)
            assertEquals("four", completed.requestedFileName)
            assertEquals("four", completed.fileName)
            assertEquals("new audio", File(path, "four").readText())
            assertEquals("original audio", kept.readText())
        }
    }

    @Test
    fun sameSourceNamesAvoidOtherTasksAndRetainedFilesWithoutRenamingExplicitTargets() = runTest {
        val engine = MockEngine { request -> respond(request.url.encodedPath) }
        withDownloader(engine) { downloader, _, path ->
            val first = downloader.download(url = "https://example.com/a/episode.mp3", path = path)
            val second = downloader.download(url = "https://example.com/b/episode.mp3", path = path)
            val firstName = downloader.awaitSuccess(first).fileName
            val secondName = downloader.awaitSuccess(second).fileName
            assertEquals("episode.mp3", firstName)
            assertNotEquals(firstName, secondName)
            assertTrue(secondName.endsWith(".mp3"))
            assertEquals("/a/episode.mp3", File(path, firstName).readText())
            assertEquals("/b/episode.mp3", File(path, secondName).readText())
            assertFailsWith<IllegalStateException> {
                downloader.download(url = "https://example.com/c", path = path, fileName = firstName)
            }

            downloader.delete(id = first, deleteFile = false)
            val third = downloader.download(url = "https://example.com/c/episode.mp3", path = path)
            val thirdName = downloader.awaitSuccess(third).fileName
            assertEquals("/c/episode.mp3", File(path, thirdName).readText())
            assertEquals("/a/episode.mp3", File(path, firstName).readText())
        }
    }

    @Test
    fun resolvedLegacyDownloadResumesFromItsOriginalPartFile() = runTest {
        val engine = MockEngine { request ->
            assertEquals("bytes=3-", request.headers[HttpHeaders.Range])
            respond(
                content = "def",
                status = HttpStatusCode.PartialContent,
                headers = headersOf(HttpHeaders.ContentRange, "bytes 3-5/6"),
            )
        }
        withDownloader(engine) { downloader, dao, path ->
            val paused = DownloadEntity(
                id = "paused",
                url = "https://example.com/episode.mp3",
                path = path,
                fileName = "resolved.mp3",
                status = Status.Paused.name,
                eTag = "\"audio\"",
                downloadedBytes = 3,
            )
            dao.insert(paused)
            File(path, "resolved.mp3.part").writeText("abc")
            downloader.resume(paused.id)
            val fileName = downloader.awaitSuccess(paused.id).fileName
            assertEquals("resolved.mp3", fileName)
            assertEquals("abcdef", File(path, fileName).readText())
        }
    }

    private suspend fun Downloader.awaitSuccess(id: String): DownloadEntity =
        withContext(Dispatchers.Default) {
            withTimeout(10_000) {
                observeDownloads().first { tasks ->
                    val task = tasks.single { it.id == id }
                    check(task.status != Status.Failed.name) { task.failureReason }
                    task.status == Status.Success.name && task.publicationDigest == null
                }.single { it.id == id }
            }
        }

    private suspend fun withDownloader(
        engine: MockEngine,
        block: suspend (Downloader, DownloadDao, String) -> Unit,
    ) {
        val directory = Files.createTempDirectory("manual-download").toFile()
        val client = HttpClient(engine) { followRedirects = false }
        val database = DownloadDatabase.instance(
            Room.databaseBuilder<DownloadDatabase>(name = File(directory, "downloads.db").absolutePath)
                .setDriver(BundledSQLiteDriver())
        )
        val dao = database.downloadDao()
        startKoin {
            modules(module {
                single { dao }
                single { DownloadExecutor(downloadDao = dao, transferEngine = DownloadTransferEngine(client)) }
            })
        }
        try {
            val downloader = Downloader(database = database, downloadManager = DownloadManager())
            block(downloader, dao, directory.absolutePath)
        } finally {
            stopKoin()
            client.close()
            engine.close()
            database.close()
            directory.deleteRecursively()
        }
    }
}
