package com.skyd.podaura.nano.capabilities.playlists

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import com.skyd.nano.resources.Res
import com.skyd.nano.resources.nano_next_page
import com.skyd.nano.resources.nano_playlist_applied
import com.skyd.nano.resources.nano_playlist_cancelled
import com.skyd.nano.resources.nano_playlist_candidate
import com.skyd.nano.resources.nano_playlist_changed
import com.skyd.nano.resources.nano_playlist_confirm_clear
import com.skyd.nano.resources.nano_playlist_confirm_delete
import com.skyd.nano.resources.nano_playlist_current_queue
import com.skyd.nano.resources.nano_playlist_empty_playlist
import com.skyd.nano.resources.nano_playlist_empty_queue
import com.skyd.nano.resources.nano_playlist_missing
import com.skyd.nano.resources.nano_playlist_not_completed
import com.skyd.nano.resources.nano_playlist_playback_ended
import com.skyd.nano.resources.nano_playlist_playback_started
import com.skyd.nano.resources.nano_playlist_playback_unknown
import com.skyd.nano.resources.nano_playlist_read_failed
import com.skyd.nano.resources.nano_playlist_result_saved
import com.skyd.nano.resources.nano_playlist_target_changed
import com.skyd.nano.resources.nano_playlist_view
import com.skyd.nano.resources.nano_playlist_visible_range
import com.skyd.nano.resources.nano_previous_page
import com.skyd.nano.resources.nano_processing
import com.skyd.nano.resources.nano_retry
import com.skyd.podaura.api.model.bean.playlist.Playlist
import com.skyd.podaura.api.model.bean.playlist.PlaylistContents
import com.skyd.podaura.api.model.bean.playlist.QueueIdentity
import com.skyd.podaura.api.model.bean.playlist.playlistMediaFileName
import com.skyd.podaura.nano.core.AssistantAction
import com.skyd.podaura.nano.core.AssistantContent
import com.skyd.podaura.nano.core.AssistantFailure
import com.skyd.podaura.nano.ui.AssistantCapabilityUi
import com.skyd.podaura.nano.ui.LocalNanoCardViewport
import com.skyd.podaura.nano.ui.NanoMarkdown
import com.skyd.podaura.nano.ui.nanoErrorText
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import org.jetbrains.compose.resources.stringResource

private const val PLAYLIST_PAGE_SIZE = 50

internal object PlaylistUi : AssistantCapabilityUi {
    private fun PlaylistCard.itemKey(turnId: String) =
        confirmation?.let { "$turnId-playlist-${it.token}" } ?: "$turnId-playlist"

    override fun supports(content: AssistantContent) = content is PlaylistCard

    @Composable
    override fun failureText(error: AssistantFailure): String? = when (error) {
        PlaylistQueryError.READ_FAILED -> stringResource(Res.string.nano_playlist_read_failed)
        PlaylistQueryError.TARGET_CHANGED -> stringResource(Res.string.nano_playlist_target_changed)
        else -> null
    }

    override fun itemKeys(
        turnId: String,
        content: AssistantContent,
        showFallbackText: Boolean
    ): List<String> =
        if (content is PlaylistCard) listOf(content.itemKey(turnId)) else emptyList()

    override fun LazyListScope.render(
        turnId: String, content: AssistantContent, showFallbackText: Boolean,
        formatDate: (Long) -> String, onAction: (AssistantAction) -> Unit,
    ) {
        if (content !is PlaylistCard) return
        item(content.itemKey(turnId)) {
            CardContent(
                turnId = turnId,
                content = content,
                showFallbackText = showFallbackText,
                formatDate = formatDate,
                onAction = onAction,
            )
        }
    }

