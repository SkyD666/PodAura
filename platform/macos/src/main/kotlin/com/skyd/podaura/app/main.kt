package com.skyd.podaura.app

import com.skyd.podaura.DesktopSession
import com.skyd.podaura.model.worker.rsssync.desktop.DESKTOP_SYNC_ARGUMENT
import com.skyd.podaura.model.worker.rsssync.desktop.MacosSyncHost
import com.skyd.podaura.ui.notification.PlatformArticleNotification
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import platform.Foundation.NSDate
import platform.Foundation.NSRunLoop
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.runUntilDate

fun main(args: Array<String>) {
    if (args.singleOrNull() == DESKTOP_SYNC_ARGUMENT) {
        // Pump the main queue for UserNotifications and Darwin networking without creating AppKit UI.
        val job = CoroutineScope(Dispatchers.Main).launch {
            try {
                DesktopSession.runHeadless(MacosSyncHost, PlatformArticleNotification::initialize)
            } catch (error: Exception) {
                error.printStackTrace()
            }
        }
        while (!job.isCompleted) {
            NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.1))
        }
    } else {
        runMacosApp {
            DesktopSession.open(MacosSyncHost) { modules(nanoAppModule) }
        }
    }
}
