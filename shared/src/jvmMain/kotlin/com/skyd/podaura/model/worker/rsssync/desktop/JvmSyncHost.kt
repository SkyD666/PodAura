package com.skyd.podaura.model.worker.rsssync.desktop

import co.touchlab.kermit.Logger
import com.skyd.fundation.config.Const
import com.skyd.fundation.config.DATA_STORE_DIR
import com.skyd.fundation.config.usesSeparateDebugStorage
import com.skyd.fundation.jna.NativeBackgroundSync
import com.skyd.fundation.util.Platform
import com.skyd.fundation.util.platform
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

object JvmSyncHost : DesktopSyncHost {
    override val dataStoreDirectory get() = Const.DATA_STORE_DIR

    private val packaged: Boolean
        get() = !usesSeparateDebugStorage &&
                !System.getProperty("jpackage.app-path").isNullOrBlank()

    override fun canClaim(): Boolean = packaged &&
            (platform == Platform.Windows || bridge(false) { NativeBackgroundSync.installedOnMac() })

    override fun conditions() = bridge(DesktopConditions.unavailable) {
        DesktopConditions.fromSnapshot(NativeBackgroundSync.conditions())
    }

    override fun configure(schedule: DesktopWakeSchedule, claim: Boolean): SyncRegistration {
        if (!packaged) return if (schedule.enabled) SyncRegistration.Unpackaged else SyncRegistration.Available
        return bridge(SyncRegistration.Failed) {
            val code = NativeBackgroundSync.configure(
                intervalMinutes = schedule.intervalMinutes,
                nextRunMillis = schedule.nextRunMillis,
                retry = schedule.retry,
                claim = claim,
            )
            SyncRegistration.fromCode(code)
        }
    }

    override fun cancelled(): Boolean =
        platform == Platform.Windows && bridge(true) { NativeBackgroundSync.windowsTaskCancelled() }

    private inline fun <T> bridge(fallback: T, action: () -> T): T {
        val failure = try {
            return action()
        } catch (error: LinkageError) {
            error
        } catch (error: Exception) {
            error
        }
        Logger.e(throwable = failure, tag = "DesktopSync") { "Desktop bridge unavailable" }
        return fallback
    }

    override fun tryLock(name: String): AutoCloseable? {
        val dir = Files.createDirectories(Path.of(Const.DATA_STORE_DIR))
        val path = dir.resolve("sync-$name.lock")
        val channel = FileChannel.open(
            path,
            StandardOpenOption.CREATE,
            StandardOpenOption.READ,
            StandardOpenOption.WRITE,
        )
        try {
            if (channel.tryLock() != null) return channel
        } catch (_: OverlappingFileLockException) {
            // The interactive process is already running.
        } catch (error: Exception) {
            channel.close()
            throw error
        }
        channel.close()
        return null
    }
}
