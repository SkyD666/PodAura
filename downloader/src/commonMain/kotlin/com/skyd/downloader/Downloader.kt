package com.skyd.downloader

import androidx.room3.withWriteTransaction
import com.skyd.downloader.db.DownloadDatabase
import com.skyd.downloader.db.DownloadEntity
import com.skyd.downloader.download.DownloadConstraints
import com.skyd.downloader.download.DownloadManager
import com.skyd.downloader.download.cleanCompletedDownloadFiles
import com.skyd.downloader.download.downloadTaskFiles
import com.skyd.downloader.download.scheduleIfReady
import com.skyd.downloader.util.FileUtil
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlin.uuid.Uuid

/** A reused task keeps its ID. Only a newly scheduled attempt counts as queued. */
data class DownloadEnqueueResult(val id: String, val queued: Boolean)

class Downloader internal constructor(
    private val database: DownloadDatabase,
    private val downloadManager: DownloadManager,
) {
    private val downloadDao = database.downloadDao()
    private val commandMutex = Mutex()
    private val batches =
        DownloadBatchQueue(database = database, schedule = downloadManager::schedule)
    private val automaticQueue =
        AutomaticDownloadQueue(dao = downloadDao, manager = downloadManager)

    suspend fun download(
        url: String,
        path: String,
        fileName: String? = null,
        metadata: String? = null,
        constraints: DownloadConstraints = DownloadConstraints(),
    ): String = enqueueManual(
        url = url,
        path = path,
        fileName = fileName,
        metadata = metadata,
        constraints = constraints,
    ).id

    suspend fun enqueueManual(
        url: String,
        path: String,
        fileName: String? = null,
        metadata: String? = null,
        constraints: DownloadConstraints = DownloadConstraints(),
    ): DownloadEnqueueResult = commandMutex.withLock {
        val target = DownloadTarget.resolve(url = url, path = path, fileName = fileName)
        val attemptId = Uuid.random().toString()
        currentCoroutineContext().ensureActive()
        // Once committed, the replacement attempt must be scheduled even if the UI closes.
        withContext(NonCancellable) {
            // The worker can mark a queued task Started independently of commandMutex.
            val entity = database.withWriteTransaction {
                prepareManualTask(
                    target = target,
                    metadata = metadata,
                    constraints = constraints,
                    attemptId = attemptId,
                )
            }
            val queued = entity.attemptId == attemptId
            if (queued) downloadManager.schedule(entity)
            DownloadEnqueueResult(id = entity.id, queued = queued)
        }
    }

    private suspend fun prepareManualTask(
        target: DownloadTarget,
        metadata: String?,
        constraints: DownloadConstraints,
        attemptId: String,
    ): DownloadEntity {
        val source = target.findSource(downloadDao)
        val owner = if (source == null) {
            downloadDao.findByDestination(target.path, target.fileName)
        } else {
            null
        }
        val existing = source ?: owner?.takeIf { it.url == target.url }
        if (existing != null) {
            val queuedAutomatic = existing.automatic && existing.status == Status.Queued.name
            if (!queuedAutomatic && existing.status.isActiveDownloadStatus()) return existing
            if (existing.status == Status.Success.name &&
                FileUtil.finalFileExists(existing.path, existing.fileName)
            ) {
                return existing
            }
        }

        val now = now()
        return existing?.copy(
            status = Status.Queued.name,
            // A matching destination can belong to an earlier, unnamed request for this URL.
            requestedFileName = target.requestedFileName.ifEmpty { existing.requestedFileName },
            fileNameResolved = existing.fileNameResolved || target.requestedFileName.isNotEmpty(),
            timeQueued = now,
            updatedTime = now,
            attemptId = attemptId,
            autoRetryCount = 0,
            nextAttemptAt = 0,
            speedInBytePerMs = 0f,
            failureReason = "",
            failureCode = "",
            metadata = metadata ?: existing.metadata,
            requireUnmetered = constraints.requireUnmetered,
            requiresCharging = constraints.requiresCharging,
            requiresBatteryNotLow = constraints.requiresBatteryNotLow,
            // A fresh manual request takes over the task. Keep its protected staging file.
            automatic = false,
            exclusiveTarget = existing.exclusiveTargetOnRestart,
            requireFileResponse = existing.batchId == null && existing.requireFileResponse,
            completionHandled = false,
        )?.also { downloadDao.update(it) }
            ?: target.forNewDownload(dao = downloadDao, destinationOwner = owner).queuedEntity(
                now = now,
                attemptId = attemptId,
                metadata = metadata,
                constraints = constraints,
            ).also { downloadDao.insert(it) }
    }

    /** Android enforces constraints through WorkManager. Desktop waits for the next host check. */
    suspend fun enqueueAutomatic(
        url: String,
        path: String,
        metadata: String,
        constraints: DownloadConstraints,
    ): String = commandMutex.withLock {
        automaticQueue.enqueue(
            url = url,
            path = path,
            metadata = metadata,
            constraints = constraints,
        )
    }

    /** Called once after taking exclusive ownership of the desktop data directory. */
    suspend fun recoverAutomatic() = commandMutex.withLock { automaticQueue.recover() }

    /** Returns whether a worker has runnable work, separately from waiting for a later wake-up. */
    suspend fun processAutomatic(allowed: (DownloadConstraints) -> Boolean): Boolean =
        commandMutex.withLock { automaticQueue.process(allowed) }

    fun hasActiveAutomatic(): Flow<Boolean> = automaticQueue.hasActive()

    /** Each submission ID can be committed once. Follow-up submissions share the batch quota. */
    suspend fun enqueueBatch(
        batchId: String,
        submissionId: String,
        items: List<DownloadBatchItem>,
        failedKeys: Set<String> = emptySet(),
    ): DownloadBatchReceipt = commandMutex.withLock {
        batches.enqueue(
            batchId = batchId,
            submissionId = submissionId,
            items = items,
            failedKeys = failedKeys
        )
    }

    suspend fun getBatchReceipt(batchId: String, submissionId: String): DownloadBatchReceipt? =
        batches.receipt(batchId = batchId, submissionId = submissionId)

    fun observeDownloads(): Flow<List<DownloadEntity>> = downloadDao.getAllEntityFlow()

    fun observePendingCompletions(): Flow<List<DownloadEntity>> =
        downloadDao.observePendingCompletions()

    suspend fun getPendingCompletions(): List<DownloadEntity> =
        downloadDao.getPendingCompletions()

    suspend fun find(id: String): DownloadEntity? = downloadDao.find(id)

    suspend fun getAllDownloads(): List<DownloadEntity> = downloadDao.getAllEntity()

    suspend fun pause(id: String) = commandMutex.withLock {
        val entity = downloadDao.find(id) ?: return@withLock
        if (downloadDao.pauseActive(
                id = id,
                attemptId = entity.attemptId,
                updatedTime = now()
            ) > 0
        ) {
            downloadManager.cancel(id)
        }
    }

    suspend fun resume(id: String) = restart(id)

    suspend fun retry(id: String) = restart(id)

    suspend fun cancel(id: String) = commandMutex.withLock {
        if (downloadDao.find(id) == null) return@withLock
        downloadDao.markCancelled(id = id, updatedTime = now())
        downloadManager.cancel(id)
        val entity = downloadDao.find(id) ?: return@withLock
        downloadTaskFiles(entity = entity, dao = downloadDao).discardCancelled()
    }

    suspend fun delete(id: String, deleteFile: Boolean) = commandMutex.withLock {
        if (downloadDao.find(id) == null) return@withLock
        downloadManager.cancel(id)
        val entity = downloadDao.find(id) ?: return@withLock
        downloadTaskFiles(entity = entity, dao = downloadDao).delete(deleteFile)
        downloadDao.remove(id)
    }

    suspend fun markCompletionHandled(id: String) {
        downloadDao.markCompletionHandled(id, now())
    }

    suspend fun initialize() = commandMutex.withLock {
        downloadManager.reconcile()
        cleanCompletedDownloadFiles(downloadDao)
    }

    private suspend fun restart(id: String) = commandMutex.withLock {
        val entity = downloadDao.find(id) ?: return@withLock
        if (entity.status.isActiveDownloadStatus()) return@withLock
        val restarted = entity.copy(
            status = Status.Queued.name,
            exclusiveTarget = entity.exclusiveTargetOnRestart,
            attemptId = Uuid.random().toString(),
            autoRetryCount = 0,
            nextAttemptAt = 0,
            speedInBytePerMs = 0f,
            failureReason = "",
            failureCode = "",
            timeQueued = now(),
            updatedTime = now(),
        )
        downloadDao.update(restarted)
        downloadManager.scheduleIfReady(restarted)
    }

    // Older tasks only wrote a .part file after claiming their response name.
    // Keep that path for interrupted transfers, but allow unresolved tasks to retry safely.
    private val DownloadEntity.exclusiveTargetOnRestart: Boolean
        get() = exclusiveTarget || (!fileNameResolved && requestedFileName.isEmpty())

    private fun now(): Long = Clock.System.now().toEpochMilliseconds()
}
