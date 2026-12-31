package com.skyd.fundation.jna

import com.skyd.fundation.util.Platform
import com.skyd.fundation.util.platform
import com.sun.jna.Callback
import com.sun.jna.Library

object NativeBackgroundSync {
    private val api by lazy {
        if (platform == Platform.Windows) {
            DesktopNativeLibrary.load(
                baseName = "podaura_windows_media_player",
                fileName = "podaura_windows_media_player.dll",
                type = BackgroundLibrary::class.java,
            )
        } else {
            DesktopNativeLibrary.load(
                baseName = "podaura_media_player",
                fileName = "libpodaura_media_player.dylib",
                type = BackgroundLibrary::class.java,
            )
        }
    }

    fun conditions(): Int = api.podaura_sync_conditions()

    fun installedOnMac() = api.podaura_sync_installed() == 1

    fun configure(intervalMinutes: Int, nextRunMillis: Long, retry: Boolean, claim: Boolean): Int =
        api.podaura_sync_configure(
            intervalMinutes = intervalMinutes,
            nextRunMillis = nextRunMillis,
            retry = if (retry) 1 else 0,
            claim = if (claim) 1 else 0,
        )

    fun serveWindowsTask(run: () -> Unit) = api.podaura_sync_serve(BackgroundCallback(run))
    fun windowsTaskCancelled() = api.podaura_sync_cancelled() != 0
}

internal fun interface BackgroundCallback : Callback {
    fun invoke()
}

internal interface BackgroundLibrary : Library {
    fun podaura_sync_conditions(): Int
    fun podaura_sync_installed(): Int
    fun podaura_sync_configure(
        intervalMinutes: Int,
        nextRunMillis: Long,
        retry: Int,
        claim: Int
    ): Int

    fun podaura_sync_serve(callback: BackgroundCallback)
    fun podaura_sync_cancelled(): Int
}
