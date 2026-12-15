package com.skyd.podaura.model.worker.rsssync.desktop

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import co.touchlab.kermit.Logger
import com.skyd.downloader.Downloader
import com.skyd.downloader.download.DownloadConstraints
import com.skyd.fundation.di.get
import com.skyd.podaura.ext.get
import com.skyd.podaura.model.preference.rss.RssSyncBatteryNotLowConstraintPreference
import com.skyd.podaura.model.preference.rss.RssSyncChargingConstraintPreference
import com.skyd.podaura.model.preference.rss.RssSyncFrequencyPreference
import com.skyd.podaura.model.preference.rss.RssSyncWifiConstraintPreference
import com.skyd.podaura.model.repository.article.ArticleRepository
import com.skyd.podaura.model.repository.download.DownloadManager
import com.skyd.podaura.model.repository.feed.FeedRepository
import com.skyd.podaura.model.worker.rsssync.rotateRssSyncFeeds
import com.skyd.podaura.ui.notification.ArticleUpdatedManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal data class DesktopSyncPlan(val frequency: Long, val constraints: DownloadConstraints) {
    val enabled get() = frequency > 0

    fun due(now: Long, lastRun: Long?): Boolean =
        enabled && (lastRun == null || lastRun > now || now - lastRun >= frequency)

    fun schedule(
        lastRun: Long?,
        pending: Boolean,
        now: Long,
        starting: Boolean = false,
    ): DesktopWakeSchedule {
        // A runnable first refresh can register the regular interval immediately.
        // Its final timestamp is only persisted once the refresh completes.
        val anchor = lastRun ?: now.takeIf { starting }
        val minutes =
            if (enabled && anchor != null) frequency.milliseconds.inWholeMinutes.toInt() else 0
        return DesktopWakeSchedule(
            intervalMinutes = minutes,
            nextRunMillis = if (enabled && anchor != null) anchor + frequency else 0L,
            retry = minutes != 15 && (pending || (!starting && due(now = now, lastRun = lastRun))),
        )
    }

    // Keep the original cadence even when launchd starts several seconds late. One run
    // covers every missed slot, including any that passed during a long refresh.
    fun completedSlot(now: Long, lastRun: Long?): Long {
        if (!enabled || lastRun == null || lastRun > now) return now
        return now - (now - lastRun) % frequency
    }
}

private fun Preferences.syncPlan() = DesktopSyncPlan(
    frequency = this[RssSyncFrequencyPreference],
    constraints = DownloadConstraints(
        requireUnmetered = this[RssSyncWifiConstraintPreference],
        requiresCharging = this[RssSyncChargingConstraintPreference],
        requiresBatteryNotLow = this[RssSyncBatteryNotLowConstraintPreference],
    ),
)

private const val TAG = "DesktopSync"
private val STORAGE_CHECK_INTERVAL = 30.seconds

/** Wake at the RSS cadence. Retry blocked work independently, including in manual mode. */
data class DesktopWakeSchedule(
    val intervalMinutes: Int,
    val nextRunMillis: Long,
    val retry: Boolean,
) {
    val enabled get() = intervalMinutes > 0 || retry
}

internal data class SyncInputs(
    val plan: DesktopSyncPlan,
    val pending: Boolean,
    val reloadAt: Long
) {
    fun nextCheckDelay(
        now: Long,
        lastRun: Long?,
        background: Boolean,
        refreshing: Boolean,
    ): Duration {
        val poll = when {
            background -> 1.seconds
            pending || refreshing -> 3.seconds
            else -> STORAGE_CHECK_INTERVAL
        }
        val nextRefresh = when {
            !plan.enabled || refreshing -> Duration.INFINITE
            lastRun == null || plan.due(now = now, lastRun = lastRun) -> 15.seconds
            else -> (lastRun + plan.frequency - now).milliseconds
        }
        return minOf(poll, nextRefresh, (reloadAt - now).milliseconds)
    }
}

