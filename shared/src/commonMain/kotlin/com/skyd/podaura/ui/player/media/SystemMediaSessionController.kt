package com.skyd.podaura.ui.player.media

import co.touchlab.kermit.Logger
import com.skyd.podaura.ui.player.PlaybackEndReason
import com.skyd.podaura.ui.player.PlayerCommand
import com.skyd.podaura.ui.player.service.PlayerState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.math.roundToLong

internal sealed interface SystemMediaCommand {
    data object Play : SystemMediaCommand
    data object Pause : SystemMediaCommand
    data object TogglePlayPause : SystemMediaCommand
    data object Previous : SystemMediaCommand
    data object Next : SystemMediaCommand
    data class ChangePlaybackPosition(val positionSeconds: Double) : SystemMediaCommand
    data class SkipBy(val offsetSeconds: Double) : SystemMediaCommand
}

internal enum class SystemPlaybackState {
    Playing,
    Paused,
    Stopped,
}

internal data class SystemMediaArtworkData(
    val pngBytes: ByteArray,
    val width: Int,
    val height: Int,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SystemMediaArtworkData) return false

        return width == other.width &&
                height == other.height &&
                pngBytes.contentEquals(other.pngBytes)
    }

    override fun hashCode(): Int {
        var result = pngBytes.contentHashCode()
        result = 31 * result + width
        result = 31 * result + height
        return result
    }
}

internal data class SystemMediaArtwork(
    val id: String,
    val data: SystemMediaArtworkData,
)

internal data class SystemMediaSnapshot(
    val mediaId: String,
    val title: String?,
    val artist: String?,
    val album: String?,
    val durationSeconds: Double?,
    val positionSeconds: Double?,
    val playbackRate: Double,
    val defaultPlaybackRate: Double,
    val queueIndex: Int?,
    val queueCount: Int,
    val isVideo: Boolean,
    val playbackState: SystemPlaybackState,
    val canPlay: Boolean,
    val canPause: Boolean,
    val canTogglePlayPause: Boolean,
    val canGoPrevious: Boolean,
    val canGoNext: Boolean,
    val canChangePlaybackPosition: Boolean,
    val canSkip: Boolean = canChangePlaybackPosition,
    val artwork: SystemMediaArtwork?,
)

internal interface SystemMediaSessionAdapter : AutoCloseable {
    fun setCommandListener(listener: (SystemMediaCommand) -> Unit)
    fun update(snapshot: SystemMediaSnapshot)
    fun clear()
    fun clearNowPlaying(artwork: SystemMediaArtwork?) = clear()
}

internal fun interface SystemMediaArtworkLoader {
    suspend fun load(source: Any): SystemMediaArtworkData?
}

