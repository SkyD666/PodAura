package com.skyd.podaura.ui.player

import co.touchlab.kermit.Logger
import coil3.PlatformContext
import com.skyd.podaura.ext.flowOf
import com.skyd.podaura.ext.getOrDefault
import com.skyd.podaura.model.preference.dataStore
import com.skyd.podaura.model.preference.player.BackgroundPlayPreference
import com.skyd.podaura.model.preference.player.PauseOnScreenOffPreference
import com.skyd.podaura.model.preference.player.PlayerForwardSecondsPreference
import com.skyd.podaura.model.preference.player.PlayerReplaySecondsPreference
import com.skyd.podaura.ui.component.imageLoaderBuilder
import com.skyd.podaura.ui.player.coordinator.PlayerCoordinator
import com.skyd.podaura.ui.player.coordinator.isReady
import com.skyd.podaura.ui.player.media.AppleMediaSessionAdapter
import com.skyd.podaura.ui.player.media.SystemMediaSessionController
import com.skyd.podaura.ui.player.media.loadAppleArtwork
import com.skyd.podaura.ui.player.media.updateAppleSkipIntervals
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.AVAudioSessionInterruptionNotification
import platform.AVFAudio.AVAudioSessionInterruptionOptionKey
import platform.AVFAudio.AVAudioSessionInterruptionOptionShouldResume
import platform.AVFAudio.AVAudioSessionInterruptionTypeBegan
import platform.AVFAudio.AVAudioSessionInterruptionTypeEnded
import platform.AVFAudio.AVAudioSessionInterruptionTypeKey
import platform.AVFAudio.AVAudioSessionMediaServicesWereResetNotification
import platform.AVFAudio.AVAudioSessionRouteChangeNotification
import platform.AVFAudio.AVAudioSessionRouteChangeReasonKey
import platform.AVFAudio.AVAudioSessionRouteChangeReasonOldDeviceUnavailable
import platform.AVFAudio.AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation
import platform.AVFAudio.setActive
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSNotification
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSOperationQueue
import platform.Foundation.create
import platform.MediaPlayer.MPMediaItemArtwork
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationProtectedDataDidBecomeAvailable
import platform.UIKit.UIApplicationProtectedDataWillBecomeUnavailable
import platform.UIKit.UIApplicationState.UIApplicationStateBackground
import platform.UIKit.UIImage

// AVAudioSession is shared across player lifetimes. Keep activation and teardown ordered.
private val audioSessionDispatcher = Dispatchers.IO.limitedParallelism(1)

