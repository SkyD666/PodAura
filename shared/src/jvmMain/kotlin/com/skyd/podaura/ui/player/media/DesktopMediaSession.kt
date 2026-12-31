package com.skyd.podaura.ui.player.media

import co.touchlab.kermit.Logger
import com.skyd.fundation.jna.DesktopMediaBridge
import com.skyd.fundation.jna.NativeCommandAvailability
import com.skyd.fundation.jna.NativeMediaArtwork
import com.skyd.fundation.jna.NativeMediaCommand
import com.skyd.fundation.jna.NativeMediaSession
import com.skyd.fundation.jna.NativeMediaType
import com.skyd.fundation.jna.NativeMediaWindowRegistration
import com.skyd.fundation.jna.NativeNowPlayingInfo
import com.skyd.fundation.jna.NativePlaybackState
import com.skyd.fundation.jna.NativeTaskbarTooltips
import com.skyd.fundation.util.platform
import com.skyd.podaura.ui.player.coordinator.PlayerCoordinator

internal fun SystemMediaSessionManager.attachWindow(
    windowHandle: Long,
    isMainWindow: Boolean,
    tooltips: NativeTaskbarTooltips,
): NativeMediaWindowRegistration? = (adapter as? JvmMediaSessionAdapter)?.attachWindow(
    windowHandle = windowHandle,
    isMainWindow = isMainWindow,
    tooltips = tooltips,
)

internal fun createDesktopMediaSessionManager(
    coordinator: PlayerCoordinator,
): AutoCloseable? {
    if (!DesktopMediaBridge.isSupported) return null
    return runCatching {
        SystemMediaSessionManager(
            playerState = coordinator.playerState,
            commandSink = coordinator::onCommand,
            adapter = JvmMediaSessionAdapter(),
            artworkLoader = CoilDesktopArtworkLoader,
        )
    }.onFailure { throwable ->
        Logger.withTag("DesktopMediaSession").e(throwable = throwable) {
            "Could not initialize desktop system media controls on $platform"
        }
    }.getOrNull()
}

private class JvmMediaSessionAdapter : SystemMediaSessionAdapter {
    @Volatile
    private var commandListener: ((SystemMediaCommand) -> Unit)? = null

    private val session: NativeMediaSession = DesktopMediaBridge.openSession { command ->
        commandListener?.let { listener ->
            listener(command.toSystemCommand())
            true
        } ?: false
    }

    override fun setCommandListener(listener: (SystemMediaCommand) -> Unit) {
        commandListener = listener
    }

    fun attachWindow(
        windowHandle: Long,
        isMainWindow: Boolean,
        tooltips: NativeTaskbarTooltips,
    ): NativeMediaWindowRegistration? {
        if (!DesktopMediaBridge.supportsWindowControls) return null
        return session.attachWindow(
            windowHandle = windowHandle,
            isMainWindow = isMainWindow,
            tooltips = tooltips,
        )
    }

    override fun update(snapshot: SystemMediaSnapshot) {
        session.update(
            info = NativeNowPlayingInfo(
                title = snapshot.title,
                artist = snapshot.artist,
                album = snapshot.album,
                durationSeconds = snapshot.durationSeconds,
                elapsedSeconds = snapshot.positionSeconds,
                playbackRate = snapshot.playbackRate,
                defaultPlaybackRate = snapshot.defaultPlaybackRate,
                queueIndex = snapshot.queueIndex,
                queueCount = snapshot.queueCount,
                mediaType = if (snapshot.isVideo) NativeMediaType.Video else NativeMediaType.Audio,
                playbackState = when (snapshot.playbackState) {
                    SystemPlaybackState.Playing -> NativePlaybackState.Playing
                    SystemPlaybackState.Paused -> NativePlaybackState.Paused
                    SystemPlaybackState.Stopped -> NativePlaybackState.Stopped
                },
                artwork = snapshot.artwork?.let { artwork ->
                    NativeMediaArtwork(
                        id = artwork.id,
                        pngBytes = artwork.data.pngBytes,
                        width = artwork.data.width,
                        height = artwork.data.height,
                    )
                },
            ),
            commandAvailability = NativeCommandAvailability(
                canPlay = snapshot.canPlay,
                canPause = snapshot.canPause,
                canTogglePlayPause = snapshot.canTogglePlayPause,
                canGoPrevious = snapshot.canGoPrevious,
                canGoNext = snapshot.canGoNext,
                canChangePlaybackPosition = snapshot.canChangePlaybackPosition,
            ),
        )
    }

    override fun clear() = session.clear()

    override fun close() {
        commandListener = null
        session.close()
    }
}

private fun NativeMediaCommand.toSystemCommand(): SystemMediaCommand = when (this) {
    NativeMediaCommand.Play -> SystemMediaCommand.Play
    NativeMediaCommand.Pause -> SystemMediaCommand.Pause
    NativeMediaCommand.TogglePlayPause -> SystemMediaCommand.TogglePlayPause
    NativeMediaCommand.Previous -> SystemMediaCommand.Previous
    NativeMediaCommand.Next -> SystemMediaCommand.Next
    is NativeMediaCommand.ChangePlaybackPosition -> {
        SystemMediaCommand.ChangePlaybackPosition(positionSeconds)
    }
}
