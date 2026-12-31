package com.skyd.podaura.ui.player.media

import platform.Foundation.NSNumber
import platform.MediaPlayer.MPChangePlaybackPositionCommandEvent
import platform.MediaPlayer.MPMediaItemArtwork
import platform.MediaPlayer.MPMediaItemPropertyAlbumTitle
import platform.MediaPlayer.MPMediaItemPropertyArtist
import platform.MediaPlayer.MPMediaItemPropertyArtwork
import platform.MediaPlayer.MPMediaItemPropertyPlaybackDuration
import platform.MediaPlayer.MPMediaItemPropertyPodcastTitle
import platform.MediaPlayer.MPMediaItemPropertyTitle
import platform.MediaPlayer.MPNowPlayingInfoCenter
import platform.MediaPlayer.MPNowPlayingInfoMediaTypeAudio
import platform.MediaPlayer.MPNowPlayingInfoMediaTypeVideo
import platform.MediaPlayer.MPNowPlayingInfoPropertyDefaultPlaybackRate
import platform.MediaPlayer.MPNowPlayingInfoPropertyElapsedPlaybackTime
import platform.MediaPlayer.MPNowPlayingInfoPropertyMediaType
import platform.MediaPlayer.MPNowPlayingInfoPropertyPlaybackQueueCount
import platform.MediaPlayer.MPNowPlayingInfoPropertyPlaybackQueueIndex
import platform.MediaPlayer.MPNowPlayingInfoPropertyPlaybackRate
import platform.MediaPlayer.MPNowPlayingPlaybackStatePaused
import platform.MediaPlayer.MPNowPlayingPlaybackStatePlaying
import platform.MediaPlayer.MPNowPlayingPlaybackStateStopped
import platform.MediaPlayer.MPRemoteCommand
import platform.MediaPlayer.MPRemoteCommandCenter
import platform.MediaPlayer.MPRemoteCommandEvent
import platform.MediaPlayer.MPRemoteCommandHandlerStatusCommandFailed
import platform.MediaPlayer.MPRemoteCommandHandlerStatusNoActionableNowPlayingItem
import platform.MediaPlayer.MPRemoteCommandHandlerStatusSuccess
import platform.MediaPlayer.MPSkipIntervalCommandEvent

