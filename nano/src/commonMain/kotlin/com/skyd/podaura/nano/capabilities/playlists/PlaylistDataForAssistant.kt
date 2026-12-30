package com.skyd.podaura.nano.capabilities.playlists

import com.skyd.podaura.api.model.bean.playlist.Playlist
import com.skyd.podaura.api.model.bean.playlist.PlaylistEntry
import com.skyd.podaura.api.model.bean.playlist.QueueIdentity
import com.skyd.podaura.api.model.bean.playlist.playlistMediaFileName
import com.skyd.podaura.nano.capabilities.ArticleTargetSource
import com.skyd.podaura.nano.capabilities.plainFeedText
import com.skyd.podaura.nano.capabilities.toModelFeedText
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.AssistantRequestEvidence
import com.skyd.podaura.nano.model.bean.allParts
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionTurn
import com.skyd.podaura.nano.model.bean.parts
import com.skyd.podaura.nano.model.repository.conversation.ConversationHistory
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.time.Instant

internal val PlaylistCard.listingSize: Int
    get() = maxOf(lists.size, media.size)

/** The original ordinals stored in this card. */
internal val PlaylistCard.listingRange: IntRange
    get() = (pageOffset + 1)..(pageOffset + listingSize)

/** Playlist data exposed to the model. Positions refer to the saved turn or the page read by the tool. */
internal data class PlaylistDataForAssistant(
    val lists: List<Playlist> = emptyList(),
    val playlist: Playlist? = null,
    val media: List<PlaylistEntry> = emptyList(),
    val queue: QueueIdentity? = null,
    val queueLookup: Boolean = false,
    val emptyQueue: Boolean? = null,
    val currentUrl: String? = null,
    val shuffled: Boolean? = null,
    val turn: Long? = null,
    val confirmation: PlaylistConfirmation? = null,
    val text: String = "",
    val facts: List<JsonObject> = emptyList(),
    val offset: Int = 0,
    val total: Int = 0,
    val pageable: Boolean = true,
    val cardId: String? = null,
) {
    fun choice(confirm: Boolean): PlaylistChoice {
        val decision = if (confirm) PlaylistDecision.CONFIRM else PlaylistDecision.CANCEL
        return checkNotNull(confirmation).choice(turn = checkNotNull(turn), option = decision)
    }

    fun row(position: Int) = media.getOrNull(position - 1 - offset)

    fun source(ref: String) =
        media.withIndex().firstOrNull { sourceRef(it.index) == ref }?.value?.feedUrl

    private fun sourceRef(index: Int) = "source-${offset + index + 1}"

    fun describe(
        ref: String? = null,
        limit: Int,
        count: Int = AssistantLimits.RESULT_ITEMS,
        includeFacts: Boolean = false,
    ) = buildJsonObject {
        ref?.let { put("reference", it) }
        cardId?.let { put("cardId", it) }
        put("total", total)
        if (pageable && total > offset.toLong() + count) {
            put("nextOffset", offset + count)
        }
        if (includeFacts && facts.isNotEmpty()) {
            put("facts", JsonArray(facts))
        }
        if (text.isNotEmpty()) {
            put("message", text.take(AssistantLimits.HISTORY_REPLY_CHARS))
        }
        if (queueLookup) {
            put("queue", true)
            emptyQueue?.let { put("empty", it) }
            shuffled?.let { put("shuffle", it) }
        }
        playlist?.let { put("target", it.describe(limit)) }
        if (lists.isNotEmpty()) {
            put(
                "playlists",
                buildJsonArray { lists.take(count).forEach { add(it.describe(limit)) } },
            )
        }
        if (media.isNotEmpty()) {
            put("media", buildJsonArray {
                media.take(count).forEachIndexed { i, item ->
                    add(buildJsonObject {
                        put("position", offset + i + 1)
                        put("title", item.title.take(limit))
                        put("file", playlistMediaFileName(item.url).take(limit))
                        put("format", item.format.name)
                        item.finished?.let { put("finished", it) }
                        put("addedAt", item.addedAt)
                        if (item.feedUrl != null) {
                            put("sourceRef", sourceRef(i))
                        }
                        item.feedTitle?.let {
                            put("sourceTitle", it.plainFeedText().toModelFeedText(limit))
                        }
                        item.articleId?.let { put("articleId", it) }
                        if (currentUrl == item.url) {
                            put("current", true)
                        }
                    })
                }
            })
        }
        if (confirmation != null) put("confirmationRequired", true)
    }

    private fun Playlist.describe(limit: Int) = buildJsonObject {
        put("id", id)
        put("name", name.take(limit))
        put("count", count)
        put("created", Instant.fromEpochMilliseconds(createdAt).toString())
        put("order", mediaSort.name)
        put("ascending", mediaSortAscending)
    }
}

