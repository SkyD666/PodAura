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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import com.skyd.nano.resources.Res
import com.skyd.nano.resources.nano_next_page
import com.skyd.nano.resources.nano_playlist_candidate
import com.skyd.nano.resources.nano_playlist_changed
import com.skyd.nano.resources.nano_playlist_confirm_clear
import com.skyd.nano.resources.nano_playlist_confirm_delete
import com.skyd.nano.resources.nano_playlist_current_queue
import com.skyd.nano.resources.nano_playlist_empty_queue
import com.skyd.nano.resources.nano_playlist_read_failed
import com.skyd.nano.resources.nano_playlist_result_saved
import com.skyd.nano.resources.nano_playlist_status_applied
import com.skyd.nano.resources.nano_playlist_status_cancelled
import com.skyd.nano.resources.nano_playlist_status_changed
import com.skyd.nano.resources.nano_playlist_status_missing
import com.skyd.nano.resources.nano_playlist_status_moved
import com.skyd.nano.resources.nano_playlist_status_no_items
import com.skyd.nano.resources.nano_playlist_status_not_applied
import com.skyd.nano.resources.nano_playlist_status_not_started
import com.skyd.nano.resources.nano_playlist_status_order_unchanged
import com.skyd.nano.resources.nano_playlist_status_sort_conflict
import com.skyd.nano.resources.nano_playlist_status_source_updated
import com.skyd.nano.resources.nano_playlist_status_started
import com.skyd.nano.resources.nano_playlist_status_unknown
import com.skyd.nano.resources.nano_playlist_status_unverified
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
import com.skyd.podaura.api.model.repository.PlaylistPlayResult
import com.skyd.podaura.nano.core.AssistantAction
import com.skyd.podaura.nano.core.AssistantContent
import com.skyd.podaura.nano.core.AssistantFailure
import com.skyd.podaura.nano.ui.AssistantCapabilityUi
import com.skyd.podaura.nano.ui.LocalNanoCardViewport
import com.skyd.podaura.nano.ui.NanoMarkdown
import com.skyd.podaura.nano.ui.nanoErrorText
import com.skyd.podaura.nano.ui.screen.chat.WithNanoAttachment
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Clock

internal object PlaylistUi : AssistantCapabilityUi {
    override fun supports(content: AssistantContent) = content is PlaylistCard