internal class AppleMediaSessionAdapter(
    private val createArtwork: (SystemMediaArtworkData) -> MPMediaItemArtwork?,
    private val onArtworkCleared: () -> Unit = {},
    private val enableSkipCommands: Boolean = false,
    private val keepPlayPauseEnabledWhenActive: Boolean = false,
    private val isCommandReady: () -> Boolean = { true },
) : SystemMediaSessionAdapter {
    private val remote = MPRemoteCommandCenter.sharedCommandCenter()
    private val nowPlaying = MPNowPlayingInfoCenter.defaultCenter()
    private val targets = mutableListOf<Pair<MPRemoteCommand, Any>>()
    private var listener: ((SystemMediaCommand) -> Unit)? = null
    private var artworkId: String? = null
    private var artwork: MPMediaItemArtwork? = null
    private var closed = false

    init {
        command(remote.playCommand) { SystemMediaCommand.Play }
        command(remote.pauseCommand) { SystemMediaCommand.Pause }
        command(remote.togglePlayPauseCommand) { SystemMediaCommand.TogglePlayPause }
        command(remote.previousTrackCommand) { SystemMediaCommand.Previous }
        command(remote.nextTrackCommand) { SystemMediaCommand.Next }
        command(remote.changePlaybackPositionCommand) { event ->
            (event as? MPChangePlaybackPositionCommandEvent)?.positionTime
                ?.takeIf { it.isFinite() && it >= 0.0 }
                ?.let(SystemMediaCommand::ChangePlaybackPosition)
        }
        if (enableSkipCommands) {
            command(remote.skipForwardCommand) { event ->
                (event as? MPSkipIntervalCommandEvent)?.interval
                    ?.takeIf { it.isFinite() && it > 0.0 }
                    ?.let(SystemMediaCommand::SkipBy)
            }
            command(remote.skipBackwardCommand) { event ->
                (event as? MPSkipIntervalCommandEvent)?.interval
                    ?.takeIf { it.isFinite() && it > 0.0 }
                    ?.let { SystemMediaCommand.SkipBy(-it) }
            }
        }
    }

    override fun setCommandListener(listener: (SystemMediaCommand) -> Unit) {
        this.listener = listener
    }

    fun isCommandEnabled(command: SystemMediaCommand): Boolean = when (command) {
        SystemMediaCommand.Play -> remote.playCommand.enabled
        SystemMediaCommand.Pause -> remote.pauseCommand.enabled
        SystemMediaCommand.TogglePlayPause -> remote.togglePlayPauseCommand.enabled
        SystemMediaCommand.Previous -> remote.previousTrackCommand.enabled
        SystemMediaCommand.Next -> remote.nextTrackCommand.enabled
        is SystemMediaCommand.ChangePlaybackPosition -> remote.changePlaybackPositionCommand.enabled
        is SystemMediaCommand.SkipBy -> {
            if (command.offsetSeconds >= 0.0) {
                remote.skipForwardCommand.enabled
            } else {
                remote.skipBackwardCommand.enabled
            }
        }
    }

    private fun command(
        command: MPRemoteCommand,
        map: (MPRemoteCommandEvent) -> SystemMediaCommand?,
    ) {
        command.enabled = false
        val token = command.addTargetWithHandler { event ->
            val callback = listener
            if (closed || callback == null || !command.enabled || !isCommandReady()) {
                MPRemoteCommandHandlerStatusNoActionableNowPlayingItem
            } else {
                val mapped = event?.let(map)
                if (mapped == null) {
                    MPRemoteCommandHandlerStatusCommandFailed
                } else {
                    // The shared controller dispatches player commands on its main-thread scope.
                    callback(mapped)
                    MPRemoteCommandHandlerStatusSuccess
                }
            }
        }
        targets += command to token
    }

    override fun update(snapshot: SystemMediaSnapshot) {
        if (closed) return
        val info = mutableMapOf<Any?, Any?>()
        snapshot.title?.let { info[MPMediaItemPropertyTitle] = it }
        snapshot.artist?.let { info[MPMediaItemPropertyArtist] = it }
        snapshot.album?.let {
            info[MPMediaItemPropertyAlbumTitle] = it
            info[MPMediaItemPropertyPodcastTitle] = it
        }
        snapshot.durationSeconds?.let {
            info[MPMediaItemPropertyPlaybackDuration] = NSNumber(double = it)
        }
        snapshot.positionSeconds?.let {
            info[MPNowPlayingInfoPropertyElapsedPlaybackTime] = NSNumber(double = it)
        }
        info[MPNowPlayingInfoPropertyPlaybackRate] = NSNumber(double = snapshot.playbackRate)
        info[MPNowPlayingInfoPropertyDefaultPlaybackRate] =
            NSNumber(double = snapshot.defaultPlaybackRate)
        snapshot.queueIndex?.let {
            info[MPNowPlayingInfoPropertyPlaybackQueueIndex] = NSNumber(int = it)
        }
        info[MPNowPlayingInfoPropertyPlaybackQueueCount] = NSNumber(int = snapshot.queueCount)
        info[MPNowPlayingInfoPropertyMediaType] = NSNumber(
            unsignedInteger = if (snapshot.isVideo) {
                MPNowPlayingInfoMediaTypeVideo
            } else {
                MPNowPlayingInfoMediaTypeAudio
            }
        )
        artworkFor(snapshot.artwork)?.let { info[MPMediaItemPropertyArtwork] = it }
        nowPlaying.nowPlayingInfo = info
        nowPlaying.playbackState = when (snapshot.playbackState) {
            SystemPlaybackState.Playing -> MPNowPlayingPlaybackStatePlaying
            SystemPlaybackState.Paused -> MPNowPlayingPlaybackStatePaused
            SystemPlaybackState.Stopped -> MPNowPlayingPlaybackStateStopped
        }
        remote.playCommand.enabled = if (keepPlayPauseEnabledWhenActive) {
            snapshot.canTogglePlayPause
        } else {
            snapshot.canPlay
        }
        remote.pauseCommand.enabled = if (keepPlayPauseEnabledWhenActive) {
            snapshot.canTogglePlayPause
        } else {
            snapshot.canPause
        }
        remote.togglePlayPauseCommand.enabled = snapshot.canTogglePlayPause
        remote.previousTrackCommand.enabled = snapshot.canGoPrevious
        remote.nextTrackCommand.enabled = snapshot.canGoNext
        remote.changePlaybackPositionCommand.enabled = snapshot.canChangePlaybackPosition
        if (enableSkipCommands) {
            remote.skipForwardCommand.enabled = snapshot.canSkip
            remote.skipBackwardCommand.enabled = snapshot.canSkip
        }
    }

    private fun artworkFor(value: SystemMediaArtwork?): MPMediaItemArtwork? {
        if (value?.id == artworkId) return artwork
        val hadArtwork = artwork != null
        artworkId = value?.id
        artwork = null
        if (value == null) {
            if (hadArtwork) onArtworkCleared()
            return null
        }
        val data = value.data
        val created = if (data.pngBytes.isNotEmpty() && data.width > 0 && data.height > 0) {
            createArtwork(data)
        } else {
            null
        }
        if (created == null && hadArtwork) {
            onArtworkCleared()
        }
        artwork = created
        return created
    }

    override fun clearNowPlaying(artwork: SystemMediaArtwork?) {
        if (closed) return
        targets.forEach { [command, _] -> command.enabled = false }
        nowPlaying.playbackState = MPNowPlayingPlaybackStateStopped
        nowPlaying.nowPlayingInfo = null
        artworkFor(artwork)
    }

    override fun clear() {
        clearNowPlaying(artwork = null)
    }

    override fun close() {
        if (closed) return
        clear()
        closed = true
        listener = null
        targets.forEach { [command, token] -> command.removeTarget(token) }
        targets.clear()
    }
}

internal fun updateAppleSkipIntervals(forwardSeconds: Int, replaySeconds: Int) {
    val remote = MPRemoteCommandCenter.sharedCommandCenter()
    remote.skipForwardCommand.preferredIntervals = listOf(NSNumber(int = forwardSeconds))
    // The app stores replay as a negative offset; MediaPlayer expects a positive interval.
    remote.skipBackwardCommand.preferredIntervals = listOf(NSNumber(int = -replaySeconds))
}
