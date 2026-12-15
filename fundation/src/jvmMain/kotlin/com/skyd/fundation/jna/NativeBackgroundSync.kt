package com.skyd.fundation.jna

import com.skyd.fundation.util.Platform
import com.skyd.fundation.util.platform
import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native

object NativeBackgroundSync {
    private val api by lazy {
        val binary = if (platform == Platform.Windows) {
            DesktopNativeLibrary.file(
                "podaura_windows_media_player",
                "podaura_windows_media_player.dll"
            )
        } else {
            DesktopNativeLibrary.file("podaura_media_player", "libpodaura_media_player.dylib")
        }
        Native.load(
            binary.absolutePath,
            BackgroundLibrary::class.java,
            mapOf(Library.OPTION_STRING_ENCODING to Charsets.UTF_8.name()),
        )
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