internal class SystemMediaSessionController(
    private val adapter: SystemMediaSessionAdapter,
    private val artworkLoader: SystemMediaArtworkLoader,
    private val commandSink: (PlayerCommand) -> Unit,
    private val scope: CoroutineScope,
    private val requireMediaStarted: Boolean = false,
    private val beforeCommand: ((SystemMediaCommand) -> Boolean)? = null,
) : AutoCloseable {
    private sealed interface PublishedState {
        data object None : PublishedState
        data object Cleared : PublishedState
        data class Hidden(val artworkId: String?) : PublishedState
        data class Active(val snapshot: SystemMediaSnapshot) : PublishedState
    }

    private val logger = Logger.withTag("SystemMediaSession")
    private var disabled = false
    private var closed = false
    private var publishedState: PublishedState = PublishedState.None
    private var generation = 0L
    private var latestPositionSeconds = 0L
    private var artworkSources: List<Any>? = null
    private var loadedArtworkSource: Any? = null
    private var currentArtwork: SystemMediaArtwork? = null
    private var artworkJob: Job? = null
    private var latestSnapshot: SystemMediaSnapshot? = null

    init {
        adapter.setCommandListener(::onRemoteCommand)
    }

    fun update(state: PlayerState, engineReady: Boolean = true) {
        latestPositionSeconds = state.position
        if (closed || disabled) return
        val descriptor = state.toSystemMediaDescriptor(
            artwork = currentArtwork,
            engineReady = engineReady,
            requireMediaStarted = requireMediaStarted,
        )
        if (descriptor == null) {
            resetArtwork()
            latestSnapshot = null
            if (publishedState != PublishedState.Cleared) {
                runAdapterAction(nextState = PublishedState.Cleared) { adapter.clear() }
            }
            return
        }

        val shouldReloadArtwork = syncArtworkSources(descriptor.artworkSources)
        val snapshot = descriptor.snapshot?.copy(artwork = currentArtwork)
        latestSnapshot = snapshot
        publish(snapshot)

        if (!disabled && shouldReloadArtwork && descriptor.artworkSources.isNotEmpty()) {
            loadArtwork(
                sources = descriptor.artworkSources,
                artworkId = "${descriptor.mediaId}:${generation}",
                expectedGeneration = generation,
            )
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        cancelArtworkLoad()
        teardownAdapter()
    }

    private fun syncArtworkSources(nextSources: List<Any>): Boolean {
        val previousSources = artworkSources
        if (previousSources == nextSources) return false
        val loadedSource = loadedArtworkSource
        if (currentArtwork != null && loadedSource != null) {
            val loadedIndex = nextSources.indexOf(loadedSource)
            if (loadedIndex >= 0 && previousSources?.take(loadedIndex) == nextSources.take(
                    loadedIndex
                )
            ) {
                artworkSources = nextSources
                return false
            }
        }
        cancelArtworkLoad()
        artworkSources = nextSources
        loadedArtworkSource = null
        currentArtwork = null
        return true
    }

    private fun loadArtwork(
        sources: List<Any>,
        artworkId: String,
        expectedGeneration: Long,
    ) {
        artworkJob = scope.launch {
            var loadedSource: Any? = null
            var data: SystemMediaArtworkData? = null
            for (source in sources) {
                data = try {
                    artworkLoader.load(source)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    logger.w(throwable = failure) { "Now-playing artwork load failed" }
                    null
                }
                if (closed || disabled || generation != expectedGeneration) return@launch
                if (data != null) {
                    loadedSource = source
                    break
                }
            }
            loadedArtworkSource = loadedSource
            currentArtwork = data?.let { SystemMediaArtwork(id = artworkId, data = it) }
            val snapshot = latestSnapshot?.copy(artwork = currentArtwork)
            latestSnapshot = snapshot
            if (snapshot != null || publishedState is PublishedState.Hidden) {
                publish(snapshot)
            }
        }
    }

    private fun onRemoteCommand(command: SystemMediaCommand) {
        scope.launch {
            if (closed || disabled) return@launch
            if (beforeCommand?.invoke(command) == false) return@launch
            val playerCommand = when (command) {
                SystemMediaCommand.Play -> PlayerCommand.Paused(paused = false)
                SystemMediaCommand.Pause -> PlayerCommand.Paused(paused = true)
                SystemMediaCommand.TogglePlayPause -> PlayerCommand.PlayOrPause
                SystemMediaCommand.Previous -> PlayerCommand.PreviousMedia
                SystemMediaCommand.Next -> PlayerCommand.NextMedia
                is SystemMediaCommand.ChangePlaybackPosition -> {
                    if (!command.positionSeconds.isFinite() || command.positionSeconds < 0.0) {
                        return@launch
                    }
                    PlayerCommand.SeekTo(command.positionSeconds.roundToLong())
                }

                is SystemMediaCommand.SkipBy -> {
                    if (!command.offsetSeconds.isFinite()) return@launch
                    PlayerCommand.SeekTo((latestPositionSeconds + command.offsetSeconds).toLong())
                }
            }
            commandSink(playerCommand)
        }
    }

    private fun publish(snapshot: SystemMediaSnapshot?) {
        if (snapshot == null) {
            val nextState = PublishedState.Hidden(artworkId = currentArtwork?.id)
            if (nextState != publishedState) {
                runAdapterAction(nextState = nextState) { adapter.clearNowPlaying(currentArtwork) }
            }
        } else {
            val nextState = PublishedState.Active(snapshot)
            if (nextState != publishedState) {
                runAdapterAction(nextState = nextState) { adapter.update(snapshot) }
            }
        }
    }

    private fun runAdapterAction(nextState: PublishedState, action: () -> Unit) {
        if (closed || disabled) return
        try {
            action()
            publishedState = nextState
        } catch (throwable: Throwable) {
            disable(throwable)
        }
    }

    private fun disable(throwable: Throwable) {
        if (disabled) return
        disabled = true
        cancelArtworkLoad()
        logger.e(throwable = throwable) {
            "System media integration is disabled for this player session"
        }
        teardownAdapter()
    }

    private fun teardownAdapter() {
        try {
            adapter.clear()
        } catch (_: Throwable) {
        }
        try {
            adapter.close()
        } catch (_: Throwable) {
        }
    }

    private fun cancelArtworkLoad() {
        generation++
        artworkJob?.cancel()
        artworkJob = null
    }

    private fun resetArtwork() {
        cancelArtworkLoad()
        artworkSources = null
        loadedArtworkSource = null
        currentArtwork = null
    }
}

internal class SystemMediaSessionManager(
    playerState: StateFlow<PlayerState>,
    commandSink: (PlayerCommand) -> Unit,
    val adapter: SystemMediaSessionAdapter,
    artworkLoader: SystemMediaArtworkLoader,
    private val scope: CoroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate
    ),
) : AutoCloseable {
    private val controller = SystemMediaSessionController(
        adapter = adapter,
        artworkLoader = artworkLoader,
        commandSink = commandSink,
        scope = scope,
    )

    // StateFlow supplies the initial state; subscribe before returning to the player session.
    private val stateJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
        playerState.collect(controller::update)
    }

    override fun close() {
        stateJob.cancel()
        controller.close()
        scope.cancel()
    }
}