internal fun PlaylistCard.toAssistantData(
    turn: Long? = null,
    offset: Int = pageOffset,
) = PlaylistDataForAssistant(
    cardId = resultId,
    lists = lists.fromOffset(offset - pageOffset),
    playlist = playlist,
    media = media.fromOffset(offset - pageOffset),
    queue = queue,
    queueLookup = queue != null,
    currentUrl = currentUrl,
    emptyQueue = (media.isEmpty() && total == 0).takeIf {
        queue != null && facts.lastOrNull()?.playlistOperation == PlaylistOperation.VIEW
    },
    shuffled = confirmation?.plan?.expectedShuffleEnabled
        ?: shuffled.takeIf { media.isNotEmpty() },
    confirmation = confirmation,
    turn = turn,
    text = text,
    facts = facts,
    offset = maxOf(offset, pageOffset),
    total = maxOf(total, pageOffset + lists.size, pageOffset + media.size),
    pageable = pageOffset == 0 && maxOf(lists.size, media.size) >= total,
)

/** Keep the outcome of every step when row and title details exceed the narration budget. */
internal fun JsonObject.compactPlaylistReceipt() = JsonObject(
    filterKeys { it in setOf("reference", "target", "queue", "total", "confirmationRequired") } +
            ("facts" to JsonArray(
                (get("facts") as? JsonArray)
                    .orEmpty()
                    .map { fact -> JsonObject(fact.jsonObject - "skippedTitles") }
            ))
)

internal fun <T> List<T>.fromOffset(offset: Int) = subList(offset.coerceIn(0, size), size)

internal fun PlaylistCard.itemKey(turnId: String) =
    confirmation?.let { "$turnId-playlist-${it.token}" } ?: "$turnId-playlist"

internal class PlaylistEvidence(
    val recent: Map<Long, List<PlaylistCard>>,
    val currentTurnId: Long,
    private val conversation: ConversationHistory,
    private val turns: MutableMap<Long, AssistantSessionTurn>,
    val execute: (suspend (PlaylistCommand) -> PlaylistStep)? = null,
    val choose: (suspend (PlaylistChoice) -> PlaylistStep)? = null,
) : AssistantRequestEvidence, ArticleTargetSource {
    val verifiedArticles = mutableMapOf<String, String>()
    override fun currentArticles(): Map<String, String> = verifiedArticles

    private val cachedCards = recent.toMutableMap()

    private suspend fun fullTurn(id: Long): AssistantSessionTurn? =
        turns[id] ?: conversation.turn(id)?.also { turns[id] = it }

    suspend fun cards(turn: Long): List<PlaylistCard> = cachedCards.getOrPut(turn) {
        if (turn in 1 until currentTurnId) {
            fullTurn(turn)?.playlistHistoryCards().orEmpty()
        } else {
            emptyList()
        }
    }

    suspend fun snapshot(turn: Long, cardId: String? = null): PlaylistCard? {
        val cards = cards(turn)
        if (cardId == null || cards.isEmpty()) return cards.singleOrNull()
        return when (val index = cardId.toIntOrNull()) {
            null -> cards.singleOrNull { it.resultId == cardId }
            else -> cards.getOrNull(index - 1)
        }
    }
}

internal suspend fun ConversationHistory.playlistEvidence(
    history: List<AssistantSessionTurn>,
    currentTurnId: Long,
    currentCards: List<PlaylistCard> = emptyList(),
    execute: (suspend (PlaylistCommand) -> PlaylistStep)? = null,
    choose: (suspend (PlaylistChoice) -> PlaylistStep)? = null,
): PlaylistEvidence {
    val playlistTurns = recentTurns(
        limit = AssistantLimits.CAPABILITY_HISTORY_TURNS,
        throughTurnId = currentTurnId - 1,
    ).filter { it.playlistHistoryCards().isNotEmpty() }.takeLast(AssistantLimits.HISTORY_TURNS)
    val turns = (playlistTurns + history.filter { it.id < currentTurnId })
        .associateBy { it.id }
        .toMutableMap()
    val cardsByTurn = turns.values
        .associate { turn -> turn.id to turn.playlistHistoryCards() }
        .let { map -> if (currentCards.isEmpty()) map else map + (currentTurnId to currentCards) }
        .filterValues { it.isNotEmpty() }
    val retainedTurns = cardsByTurn.keys.sorted().takeLast(AssistantLimits.HISTORY_TURNS).toSet()
    return PlaylistEvidence(
        recent = cardsByTurn.filterKeys { it in retainedTurns }
            .entries
            .sortedBy { it.key }
            .associate { it.key to it.value },
        currentTurnId = currentTurnId,
        conversation = this,
        turns = turns,
        execute = execute,
        choose = choose,
    )
}

private fun AssistantSessionTurn.playlistHistoryCards(): List<PlaylistCard> {
    val visible = content.parts().filterIsInstance<PlaylistCard>()
    return content.allParts().filterIsInstance<PlaylistCard>().map { card ->
        val shown =
            visible.any { it === card || it.resultId != null && it.resultId == card.resultId }
        if (shown && card.text.isEmpty() && reply.isNotEmpty()) {
            card.copy(text = reply.take(AssistantLimits.HISTORY_REPLY_CHARS))
        } else {
            card
        }
    }
}
