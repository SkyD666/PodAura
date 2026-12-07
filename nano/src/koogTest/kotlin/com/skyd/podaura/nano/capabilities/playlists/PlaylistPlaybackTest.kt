package com.skyd.podaura.nano.capabilities.playlists

import com.skyd.podaura.api.model.bean.playlist.Playlist
import com.skyd.podaura.api.model.bean.playlist.PlaylistContents
import com.skyd.podaura.api.model.bean.playlist.PlaylistEdit
import com.skyd.podaura.api.model.bean.playlist.PlaylistEditOptions
import com.skyd.podaura.api.model.bean.playlist.PlaylistEntry
import com.skyd.podaura.api.model.bean.playlist.PlaylistMediaSort
import com.skyd.podaura.api.model.bean.playlist.QueueIdentity
import com.skyd.podaura.api.model.repository.IPlayerController
import com.skyd.podaura.api.model.repository.PlaylistPlayResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaylistPlaybackTest {
    @Test
    fun recoveryKeepsTheTargetAndPriorEditWithoutStoringTheLaunchUrl() {
        val target = Playlist(
            id = "weekend",
            name = "集".repeat(30_000),
            count = 1,
            createdAt = 0,
            mediaSort = PlaylistMediaSort.MANUAL,
        )
        val prior = PlaylistPlan(PlaylistOperation.ADD).result(PlaylistOutcome.APPLIED).facts
        val opening = PlaylistCard(
            facts = prior,
            phase = PlaylistPhase.OPENING,
            playlist = target,
            playback = PlaylistStart(
                url = "https://media.example/episode.mp3?secret=" + "x".repeat(30_000),
                title = "节".repeat(30_000),
            ),
        )
        val checkpoint = opening.playbackCheckpoint()
        assertNull(checkpoint.playback)
        assertEquals(PlaylistPhase.OPENING, checkpoint.phase)
        assertEquals(target.id, checkpoint.playlist?.id)
        assertTrue(checkpoint.retainedBytes < 4_096)
        assertEquals(prior, checkpoint.facts.dropLast(1))
        val unknown = checkpoint.facts.last()
        assertEquals(JsonPrimitive(PlaylistOutcome.PLAYBACK_OUTCOME_UNKNOWN.name), unknown[PlaylistFactKey.OUTCOME])
        assertEquals(JsonPrimitive(target.id), unknown["targetId"])
        assertEquals(JsonPrimitive(target.name.take(200)), unknown["playlist"])
        assertEquals(JsonPrimitive("episode.mp3"), unknown["file"])

        val finished = opening.playbackResult(PlaylistPlayResult.STARTED)
        val observed = finished.facts.last()
        assertEquals(PlaylistPhase.FINISHED, finished.phase)
        assertEquals(prior, finished.facts.dropLast(1))
        assertEquals(JsonPrimitive(PlaylistPlayResult.STARTED.name), observed[PlaylistFactKey.PLAYBACK])
        assertEquals(unknown - PlaylistFactKey.OUTCOME, observed - PlaylistFactKey.PLAYBACK)
    }

    @Test
    fun unavailableStartReturnsTheTargetAndCountWithoutStartingPlayback() {
        val target = Playlist(
            id = "weekend",
            name = "Weekend",
            count = 1,
            createdAt = 0,
            mediaSort = PlaylistMediaSort.MANUAL,
        )
        val plan = PlaylistPlan(operation = PlaylistOperation.PLAY, id = target.id, startArticle = "missing")
        val alternative = PlaylistEntry(
            url = "other.mp3",
            title = "Other",
            articleId = "other",
            addedAt = 0,
            finished = null,
        )
        val contents = PlaylistContents(playlist = target, media = listOf(alternative))
        val receipt = plan.preparePlayback(contents)

        assertTrue(receipt.media.isEmpty())
        assertNull(receipt.playback)
        assertEquals(JsonPrimitive(PlaylistOutcome.REQUESTED_START_UNAVAILABLE.name), receipt.facts.single()[PlaylistFactKey.OUTCOME])
        assertEquals(JsonPrimitive(1), receipt.facts.single()["availableStartCount"])
        assertEquals(target, receipt.playlist)

        assertNull(receipt.confirmation)

    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aRequestedStartWaitsForFeedbackAndReleasesThePlayerOnTimeoutOrStop() = runTest {
        var requests = 0
        var released = 0
        val player = object : IPlayerController {
            override fun play(playlistId: String, url: String) = flow {
                requests++
                try {
                    emit(PlaylistPlayResult.REQUESTED)
                    awaitCancellation()
                } finally {
                    released++
                }
            }

            override suspend fun currentQueue() = error("Unused")
            override suspend fun editQueue(queue: QueueIdentity, edit: PlaylistEdit, editOptions: PlaylistEditOptions) =
                error("Unused")
        }
        val timedOut = async { player.awaitPlaybackStart(playlistId = "a", url = "episode") }
        runCurrent()
        assertTrue(timedOut.isActive)
        assertNull(timedOut.await())
        assertEquals(1, requests)
        assertEquals(1, released)

        var answered = false
        val stopped = launch {
            player.awaitPlaybackStart(playlistId = "b", url = "episode")
            answered = true
        }
        runCurrent()
        stopped.cancelAndJoin()
        assertFalse(answered)
        assertEquals(2, requests)
        assertEquals(2, released)
    }
}