private data class SystemMediaDescriptor(
    val mediaId: String,
    val snapshot: SystemMediaSnapshot?,
    val artworkSources: List<Any>,
)

private fun PlayerState.toSystemMediaDescriptor(
    artwork: SystemMediaArtwork?,
    engineReady: Boolean,
    requireMediaStarted: Boolean,
): SystemMediaDescriptor? {
    if (playlist.isEmpty()) return null
    val validPlaylistPosition = playlistPosition.takeIf { it in playlist.indices }
    val pathIndex = validPlaylistPosition
        ?.takeIf { playlist[it].playlistMediaBean.url == path }
        ?: path?.let { currentPath ->
            playlist.indexOfFirst { it.playlistMediaBean.url == currentPath }
        }
            ?.takeIf { it >= 0 }
    val currentIndex = pathIndex ?: validPlaylistPosition ?: 0
    val queueIndex = validPlaylistPosition?.let { pathIndex ?: it }
    val currentMedia = playlist[currentIndex]
    // Match Android PiP: prefer the article/local cover, then try the decoded media image.
    val artworkSources = listOfNotNull(currentMedia.thumbnailAny, mediaThumbnail).distinct()
    val mediaId = currentMedia.playlistMediaBean.url
    if (requireMediaStarted && !mediaStarted) {
        return SystemMediaDescriptor(
            mediaId = mediaId,
            snapshot = null,
            artworkSources = artworkSources,
        )
    }
    val duration = duration.takeIf { it > 0L }?.toDouble()
    val position = duration?.let { position.coerceIn(0L, it.toLong()).toDouble() }
    val playing = mediaStarted && !paused
    val playbackFailed = lastPlaybackEnd?.reason == PlaybackEndReason.Error
    val effectiveRate = speed.toDouble().takeIf { it.isFinite() && it > 0.0 } ?: 1.0
    val canSeek = engineReady && !playbackFailed && mediaStarted && seekable
    val showTitle = currentMedia.article?.articleWithEnclosure?.article?.title.nonBlankOrNull()
        ?: currentMedia.playlistMediaBean.title.nonBlankOrNull()
        ?: mediaTitle.nonBlankOrNull()
        ?: currentMedia.playlistMediaBean.stableUrl.substringAfterLast("/").nonBlankOrNull()
    val showArtist = currentMedia.artist.nonBlankOrNull() ?: artist.nonBlankOrNull()
    val showAlbum = currentMedia.article?.feed?.title.nonBlankOrNull() ?: album.nonBlankOrNull()

    return SystemMediaDescriptor(
        mediaId = mediaId,
        snapshot = SystemMediaSnapshot(
            mediaId = mediaId,
            title = showTitle,
            artist = showArtist,
            album = showAlbum,
            durationSeconds = duration,
            positionSeconds = position,
            playbackRate = if (engineReady && playing && !loading) effectiveRate else 0.0,
            defaultPlaybackRate = effectiveRate,
            queueIndex = queueIndex,
            queueCount = playlist.size,
            isVideo = isVideo,
            playbackState = when {
                playbackFailed -> SystemPlaybackState.Stopped
                engineReady && playing -> SystemPlaybackState.Playing
                else -> SystemPlaybackState.Paused
            },
            canPlay = engineReady && (playbackFailed || !playing),
            canPause = engineReady && !playbackFailed && playing,
            canTogglePlayPause = engineReady,
            canGoPrevious = engineReady && queueIndex != null && queueIndex > 0,
            canGoNext = engineReady && queueIndex != null && queueIndex < playlist.lastIndex,
            canChangePlaybackPosition = canSeek && duration != null,
            canSkip = canSeek,
            artwork = artwork,
        ),
        artworkSources = artworkSources,
    )
}

private fun String?.nonBlankOrNull(): String? = this?.trim()?.takeIf(String::isNotEmpty)
