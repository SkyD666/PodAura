package com.skyd.podaura.model.worker.rsssync.desktop

import co.touchlab.kermit.Logger
import com.skyd.downloader.download.DownloadConstraints
import com.skyd.fundation.util.Platform
import com.skyd.fundation.util.isMac
import com.skyd.fundation.util.platform
import com.skyd.podaura.ui.notification.ArticleUpdatedManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

const val DESKTOP_SYNC_ARGUMENT = "--podaura-background-sync"
internal val supportsDesktopSync: Boolean
    get() = platform == Platform.Windows || platform.isMac

enum class SyncRegistration {
    Available, Disabled, Failed, Unpackaged;

    companion object {
        internal fun fromCode(code: Int) = when (code) {
            0 -> Available
            1 -> Disabled
            3 -> Unpackaged
            else -> Failed
        }
    }
}

interface DesktopSyncHost {
    val dataStoreDirectory: String
    fun conditions(): DesktopConditions
    fun canClaim(): Boolean
    fun configure(schedule: DesktopWakeSchedule, claim: Boolean): SyncRegistration
    fun tryLock(name: String): AutoCloseable?
    fun cancelled(): Boolean = false
}

internal suspend fun DesktopSyncHost.awaitLock(name: String): AutoCloseable {
    while (true) {
        tryLock(name)?.let { return it }
        delay(100.milliseconds)
    }
}

data class DesktopConditions(
    val connected: Boolean,
    val unmetered: Boolean,
    val onExternalPower: Boolean,
    val batteryPercent: Int?,
) {
    fun allows(rule: DownloadConstraints): Boolean =
        connected && (!rule.requireUnmetered || unmetered) &&
                (!rule.requiresCharging || onExternalPower) &&
                (!rule.requiresBatteryNotLow || onExternalPower || (batteryPercent ?: 0) > 15)

    companion object {
        val unavailable = DesktopConditions(
            connected = false,
            unmetered = false,
            onExternalPower = false,
            batteryPercent = null,
        )

        // The native and JVM bridges use the same snapshot, with 255 for unknown charge.
        fun fromSnapshot(value: Int) = DesktopConditions(
            connected = value and 1 != 0,
            unmetered = value and 2 != 0,
            onExternalPower = value and 4 != 0,
            batteryPercent = (value ushr 8).takeIf { it in 0..100 },
        )
    }
}

object DesktopSyncStatus {
    internal val failures = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val messages = failures.asSharedFlow()
}

/** A system wake never opens Room or DataStore while the interactive application owns them. */
internal class DesktopSync private constructor(
    private val host: DesktopSyncHost,
    private val background: Boolean,
    private var lease: AutoCloseable?,
    claim: Boolean,
) : AutoCloseable {
    private val scheduler by lazy {
        DesktopSyncScheduler(
            host = host,
            background = background,
            claim = claim
        )
    }
    private var running: Job? = null

    fun start() {
        check(!background && running == null)
        running = CoroutineScope(Dispatchers.IO).launch {
            while (isActive) {
                try {
                    // A standby window may take a vacant lease, but never request a handoff.
                    if (lease == null) {
                        lease = host.tryLock("worker")
                        if (lease != null && interactiveAppWaiting()) close()
                    }
                    if (lease != null) runSession()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Logger.e(
                        throwable = error,
                        tag = "DesktopSync"
                    ) { "Desktop sync stopped, retrying" }
                    delay(5.seconds)
                } finally {
                    close()
                }
                delay(2.seconds)
            }
        }
    }

    internal suspend fun runBackground() = withContext(Dispatchers.IO) {
        check(background)
        runSession()
    }

    private suspend fun runSession() = coroutineScope {
        if (background && (host.cancelled() || interactiveAppWaiting())) return@coroutineScope
        val session = launch { scheduler.run() }
        val interval = if (background) 1.seconds else 2.seconds
        while (withTimeoutOrNull(interval) { session.join() } == null) {
            if ((background && host.cancelled()) || interactiveAppWaiting()) {
                session.cancel()
                break
            }
        }
    }

    private fun interactiveAppWaiting(): Boolean {
        val lock = host.tryLock("interactive") ?: return true
        lock.close()
        return false
    }

    suspend fun stop() = withContext(NonCancellable + Dispatchers.IO) {
        val job = running ?: return@withContext
        // Serialize simultaneous window exits. Either the owner observes the flushed
        // queue on shutdown or the last standby window can take the vacant lease.
        host.awaitLock("closing").use {
            job.cancelAndJoin()
            ArticleUpdatedManager.flush()
            // Cancellation may have interrupted recovery immediately after taking the
            // worker lease, before the scheduler could install its own cleanup handler.
            val worker = lease ?: host.tryLock("worker") ?: return@withContext
            lease = null
            worker.use {
                scheduler.registerPendingDownloads()
            }
        }
    }

    override fun close() {
        lease?.close()
        lease = null
    }

    companion object {
        suspend fun acquire(host: DesktopSyncHost, background: Boolean): DesktopSync? {
            if (background) {
                val backgroundLock = host.tryLock("background") ?: return null
                val worker = host.tryLock("worker")
                if (worker == null) {
                    backgroundLock.close()
                    return null
                }
                val session = DesktopSync(
                    host = host,
                    background = true,
                    lease = AutoCloseable {
                        worker.close()
                        backgroundLock.close()
                    },
                    claim = false,
                )
                if (!session.interactiveAppWaiting()) return session
                session.close()
                return null
            }
            val claim = host.canClaim()
            // Installed launches request a handoff. An uninstalled build waits for headless
            // work to finish and can only take a vacant lease, never evict an installed app.
            val worker = if (claim) {
                host.awaitLock("interactive").use { host.awaitLock("worker") }
            } else {
                host.awaitLock("background").use { host.tryLock("worker") }
            }
            return DesktopSync(host = host, background = false, lease = worker, claim = claim)
        }
    }
}
