package com.skyd.podaura.nano.capabilities.playlists

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import com.skyd.nano.resources.Res
import com.skyd.nano.resources.nano_next_page
import com.skyd.nano.resources.nano_previous_page
import com.skyd.nano.resources.nano_retry
import com.skyd.podaura.api.model.bean.playlist.Playlist
import com.skyd.podaura.api.model.bean.playlist.PlaylistEntry
import com.skyd.podaura.api.model.bean.playlist.PlaylistMediaSort
import com.skyd.podaura.nano.core.AssistantAction
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.model.bean.conversation.AssistantConversationsState
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionState
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionTurn
import com.skyd.podaura.nano.model.bean.conversation.AssistantTurnStatus
import com.skyd.podaura.nano.model.bean.conversation.ConversationPosition
import com.skyd.podaura.nano.ui.LocalCapabilityUis
import com.skyd.podaura.nano.ui.LocalNanoCardViewport
import com.skyd.podaura.nano.ui.NanoCardViewport
import com.skyd.podaura.nano.ui.screen.chat.NanoIntent
import com.skyd.podaura.nano.ui.screen.chat.NanoMessageList
import com.skyd.podaura.nano.ui.screen.chat.NanoState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.compose.resources.getString

@OptIn(ExperimentalTestApi::class)
class PlaylistUiTest {
    @Test
    fun aSavedPlaylistKeepsTheSameTrackNumbersOnScreenAndForTheAssistant() = runDesktopComposeUiTest {
        val stored = PlaylistCard(
            text = "Tracks",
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
        val record = checkNotNull(PlaylistHistoryCodec.encodeContent(stored))
        val card = PlaylistHistoryCodec.decodeContent(record) as PlaylistCard
        val data = card.toAssistantData(turn = 8, offset = 50)
        val report = data.describe(ref = "turn-8", limit = 40)
        assertEquals("[1,123]", report.getValue("cardRange").toString())
        val track = report.getValue("media").jsonArray.first().jsonObject
        assertEquals("51", track.getValue("position").jsonPrimitive.content)
        assertEquals("Track 51", track.getValue("title").jsonPrimitive.content)
        assertEquals("Track 123", data.row(123)?.title)
        setContent {
            WithPlaylistViewport {
                LazyColumn {
                    with(PlaylistUi) {
                        render(turnId = "8", content = card, showFallbackText = true, formatDate = Long::toString, onAction = {})
                    }
                }
            }
        }
        onNodeWithText("1. Track 1 · track-1.mp3").assertExists()
        val next = onNodeWithText(getString(Res.string.nano_next_page))
        next.performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        onNodeWithText("51. Track 51 · track-51.mp3").assertExists()
        onNodeWithText("100. Track 100 · track-100.mp3").assertExists()
        onNodeWithText("101. Track 101 · track-101.mp3").assertDoesNotExist()
        next.performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        onNodeWithText("101. Track 101 · track-101.mp3").assertExists()
        onNodeWithText("123. Track 123 · track-123.mp3").assertExists()
        next.assertIsNotEnabled()
    }

    @Test
    fun aFailedNarrationWriteOffersRetryOnTheCardInState() = runDesktopComposeUiTest {
        val card = PlaylistCard(
            resultId = "checked", usesTurnReply = true,
            replyError = AssistantError.CONVERSATION_STORAGE, lists = (1..55).map {
                Playlist(id = "$it", name = "List $it", count = 0, createdAt = 0, mediaSort = PlaylistMediaSort.MANUAL)
            },
        )
        val actions = mutableListOf<AssistantAction>()
        setContent {
            WithPlaylistViewport {
                LazyColumn {
                    with(PlaylistUi) {
                        render(turnId = "8", content = card, showFallbackText = true, formatDate = Long::toString, onAction = actions::add)
                    }
                }
            }
        }
        onNodeWithText(getString(Res.string.nano_retry)).performClick()
        assertEquals<AssistantAction>(RetryPlaylistReply(turn = 8, resultId = "checked"), actions.single())
    }

    @Test
    fun browsingAnOlderCardKeepsItsAnchorAndRestoresThePageAndOffset() = runDesktopComposeUiTest(width = 390, height = 500) {
        val card = PlaylistCard(
            text = "Tracks",
            media = (1..56).map {
                PlaylistEntry(url = "$it.mp3", title = "Track $it", articleId = null, addedAt = 0, finished = null)
            },
        )
        val saved = AssistantSessionTurn(id = 7, question = "Play", content = card, status = AssistantTurnStatus.COMPLETED)
        val after = AssistantSessionTurn(id = 8, question = "Following message", reply = "Details ".repeat(500), status = AssistantTurnStatus.COMPLETED)
        val session = AssistantSessionState()
        var position = ConversationPosition(turnId = 7, itemKey = "7-playlist", followLatest = false)
        var visible by mutableStateOf(true)
        setContent {
            if (visible) {
                val initial = remember { position }
                val state = NanoState.initial(
                    conversations = AssistantConversationsState(selected = session.copy(turns = listOf(saved, after), position = initial)),
                    available = true,
                )
                CompositionLocalProvider(LocalCapabilityUis provides listOf(PlaylistUi)) {
                    MaterialTheme {
                        NanoMessageList(
                            uiState = state,
                            listState = rememberLazyListState(),
                            followLatest = false,
                            onFollowLatest = {},
                            keyboardVisible = false,
                            onHideKeyboard = {},
                            formatDate = Long::toString,
                            dispatch = { if (it is NanoIntent.UpdatePosition) position = it.position },
                        )
                    }
                }
            }
        }
        onNodeWithText("1. Track 1 · 1.mp3").assertIsDisplayed()
        val next = onNodeWithText(getString(Res.string.nano_next_page))
        next.performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        onNodeWithText("51. Track 51 · 51.mp3").assertIsDisplayed()
        val last = onNodeWithText("56. Track 56 · 56.mp3").assertIsDisplayed()
        val bounds = last.getUnclippedBoundsInRoot()
        runOnIdle {
            assertEquals(mapOf("7-playlist" to 1), position.cardPages)
            visible = false
        }
        waitForIdle()
        runOnIdle { visible = true }
        last.assertIsDisplayed()
        assertEquals(bounds, last.getUnclippedBoundsInRoot())
    }
}

@Composable
private fun WithPlaylistViewport(content: @Composable () -> Unit) {
    val pages = remember { mutableStateMapOf<String, Int>() }
    val viewport = remember {
        NanoCardViewport(pages = pages, showPage = { key, page -> pages[key] = page })
    }
    CompositionLocalProvider(LocalNanoCardViewport provides viewport, content = content)
}
