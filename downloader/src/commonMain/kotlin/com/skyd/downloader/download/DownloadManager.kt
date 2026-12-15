package com.skyd.downloader.download

import com.skyd.downloader.db.DownloadEntity
import com.skyd.fundation.util.Platform
import com.skyd.fundation.util.platform

internal expect class DownloadManager() {
    suspend fun schedule(entity: DownloadEntity)
    suspend fun cancel(id: String)
    suspend fun reconcile()
}

// WorkManager can accept constrained work immediately. The desktop scheduler calls
// schedule() itself after checking the network and power requirements.
internal suspend fun DownloadManager.scheduleIfReady(entity: DownloadEntity) {
    if (!entity.automatic || platform == Platform.Android) schedule(entity)
}
