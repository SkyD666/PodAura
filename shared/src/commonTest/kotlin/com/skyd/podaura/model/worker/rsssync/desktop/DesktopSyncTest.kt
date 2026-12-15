package com.skyd.podaura.model.worker.rsssync.desktop

import com.skyd.downloader.download.DownloadConstraints
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class DesktopSyncTest {
    @Test
    fun idleDailySyncUsesOneWakeAndBlockedWorkKeepsIndependentRetries() {
        val day = 1440.minutes.inWholeMilliseconds
        val plan = DesktopSyncPlan(frequency = day, constraints = DownloadConstraints())
        val normal = plan.schedule(lastRun = 10, pending = false, now = 100)
        assertEquals(1440, normal.intervalMinutes)
        assertEquals(day + 10, normal.nextRunMillis)
        assertFalse(normal.retry)
        assertTrue(plan.schedule(lastRun = 10, pending = true, now = 100).retry)
        assertTrue(plan.schedule(lastRun = 10, pending = false, now = day + 10).retry)
        assertTrue(plan.schedule(lastRun = null, pending = false, now = 100).retry)
        val starting = plan.schedule(lastRun = null, pending = false, now = 100, starting = true)
        assertEquals(1440, starting.intervalMinutes)
        assertEquals(day + 100, starting.nextRunMillis)
        assertFalse(starting.retry)
        assertFalse(plan.schedule(lastRun = 10, pending = false, now = day + 10, starting = true).retry)
        assertTrue(plan.schedule(lastRun = 10, pending = true, now = day + 10, starting = true).retry)
        val manual = plan.copy(frequency = -1)
        assertTrue(manual.schedule(lastRun = null, pending = true, now = 100).retry)
        assertFalse(manual.schedule(lastRun = null, pending = false, now = 100).enabled)
        val frequent = plan.copy(frequency = 15.minutes.inWholeMilliseconds)
        assertFalse(frequent.schedule(lastRun = 10, pending = true, now = 100).retry)
    }

    @Test
    fun firstEnableRunsPromptlyAndOnlyOneCatchUpIsDueAfterSleep() {
        val period = 30.minutes.inWholeMilliseconds
        val plan = DesktopSyncPlan(frequency = period, constraints = DownloadConstraints())
        assertFalse(plan.copy(frequency = -1).due(now = 0, lastRun = null))
        assertTrue(plan.due(now = 0, lastRun = null))
        assertFalse(plan.due(now = period - 1, lastRun = 0))
        assertTrue(plan.due(now = period, lastRun = 0))
        assertTrue(plan.due(now = 4 * period, lastRun = 0))
        assertFalse(plan.due(now = 4 * period + 1, lastRun = 4 * period))
        assertTrue(plan.due(now = 1, lastRun = 4 * period))
        val slot = plan.completedSlot(now = 4 * period + 9_000, lastRun = 0)
        assertEquals(4 * period, slot)
        assertFalse(plan.due(now = 4 * period + 9_001, lastRun = slot))
        assertTrue(plan.due(now = 5 * period + 2_000, lastRun = slot))
    }

    @Test
    fun checksRespectTheNextRefreshAndStorageReloadDeadlines() {
        val period = 30.minutes.inWholeMilliseconds
        val inputs = SyncInputs(
            plan = DesktopSyncPlan(frequency = period, constraints = DownloadConstraints()),
            pending = false,
            reloadAt = period + 30_000,
        )
        fun SyncInputs.waitAt(
            now: Long,
            background: Boolean = false,
            refreshing: Boolean = false,
        ) = nextCheckDelay(now = now, lastRun = 0L, background = background, refreshing = refreshing)

        assertEquals(30.seconds, inputs.waitAt(0))
        assertEquals(15.seconds, inputs.waitAt(period))
        assertEquals(3.seconds, inputs.waitAt(now = period, refreshing = true))
        assertEquals(1.seconds, inputs.waitAt(now = period, background = true, refreshing = true))
        val downloading = inputs.copy(pending = true)
        assertEquals(3.seconds, downloading.waitAt(0))
        assertEquals(500.milliseconds, downloading.waitAt(period - 500))
        assertEquals(200.milliseconds, downloading.waitAt(inputs.reloadAt - 200))
    }

    @Test
    fun constraintsRequireKnownConnectivityAndPowerAtTheBatteryBoundary() {
        val rule = DownloadConstraints(requireUnmetered = true, requiresBatteryNotLow = true)
        val laptop = DesktopConditions.fromSnapshot((15 shl 8) or 3)
        assertFalse(laptop.allows(rule))
        assertTrue(laptop.copy(batteryPercent = 16).allows(rule))
        assertFalse(laptop.copy(batteryPercent = null).allows(rule))
        assertFalse(laptop.copy(unmetered = false, onExternalPower = true).allows(rule))
        assertFalse(laptop.copy(batteryPercent = 100).allows(rule.copy(requiresCharging = true)))
        assertTrue(DesktopConditions.fromSnapshot((255 shl 8) or 7).allows(rule.copy(requiresCharging = true)))
        assertFalse(DesktopConditions.unavailable.allows(DownloadConstraints()))
    }

    @Test
    fun workerDoesNotOpenAppStorageWhileAnInteractiveOrBackgroundSessionOwnsIt() = runTest {
        val locks = mutableSetOf<String>()
        val host = object : DesktopSyncHost {
            override val dataStoreDirectory: String get() = error("No storage access during lock checks")
            override fun tryLock(name: String): AutoCloseable? {
                if (!locks.add(name)) return null
                return AutoCloseable { locks.remove(name) }
            }

            override fun canClaim() = true
            override fun configure(schedule: DesktopWakeSchedule, claim: Boolean) = error("No registration during lock checks")
            override fun conditions() = error("No network check during lock checks")
        }
        val longWorker = assertNotNull(DesktopSync.acquire(host = host, background = true))
        val handoff = async { DesktopSync.acquire(host = host, background = false) }
        delay(20_000)
        assertFalse(handoff.isCompleted)
        longWorker.close()
        assertNotNull(handoff.await()).close()
        for (background in listOf(true, false)) {
            val owner = assertNotNull(DesktopSync.acquire(host = host, background = background))
            owner.use { assertNull(DesktopSync.acquire(host = host, background = true)) }
            assertTrue(locks.isEmpty())
        }
    }
}
