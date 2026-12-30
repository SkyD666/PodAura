package com.skyd.podaura.nano.capabilities.playlists

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.skyd.nano.resources.Res
import com.skyd.nano.resources.nano_playlist_status_cancelled
import com.skyd.nano.resources.nano_playlist_status_changed
import com.skyd.nano.resources.nano_playlist_status_missing
import com.skyd.nano.resources.nano_playlist_status_moved
import com.skyd.nano.resources.nano_playlist_status_not_started
import com.skyd.nano.resources.nano_playlist_status_order_unchanged
import com.skyd.nano.resources.nano_playlist_status_source_updated
import com.skyd.nano.resources.nano_playlist_status_unknown
import com.skyd.nano.resources.nano_playlist_view
import com.skyd.nano.resources.nano_playlist_visible_range
import com.skyd.nano.resources.nano_retry
import com.skyd.podaura.api.model.bean.playlist.Playlist
import com.skyd.podaura.api.model.bean.playlist.PlaylistEntry
import com.skyd.podaura.api.model.bean.playlist.PlaylistMediaSort
import com.skyd.podaura.api.model.repository.PlaylistPlayResult
import com.skyd.podaura.nano.core.AssistantAction
import com.skyd.podaura.nano.core.AssistantError
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.jetbrains.compose.resources.getString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

@OptIn(ExperimentalTestApi::class)
class PlaylistUiTest {
    @Test
    fun cardsWithoutModelTextShowTheirOperationOutcomes() = runDesktopComposeUiTest {
        val outcomes = mapOf(
            PlaylistOutcome.PLAYLIST_MISSING to Res.string.nano_playlist_status_missing,
            PlaylistOutcome.CANCELLED to Res.string.nano_playlist_status_cancelled,
            PlaylistOutcome.EDIT_OUTCOME_UNKNOWN to Res.string.nano_playlist_status_unknown,
            PlaylistOutcome.SOURCE_UPDATED to Res.string.nano_playlist_status_source_updated,
            PlaylistOutcome.MOVED to Res.string.nano_playlist_status_moved,
            PlaylistOutcome.UNCHANGED to Res.string.nano_playlist_status_order_unchanged,
            PlaylistOutcome.CHANGED to Res.string.nano_playlist_status_changed,
        )
        var outcome by mutableStateOf(outcomes.keys.first())
        setContent {
            LazyColumn {
                with(PlaylistUi) {
                    render(
                        turnId = "1",
                        content = PlaylistCard(
                            facts = listOf(buildJsonObject { put(PlaylistFactKey.OUTCOME, outcome.name) })
                        ),
                        showFallbackText = true,
                        formatDate = Long::toString,
                        onAction = {},
                    )
                }
            }
        }
        for ((code, label) in outcomes) {
            runOnIdle { outcome = code }
            onNodeWithText(getString(label)).assertIsDisplayed()
        }
    }

    @Test
    fun theLastPlayReceiptDeterminesTheCardStatus() = runDesktopComposeUiTest {
        val card = PlaylistCard(
            facts = listOf(
                buildJsonObject {
                    put(PlaylistFactKey.OPERATION, PlaylistOperation.PLAY.name)
                    put(PlaylistFactKey.PLAYBACK, PlaylistPlayResult.STARTED.name)
                },
                buildJsonObject {
                    put(PlaylistFactKey.OPERATION, PlaylistOperation.PLAY.name)
                    put(PlaylistFactKey.OUTCOME, PlaylistOutcome.EMPTY_PLAYLIST.name)
                },
            )
        )
        setContent {
            LazyColumn {
                with(PlaylistUi) {
                    render(
                        turnId = "8",
                        content = card,
                        showFallbackText = true,
                        formatDate = { "" },
                        onAction = {},
                    )
                }
            }
        }
        onNodeWithText(getString(Res.string.nano_playlist_status_not_started)).assertIsDisplayed()
    }

    @Test
    fun aSavedBoundedPreviewKeepsOriginalTrackNumbersAndOpensTheFullPlaylist() = runDesktopComposeUiTest {
        val playlist = Playlist(
            id = "tracks",
            name = "Tracks",
            count = 123,
            createdAt = 0,
            mediaSort = PlaylistMediaSort.MANUAL,
        )
        val full = PlaylistCard(
            text = "Tracks",
            playlist = playlist,
            media = (1..123).map {
                PlaylistEntry(
                    url = "track-$it.mp3",
                    title = "Track $it",
                    articleId = null,
                    addedAt = 0,
                    finished = null,
                )
            },
        )
        val preview = full.boundedPreview(offset = 20)
        val record = checkNotNull(PlaylistHistoryCodec.encodeContent(preview))
        val card = PlaylistHistoryCodec.decodeContent(record) as PlaylistCard
        val data = card.toAssistantData(turn = 8)
        val report = data.describe(ref = "turn-8", limit = 40)
        assertFalse("nextOffset" in report)
        val track = report.getValue("media").jsonArray.first().jsonObject
        assertEquals("21", track.getValue("position").jsonPrimitive.content)
        assertEquals("Track 21", track.getValue("title").jsonPrimitive.content)
        assertEquals("Track 40", data.row(40)?.title)
        assertNull(data.row(41))

        val actions = mutableListOf<AssistantAction>()
        setContent {
            LazyColumn {
                with(PlaylistUi) {
                    render(
                        turnId = "8",
                        content = card,
                        showFallbackText = true,
                        formatDate = Long::toString,
                        onAction = actions::add,
                    )
                }
            }
        }
        onNodeWithText(getString(Res.string.nano_playlist_visible_range, 21, 40, 123)).assertExists()
        onNodeWithText("21. Track 21 · track-21.mp3").assertExists()
        onNodeWithText("40. Track 40 · track-40.mp3").assertExists()
        onNodeWithText("20. Track 20 · track-20.mp3").assertDoesNotExist()
        onNodeWithText("41. Track 41 · track-41.mp3").assertDoesNotExist()
        onNodeWithText(getString(Res.string.nano_playlist_view)).performScrollTo().performClick()
        assertEquals<AssistantAction>(ViewPlaylist(id = playlist.id), actions.single())
    }

    @Test
    fun aFailedNarrationWriteOffersRetryOnTheCardInState() = runDesktopComposeUiTest {
        val card = PlaylistCard(
            resultId = "checked",
            usesTurnReply = true,
            replyError = AssistantError.CONVERSATION_STORAGE,
            lists = (1..55).map {
                Playlist(
                    id = "$it",
                    name = "List $it",
                    count = 0,
                    createdAt = 0,
                    mediaSort = PlaylistMediaSort.MANUAL,
                )
            },
        ).boundedPreview()
        val actions = mutableListOf<AssistantAction>()
        setContent {
            LazyColumn {
                with(PlaylistUi) {
                    render(
                        turnId = "8",
                        content = card,
                        showFallbackText = true,
                        formatDate = Long::toString,
                        onAction = actions::add,
                    )
                }
            }
        }
        onNodeWithText(getString(Res.string.nano_retry)).performClick()
        assertEquals<AssistantAction>(RetryPlaylistReply(turn = 8, resultId = "checked"), actions.single())
    }
}
