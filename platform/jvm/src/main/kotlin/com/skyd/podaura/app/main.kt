package com.skyd.podaura.app

import com.skyd.fundation.jna.NativeBackgroundSync
import com.skyd.fundation.util.Platform
import com.skyd.fundation.util.platform
import com.skyd.podaura.DesktopSession
import com.skyd.podaura.model.worker.rsssync.desktop.DESKTOP_SYNC_ARGUMENT
import com.skyd.podaura.model.worker.rsssync.desktop.JvmSyncHost
import com.skyd.podaura.ui.notification.DesktopArticleNotifications
import kotlinx.coroutines.runBlocking
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    when {
        platform == Platform.Windows && args.firstOrNull() == "--podaura-sync-server" -> {
            NativeBackgroundSync.serveWindowsTask {
                runCatching { runBackgroundSync() }.onFailure { it.printStackTrace() }
            }
            exitProcess(0)
        }

        args.singleOrNull() == DESKTOP_SYNC_ARGUMENT && platform != Platform.Linux -> {
            runBackgroundSync()
            exitProcess(0)
        }

        else -> runDesktopApp(args) {
            DesktopSession.open(JvmSyncHost) { modules(nanoAppModule) }
        }
    }
}

private fun runBackgroundSync() = runBlocking {
    System.setProperty("java.awt.headless", "true")
    System.setProperty("apple.awt.UIElement", "true")
    DesktopSession.runHeadless(JvmSyncHost) { DesktopArticleNotifications.initialize(background = true) }
}
