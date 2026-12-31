package com.skyd.podaura.ui.player.media

import com.skyd.podaura.model.bean.article.ArticleBean
import com.skyd.podaura.model.bean.article.ArticleWithEnclosureBean
import com.skyd.podaura.model.bean.article.ArticleWithFeed
import com.skyd.podaura.model.bean.article.RssMediaBean
import com.skyd.podaura.model.bean.feed.FeedBean
import com.skyd.podaura.model.bean.playlist.PlaylistMediaBean
import com.skyd.podaura.model.bean.playlist.PlaylistMediaWithArticleBean
import com.skyd.podaura.ui.player.PlaybackEnd
import com.skyd.podaura.ui.player.PlaybackEndReason
import com.skyd.podaura.ui.player.PlayerCommand
import com.skyd.podaura.ui.player.service.PlayerState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SystemMediaSessionControllerTest {
    @Test
    fun audioWithoutEmbeddedArtworkUsesArticleCoverBeforeFeedIcon() = runTest {
        val adapter = RecordingAdapter()
        val loaded = mutableListOf<String>()
        val controller = SystemMediaSessionController(
            adapter = adapter,
            artworkLoader = { source ->
                loaded += source.toString()
                SystemMediaArtworkData(pngBytes = byteArrayOf(1), width = 1, height = 1)
            },
            commandSink = {},
            scope = this,
        )
        val path = "https://example.com/audio.mp3"
        val state = playerState(paths = listOf(path), index = 0)
        val article = ArticleWithFeed(
            articleWithEnclosure = ArticleWithEnclosureBean(
                article = ArticleBean(
                    articleId = "article",
                    feedUrl = "feed",
                    image = "article.jpg",
                ),
                enclosures = emptyList(),
                categories = emptyList(),
                media = RssMediaBean(articleId = "article", image = " "),
            ),
            feed = FeedBean(url = "feed", icon = "feed.jpg"),
        )
        fun withArticle(value: ArticleWithFeed) = state.copy(
            playlist = listOf(state.playlist.single().copy(article = value)),
        )
        controller.update(withArticle(article))
        advanceUntilIdle()
        assertEquals(listOf("article.jpg"), loaded)
        assertIs<SystemMediaArtwork>(adapter.updates.last().artwork)

        val enclosure = article.articleWithEnclosure
        controller.update(
            withArticle(
                article.copy(
                    articleWithEnclosure = enclosure.copy(
                        media = RssMediaBean(articleId = "article", image = "episode.jpg")
                    ),
                )
            )
        )
        advanceUntilIdle()
        assertEquals(listOf("article.jpg", "episode.jpg"), loaded)

        controller.update(
            withArticle(
                article.copy(
                    articleWithEnclosure = enclosure.copy(
                        article = enclosure.article.copy(image = " ")
                    ),
                )
            )
        )
        advanceUntilIdle()
        assertEquals(listOf("article.jpg", "episode.jpg", "feed.jpg"), loaded)
        controller.close()
    }

    @Test
    fun managerPublishesCurrentStateAndStopsObservingAndDispatchingAfterClose() = runTest {
        val adapter = RecordingAdapter()
        val commands = mutableListOf<PlayerCommand>()
        val state = MutableStateFlow(
            playerState(
                paths = listOf("https://example.com/episode.mp3"),
                index = 0,
                duration = 120L,
            )
        )
        val manager = SystemMediaSessionManager(
            playerState = state,
            commandSink = commands::add,
            adapter = adapter,
            artworkLoader = { null },
            scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)),
        )
        try {
            assertEquals("Episode 1", adapter.updates.single().title)
            state.value = state.value.copy(position = 30L, paused = false)
            runCurrent()
            assertEquals(30.0, adapter.updates.last().positionSeconds)
            assertEquals(SystemPlaybackState.Playing, adapter.updates.last().playbackState)
            adapter.send(SystemMediaCommand.Pause)
            runCurrent()
            assertEquals(listOf<PlayerCommand>(PlayerCommand.Paused(true)), commands)

            manager.close()
            val updateCount = adapter.updates.size
            state.value = state.value.copy(position = 40L)
            adapter.send(SystemMediaCommand.Play)
            runCurrent()
            assertEquals(updateCount, adapter.updates.size)
            assertEquals(1, commands.size)
            assertEquals(1, adapter.clearCount)
            assertTrue(adapter.closed)
        } finally {
            manager.close()
        }
        assertEquals(1, adapter.clearCount)
    }

    @Test
    fun publishesMetadataAvailabilityAndMapsEveryRemoteCommand() = runTest {
        val adapter = RecordingAdapter()
        val commands = mutableListOf<PlayerCommand>()
        val controller = SystemMediaSessionController(
            adapter = adapter,
            artworkLoader = { null },
            commandSink = commands::add,
            scope = this,
        )

        controller.update(
            playerState(
                paths = listOf(
                    "https://example.com/first.mp3",
                    "https://example.com/second.mp3",
                ),
                index = 1,
                paused = false,
                seekable = true,
                duration = 120L,
                position = 30L,
                speed = 1.5f,
                album = "Season 4",
            ),
        )

        val snapshot = adapter.updates.single()
        assertEquals("Episode 2", snapshot.title)
        assertEquals("Presenter 2", snapshot.artist)
        assertEquals("Season 4", snapshot.album)
        assertEquals(120.0, snapshot.durationSeconds)
        assertEquals(30.0, snapshot.positionSeconds)
        assertEquals(1.5, snapshot.playbackRate)
        assertEquals(1.5, snapshot.defaultPlaybackRate)
        assertEquals(1, snapshot.queueIndex)
        assertEquals(2, snapshot.queueCount)
        assertTrue(snapshot.canGoPrevious)
        assertFalse(snapshot.canGoNext)
        assertTrue(snapshot.canChangePlaybackPosition)
        assertTrue(snapshot.canSkip)

        adapter.send(SystemMediaCommand.Play)
        adapter.send(SystemMediaCommand.Pause)
        adapter.send(SystemMediaCommand.TogglePlayPause)
        adapter.send(SystemMediaCommand.Previous)
        adapter.send(SystemMediaCommand.Next)
        adapter.send(SystemMediaCommand.ChangePlaybackPosition(42.6))
        adapter.send(SystemMediaCommand.SkipBy(15.0))
        adapter.send(SystemMediaCommand.SkipBy(-10.0))
        advanceUntilIdle()

        assertEquals(
            listOf(
                PlayerCommand.Paused(paused = false),
                PlayerCommand.Paused(paused = true),
                PlayerCommand.PlayOrPause,
                PlayerCommand.PreviousMedia,
                PlayerCommand.NextMedia,
                PlayerCommand.SeekTo(position = 43L),
                PlayerCommand.SeekTo(position = 45L),
                PlayerCommand.SeekTo(position = 20L),
            ),
            commands,
        )
        controller.close()
    }

    @Test
    fun firstQueueItemDisablesPreviousAndKeepsNextAvailable() = runTest {
        val adapter = RecordingAdapter()
        val controller = controller(adapter)

        controller.update(
            playerState(
                paths = listOf(
                    "https://example.com/first.mp3",
                    "https://example.com/second.mp3",
                ),
                index = 0,
            )
        )

        assertFalse(adapter.updates.single().canGoPrevious)
        assertTrue(adapter.updates.single().canGoNext)
        controller.close()
    }

    @Test
    fun currentPathWinsDuringAStalePlaylistPositionTransition() = runTest {
        val adapter = RecordingAdapter()
        val controller = controller(adapter)

        controller.update(
            playerState(
                paths = listOf(
                    "https://example.com/first.mp3",
                    "https://example.com/second.mp3",
                ),
                index = 1,
                playlistPosition = 0,
            )
        )

        val snapshot = adapter.updates.single()
        assertEquals("Episode 2", snapshot.title)
        assertTrue(snapshot.canGoPrevious)
        assertFalse(snapshot.canGoNext)
        controller.close()
    }

    @Test
    fun unsetPlaylistPositionDisablesQueueNavigationWhileKeepingMetadata() = runTest {
        val adapter = RecordingAdapter()
        val controller = controller(adapter)

        controller.update(
            playerState(
                paths = listOf(
                    "https://example.com/first.mp3",
                    "https://example.com/second.mp3",
                ),
                index = 0,
                playlistPosition = -1,
            )
        )

        val snapshot = adapter.updates.single()
        assertEquals("Episode 1", snapshot.title)
        assertNull(snapshot.queueIndex)
        assertFalse(snapshot.canGoPrevious)
        assertFalse(snapshot.canGoNext)
        controller.close()
    }

    @Test
    fun prefersEmbeddedTitleBeforeFilenameFallback() = runTest {
        val adapter = RecordingAdapter()
        val controller = controller(adapter)
        val path = "file:///media/episode.m4a"
        val item = PlaylistMediaWithArticleBean(
            playlistMediaBean = PlaylistMediaBean(
                playlistId = "playlist",
                url = path,
                articleId = null,
                orderPosition = 0.0,
                createTime = 0L,
            ),
            article = null,
        )
        val baseState = PlayerState(
            playlistId = "playlist",
            playlist = listOf(item),
            mediaStarted = true,
            path = path,
            mediaTitle = "Embedded title",
        )

        controller.update(baseState)
        assertEquals("Embedded title", adapter.updates.last().title)

        controller.update(baseState.copy(mediaTitle = " "))
        assertEquals("episode.m4a", adapter.updates.last().title)
        controller.close()
    }

    @Test
    fun requireMediaStartedClearsWhenUnstartedAndGatesControlsOnEngineReadiness() = runTest {
        val adapter = RecordingAdapter()
        val commands = mutableListOf<PlayerCommand>()
        var allowCommands = true
        val controller = SystemMediaSessionController(
            adapter = adapter,
            artworkLoader = { null },
            commandSink = commands::add,
            scope = this,
            requireMediaStarted = true,
            beforeCommand = { allowCommands },
        )
        val playing = playerState(
            paths = listOf(
                "https://example.com/first.mp3",
                "https://example.com/second.mp3",
            ),
            index = 0,
            paused = false,
            seekable = true,
            duration = 120L,
            position = 30L,
            speed = 1.5f,
        )

        controller.update(state = playing, engineReady = false)
        val unready = adapter.updates.last()
        assertEquals(0.0, unready.playbackRate)
        assertEquals(SystemPlaybackState.Paused, unready.playbackState)
        assertFalse(unready.canPlay)
        assertFalse(unready.canPause)
        assertFalse(unready.canTogglePlayPause)
        assertFalse(unready.canGoPrevious)
        assertFalse(unready.canGoNext)
        assertFalse(unready.canChangePlaybackPosition)
        assertFalse(unready.canSkip)

        controller.update(state = playing, engineReady = true)
        val ready = adapter.updates.last()
        assertEquals(1.5, ready.playbackRate)
        assertEquals(SystemPlaybackState.Playing, ready.playbackState)
        assertTrue(ready.canPause)
        assertTrue(ready.canGoNext)
        assertTrue(ready.canSkip)

        allowCommands = false
        adapter.send(SystemMediaCommand.Pause)
        advanceUntilIdle()
        assertTrue(commands.isEmpty())

        controller.update(state = playing.copy(mediaStarted = false), engineReady = true)
        assertEquals(1, adapter.clearNowPlayingCalls.size)
        controller.update(state = playing.copy(mediaStarted = false, position = 31L), engineReady = true)
        assertEquals(1, adapter.clearNowPlayingCalls.size)

        controller.close()
    }

    @Test
    fun requireMediaStartedKeepsArtworkAcrossEndFileAndClearsWhenQueueEmpties() = runTest {
        val adapter = RecordingAdapter()
        val loaded = mutableListOf<String>()
        val controller = SystemMediaSessionController(
            adapter = adapter,
            artworkLoader = { source ->
                loaded += source.toString()
                SystemMediaArtworkData(pngBytes = byteArrayOf(7), width = 10, height = 10)
            },
            commandSink = {},
            scope = this,
            requireMediaStarted = true,
        )
        val path = "/music/episode.mp3"
        val started = playerState(paths = listOf(path), index = 0)

        controller.update(state = started.copy(mediaStarted = false), engineReady = true)
        advanceUntilIdle()
        assertTrue(adapter.updates.isEmpty())
        assertEquals(0, adapter.clearCount)
        assertEquals(listOf("LocalMedia(file=$path)"), loaded)
        val initialArtwork = assertIs<SystemMediaArtwork>(adapter.clearNowPlayingCalls.last())

        controller.update(state = started, engineReady = true)
        assertEquals(initialArtwork, adapter.updates.last().artwork)
        assertEquals(1, loaded.size)

        controller.update(state = started.copy(mediaStarted = false), engineReady = true)
        assertEquals(initialArtwork, adapter.clearNowPlayingCalls.last())
        assertEquals(0, adapter.clearCount)
        assertEquals(1, loaded.size)

        controller.update(state = started, engineReady = true)
        assertEquals(initialArtwork, adapter.updates.last().artwork)
        assertEquals(1, loaded.size)

        controller.update(
            state = playerState(paths = listOf("https://example.com/no-cover.mp3"), index = 0)
                .copy(mediaStarted = false),
            engineReady = true,
        )
        assertNull(adapter.clearNowPlayingCalls.last())

        controller.update(state = PlayerState(), engineReady = true)
        assertEquals(1, adapter.clearCount)
        controller.close()
    }

    @Test
    fun duplicateUrlsInPlaylistUseMatchingPlaylistPosition() = runTest {
        val adapter = RecordingAdapter()
        val controller = controller(adapter)
        val url = "https://example.com/repeated.mp3"

        controller.update(
            playerState(
                paths = listOf(url, url),
                index = 1,
                playlistPosition = 1,
            )
        )

        val snapshot = adapter.updates.single()
        assertEquals("Episode 2", snapshot.title)
        assertEquals(1, snapshot.queueIndex)
        assertEquals(2, snapshot.queueCount)
        assertTrue(snapshot.canGoPrevious)
        assertFalse(snapshot.canGoNext)
        controller.close()
    }

    @Test
    fun beforeCommandCanRefreshPositionBeforeSkipByExecutes() = runTest {
        val adapter = RecordingAdapter()
        val commands = mutableListOf<PlayerCommand>()
        val initial = playerState(
            paths = listOf("https://example.com/episode.mp3"),
            index = 0,
            duration = 120L,
            position = 30L,
            seekable = true,
        )
        lateinit var controller: SystemMediaSessionController
        controller = SystemMediaSessionController(
            adapter = adapter,
            artworkLoader = { null },
            commandSink = commands::add,
            scope = this,
            beforeCommand = {
                controller.update(initial.copy(position = 50L))
                true
            },
        )

        controller.update(initial)
        adapter.send(SystemMediaCommand.SkipBy(15.0))
        advanceUntilIdle()

        assertEquals(listOf<PlayerCommand>(PlayerCommand.SeekTo(65L)), commands)
        controller.close()
    }

    @Test
    fun unknownOrNonSeekableMediaDisablesPositionCommand() = runTest {
        val adapter = RecordingAdapter()
        val controller = controller(adapter)

        controller.update(
            playerState(
                paths = listOf("https://example.com/live"),
                index = 0,
                seekable = false,
                duration = 0L,
            )
        )

        val snapshot = adapter.updates.single()
        assertNull(snapshot.durationSeconds)
        assertNull(snapshot.positionSeconds)
        assertFalse(snapshot.canChangePlaybackPosition)
        assertFalse(snapshot.canSkip)
        controller.close()
    }

    @Test
    fun everyPositionTickIsPublishedToTheSystemTimeline() = runTest {
        val adapter = RecordingAdapter()
        val controller = controller(adapter)
        val initial = playerState(
            paths = listOf("https://example.com/episode.mp3"),
            index = 0,
            seekable = true,
            duration = 120L,
            position = 10L,
        )

        controller.update(initial)
        controller.update(initial.copy(position = 11L))
        assertEquals(2, adapter.updates.size)

        controller.update(initial.copy(position = 11L))
        controller.update(initial.copy(position = 70L))
        assertEquals(3, adapter.updates.size)
        assertEquals(70.0, adapter.updates.last().positionSeconds)
        controller.close()
    }

    @Test
    fun loadingPauseAndEndKeepMetadataWithTheCorrectPlaybackRate() = runTest {
        val adapter = RecordingAdapter()
        val controller = controller(adapter)
        val playing = playerState(
            paths = listOf("https://example.com/episode.mp3"),
            index = 0,
            paused = false,
            seekable = true,
            duration = 120L,
            speed = 1.5f,
        )

        controller.update(playing.copy(loading = true))
        assertEquals(0.0, adapter.updates.last().playbackRate)
        assertEquals(1.5, adapter.updates.last().defaultPlaybackRate)
        controller.update(playing.copy(loading = false))
        assertEquals(1.5, adapter.updates.last().playbackRate)
        controller.update(playing.copy(paused = true, loading = false))
        assertEquals(SystemPlaybackState.Paused, adapter.updates.last().playbackState)
        assertEquals(0.0, adapter.updates.last().playbackRate)
        assertTrue(adapter.updates.last().canPlay)

        controller.update(playing.copy(paused = true, mediaStarted = false))
        val ended = adapter.updates.last()
        assertEquals("Episode 1", ended.title)
        assertEquals(SystemPlaybackState.Paused, ended.playbackState)
        assertTrue(ended.canPlay)
        assertFalse(ended.canPause)
        assertFalse(ended.canChangePlaybackPosition)
        assertEquals(0, adapter.clearCount)
        controller.close()
    }

    @Test
    fun playbackErrorPublishesStoppedStateAndKeepsRetryAvailable() = runTest {
        val adapter = RecordingAdapter()
        val controller = controller(adapter)

        controller.update(
            playerState(
                paths = listOf("https://example.com/episode.mp3"),
                index = 0,
                playbackEnd = PlaybackEnd(
                    reason = PlaybackEndReason.Error,
                    errorCode = -13,
                    playlistEntryId = 42L,
                    path = "https://example.com/episode.mp3",
                ),
            )
        )

        val snapshot = adapter.updates.single()
        assertEquals(SystemPlaybackState.Stopped, snapshot.playbackState)
        assertTrue(snapshot.canPlay)
        assertFalse(snapshot.canPause)
        assertFalse(snapshot.canChangePlaybackPosition)
        controller.close()
    }

    @Test
    fun staleArtworkResultCannotOverwriteTheNewMedia() = runTest {
        val adapter = RecordingAdapter()
        val loads = mutableMapOf<String, CompletableDeferred<SystemMediaArtworkData?>>()
        val loader = SystemMediaArtworkLoader { source ->
            val key = source.toString()
            withContext(NonCancellable) {
                loads.getOrPut(key, ::CompletableDeferred).await()
            }
        }
        val controller = SystemMediaSessionController(
            adapter = adapter,
            artworkLoader = loader,
            commandSink = {},
            scope = this,
        )
        val paths = listOf("/music/first.mp3", "/music/second.mp3")

        controller.update(playerState(paths = paths, index = 0))
        runCurrent()
        controller.update(playerState(paths = paths, index = 1))
        runCurrent()

        loads.getValue("LocalMedia(file=/music/first.mp3)").complete(
            SystemMediaArtworkData(pngBytes = byteArrayOf(1), width = 100, height = 100)
        )
        loads.getValue("LocalMedia(file=/music/second.mp3)").complete(
            SystemMediaArtworkData(pngBytes = byteArrayOf(2), width = 200, height = 200)
        )
        advanceUntilIdle()

        val artwork = assertIs<SystemMediaArtwork>(adapter.updates.last().artwork)
        assertTrue(artwork.id.startsWith("/music/second.mp3:"))
        assertContentEquals(byteArrayOf(2), artwork.data.pngBytes)
        controller.close()
    }

    @Test
    fun artworkFailureLeavesControlsAndMetadataActive() = runTest {
        val adapter = RecordingAdapter()
        val controller = SystemMediaSessionController(
            adapter = adapter,
            artworkLoader = SystemMediaArtworkLoader { error("decode failed") },
            commandSink = {},
            scope = this,
        )

        controller.update(playerState(paths = listOf("/music/episode.mp3"), index = 0))
        advanceUntilIdle()

        assertFalse(adapter.closed)
        assertEquals("Episode 1", adapter.updates.last().title)
        assertNull(adapter.updates.last().artwork)
        controller.close()
    }

    @Test
    fun adapterFailureDisablesOnlyTheSystemMediaController() = runTest {
        val adapter = RecordingAdapter().apply {
            updateFailure = IllegalStateException("native update failed")
        }
        val commands = mutableListOf<PlayerCommand>()
        val controller = SystemMediaSessionController(
            adapter = adapter,
            artworkLoader = SystemMediaArtworkLoader { null },
            commandSink = commands::add,
            scope = this,
        )

        controller.update(playerState(paths = listOf("https://example.com/episode"), index = 0))
        adapter.send(SystemMediaCommand.TogglePlayPause)
        advanceUntilIdle()

        assertTrue(adapter.closed)
        assertTrue(adapter.clearCount > 0)
        assertTrue(commands.isEmpty())
        controller.close()
    }

    @Test
    fun emptyQueueClearsTheSystemSession() = runTest {
        val adapter = RecordingAdapter()
        val controller = controller(adapter)

        controller.update(playerState(paths = listOf("https://example.com/episode"), index = 0))
        controller.update(PlayerState())

        assertEquals(1, adapter.clearCount)
        controller.close()
        assertTrue(adapter.closed)
    }

    @Test
    fun closingIsIdempotentAndStopsRemoteCommands() = runTest {
        val adapter = RecordingAdapter()
        val commands = mutableListOf<PlayerCommand>()
        val controller = SystemMediaSessionController(
            adapter = adapter,
            artworkLoader = SystemMediaArtworkLoader { null },
            commandSink = commands::add,
            scope = this,
        )

        controller.update(playerState(paths = listOf("https://example.com/episode"), index = 0))
        controller.close()
        controller.close()
        adapter.send(SystemMediaCommand.TogglePlayPause)
        advanceUntilIdle()

        assertEquals(1, adapter.clearCount)
        assertTrue(adapter.closed)
        assertTrue(commands.isEmpty())
    }

    private fun TestScope.controller(
        adapter: RecordingAdapter,
    ) = SystemMediaSessionController(
        adapter = adapter,
        artworkLoader = { null },
        commandSink = {},
        scope = this,
    )

    private fun playerState(
        paths: List<String>,
        index: Int,
        paused: Boolean = true,
        seekable: Boolean = false,
        duration: Long = 0L,
        position: Long = 0L,
        speed: Float = 1f,
        album: String? = null,
        playlistPosition: Int = index,
        playbackEnd: PlaybackEnd? = null,
    ): PlayerState {
        val playlist = paths.mapIndexed { itemIndex, path ->
            val bean = PlaylistMediaBean(
                playlistId = "playlist",
                url = path,
                articleId = null,
                orderPosition = itemIndex.toDouble(),
                createTime = itemIndex.toLong(),
            ).apply {
                title = "Episode ${itemIndex + 1}"
                artist = "Presenter ${itemIndex + 1}"
            }
            PlaylistMediaWithArticleBean(playlistMediaBean = bean, article = null)
        }
        return PlayerState(
            playlistId = "playlist",
            playlist = playlist,
            mediaStarted = true,
            seekable = seekable,
            path = paths[index],
            speed = speed,
            album = album,
            position = position,
            duration = duration,
            playlistPosition = playlistPosition,
            paused = paused,
            idling = false,
            lastPlaybackEnd = playbackEnd,
        )
    }

    private class RecordingAdapter : SystemMediaSessionAdapter {
        val updates = mutableListOf<SystemMediaSnapshot>()
        val clearNowPlayingCalls = mutableListOf<SystemMediaArtwork?>()
        var clearCount = 0
        var closed = false
        var updateFailure: Throwable? = null
        private var listener: ((SystemMediaCommand) -> Unit)? = null

        override fun setCommandListener(listener: (SystemMediaCommand) -> Unit) {
            this.listener = listener
        }

        override fun update(snapshot: SystemMediaSnapshot) {
            updateFailure?.let { throw it }
            updates += snapshot
        }

        override fun clear() {
            clearCount++
        }

        override fun clearNowPlaying(artwork: SystemMediaArtwork?) {
            clearNowPlayingCalls += artwork
        }

        override fun close() {
            closed = true
        }

        fun send(command: SystemMediaCommand) {
            assertIs<(SystemMediaCommand) -> Unit>(listener).invoke(command)
        }
    }
}
