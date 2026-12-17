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
import com.skyd.podaura.nano.core.CapabilityRecord
import com.skyd.podaura.nano.model.bean.AssistantReplyContent
import com.skyd.podaura.nano.model.bean.allParts
import com.skyd.podaura.nano.model.bean.contentPartKey
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionTurn
import com.skyd.podaura.nano.model.bean.parts
import com.skyd.podaura.nano.model.repository.conversation.ConversationHistory
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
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
    val initialCardRange: IntRange? = null,
    val lastShown: PlaylistDisplay? = null,
    val snapshotId: String? = null,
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
        if (initialCardRange != null && !initialCardRange.isEmpty()) {
            put("initialCardRange", buildJsonArray {
                add(initialCardRange.first)
                add(initialCardRange.last)
            })
        }
        lastShown?.let { put("lastShown", PlaylistHistoryCodec.json.encodeToJsonElement(it)) }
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
    initialCardRange: IntRange? = if (isConversationPreview) null else initialDisplayRange,
) =
    PlaylistDataForAssistant(
        preview = isConversationPreview,
        cardId = resultId,
        snapshotId = snapshotId,
        lists = lists.fromOffset(offset - pageOffset),
        playlist = playlist,
        initialCardRange = initialCardRange,
        media = media.fromOffset(offset - pageOffset),
        queue = queue,
        queueLookup = queue != null,
        currentUrl = currentUrl,
        emptyQueue = (media.isEmpty() && total == 0).takeIf {
            queue != null && facts.lastOrNull()?.playlistOperation == PlaylistOperation.VIEW
        },
        shuffled = confirmation?.plan?.editOptions?.expectedShuffleEnabled
            ?: shuffled.takeIf { media.isNotEmpty() || isConversationPreview },
        confirmation = confirmation,
        turn = turn,
        text = text,
        facts = facts,
        offset = maxOf(offset, pageOffset),
        total = maxOf(total, pageOffset + lists.size, pageOffset + media.size),
        pageable = snapshotId != null || pageOffset == 0 && maxOf(lists.size, media.size) >= total,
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

internal const val PLAYLIST_PAGE_SIZE = 50

internal fun PlaylistCard.itemKey(turnId: String) =
    confirmation?.let { "$turnId-playlist-${it.token}" } ?: "$turnId-playlist"

internal fun PlaylistCard.displayRange(page: Int): IntRange {
    val lastPage = (listingSize - 1).coerceAtLeast(0) / PLAYLIST_PAGE_SIZE
    val start = page.coerceIn(0, lastPage) * PLAYLIST_PAGE_SIZE
    return (pageOffset + start + 1)..(pageOffset + minOf(start + PLAYLIST_PAGE_SIZE, listingSize))
}

internal val PlaylistCard.initialDisplayRange: IntRange?
    get() {
        val full = if (snapshotId == null) this else snapshot?.let(::withRowsFrom) ?: return null
        return full.displayRange(pageOffset / PLAYLIST_PAGE_SIZE)
    }

@Serializable
internal data class PlaylistDisplay(
    val turn: Long,
    val first: Int,
    val last: Int,
    val shownAt: Long,
) {
    fun record() = CapabilityRecord(
        capabilityId = PlaylistHistoryCodec.capabilityId,
        version = 1,
        payload = PlaylistHistoryCodec.json.encodeToString(this),
        fallback = "",
    )
}

/** Request-local cache of the latest display facts, read only through the question's turn. */
internal class PlaylistDisplayHistory(
    private val history: ConversationHistory,
    questionTurnId: Long,
) {
    private val views = linkedMapOf<String, PlaylistDisplay>()
    private var through = questionTurnId

    /** Default context reads one page; explicit tool lookups can continue through older records. */
    suspend fun recent(count: Int): List<Pair<String, PlaylistDisplay>> {
        if (views.isEmpty() && through > 0) {
            loadPage()
        }
        return views.entries.take(count).map { it.key to it.value }
    }

    suspend fun page(offset: Int, count: Int): List<Pair<String, PlaylistDisplay>> {
        while (through > 0 && views.size.toLong() < offset.toLong() + count) {
            loadPage()
        }
        return views.entries.drop(offset).take(count).map { it.key to it.value }
    }

    suspend fun find(key: String, afterTurnId: Long): PlaylistDisplay? {
        while (key !in views && through > afterTurnId) {
            loadPage(afterTurnId)
        }
        return views[key]
    }

    private suspend fun loadPage(afterTurnId: Long = 0) {
        val pageSize = 50
        val page = history.cardViewsByTurn(
            throughTurnId = through,
            limit = pageSize,
            afterTurnId = afterTurnId,
        )
        for ((turnId, records) in page.entries.sortedByDescending { it.key }) {
            for ((key, record) in records.asReversed()) {
                if (key in views || record.capabilityId != PlaylistHistoryCodec.capabilityId || record.version != 1) {
                    continue
                }
                val view = runCatching {
                    PlaylistHistoryCodec.json.decodeFromString<PlaylistDisplay>(record.payload)
                }.getOrNull() ?: continue
                if (view.turn in 1 until turnId && view.first > 0 && view.last >= view.first) {
                    views[key] = view
                }
            }
        }
        // This lookup ends at its lower bound; an older-card lookup can continue from there.
        through = if (page.size < pageSize) afterTurnId else page.keys.min() - 1
    }
}

internal class PlaylistEvidence(
    val recent: Map<Long, List<PlaylistCard>>,
    val currentTurnId: Long,
    private val conversation: ConversationHistory,
    private val turns: MutableMap<Long, AssistantSessionTurn>,
    private val displayHistory: PlaylistDisplayHistory,
    val displayed: Map<Long, Map<String, PlaylistDisplay>>,
    val execute: (suspend (PlaylistPlan) -> PlaylistStep)? = null,
    val trackedEdit: (suspend (PlaylistToolCall, suspend () -> PlaylistPlan) -> PlaylistStep)? = null,
    val choose: (suspend (PlaylistChoice) -> PlaylistStep)? = null,
) : AssistantRequestEvidence, ArticleTargetSource {
    val verifiedArticles = mutableMapOf<String, String>()
    override fun currentArticles(): Map<String, String> = verifiedArticles

    private val snapshots =
        recent.filterValues { cards -> cards.none { it.isConversationPreview } }.toMutableMap()

    suspend fun readAttachment(id: String) = conversation.attachment(id)

    private suspend fun fullTurn(id: Long): AssistantSessionTurn? =
        turns[id]?.takeUnless { saved ->
            saved.content.allParts().any { it is PlaylistCard && it.isConversationPreview }
        } ?: conversation.turn(id)?.also { turns[id] = it }

    private suspend fun displayKeys(turn: Long) = fullTurn(turn)?.playlistDisplayKeys().orEmpty()

    suspend fun cards(turn: Long): List<PlaylistCard> = snapshots.getOrPut(turn) {
        if (turn in 1 until currentTurnId) {
            fullTurn(turn)?.playlistHistoryCards().orEmpty()
        } else {
            emptyList()
        }
    }

    /** History enumeration returns display keys as opaque card IDs. */
    suspend fun snapshot(turn: Long, cardId: String? = null): PlaylistCard? {
        val cards = cards(turn)
        if (cardId == null || cards.isEmpty()) return cards.singleOrNull()
        fun find(id: String) = when (val index = id.toIntOrNull()) {
            null -> cards.singleOrNull { it.resultId == id }
            else -> cards.getOrNull(index - 1)
        }
        return find(cardId) ?: displayKeys(turn).entries.singleOrNull { it.value == cardId }
            ?.key?.let(::find)
    }

    suspend fun lastShown(turn: Long, cardId: String?): PlaylistDisplay? {
        val cards = cards(turn)
        val card = snapshot(turn, cardId) ?: return null
        val id = card.resultId ?: (cards.indexOfFirst { it === card } + 1).toString()
        displayed[turn]?.get(id)?.let { return it }
        val key = displayKeys(turn)[id] ?: return null
        return displayHistory.find(key = key, afterTurnId = turn)
    }

    suspend fun displayPage(offset: Int, count: Int): List<Pair<String, PlaylistDisplay>> =
        displayHistory.page(offset = offset, count = count)
}

internal suspend fun ConversationHistory.playlistEvidence(
    history: List<AssistantSessionTurn>,
    currentTurnId: Long,
    currentCards: List<PlaylistCard> = emptyList(),
    execute: (suspend (PlaylistPlan) -> PlaylistStep)? = null,
    trackedEdit: (suspend (PlaylistToolCall, suspend () -> PlaylistPlan) -> PlaylistStep)? = null,
    choose: (suspend (PlaylistChoice) -> PlaylistStep)? = null,
): PlaylistEvidence {
    val playlistTurns = recentTurns(
        limit = AssistantLimits.CAPABILITY_HISTORY_TURNS,
        throughTurnId = currentTurnId - 1,
    ).filter { it.playlistHistoryCards().isNotEmpty() }.takeLast(AssistantLimits.HISTORY_TURNS)
    val displayHistory = PlaylistDisplayHistory(history = this, questionTurnId = currentTurnId)
    val views = displayHistory.recent(count = AssistantLimits.HISTORY_TURNS).toMap()
    val turns = (playlistTurns + history.filter { it.id < currentTurnId }).associateBy { it.id }
        .toMutableMap()
    for (id in views.values.map { it.turn }.distinct()) {
        if (id !in turns) turn(id)?.let { turns[id] = it }
    }
    val displayed = turns.mapValues { (_, turn) ->
        turn.playlistDisplayKeys().mapNotNull { (id, key) -> views[key]?.let { id to it } }.toMap()
    }
    val cardsByTurn = turns.values
        .associate { turn ->
            turn.id to turn.playlistHistoryCards().map { it.modelHistoryPreview ?: it }
        }.let { turns ->
            if (currentCards.isEmpty()) turns else turns + (currentTurnId to currentCards)
        }.filterValues { it.isNotEmpty() }
    val retainedTurns = cardsByTurn.keys.sorted().takeLast(AssistantLimits.HISTORY_TURNS).toSet() +
            views.values.map(PlaylistDisplay::turn)
    return PlaylistEvidence(
        recent = cardsByTurn.filterKeys { it in retainedTurns }.entries.sortedBy { it.key }
            .associate { it.key to it.value },
        currentTurnId = currentTurnId,
        conversation = this,
        turns = turns,
        displayHistory = displayHistory,
        displayed = displayed,
        execute = execute,
        trackedEdit = trackedEdit,
        choose = choose,
    )
}

private fun AssistantSessionTurn.playlistDisplayKeys(): Map<String, String> {
    val cards = content.allParts().filterIsInstance<PlaylistCard>()
    return buildMap {
        content.parts().forEachIndexed { index, part ->
            val card = part as? PlaylistCard ?: return@forEachIndexed
            val prefix = if (content is AssistantReplyContent) {
                contentPartKey(parent = id.toString(), index = index)
            } else {
                id.toString()
            }
            val cardIndex =
                cards.indexOfFirst { it === card || it.resultId != null && it.resultId == card.resultId }
            if (cardIndex >= 0) {
                put(card.resultId ?: (cardIndex + 1).toString(), card.itemKey(prefix))
            }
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
