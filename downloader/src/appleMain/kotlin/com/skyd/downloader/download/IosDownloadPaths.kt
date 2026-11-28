package com.skyd.downloader.download

import com.skyd.downloader.db.DownloadDao
import com.skyd.fundation.ext.iosContainerRelativePath

// iOS can relocate the app container during an update.
internal suspend fun relocateIosDownloadPaths(
    dao: DownloadDao,
    documentsPath: String,
    applicationSupportPath: String,
) {
    dao.getAllEntity().forEach { download ->
        val relative = iosContainerRelativePath(download.path) ?: return@forEach
        val path = when {
            relative == "Documents" || relative.startsWith("Documents/") ->
                documentsPath.trimEnd('/') + relative.removePrefix("Documents")

            relative == "Library/Application Support" || relative.startsWith("Library/Application Support/") ->
                applicationSupportPath.trimEnd('/') + relative.removePrefix("Library/Application Support")

            else -> return@forEach
        }
        if (path != download.path) dao.relocatePath(download.id, download.path, path)
    }
}
