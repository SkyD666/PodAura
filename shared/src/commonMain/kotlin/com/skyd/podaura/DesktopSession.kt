package com.skyd.podaura

import com.skyd.podaura.di.initKoin
import com.skyd.podaura.model.repository.feed.FeedRefreshStorage
import com.skyd.podaura.model.worker.rsssync.desktop.DesktopSync
import com.skyd.podaura.model.worker.rsssync.desktop.DesktopSyncHost
import com.skyd.podaura.model.worker.rsssync.desktop.awaitLock
import com.skyd.podaura.model.worker.rsssync.desktop.supportsDesktopSync
import org.koin.core.context.stopKoin
import org.koin.dsl.KoinAppDeclaration
import org.koin.dsl.module

/** Acquire the desktop worker before opening app storage. Keep Koin alive until pending work is saved. */
class DesktopSession private constructor(private val sync: DesktopSync?) {
    fun start() {
        onAppStart()
        sync?.start()
    }

    suspend fun shutdown() {
        try {
            sync?.use { it.stop() }
        } finally {
            stopKoin()
        }
    }

    companion object {
        suspend fun open(
            host: DesktopSyncHost,
            appDeclaration: KoinAppDeclaration
        ): DesktopSession {
            val activeHost = host.takeIf { supportsDesktopSync }
            val sync = activeHost?.let { DesktopSync.acquire(host = it, background = false) }
            return try {
                initServices(activeHost, appDeclaration)
                DesktopSession(sync)
            } catch (error: Throwable) {
                sync?.close()
                throw error
            }
        }

        suspend fun runHeadless(host: DesktopSyncHost, initializeNotifications: () -> Unit) {
            if (!supportsDesktopSync) return
            DesktopSync.acquire(host = host, background = true)?.use { sync ->
                initServices(host)
                try {
                    initializeNotifications()
                    sync.runBackground()
                } finally {
                    stopKoin()
                }
            }
        }

        private fun initServices(host: DesktopSyncHost?, appDeclaration: KoinAppDeclaration = {}) {
            // startKoin registers the instance before installing modules. Roll back only our own startup.
            var registered = false
            try {
                initKoin {
                    registered = true
                    if (host != null) {
                        modules(module {
                            single { FeedRefreshStorage(host.dataStoreDirectory) { host.awaitLock("refresh") } }
                        })
                    }
                    appDeclaration()
                }
            } catch (error: Throwable) {
                if (registered) stopKoin()
                throw error
            }
        }
    }
}
