package com.skyd.downloader.download

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.skyd.downloader.Status
import com.skyd.downloader.db.DownloadDatabase
import com.skyd.downloader.db.DownloadEntity
import com.skyd.downloader.db.instance
import com.skyd.downloader.util.FileUtil
import com.skyd.downloader.util.publishPartWithoutReplacement
import com.skyd.downloader.util.shareFileIdentity
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.createDirectories
import io.github.vinceglb.filekit.delete
import io.github.vinceglb.filekit.exists
import io.github.vinceglb.filekit.name
import io.github.vinceglb.filekit.path
import io.github.vinceglb.filekit.writeString
import kotlinx.coroutines.test.runTest
import platform.Foundation.NSTemporaryDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class IosDownloadPathsTest {
    @Test
    fun atomicPublicationKeepsAStagingLinkAndRejectsAnIdenticalCopy() = runTest {
        val directory = PlatformFile(NSTemporaryDirectory() + "apple-download-publication-${Uuid.random()}")
            .apply { createDirectories() }
        try {
            val staged = PlatformFile(directory, "task.part").apply { writeString("download") }
            val final = PlatformFile(directory, "episode.mp3").apply { writeString("download") }
            assertFalse(publishPartWithoutReplacement(part = staged, target = final))
            assertFalse(shareFileIdentity(part = staged, target = final))
            final.delete()
            assertTrue(publishPartWithoutReplacement(part = staged, target = final))
            assertTrue(shareFileIdentity(part = staged, target = final))
            staged.delete()
            assertTrue(final.exists())
        } finally {
            directory.delete(recursively = true)
        }
    }

    @Test
    fun relocatedDownloadsFindTheSameFilesAsTheMediaLibrary() = runTest {
        val directory = PlatformFile(NSTemporaryDirectory() + "ios-download-relocation-${Uuid.random()}")
            .apply { createDirectories() }
        val documents = PlatformFile(directory, "Documents").apply { createDirectories() }
        val support = PlatformFile(directory, "Library/Application Support")
        val feed = PlatformFile(documents, "播客 feed").apply { createDirectories() }
        val media = PlatformFile(feed, "episode 01.mp3").apply { writeString("local media") }
        val database = DownloadDatabase.instance(
            Room.databaseBuilder<DownloadDatabase>(name = PlatformFile(directory, "downloads.db").path)
                .setDriver(BundledSQLiteDriver())
        )
        try {
            val dao = database.downloadDao()
            val oldDocuments = "/private/var/mobile/Containers/Data/Application/" +
                    "00000000-0000-0000-0000-000000000001/Documents"
            val completed = DownloadEntity(
                id = "completed",
                path = "$oldDocuments/${feed.name}",
                fileName = media.name,
                status = Status.Success.name,
                downloadedBytes = 100,
                metadata = "article metadata",
            )
            val missing = completed.copy(id = "missing", fileName = "missing.mp3")
            val paused = completed.copy(id = "paused", status = Status.Paused.name)
            val simulator = completed.copy(
                id = "simulator",
                path = completed.path.replace(
                    "/private/var/mobile",
                    "/Users/test/Library/Developer/CoreSimulator/Devices/" +
                            "00000000-0000-0000-0000-000000000002/data",
                ),
            )
            val external = completed.copy(id = "external", path = "/external/Documents/feed")
            val sibling = completed.copy(id = "sibling", path = "${oldDocuments}Backup/feed")
            val debug = completed.copy(
                id = "debug",
                path = oldDocuments.removeSuffix("Documents") + "Library/Application Support/app/Video-debug/feed",
            )
            listOf(completed, missing, paused, simulator, external, sibling, debug).forEach { dao.insert(it) }

            assertTrue(media.exists()) // The media library scans the current Documents directory.
            assertFalse(FileUtil.finalFileExists(completed.path, completed.fileName))

            relocateIosDownloadPaths(dao = dao, documentsPath = documents.path, applicationSupportPath = support.path)

            assertEquals(completed.copy(path = feed.path), dao.find(completed.id))
            assertTrue(FileUtil.finalFileExists(dao.find(completed.id)!!.path, completed.fileName))
            assertFalse(FileUtil.finalFileExists(dao.find(missing.id)!!.path, missing.fileName))
            assertEquals(paused.copy(path = feed.path), dao.find(paused.id))
            assertEquals(simulator.copy(path = feed.path), dao.find(simulator.id))
            assertEquals(debug.copy(path = "${support.path}/app/Video-debug/feed"), dao.find(debug.id))
            assertEquals(external, dao.find(external.id))
            assertEquals(sibling, dao.find(sibling.id))

            relocateIosDownloadPaths(dao = dao, documentsPath = documents.path, applicationSupportPath = support.path)
            assertEquals(completed.copy(path = feed.path), dao.find(completed.id))
        } finally {
            database.close()
            directory.delete(recursively = true)
        }
    }
}
