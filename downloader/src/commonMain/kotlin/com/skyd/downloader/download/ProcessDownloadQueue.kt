package com.skyd.downloader.download

import com.skyd.downloader.ACTIVE_DOWNLOAD_STATUS_NAMES
import com.skyd.downloader.Status
import com.skyd.downloader.db.DownloadDao
import com.skyd.downloader.db.DownloadEntity
import com.skyd.fundation.ext.currentTimeMillis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds

internal class ProcessDownloadQueue(
    private val downloadDao: DownloadDao,
    private val executor: DownloadExecutor,
) {
    private class WorkItem(val id: String, val attemptId: String, val automatic: Boolean)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val channel = Channel<WorkItem>(Channel.UNLIMITED)
    private val mutex = Mutex()

    // A cancelled item can still be in the channel when conditions recover. Match the
    // specific submission by identity, even when reusing the same persisted attempt.
    private val scheduled = mutableMapOf<String, WorkItem>()
    private val activeJobs = mutableMapOf<String, Job>()

    init {
        repeat(MAX_CONCURRENT_DOWNLOADS) {
            scope.launch {
                for (item in channel) execute(item)
            }
        }
    }

    suspend fun schedule(entity: DownloadEntity) {
        val item = WorkItem(
            id = entity.id,
            attemptId = entity.attemptId,
            automatic = entity.automatic
        )
        mutex.withLock {
            if (scheduled[item.id]?.attemptId == item.attemptId) return
            scheduled[item.id] = item
            channel.trySend(item).getOrThrow()
        }
    }

    suspend fun cancel(id: String) {
        val (item, job) = mutex.withLock {
            val item = scheduled.remove(id) ?: return
            item to activeJobs.remove(id)
        }
        if (job == null) return
        job.cancelAndJoin()
        if (item.automatic) {
            // Cancellation can race with the database committing the Started transition.
            downloadDao.markInterruptedQueued(
                id = id,
                attemptId = item.attemptId,
                updatedTime = Clock.currentTimeMillis(),
            )
        }
    }

    suspend fun reconcile() {
        val interrupted = downloadDao.findAllInStatuses(
            ACTIVE_DOWNLOAD_STATUS_NAMES
        )
        for (entity in interrupted) {
            // The desktop scheduler recovers automatic transfers once it has checked conditions.
            if (entity.automatic) continue
            if (mutex.withLock { scheduled[entity.id]?.attemptId == entity.attemptId }) continue
            if (entity.resumeInterruptedAtStartup) {
                if (entity.status != Status.Queued.name && downloadDao.markInterruptedQueued(
                        id = entity.id,
                        attemptId = entity.attemptId,
                        updatedTime = Clock.currentTimeMillis(),
                    ) == 0
                ) {
                    continue
                }
                schedule(entity)
            } else {
                downloadDao.pauseActive(id = entity.id, attemptId = entity.attemptId)
            }
        }
    }

    private suspend fun execute(item: WorkItem) {
        var result: DownloadExecutionResult? = null
        val job = scope.launch(start = CoroutineStart.LAZY) {
            result = executor.execute(item.id, item.attemptId)
        }
        val accepted = mutex.withLock {
            if (scheduled[item.id] !== item) {
                false
            } else {
                activeJobs[item.id] = job
                true
            }
        }
        if (!accepted) {
            job.cancel()
            return
        }
        job.start()
        job.join()
        val retryDelay = mutex.withLock {
            val retry = result as? DownloadExecutionResult.Retry
            if (activeJobs[item.id] === job) activeJobs.remove(item.id)
            if (scheduled[item.id] !== item) return
            // Automatic retries are governed by persisted nextAttemptAt and current conditions.
            if (item.automatic || retry == null) {
                scheduled.remove(item.id)
                return
            }
            retry.delayMillis.milliseconds
        }
        scope.launch {
            delay(retryDelay)
            if (mutex.withLock { scheduled[item.id] === item }) channel.send(item)
        }
    }

    companion object {
        private const val MAX_CONCURRENT_DOWNLOADS = 3
    }
}