    @Composable
    override fun failureText(error: AssistantFailure): String? = when (error) {
        PlaylistQueryError.READ_FAILED,
        PlaylistQueryError.SNAPSHOT_UNAVAILABLE -> stringResource(Res.string.nano_playlist_read_failed)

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
            WithNanoAttachment(
                id = content.snapshotId,
                snapshot = content.snapshot,
                decode = {
                    PlaylistHistoryCodec.decodeSnapshot(payload = it, id = content.snapshotId)
                },
                validate = { it is PlaylistCard && content.acceptsSnapshot(it) },
            ) { snapshot ->
                CardContent(
                    turnId = turnId,
                    content = content,
                    snapshot = snapshot as? PlaylistCard,
                    showFallbackText = showFallbackText,
                    formatDate = formatDate,
                    onAction = onAction,
                )
            }
        }
    }

    @Composable
    private fun CardContent(
        turnId: String,
        content: PlaylistCard,
        snapshot: PlaylistCard?,
        showFallbackText: Boolean,
        formatDate: (Long) -> String,
        onAction: (AssistantAction) -> Unit,
    ) {
        val card = snapshot?.let(content::withRowsFrom) ?: content
        val confirmation = card.confirmation
        val count = card.listingSize
        val lastPage = (count - 1).coerceAtLeast(0) / PLAYLIST_PAGE_SIZE
        val itemKey = card.itemKey(turnId)
        val viewport = LocalNanoCardViewport.current
        var localPage by remember(itemKey) { mutableStateOf(content.pageOffset / PLAYLIST_PAGE_SIZE) }
        val currentPage = (viewport?.pages?.get(itemKey) ?: localPage).coerceIn(0, lastPage)
        val range = card.displayRange(currentPage)
        val start = range.first - card.pageOffset - 1
        val end = start + range.count()
        val visible = viewport?.isVisible(itemKey) == true
        DisposableEffect(keys = arrayOf(viewport, itemKey, range, visible)) {
            if (visible && !range.isEmpty()) {
                viewport.recordView(
                    itemKey,
                    PlaylistDisplay(
                        turn = turnId.substringBefore('-').toLong(),
                        first = range.first,
                        last = range.last,
                        shownAt = Clock.System.now().toEpochMilliseconds(),
                    ).record()
                )
            }
            onDispose { }
        }
        Column {
            if (card.text.isNotBlank()) {
                NanoMarkdown(text = card.text)
            } else if (card.replyError != null && card.resultId != null && card.usesTurnReply) {
                Text(text = nanoErrorText(card.replyError))
                if (card.facts.isNotEmpty()) {
                    Text(stringResource(Res.string.nano_playlist_result_saved))
                }
                TextButton(onClick = {
                    onAction(
                        RetryPlaylistReply(
                            turn = turnId.substringBefore('-').toLong(),
                            resultId = card.resultId
                        )
                    )
                }) {
                    Text(stringResource(Res.string.nano_retry))
                }
            } else if (card.phase != PlaylistPhase.FINISHED) {
                Text(text = stringResource(Res.string.nano_processing))
            }
            if (showFallbackText && card.text.isBlank() && card.phase == PlaylistPhase.FINISHED && confirmation == null) {
                PlaylistReceiptStatus(card)
            }
            if (confirmation != null) {
                val operation = when (confirmation.plan.operation) {
                    PlaylistOperation.DELETE -> Res.string.nano_playlist_confirm_delete
                    PlaylistOperation.CLEAR -> Res.string.nano_playlist_confirm_clear
                    else -> null
                }
                val target = if (confirmation.plan.queueTarget) {
                    stringResource(Res.string.nano_playlist_current_queue)
                } else card.playlist?.name ?: confirmation.plan.targetName.orEmpty()
                val count =
                    (card.facts.lastOrNull()?.get("matchingCount") as? JsonPrimitive)?.intOrNull
                        ?: 0
                if (operation != null) {
                    Text(stringResource(operation, target, count))
                }
            }
            PlaylistRangeNotice(total = maxOf(card.total, card.listingSize), range = range)
            for (index in start until minOf(end, card.lists.size)) {
                val list = card.lists[index]
                TextButton(onClick = { onAction(ViewPlaylist(list.id)) }) {
                    Text("${card.pageOffset + index + 1}. " + list.label(formatDate))
                }
            }
            for (index in start until minOf(end, card.media.size)) {
                val row = card.media[index]
                Text("${card.pageOffset + index + 1}. ${row.title} · ${playlistMediaFileName(row.url)}")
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
            if (card.playlist != null || card.openLibrary || card.queue != null) {
                TextButton(onClick = {
                    onAction(
                        ViewPlaylist(
                            id = card.playlist?.id,
                            queue = card.queue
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

}

@Composable
private fun PlaylistReceiptStatus(card: PlaylistCard) {
    val fact = card.facts.lastOrNull() ?: return
    val label = if (fact[PlaylistFactKey.PLAYBACK] is JsonPrimitive) {
        when (fact.playlistPlayback) {
            PlaylistPlayResult.STARTED -> Res.string.nano_playlist_status_started
            PlaylistPlayResult.ENDED_BEFORE_START, PlaylistPlayResult.UNAVAILABLE ->
                Res.string.nano_playlist_status_not_started

            PlaylistPlayResult.REQUESTED, null -> Res.string.nano_playlist_status_unknown
        }
    } else {
        when (fact.playlistOutcome) {
            PlaylistOutcome.EMPTY_PLAYLIST, PlaylistOutcome.REQUESTED_START_UNAVAILABLE,
            PlaylistOutcome.PLAYBACK_NOT_REQUESTED -> Res.string.nano_playlist_status_not_started

            PlaylistOutcome.PLAYBACK_OUTCOME_UNKNOWN -> Res.string.nano_playlist_status_unverified
            PlaylistOutcome.APPLIED -> Res.string.nano_playlist_status_applied
            PlaylistOutcome.SOURCE_UPDATED -> Res.string.nano_playlist_status_source_updated
            PlaylistOutcome.MOVED -> Res.string.nano_playlist_status_moved
            PlaylistOutcome.UNCHANGED -> Res.string.nano_playlist_status_order_unchanged
            PlaylistOutcome.CANCELLED -> Res.string.nano_playlist_status_cancelled
            PlaylistOutcome.PLAYLIST_MISSING -> Res.string.nano_playlist_status_missing
            PlaylistOutcome.TARGET_CHANGED, PlaylistOutcome.CHANGED -> Res.string.nano_playlist_status_changed
            PlaylistOutcome.SORT_CONFLICT -> Res.string.nano_playlist_status_sort_conflict
            PlaylistOutcome.EMPTY_QUEUE -> Res.string.nano_playlist_empty_queue
            PlaylistOutcome.ACTION_TOO_LARGE, PlaylistOutcome.DUPLICATE_QUEUE_ENTRIES,
            PlaylistOutcome.NOTHING_PLAYABLE, PlaylistOutcome.UNSUPPORTED_SORT_ORDER ->
                Res.string.nano_playlist_status_not_applied

            PlaylistOutcome.FOUND -> if ((fact[PlaylistFactKey.COUNT] as? JsonPrimitive)?.intOrNull == 0) {
                Res.string.nano_playlist_status_no_items
            } else null

            PlaylistOutcome.MULTIPLE_MATCHES -> null
            PlaylistOutcome.EDIT_OUTCOME_UNKNOWN, PlaylistOutcome.CONFIRMATION_REQUIRED, null ->
                Res.string.nano_playlist_status_unknown
        }
    }
    if (card.listingSize == 0 && card.playlist != null) Text(card.playlist.name)
    if (label != null) Text(stringResource(label))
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