    @Composable
    private fun CardContent(
        turnId: String,
        content: PlaylistCard,
        showFallbackText: Boolean,
        formatDate: (Long) -> String,
        onAction: (AssistantAction) -> Unit,
    ) {
        val confirmation = content.confirmation
        val range = content.listingRange
        val count = range.count()
        val lastPage = (count - 1).coerceAtLeast(0) / PLAYLIST_PAGE_SIZE
        val itemKey = content.itemKey(turnId)
        val viewport = LocalNanoCardViewport.current
        var localPage by remember(itemKey) { mutableStateOf(0) }
        val currentPage = (viewport?.pages?.get(itemKey) ?: localPage).coerceIn(0, lastPage)
        val start = currentPage * PLAYLIST_PAGE_SIZE
        val end = start + minOf(PLAYLIST_PAGE_SIZE, count - start)
        Column {
            if (content.text.isNotBlank()) {
                NanoMarkdown(text = content.text)
            } else if (content.replyError != null && content.resultId != null && content.usesTurnReply) {
                Text(text = nanoErrorText(content.replyError))
                if (content.facts.isNotEmpty()) {
                    Text(stringResource(Res.string.nano_playlist_result_saved))
                }
                TextButton(onClick = {
                    onAction(
                        RetryPlaylistReply(
                            turn = turnId.substringBefore('-').toLong(),
                            resultId = content.resultId
                        )
                    )
                }) {
                    Text(stringResource(Res.string.nano_retry))
                }
            } else if (content.phase != PlaylistPhase.FINISHED) {
                Text(text = stringResource(Res.string.nano_processing))
            } else if (showFallbackText && confirmation == null) {
                content.outcomeText()?.let { Text(text = it) }
            }
            if (confirmation != null) {
                val operation = when (confirmation.plan.operation) {
                    PlaylistOperation.DELETE -> Res.string.nano_playlist_confirm_delete
                    PlaylistOperation.CLEAR -> Res.string.nano_playlist_confirm_clear
                    else -> null
                }
                val target = if (confirmation.plan.queueTarget) {
                    stringResource(Res.string.nano_playlist_current_queue)
                } else content.playlist?.name ?: confirmation.plan.targetName.orEmpty()
                val count =
                    (content.facts.lastOrNull()?.get("matchingCount") as? JsonPrimitive)?.intOrNull
                        ?: 0
                if (operation != null) {
                    Text(stringResource(operation, target, count))
                }
            }
            PlaylistRangeNotice(total = maxOf(content.total, content.listingSize), range = range)
            for (index in start until minOf(end, content.lists.size)) {
                val list = content.lists[index]
                TextButton(onClick = { onAction(ViewPlaylist(list.id)) }) {
                    Text("${content.pageOffset + index + 1}. " + list.label(formatDate))
                }
            }
            for (index in start until minOf(end, content.media.size)) {
                val row = content.media[index]
                Text("${content.pageOffset + index + 1}. ${row.title} · ${playlistMediaFileName(row.url)}")
            }
            if (lastPage > 0) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        enabled = currentPage > 0,
                        onClick = {
                            if (viewport == null) localPage = currentPage - 1
                            else viewport.showPage(itemKey, currentPage - 1)
                        }
                    ) {
                        Text(stringResource(Res.string.nano_previous_page))
                    }
                    Text("${currentPage + 1} / ${lastPage + 1}")
                    TextButton(
                        enabled = currentPage < lastPage,
                        onClick = {
                            if (viewport == null) localPage = currentPage + 1
                            else viewport.showPage(itemKey, currentPage + 1)
                        }
                    ) {
                        Text(stringResource(Res.string.nano_next_page))
                    }
                }
            }
            if (content.playlist != null || content.openLibrary || content.queue != null) {
                TextButton(onClick = {
                    onAction(
                        ViewPlaylist(
                            id = content.playlist?.id,
                            queue = content.queue
                        )
                    )
                }) {
                    Text(stringResource(Res.string.nano_playlist_view))
                }
            }
        }
    }

    @Composable
    private fun Playlist.label(formatDate: (Long) -> String) =
        stringResource(Res.string.nano_playlist_candidate, name, count, formatDate(createdAt))

    @Composable
    private fun PlaylistCard.outcomeText(): String? {
        val fact = facts.lastOrNull() ?: return null
        val playback = (fact["playback"] as? JsonPrimitive)?.content
        val outcome = (fact["outcome"] as? JsonPrimitive)?.content
        val message = when {
            playback == "STARTED" -> Res.string.nano_playlist_playback_started
            playback == "ENDED_BEFORE_START" -> Res.string.nano_playlist_playback_ended
            playback == "UNAVAILABLE" -> Res.string.nano_playlist_not_completed
            outcome == "playbackOutcomeUnknown" -> Res.string.nano_playlist_playback_unknown
            outcome == "applied" || outcome == "sourceUpdated" -> Res.string.nano_playlist_applied
            outcome == "cancelled" -> Res.string.nano_playlist_cancelled
            outcome == "emptyQueue" -> Res.string.nano_playlist_empty_queue
            outcome == "playlistMissing" -> Res.string.nano_playlist_missing
            outcome == "emptyPlaylist" -> Res.string.nano_playlist_empty_playlist
            outcome == "targetChanged" -> Res.string.nano_playlist_target_changed
            outcome in setOf(
                "actionTooLarge",
                "duplicateQueueEntries",
                "nothingPlayable",
                "playbackNotRequested",
                "requestedStartUnavailable",
                "sortConflict",
                "unsupportedSortOrder",
            ) -> Res.string.nano_playlist_not_completed

            else -> return null
        }
        return stringResource(message)
    }
}

@Composable
private fun PlaylistRangeNotice(total: Int, range: IntRange) {
    if (!range.isEmpty() && (range.first > 1 || range.last < total)) {
        Text(stringResource(Res.string.nano_playlist_visible_range, range.first, range.last, total))
    }
}

/** Read a fresh snapshot when opening a temporary queue from a receipt, including an old chat. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistQueuePreview(
    expected: QueueIdentity,
    onDismissRequest: () -> Unit,
    read: suspend () -> PlaylistContents?
) {
    var result by remember(expected) { mutableStateOf<Result<PlaylistContents?>?>(null) }
    LaunchedEffect(expected) {
        result = try {
            Result.success(read())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(failure)
        }
    }
    ModalBottomSheet(onDismissRequest = onDismissRequest) {
        val loaded = result
        if (loaded == null) {
            Text(stringResource(Res.string.nano_processing))
            return@ModalBottomSheet
        }
        if (loaded.isFailure) {
            Text(stringResource(Res.string.nano_playlist_read_failed))
            return@ModalBottomSheet
        }
        val contents = loaded.getOrNull()
        if (contents == null || contents.queue != expected) {
            Text(stringResource(if (contents == null) Res.string.nano_playlist_empty_queue else Res.string.nano_playlist_changed))
        } else {
            val count = contents.media.size
            LazyColumn {
                items(count = count) { i ->
                    val item = contents.media[i]
                    ListItem(
                        headlineContent = { Text("${i + 1}. ${item.title}") },
                        supportingContent = { Text(playlistMediaFileName(item.url)) },
                    )
                }
            }
        }
    }
}