internal class DesktopSyncScheduler(
    private val host: DesktopSyncHost,
    private val background: Boolean,
    private var claim: Boolean,
) {
    private val downloader = get<Downloader>()
    private val changes = Channel<Unit>(Channel.CONFLATED)
    private var registration: DesktopWakeSchedule? = null
    private var retryAfter = Long.MAX_VALUE
    private lateinit var history: DesktopSyncHistory

    suspend fun run() = coroutineScope {
        registration = null
        history = DesktopSyncHistory.read(host.dataStoreDirectory)
        downloader.recoverAutomatic()
        val observer = launch {
            combine(
                get<DataStore<Preferences>>().data.map { it.syncPlan() }.distinctUntilChanged(),
                downloader.hasActiveAutomatic().distinctUntilChanged(),
            ) { _, _ -> }.collect { changes.trySend(Unit) }
        }
        try {
            processWork()
        } finally {
            observer.cancel()
            withContext(NonCancellable) {
                ArticleUpdatedManager.flush()
                downloader.processAutomatic { false }
                if (background) DownloadManager.instance.finishAutomaticDownloads()
                val inputs = readInputs()
                // Permission may have been restored in system settings just before quitting.
                if (retryAfter != Long.MAX_VALUE) {
                    registration = null
                }
                register(plan = inputs.plan, pending = inputs.pending)
            }
        }
    }

    suspend fun registerPendingDownloads() {
        if (!downloader.hasActiveAutomatic().first()) return
        claim = false
        registration = null
        history = DesktopSyncHistory.read(host.dataStoreDirectory)
        register(plan = readPlan(), pending = true)
    }

    private suspend fun readPlan() = readDesktopPreferences(host.dataStoreDirectory).syncPlan()

    // Room and DataStore notifications are local. Recheck other desktop clients' writes periodically.
    private suspend fun readInputs() = SyncInputs(
        plan = readPlan(),
        pending = downloader.hasActiveAutomatic().first(),
        reloadAt = nowMillis() + STORAGE_CHECK_INTERVAL.inWholeMilliseconds,
    )

    private suspend fun processWork() = coroutineScope {
        var refresh: Job? = null
        var nextAttempt = 0L
        var inputs = readInputs()
        while (isActive) {
            val (plan, pending, reloadAt) = inputs
            val now = nowMillis()
            val due = refresh == null && plan.due(now = now, lastRun = history.lastRun)
            val conditions = if (pending || due || refresh != null) {
                host.conditions()
            } else {
                DesktopConditions.unavailable
            }
            val allowed = plan.enabled && conditions.allows(plan.constraints)
            // Finish this transition with the observed settings even if they change during cleanup.
            val interrupted = refresh != null && !allowed
            if (interrupted) {
                refresh.cancelAndJoin()
                refresh = null
            }
            if (refresh == null) {
                if (!plan.enabled && history.lastRun != null) save(history.copy(lastRun = null))
                val start = due && allowed && now >= nextAttempt
                // Keep the existing timer until the refresh has committed its slot.
                if (!background && (!start || registration == null)) {
                    register(plan = plan, pending = pending, starting = start)
                }
                if (start) {
                    nextAttempt = now + 30.seconds.inWholeMilliseconds
                    refresh = launch { refreshFeeds(plan) }
                }
            }

            val transferring = pending && downloader.processAutomatic(conditions::allows)
            if (background && refresh == null && !transferring) break

            val wait = inputs.nextCheckDelay(
                now = now,
                lastRun = history.lastRun,
                background = background,
                refreshing = refresh != null,
            )
            val reload = interrupted || select {
                refresh?.onJoin {
                    refresh = null
                    true
                }
                changes.onReceive { true }
                onTimeout(wait) { nowMillis() >= reloadAt }
            }
            if (reload) {
                inputs = readInputs()
            }
        }
    }

    private suspend fun save(updated: DesktopSyncHistory) {
        updated.save(host.dataStoreDirectory)
        history = updated
    }

    private suspend fun refreshFeeds(plan: DesktopSyncPlan) {
        try {
            get<FeedRepository>().refreshAllOrJoin { urls ->
                val ordered =
                    rotateRssSyncFeeds(feedUrls = urls, lastStartingFeed = history.lastStartingFeed)
                // Advance rotation before network I/O so an interrupted window cannot
                // repeatedly starve the same feeds. The time slot is still due.
                ordered.firstOrNull()?.let { save(history.copy(lastStartingFeed = it)) }
                ordered
            }
        } catch (error: ArticleRepository.RefreshFeedsException) {
            if (!background) error.message?.let { DesktopSyncStatus.failures.tryEmit(it) }
            Logger.w(tag = TAG) { "Subscription refresh completed with errors" }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.e(throwable = error, tag = TAG) { "Failed to refresh subscriptions" }
            return
        }
        currentCoroutineContext().ensureActive()
        save(
            history.copy(
                lastRun = plan.completedSlot(
                    now = nowMillis(),
                    lastRun = history.lastRun
                )
            )
        )
        ArticleUpdatedManager.flush()
    }

    private fun nowMillis() = Clock.System.now().toEpochMilliseconds()

    private fun register(plan: DesktopSyncPlan, pending: Boolean, starting: Boolean = false) {
        val now = nowMillis()
        val schedule = plan.schedule(
            lastRun = history.lastRun,
            pending = pending,
            now = now,
            starting = starting
        )
        if (registration == schedule && now < retryAfter) return
        val retry = try {
            val result = host.configure(schedule = schedule, claim = claim)
            if (result != SyncRegistration.Available) {
                Logger.w(tag = TAG) { "Background sync registration returned $result" }
            }
            result == SyncRegistration.Failed || result == SyncRegistration.Disabled
        } catch (error: Exception) {
            Logger.w(throwable = error, tag = TAG) { "Cannot configure system background sync" }
            true
        }
        registration = schedule
        claim = false
        retryAfter = if (retry) now + 300.seconds.inWholeMilliseconds else Long.MAX_VALUE
    }
}
