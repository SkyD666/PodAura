package com.skyd.podaura.model.worker.rsssync.desktop

import com.skyd.fundation.config.Const
import com.skyd.fundation.config.DATA_STORE_DIR
import com.skyd.fundation.config.usesSeparateDebugStorage
import com.skyd.fundation.util.joinPath
import com.skyd.podaura.desktopSync.podaura_sync_conditions
import com.skyd.podaura.desktopSync.podaura_sync_configure
import com.skyd.podaura.desktopSync.podaura_sync_installed
import com.skyd.podaura.desktopSync.podaura_sync_lock
import com.skyd.podaura.desktopSync.podaura_sync_unlock

object MacosSyncHost : DesktopSyncHost {
    override val dataStoreDirectory get() = Const.DATA_STORE_DIR
    override fun canClaim() = !usesSeparateDebugStorage && podaura_sync_installed() == 1

    override fun conditions() = DesktopConditions.fromSnapshot(podaura_sync_conditions())

    override fun configure(schedule: DesktopWakeSchedule, claim: Boolean): SyncRegistration {
        if (usesSeparateDebugStorage) {
            return if (schedule.enabled) SyncRegistration.Unpackaged else SyncRegistration.Available
        }
        val code = podaura_sync_configure(
            intervalMinutes = schedule.intervalMinutes,
            nextRunMillis = schedule.nextRunMillis,
            retry = if (schedule.retry) 1 else 0,
            claim = if (claim) 1 else 0,
        )
        return SyncRegistration.fromCode(code)
    }

    override fun tryLock(name: String): AutoCloseable? {
        val path = joinPath(Const.DATA_STORE_DIR, "sync-$name.lock")
        val fd = podaura_sync_lock(path)
        if (fd == -1) return null
        check(fd >= 0) { "Cannot open the desktop sync lock" }
        return AutoCloseable { podaura_sync_unlock(fd) }
    }
}
