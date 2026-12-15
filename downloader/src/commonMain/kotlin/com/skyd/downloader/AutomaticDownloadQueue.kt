package com.skyd.downloader

import com.skyd.downloader.db.DownloadDao
import com.skyd.downloader.download.DownloadConstraints
import com.skyd.downloader.download.DownloadManager
import com.skyd.downloader.download.cleanCompletedDownloadFiles
import com.skyd.downloader.download.scheduleIfReady
import com.skyd.downloader.util.FileUtil
import com.skyd.fundation.ext.currentTimeMillis
import kotlinx.coroutines.flow.Flow
import kotlin.time.Clock
import kotlin.uuid.Uuid

/** Downloader serializes queue changes with manual and batch download commands. */
internal class AutomaticDownloadQueue(
    private val dao: DownloadDao,
    private val manager: DownloadManager,
) {
    suspend fun enqueue(
        url: String,
        path: String,
        metadata: String,
        constraints: DownloadConstraints,
    ): String {
        val target = DownloadTarget.resolve(url = url, path = path, fileName = null)
        // Never restart, replace or take ownership of a user's download.
        target.findSource(dao)?.let { return it.id }
        val owner = dao.findByDestination(path = path, fileName = target.fileName)
        if (owner?.url == url) return owner.id
        val name = if (owner != null || FileUtil.finalFileExists(path, target.fileName)) {
            dao.availableBatchFileName(target = target, reservedNames = emptySet())
        } else {
            target.fileName
        }
        val entity = target.copy(fileName = name).queuedEntity(
            now = Clock.currentTimeMillis(),
            attemptId = Uuid.random().toString(),
            metadata = metadata,
            constraints = constraints,
        ).copy(automatic = true, requireFileResponse = true, exclusiveTarget = true)
        dao.insert(entity)
        manager.scheduleIfReady(entity)
        return entity.id
    }

    suspend fun recover() {
        for (task in dao.findAllInStatuses(ACTIVE_DOWNLOAD_STATUS_NAMES)) {
            if (!task.automatic || task.status == Status.Queued.name) continue
            dao.markInterruptedQueued(
                id = task.id,
                attemptId = task.attemptId,
                updatedTime = Clock.currentTimeMillis(),
            )
        }
        cleanCompletedDownloadFiles(dao = dao, automaticOnly = true)
    }

    suspend fun process(allowed: (DownloadConstraints) -> Boolean): Boolean {
        val now = Clock.currentTimeMillis()
        var runnable = false
        for (task in dao.findAllInStatuses(ACTIVE_DOWNLOAD_STATUS_NAMES)) {
            if (!task.automatic) continue
            val constraints = DownloadConstraints(
                requireUnmetered = task.requireUnmetered,
                requiresCharging = task.requiresCharging,
                requiresBatteryNotLow = task.requiresBatteryNotLow,
            )
            if (task.nextAttemptAt > now || !allowed(constraints)) {
                manager.cancel(task.id)
            } else {
                runnable = true
                if (task.status == Status.Queued.name) manager.schedule(task)
            }
        }
        return runnable
    }

    fun hasActive(): Flow<Boolean> = dao.hasActiveAutomatic(ACTIVE_DOWNLOAD_STATUS_NAMES)
}
