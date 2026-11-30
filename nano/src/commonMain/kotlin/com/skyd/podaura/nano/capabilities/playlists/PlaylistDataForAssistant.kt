package com.skyd.podaura.nano.capabilities.playlists

import com.skyd.podaura.api.model.bean.playlist.Playlist
import com.skyd.podaura.api.model.bean.playlist.PlaylistEntry
import com.skyd.podaura.api.model.bean.playlist.QueueIdentity
import com.skyd.podaura.api.model.bean.playlist.playlistMediaFileName
import com.skyd.podaura.nano.capabilities.ArticleTargetSource
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.AssistantRequestEvidence
import com.skyd.podaura.nano.model.bean.allParts
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionTurn
import com.skyd.podaura.nano.model.bean.parts
import com.skyd.podaura.nano.model.repository.conversation.ConversationHistory
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
    val preview: Boolean = false,
    val cardId: String? = null,
    val cardRange: IntRange? = null,
) {
    fun choice(position: Int): PlaylistChoice {
        val decision = when (position) {
            1 -> PlaylistDecision.CONFIRM
            2 -> PlaylistDecision.CANCEL
            else -> error("Invalid confirmation option")
        }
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
        includeFacts: Boolean = false
    ) = buildJsonObject {
        ref?.let { put("reference", it) }
        cardId?.let { put("cardId", it) }
        put("total", total)
        if (cardRange != null && !cardRange.isEmpty()) {
            put("cardRange", buildJsonArray {
                add(cardRange.first)
                add(cardRange.last)
            })
        }
        if (preview) {
            put("readTurnId", turn)
            put("nextOffset", 0)
        } else if (pageable && total > offset.toLong() + count) {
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
                buildJsonArray { lists.take(count).forEach { add(it.describe(limit)) } }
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
                        item.feedTitle?.let { put("sourceTitle", it.take(limit)) }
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

internal fun PlaylistCard.toAssistantData(turn: Long? = null, offset: Int = pageOffset) =
    PlaylistDataForAssistant(
        preview = isConversationPreview,
        cardId = resultId,
        lists = lists.fromOffset(offset - pageOffset),
        playlist = playlist,
        cardRange = if (isConversationPreview) null else listingRange,
        media = media.fromOffset(offset - pageOffset),
        queue = queue,
        queueLookup = queue != null,
        currentUrl = currentUrl,
        emptyQueue = (media.isEmpty() && total == 0).takeIf {
            queue != null && facts.lastOrNull()?.get("operation") == JsonPrimitive("VIEW")
        },
        shuffled = confirmation?.plan?.editOptions?.expectedShuffleEnabled
            ?: shuffled.takeIf { media.isNotEmpty() || isConversationPreview },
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

internal class PlaylistEvidence(
    val recent: Map<Long, List<PlaylistCard>>,
    val execute: (suspend (PlaylistPlan) -> PlaylistCard)? = null,
    val currentTurnId: Long? = null,
    val choose: (suspend (PlaylistChoice) -> PlaylistCard)? = null,
    private val read: suspend (Long) -> List<PlaylistCard>,
) : AssistantRequestEvidence, ArticleTargetSource {
    val verifiedArticles = mutableMapOf<String, String>()
    override fun currentArticles(): Map<String, String> = verifiedArticles

    private val snapshots =
        recent.filterValues { cards -> cards.none { it.isConversationPreview } }.toMutableMap()

    suspend fun cards(turn: Long): List<PlaylistCard> = snapshots.getOrPut(turn) { read(turn) }

    suspend fun snapshot(turn: Long, cardId: String? = null): PlaylistCard? {
        val cards = cards(turn)
        if (cardId == null) return cards.singleOrNull()
        val index = cardId.toIntOrNull()
        return if (index == null) {
            cards.singleOrNull { it.resultId == cardId }
        } else {
            cards.getOrNull(index - 1)
        }
    }
}

internal suspend fun ConversationHistory.playlistEvidence(
    history: List<AssistantSessionTurn>,
    currentTurnId: Long,
    currentCards: List<PlaylistCard> = emptyList(),
    execute: (suspend (PlaylistPlan) -> PlaylistCard)? = null,
    choose: (suspend (PlaylistChoice) -> PlaylistCard)? = null,
): PlaylistEvidence {
    val playlistTurns = recentCapabilityTurns(
        capabilityId = PlaylistHistoryCodec.capabilityId,
        beforeTurnId = currentTurnId,
        limit = AssistantLimits.HISTORY_TURNS,
    )
    val recent = (playlistTurns + history.filter { it.id < currentTurnId })
        .associate { turn ->
            turn.id to turn.playlistHistoryCards().map { it.modelHistoryPreview ?: it }
        }.let { turns ->
            if (currentCards.isEmpty()) turns else turns + (currentTurnId to currentCards)
        }.filterValues { it.isNotEmpty() }
        .entries
        .sortedBy { it.key }
        .takeLast(AssistantLimits.HISTORY_TURNS)
        .associate { it.key to it.value }
    return PlaylistEvidence(
        recent = recent,
        execute = execute,
        currentTurnId = currentTurnId,
        choose = choose
    ) { id ->
        if (id in 1 until currentTurnId) {
            turn(id)?.playlistHistoryCards().orEmpty()
        } else {
            emptyList()
        }
    }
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

internal fun PlaylistPlan.acceptedArticles(facts: List<JsonObject>): Map<String, String> {
    val titles = episodes.associate { it.articleId to it.title } +
            sourceRows.mapNotNull { row -> row.articleId?.let { it to row.title } }.toMap()
    val verified = facts.flatMap { fact ->
        listOf("addedArticleIds", "existingArticleIds").flatMap { key ->
            (fact[key] as? JsonArray).orEmpty().map { it.jsonPrimitive.content }
        }
    }.toSet()
    return titles.filterKeys { it in verified }
}
