package com.skyd.podaura.ui.player

import androidx.datastore.preferences.core.edit
import com.skyd.podaura.di.dataStoreModule
import com.skyd.podaura.model.bean.playlist.PlaylistMediaBean
import com.skyd.podaura.model.bean.playlist.PlaylistMediaWithArticleBean
import com.skyd.podaura.model.preference.dataStore
import com.skyd.podaura.model.preference.player.BackgroundPlayPreference
import com.skyd.podaura.model.preference.player.PauseOnScreenOffPreference
import com.skyd.podaura.model.repository.player.IPlayerRepository
import com.skyd.podaura.ui.player.coordinator.PlayerCoordinator
import com.skyd.podaura.ui.player.coordinator.PlayerEngineState
import com.skyd.podaura.ui.player.coordinator.isReady
import com.skyd.podaura.ui.player.media.SystemMediaArtworkData
import com.skyd.podaura.ui.player.media.SystemMediaCommand
import com.skyd.podaura.ui.player.media.SystemMediaSessionController
import com.skyd.podaura.ui.player.media.updateAppleSkipIntervals
import com.skyd.podaura.ui.player.mpv.MPV
import com.skyd.podaura.ui.player.service.PlayerState
import io.ktor.client.HttpClient
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.jetbrains.skia.Bitmap
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.koin.dsl.onClose
import platform.Foundation.NSData
import platform.Foundation.NSDate
import platform.Foundation.NSFileManager
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSRunLoop
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.create
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.runUntilDate
import platform.Foundation.timeIntervalSinceNow
import platform.Foundation.writeToFile
import platform.MediaPlayer.MPMediaItemPropertyAlbumTitle
import platform.MediaPlayer.MPMediaItemPropertyArtist
import platform.MediaPlayer.MPMediaItemPropertyPlaybackDuration
import platform.MediaPlayer.MPMediaItemPropertyPodcastTitle
import platform.MediaPlayer.MPMediaItemPropertyTitle
import platform.MediaPlayer.MPNowPlayingInfoCenter
import platform.MediaPlayer.MPNowPlayingInfoMediaTypeAudio
import platform.MediaPlayer.MPNowPlayingInfoPropertyDefaultPlaybackRate
import platform.MediaPlayer.MPNowPlayingInfoPropertyElapsedPlaybackTime
import platform.MediaPlayer.MPNowPlayingInfoPropertyMediaType
import platform.MediaPlayer.MPNowPlayingInfoPropertyPlaybackQueueCount
import platform.MediaPlayer.MPNowPlayingInfoPropertyPlaybackQueueIndex
import platform.MediaPlayer.MPNowPlayingInfoPropertyPlaybackRate
import platform.MediaPlayer.MPRemoteCommandCenter
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationProtectedDataDidBecomeAvailable
import platform.UIKit.UIApplicationProtectedDataWillBecomeUnavailable
import platform.UIKit.UIImage
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IosMediaSessionTest {
    @Test
    fun lockPauseSurvivesTransientActiveNotification() {
        startKoin { modules(dataStoreModule, module {
            single(named("coil")) { HttpClient() }.onClose { it?.close() }
            single<IPlayerRepository> { object : IPlayerRepository {
                override fun requestLastPlayPosition(path: String, fallbackPath: String?) = flowOf(0L)
                override fun insertPlayHistory(path: String, duration: Long, articleId: String?) = flowOf(Unit)
                override fun updateLastPlayPosition(path: String, lastPlayPosition: Long, duration: Long, articleId: String?) = flowOf(Unit)
            } }
        }) }
        val path = NSTemporaryDirectory() + "podaura-lock-pause-test.wav"
        AppleMpvIntegrationTest().silentWave().usePinned {
            NSData.create(bytes = it.addressOf(0), length = it.get().size.toULong()).writeToFile(path, true)
        }
        var coordinator: PlayerCoordinator? = null
        var session: IosMediaSession? = null
        try {
            runBlocking {
                dataStore.edit {
                    it[BackgroundPlayPreference.key] = true
                    it[PauseOnScreenOffPreference.key] = true
                }
            }
            val player = PlayerCoordinator().also { coordinator = it }
            awaitPlayback { player.engineState.value == PlayerEngineState.AwaitingMedia }
            player.renderPlayer.setPropertyString("ao", "null")
            session = IosMediaSession(player) {}
            val pauses = mutableListOf<Boolean>()
            // Exercise the real SystemPause actor channel and observe native playback changes.
            // Keep this test focused on notification routing, without activating system audio.
            player.preparePlaybackCommand = { true }
            fun notify(name: String?) = NSNotificationCenter.defaultCenter
                .postNotificationName(name, `object` = null)
            notify(UIApplicationProtectedDataDidBecomeAvailable)
            notify(UIApplicationDidBecomeActiveNotification)
            player.onCommand(PlayerCommand.LoadList(listOf(media(path))))
            awaitPlayback { player.engineState.value.isReady && !player.playerState.value.paused }
            var lastPaused = false
            player.addObserver { event ->
                if (event is PlayerEvent.Paused && event.value != lastPaused) {
                    lastPaused = event.value
                    pauses += event.value
                }
            }
            fun awaitPaused(paused: Boolean) {
                awaitPlayback { player.playerState.value.paused == paused && lastPaused == paused }
                // Process policy collectors too, so an unwanted automatic resume is observed.
                NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.1))
            }
            // Observed on a physical iPhone: lock warning -> active -> background.
            notify(UIApplicationProtectedDataWillBecomeUnavailable)
            awaitPaused(true)
            assertEquals(listOf(true), pauses)
            notify(UIApplicationDidBecomeActiveNotification)
            notify(UIApplicationDidEnterBackgroundNotification)
            awaitPaused(true)
            assertEquals(listOf(true), pauses)
            assertTrue(player.playerState.value.paused)

            notify(UIApplicationProtectedDataDidBecomeAvailable)
            notify(UIApplicationProtectedDataDidBecomeAvailable)
            notify(UIApplicationDidBecomeActiveNotification)
            awaitPaused(false)
            assertEquals(listOf(true, false), pauses)
            assertFalse(player.playerState.value.paused)

            notify(UIApplicationProtectedDataWillBecomeUnavailable)
            awaitPaused(true)
            player.onCommand(PlayerCommand.Paused(true))
            notify(UIApplicationDidBecomeActiveNotification)
            awaitPaused(true)
            notify(UIApplicationDidEnterBackgroundNotification)
            notify(UIApplicationProtectedDataDidBecomeAvailable)
            notify(UIApplicationDidBecomeActiveNotification)
            awaitPaused(true)
            assertTrue(player.playerState.value.paused)
            assertEquals(1, pauses.count { !it })
        } finally {
            session?.close()
            coordinator?.let { player ->
                player.onCommand(PlayerCommand.Destroy)
                var destroyed = false
                CoroutineScope(Dispatchers.Main).launch {
                    player.awaitDestroyed()
                    destroyed = true
                }
                awaitPlayback { destroyed }
            }
            NSFileManager.defaultManager.removeItemAtPath(path, null)
            stopKoin()
        }
    }

    private fun awaitPlayback(condition: () -> Boolean) {
        val deadline = NSDate.dateWithTimeIntervalSinceNow(15.0)
        while (!condition() && deadline.timeIntervalSinceNow > 0) {
            NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.01))
        }
        assertTrue(condition(), "Timed out waiting for native playback")
    }

    @Test
    fun iosAudioOutputDisablesMixingForNowPlaying() {
        val player = MPV()
        try {
            player.option("config", "no")
            player.option("audio-exclusive", "no")
            player.initialize()
            assertEquals("audiounit", player.getPropertyString("ao"))
            assertTrue(player.getPropertyBoolean("audio-exclusive"))
        } finally {
            player.destroy()
        }
    }

    @Test
    fun systemControlsFollowPlayerStateAndClearWithTheMedia() {
        val remote = MPRemoteCommandCenter.sharedCommandCenter()
        val center = MPNowPlayingInfoCenter.defaultCenter()
        val commands = listOf(
            remote.playCommand,
            remote.pauseCommand,
            remote.togglePlayPauseCommand,
            remote.previousTrackCommand,
            remote.nextTrackCommand,
            remote.changePlaybackPositionCommand,
            remote.skipForwardCommand,
            remote.skipBackwardCommand,
        )
        val playlist = listOf(media("first"), media("last"))
        val playing = PlayerState(
            playlist = playlist,
            path = "first",
            playlistPosition = 0,
            mediaStarted = true,
            paused = false,
            seekable = true,
            duration = 120,
            position = 30,
            speed = 1.5f,
            mediaTitle = "Embedded title",
            artist = "Embedded artist",
            album = "Podcast show",
            loop = LoopMode.LoopPlaylist,
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val adapter = createIosMediaSessionAdapter()
        val controller = SystemMediaSessionController(
            adapter = adapter,
            artworkLoader = { null },
            commandSink = {},
            scope = scope,
            requireMediaStarted = true,
        )

        fun publish(state: PlayerState, ready: Boolean = true) =
            controller.update(state = state, engineReady = ready)

        fun number(key: String?) =
            (assertNotNull(center.nowPlayingInfo)[key] as NSNumber).doubleValue

        try {
            publish(playing)
            val info = assertNotNull(center.nowPlayingInfo)
            assertEquals("App title", info[MPMediaItemPropertyTitle])
            assertEquals("App artist", info[MPMediaItemPropertyArtist])
            assertEquals("Podcast show", info[MPMediaItemPropertyAlbumTitle])
            assertEquals("Podcast show", info[MPMediaItemPropertyPodcastTitle])
            assertEquals(120.0, number(MPMediaItemPropertyPlaybackDuration))
            assertEquals(30.0, number(MPNowPlayingInfoPropertyElapsedPlaybackTime))
            assertEquals(1.5, number(MPNowPlayingInfoPropertyPlaybackRate))
            assertEquals(0.0, number(MPNowPlayingInfoPropertyPlaybackQueueIndex))
            assertEquals(2.0, number(MPNowPlayingInfoPropertyPlaybackQueueCount))
            assertEquals(
                MPNowPlayingInfoMediaTypeAudio.toDouble(),
                number(MPNowPlayingInfoPropertyMediaType),
            )
            assertTrue(adapter.isCommandEnabled(SystemMediaCommand.Play))
            assertTrue(adapter.isCommandEnabled(SystemMediaCommand.Pause))
            assertTrue(adapter.isCommandEnabled(SystemMediaCommand.TogglePlayPause))
            assertFalse(adapter.isCommandEnabled(SystemMediaCommand.Previous))
            assertTrue(adapter.isCommandEnabled(SystemMediaCommand.Next))
            assertTrue(adapter.isCommandEnabled(SystemMediaCommand.ChangePlaybackPosition(10.0)))
            assertTrue(adapter.isCommandEnabled(SystemMediaCommand.SkipBy(15.0)))
            assertTrue(adapter.isCommandEnabled(SystemMediaCommand.SkipBy(-10.0)))
            assertFalse(remote.previousTrackCommand.enabled)
            assertTrue(remote.nextTrackCommand.enabled)
            assertTrue(remote.skipForwardCommand.enabled)
            assertTrue(remote.skipBackwardCommand.enabled)

            publish(playing.copy(path = "last", playlistPosition = 1, paused = true))
            assertTrue(remote.previousTrackCommand.enabled)
            assertFalse(remote.nextTrackCommand.enabled)
            assertTrue(remote.playCommand.enabled)
            assertTrue(remote.togglePlayPauseCommand.enabled)
            assertEquals(0.0, number(MPNowPlayingInfoPropertyPlaybackRate))
            assertEquals(1.5, number(MPNowPlayingInfoPropertyDefaultPlaybackRate))

            publish(playing.copy(loading = true, seekable = false))
            assertEquals(0.0, number(MPNowPlayingInfoPropertyPlaybackRate))
            assertFalse(adapter.isCommandEnabled(SystemMediaCommand.ChangePlaybackPosition(10.0)))
            assertFalse(adapter.isCommandEnabled(SystemMediaCommand.SkipBy(15.0)))
            assertFalse(adapter.isCommandEnabled(SystemMediaCommand.SkipBy(-10.0)))
            assertFalse(remote.changePlaybackPositionCommand.enabled)
            assertFalse(remote.skipForwardCommand.enabled)
            assertFalse(remote.skipBackwardCommand.enabled)
            publish(playing)
            assertEquals(1.5, number(MPNowPlayingInfoPropertyPlaybackRate))
            assertTrue(remote.changePlaybackPositionCommand.enabled)

            publish(playing, ready = false)
            assertTrue(commands.none { it.enabled })
            assertFalse(adapter.isCommandEnabled(SystemMediaCommand.Play))
            assertFalse(adapter.isCommandEnabled(SystemMediaCommand.Pause))
            assertEquals(0.0, number(MPNowPlayingInfoPropertyPlaybackRate))

            publish(playing.copy(playlist = listOf(media("first", " ", ""))))
            assertFalse(remote.previousTrackCommand.enabled)
            assertFalse(remote.nextTrackCommand.enabled)
            assertEquals("Embedded title", center.nowPlayingInfo?.get(MPMediaItemPropertyTitle))
            assertEquals("Embedded artist", center.nowPlayingInfo?.get(MPMediaItemPropertyArtist))

            publish(playing.copy(playlistPosition = -1))
            assertFalse(remote.previousTrackCommand.enabled)
            assertFalse(remote.nextTrackCommand.enabled)

            // EndFile clears mediaStarted while other state may still describe the old item.
            publish(playing.copy(mediaStarted = false))
            assertNull(center.nowPlayingInfo)
            assertTrue(commands.none { it.enabled })
            publish(playing)
            assertNotNull(center.nowPlayingInfo)
            assertTrue(remote.pauseCommand.enabled)
        } finally {
            controller.close()
            scope.cancel()
        }
    }

    @Test
    fun iosAdapterPreservesArtworkCallbackAcrossEndFileAndClearsWhenQueueEmpties() = runTest {
        val center = MPNowPlayingInfoCenter.defaultCenter()
        val artworkUpdates = mutableListOf<UIImage?>()
        val pngBytes = Base64.decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUB" +
                    "AScY42YAAAAASUVORK5CYII="
        )
        val adapter = createIosMediaSessionAdapter(onArtwork = { artworkUpdates += it })
        val controller = SystemMediaSessionController(
            adapter = adapter,
            artworkLoader = {
                SystemMediaArtworkData(pngBytes = pngBytes, width = 1, height = 1)
            },
            commandSink = {},
            scope = this,
            requireMediaStarted = true,
        )
        val path = "/audio/episode.mp3"
        val playing = PlayerState(
            playlist = listOf(media(path)),
            path = path,
            playlistPosition = 0,
            mediaStarted = true,
            paused = false,
            duration = 120,
            position = 10,
        )
        val fallbackCover = Bitmap().apply { allocN32Pixels(1, 1) }
        try {
            controller.update(state = playing, engineReady = true)
            advanceUntilIdle()
            assertEquals(1, artworkUpdates.size)
            assertNotNull(artworkUpdates.last())
            assertNotNull(center.nowPlayingInfo)

            controller.update(
                state = playing.copy(mediaThumbnail = fallbackCover),
                engineReady = true,
            )
            advanceUntilIdle()
            assertEquals(1, artworkUpdates.size)
            assertNotNull(artworkUpdates.last())

            controller.update(state = playing.copy(mediaStarted = false), engineReady = true)
            assertNull(center.nowPlayingInfo)
            assertEquals(1, artworkUpdates.size)
            assertNotNull(artworkUpdates.last())

            controller.update(state = PlayerState(), engineReady = true)
            assertEquals(2, artworkUpdates.size)
            assertNull(artworkUpdates.last())
        } finally {
            controller.close()
            fallbackCover.close()
        }
    }

    @Test
    fun nowPlayingUsesEmbeddedTitleBeforeFilenameFallback() {
        val path = "file:///media/episode.m4a"
        val item = media(path, title = null)
        val playing = PlayerState(
            playlist = listOf(item),
            path = path,
            mediaStarted = true,
            mediaTitle = "Embedded title",
        )
        val center = MPNowPlayingInfoCenter.defaultCenter()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val controller = SystemMediaSessionController(
            adapter = createIosMediaSessionAdapter(),
            artworkLoader = { null },
            commandSink = {},
            scope = scope,
            requireMediaStarted = true,
        )
        try {
            // The bean's display title already includes the filename fallback.
            assertEquals("episode.m4a", item.title)
            controller.update(state = playing, engineReady = true)
            assertEquals("Embedded title", center.nowPlayingInfo?.get(MPMediaItemPropertyTitle))

            for (embeddedTitle in listOf(null, "", " ")) {
                controller.update(
                    state = playing.copy(mediaTitle = embeddedTitle),
                    engineReady = true,
                )
                assertEquals("episode.m4a", center.nowPlayingInfo?.get(MPMediaItemPropertyTitle))
            }
        } finally {
            controller.close()
            scope.cancel()
        }
    }

    @Test
    fun skipIntervalsTrackChangedSettingsAndUsePositiveReplayIntervals() {
        val remote = MPRemoteCommandCenter.sharedCommandCenter()
        try {
            for ((forward, replay) in listOf(10 to -10, 45 to -20, 300 to -5)) {
                updateAppleSkipIntervals(forwardSeconds = forward, replaySeconds = replay)
                assertEquals(
                    forward,
                    (remote.skipForwardCommand.preferredIntervals.single() as NSNumber).intValue
                )
                assertEquals(
                    -replay,
                    (remote.skipBackwardCommand.preferredIntervals.single() as NSNumber).intValue
                )
            }
        } finally {
            updateAppleSkipIntervals(forwardSeconds = 10, replaySeconds = -10)
        }
    }

    private fun media(path: String, title: String? = "App title", artist: String = "App artist") =
        PlaylistMediaWithArticleBean(
            PlaylistMediaBean("test", path, null, 0.0, 0).apply {
                this.title = title
                this.artist = artist
            },
            article = null,
        )
}