/** App-lifetime system integration; never owned by the full-screen composable. */
internal class IosMediaSession(
    private val coordinator: PlayerCoordinator,
    private val onArtwork: (UIImage?) -> Unit,
) : AutoCloseable {
    private val audio = AVAudioSession.sharedInstance()
    private val center = NSNotificationCenter.defaultCenter
    private val imageLoader = lazy { PlatformContext.INSTANCE.imageLoaderBuilder().build() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val observers = mutableListOf<Any>()
    private val resumePolicy = PlaybackResumePolicy(
        initiallyBackground =
            UIApplication.sharedApplication.applicationState == UIApplicationStateBackground,
        initiallyScreenLocked = !UIApplication.sharedApplication.protectedDataAvailable,
        pauseOnScreenOff = dataStore.getOrDefault(PauseOnScreenOffPreference),
    )

    // Seed once when creating the session; system events use the subscription's latest values.
    private var backgroundEnabled = dataStore.getOrDefault(BackgroundPlayPreference)
    private var audioActivationGeneration = 0L
    private var requestedAudioActivationGeneration: Long? = null
    private var closed = false

    private val adapter = createIosMediaSessionAdapter(
        onArtwork = { image -> if (!closed) onArtwork(image) },
        isCommandReady = {
            !closed &&
                    coordinator.engineState.value.isReady &&
                    coordinator.playerState.value.mediaStarted
        },
    )
    private val mediaController = SystemMediaSessionController(
        adapter = adapter,
        artworkLoader = { source -> loadAppleArtwork(source, imageLoader.value) },
        commandSink = coordinator::onCommand,
        scope = scope,
        requireMediaStarted = true,
        beforeCommand = { command ->
            // Recheck availability after dispatching to the player's main thread.
            updateNowPlaying()
            adapter.isCommandEnabled(command)
        },
    )

    init {
        coordinator.onPlaybackCommand = ::userCommand
        coordinator.preparePlaybackCommand = ::preparePlaybackCommand
        scope.launch {
            dataStore.flowOf(PlayerForwardSecondsPreference, PlayerReplaySecondsPreference)
                .collect { (forward, replay) ->
                    updateAppleSkipIntervals(
                        forwardSeconds = forward,
                        replaySeconds = replay,
                    )
                }
        }
        observe(UIApplicationDidEnterBackgroundNotification) {
            if (resumePolicy.enterBackground(
                    playing = !coordinator.playerState.value.paused,
                    enabled = backgroundEnabled,
                )
            ) {
                systemPause(true)
            }
            updateNowPlaying()
        }
        observe(UIApplicationDidBecomeActiveNotification) {
            if (resumePolicy.enterForeground()) {
                systemPause(false)
            }
            // iOS can briefly become active between the lock warning and entering background.
            // Only ProtectedDataDidBecomeAvailable clears a lock, not application activation.
            updateNowPlaying()
        }
        observe(UIApplicationProtectedDataWillBecomeUnavailable) { setScreenLocked(true) }
        observe(UIApplicationProtectedDataDidBecomeAvailable) { setScreenLocked(false) }
        observe(AVAudioSessionInterruptionNotification) { notification ->
            val info = notification.userInfo.orEmpty()
            val type = (info[AVAudioSessionInterruptionTypeKey] as? NSNumber)?.unsignedIntegerValue
            if (type == AVAudioSessionInterruptionTypeBegan) {
                audioActivationGeneration++
                resumePolicy.beginInterruption(!coordinator.playerState.value.paused)
                systemPause(true)
            } else if (type == AVAudioSessionInterruptionTypeEnded) {
                val options =
                    (info[AVAudioSessionInterruptionOptionKey] as? NSNumber)?.unsignedIntegerValue
                        ?: 0u
                val resume = resumePolicy.endInterruption(
                    shouldResume = options and AVAudioSessionInterruptionOptionShouldResume != 0uL,
                    backgroundEnabled = backgroundEnabled,
                )
                if (resume) {
                    systemPause(false)
                }
            }
        }
        observe(AVAudioSessionRouteChangeNotification) { notification ->
            val reason = (notification.userInfo?.get(AVAudioSessionRouteChangeReasonKey) as? NSNumber)
                ?.unsignedIntegerValue
            if (reason == AVAudioSessionRouteChangeReasonOldDeviceUnavailable) {
                coordinator.onCommand(PlayerCommand.Paused(true))
            }
        }
        observe(AVAudioSessionMediaServicesWereResetNotification) {
            if (!coordinator.playerState.value.paused) {
                scope.launch {
                    if (!activateAudio()) systemPause(true)
                }
            }
        }
        scope.launch {
            combine(
                coordinator.playerState,
                coordinator.engineState,
                dataStore.flowOf(BackgroundPlayPreference, PauseOnScreenOffPreference),
            ) { state, engine, preferences -> Triple(state, engine, preferences) }
                .collect { (state, engine, preferences) ->
                    val (enabled, pauseOnScreenOff) = preferences
                    backgroundEnabled = enabled
                    resumePolicy.pauseOnScreenOff = pauseOnScreenOff
                    enforcePolicy(playing = !state.paused, ready = engine.isReady)
                    updateNowPlaying()
                }
        }
    }

    private fun setScreenLocked(locked: Boolean) {
        if (resumePolicy.setScreenLocked(
                locked = locked,
                playing = !coordinator.playerState.value.paused,
                backgroundEnabled = backgroundEnabled,
            )
        ) {
            systemPause(locked)
        }
        enforcePolicy()
        updateNowPlaying()
    }

    fun setPictureInPictureActive(active: Boolean) {
        if (resumePolicy.setPictureInPictureActive(active)) {
            systemPause(false)
        }
        enforcePolicy()
        updateNowPlaying()
    }

    private fun enforcePolicy(
        playing: Boolean = !coordinator.playerState.value.paused,
        ready: Boolean = coordinator.engineState.value.isReady,
    ) {
        if (resumePolicy.pauseWhenRequired(
                playing = playing,
                ready = ready,
                backgroundEnabled = backgroundEnabled,
            )
        ) {
            systemPause(true)
        }
    }

    private fun systemPause(paused: Boolean) = coordinator.setSystemPaused(paused)

    /** UI commands clear pending system resumes even if pause was already true. */
    private fun userCommand(command: PlayerCommand, intent: Boolean?) {
        val paused = coordinator.playerState.value.paused
        intent?.let { allowsResume ->
            audioActivationGeneration++
            requestedAudioActivationGeneration = audioActivationGeneration.takeIf { allowsResume }
            resumePolicy.userAction(
                allowsResume = allowsResume,
                explicitPlay = command.isExplicitPlay(paused),
            )
        }
    }

    private suspend fun preparePlaybackCommand(intent: Boolean?): Boolean {
        if (intent != true) return true
        return withContext(Dispatchers.Main.immediate) {
            if (closed) return@withContext false
            val generation = requestedAudioActivationGeneration
            val activated = activateAudio()
            if (closed) return@withContext false
            if (activated && generation != null && generation == audioActivationGeneration) {
                resumePolicy.audioSessionActivated()
            }
            activated
        }
    }

    private fun updateNowPlaying() {
        val state = coordinator.playerState.value
        UIApplication.sharedApplication.idleTimerDisabled =
            state.mediaStarted && !resumePolicy.background && !state.paused && state.isVideo
        mediaController.update(
            state = state,
            engineReady = coordinator.engineState.value.isReady,
        )
    }

    private suspend fun activateAudio(): Boolean = withContext(audioSessionDispatcher) {
        playerTrace("Player/AudioSessionActivate") {
            memScoped {
                val error = alloc<ObjCObjectVar<NSError?>>()
                if ((audio.category != AVAudioSessionCategoryPlayback &&
                            !audio.setCategory(AVAudioSessionCategoryPlayback, error.ptr)) ||
                    !audio.setActive(true, error.ptr)
                ) {
                    Logger.w(
                        "Audio session: ${error.value?.localizedDescription}",
                        tag = "IosMediaSession",
                    )
                    false
                } else {
                    true
                }
            }
        }
    }

    private fun observe(name: String?, block: (NSNotification) -> Unit) {
        observers += center.addObserverForName(name, null, NSOperationQueue.mainQueue) {
            it?.let(block)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        coordinator.onPlaybackCommand = null
        coordinator.preparePlaybackCommand = null
        observers.forEach(center::removeObserver)
        mediaController.close()
        scope.cancel()
        if (imageLoader.isInitialized()) imageLoader.value.shutdown()
        UIApplication.sharedApplication.idleTimerDisabled = false
        // This job must survive cancellation of the player session above.
        CoroutineScope(audioSessionDispatcher).launch {
            memScoped {
                val error = alloc<ObjCObjectVar<NSError?>>()
                if (!audio.setActive(
                        false,
                        AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation,
                        error.ptr,
                    )
                ) {
                    Logger.w(
                        "Audio session deactivation: ${error.value?.localizedDescription}",
                        tag = "IosMediaSession",
                    )
                }
            }
        }
    }
}

internal fun createIosMediaSessionAdapter(
    onArtwork: (UIImage?) -> Unit = {},
    isCommandReady: () -> Boolean = { true },
): AppleMediaSessionAdapter = AppleMediaSessionAdapter(
    createArtwork = { data ->
        val image = data.pngBytes.toUIImage() ?: return@AppleMediaSessionAdapter null
        onArtwork(image)
        MPMediaItemArtwork(image.size) { image }
    },
    onArtworkCleared = { onArtwork(null) },
    enableSkipCommands = true,
    keepPlayPauseEnabledWhenActive = true,
    isCommandReady = isCommandReady,
)

internal fun ByteArray.toUIImage(): UIImage? {
    if (isEmpty()) return null
    return usePinned {
        UIImage.imageWithData(
            NSData.create(
                bytes = it.addressOf(0),
                length = size.toULong(),
            )
        )
    }
}
