package com.skyd.podaura.nano.capabilities.playlists

import ai.koog.agents.core.tools.Tool
import ai.koog.agents.core.tools.fail
import ai.koog.serialization.typeToken
import com.skyd.podaura.api.model.repository.IPlayerController
import com.skyd.podaura.api.model.repository.IPlaylistRepository
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantLimits
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

@Serializable
internal data class PlaylistLookup(
    val name: String? = null,
    val playlistId: String? = null,
    val queue: Boolean = false,
    val history: Boolean = false,
    val turnId: Long? = null,
    val cardId: String? = null,
    val reference: String? = null,
    val offset: Int? = null,
)

internal class ReadPlaylistsTool(
    private val repository: IPlaylistRepository,
    private val player: IPlayerController,
    private val evidence: PlaylistEvidence?,
) : Tool<PlaylistLookup, String>(
    argsType = typeToken<PlaylistLookup>(),
    resultType = typeToken<String>(),
    name = "read_playlists",
    description = """
        List saved playlists, read one by exact name or playlistId, or read the queue (queue=true).
        history=true lists earlier cards. Open one by turnId and cardId. Page a read or edit receipt by reference and offset=nextOffset.
        media holds the returned page. initialCardRange is the first page. lastShown is the most recently viewed range (inclusive, shownAt in epoch milliseconds).
    """.trimIndent(),
) {
    val dataByRef = mutableMapOf<String, PlaylistDataForAssistant>()
    val verifiedArticles = evidence?.verifiedArticles ?: mutableMapOf()
    private val listings = mutableMapOf<String, PlaylistCard>()
    private val displayCards = mutableMapOf<String, PlaylistCard>()
    private val snapshotsById = mutableMapOf<String, PlaylistCard>()
    private val resolvedByRef = mutableMapOf<String, PlaylistDataForAssistant>()
    private suspend fun readContents(id: String) = read { repository.contents(id) }
    private suspend fun readQueue() = read { player.currentQueue() }

    suspend fun currentQueueData() = readQueue()?.listing()?.toAssistantData()
        ?: PlaylistDataForAssistant(queueLookup = true, emptyQueue = true)

    suspend fun currentPlaylistData(id: String) = readContents(id)?.listing()?.toAssistantData()

    fun display(ref: String): PlaylistCard? = displayCards[ref]

    fun isEditReference(ref: String?) = ref != null && ref.startsWith("edit-") && ref in dataByRef

    fun recordEdit(
        data: PlaylistDataForAssistant,
        card: PlaylistCard,
        articles: Map<String, String>
    ): String {
        verifiedArticles.putAll(articles)
        val ref = "edit-${dataByRef.size + 1}"
        dataByRef[ref] = data.copy(turn = evidence?.currentTurnId)
        displayCards[ref] = card
        return ref
    }

    private inline fun <T> read(block: () -> T): T = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        throw AssistantException(PlaylistQueryError.READ_FAILED)
    }

    private suspend fun PlaylistCard.withSnapshotRows(): PlaylistCard {
        val id = snapshotId ?: return this
        val full = snapshot ?: snapshotsById.getOrPut(id) {
            read {
                evidence?.readAttachment(id)
                    ?.let { PlaylistHistoryCodec.decodeSnapshot(payload = it, id = id) }
            } ?: throw AssistantException(PlaylistQueryError.SNAPSHOT_UNAVAILABLE)
        }
        return withRowsFrom(full)?.copy(snapshot = full)
            ?: throw AssistantException(PlaylistQueryError.SNAPSHOT_UNAVAILABLE)
    }

    suspend fun resolve(ref: String): PlaylistDataForAssistant? {
        resolvedByRef[ref]?.let { return it }
        val page = dataByRef[ref] ?: return null
        if (page.snapshotId == null && !page.preview) {
            return page
        }
        val card = listings[ref] ?: page.turn?.let { turn ->
            evidence?.snapshot(turn, page.cardId)?.withSnapshotRows()
        } ?: return null
        return card.toAssistantData(turn = page.turn).copy(cardId = page.cardId)
            .also { resolvedByRef[ref] = it }
    }

    init {
        evidence?.recent?.forEach { (turn, cards) ->
            cards.forEachIndexed { index, card ->
                val ref = if (cards.size == 1) "turn-$turn" else "turn-$turn-${index + 1}"
                dataByRef[ref] = card.toAssistantData(turn)
                    .copy(
                        cardId = card.resultId ?: (index + 1).toString(),
                        lastShown = evidence.displayed[turn]?.get(
                            card.resultId ?: (index + 1).toString()
                        ),
                    )
                if (!card.isConversationPreview && card.retainedBytes <= AssistantLimits.CONTENT_BYTES) {
                    displayCards[ref] = card
                }
            }
        }
    }

    override suspend fun execute(args: PlaylistLookup): String = try {
        lookup(args)
    } catch (e: AssistantException) {
        fail(e.error.toString())
    }

    private suspend fun lookup(args: PlaylistLookup): String {
        if ((args.offset ?: 0) < 0 || listOfNotNull(
                args.name,
                args.playlistId,
                args.turnId,
                args.reference,
                true.takeIf { args.queue },
                true.takeIf { args.history }).size > 1
        ) {
            return """{"error":"INVALID_LOOKUP"}"""
        }
        if (args.history) {
            val history = evidence ?: return """{"error":"UNAVAILABLE"}"""
            val offset = args.offset ?: 0
            val count = AssistantLimits.RESULT_ITEMS
            val page = history.displayPage(offset = offset, count = count + 1)
            return buildJsonObject {
                put("displays", buildJsonArray {
                    page.take(count).forEach { (cardId, view) ->
                        add(buildJsonObject {
                            put("turnId", view.turn)
                            put("cardId", cardId)
                            put("lastShown", PlaylistHistoryCodec.json.encodeToJsonElement(view))
                        })
                    }
                })
                if (page.size > count) {
                    put("nextOffset", offset + count)
                }
            }.toString()
        }
        val previous = args.reference?.let { dataByRef[it] ?: return """{"error":"UNAVAILABLE"}""" }
        if (previous != null && isEditReference(args.reference)) {
            val offset = args.offset ?: 0
            return previous.copy(
                lists = previous.lists.fromOffset(offset),
                media = previous.media.fromOffset(offset),
                offset = offset,
            ).describe(ref = args.reference, limit = 100, includeFacts = offset == 0)
                .toString()
        }
        val turn = args.turnId ?: previous?.turn
        val cardId = args.cardId ?: previous?.cardId
        val source = when {
            turn != null -> {
                val cards = evidence?.cards(turn).orEmpty()
                if (cardId == null && cards.size > 1) {
                    val descriptions = cards.mapIndexed { index, card ->
                        val id = card.resultId ?: (index + 1).toString()
                        card.toAssistantData(turn).copy(
                            cardId = id,
                            lastShown = evidence?.lastShown(turn = turn, cardId = id),
                        ).describe(limit = 80, count = 0)
                    }
                    return buildJsonObject {
                        put("cards", JsonArray(descriptions))
                    }.toString()
                }
                evidence?.snapshot(turn, cardId)
            }

            previous != null -> listings[args.reference]
            args.queue -> readQueue()?.listing() ?: PlaylistPlan(
                operation = PlaylistOperation.VIEW,
                queueTarget = true
            ).result(PlaylistOutcome.EMPTY_QUEUE)

            args.playlistId != null -> readContents(args.playlistId)?.listing()
            else -> {
                val all =
                    read { repository.playlists() }.filter { args.name == null || it.name == args.name }
                val only = all.singleOrNull()?.takeIf { args.name != null }
                if (only != null) {
                    readContents(only.id)?.listing()
                } else {
                    PlaylistPlan(operation = PlaylistOperation.LIST, targetName = args.name)
                        .result(PlaylistOutcome.FOUND) { put(PlaylistFactKey.COUNT, all.size) }
                        .copy(lists = all, openLibrary = true)
                }
            }
        } ?: return """{"error":"UNAVAILABLE"}"""
        val offset = args.offset ?: source.pageOffset
        val card = if (turn == null) source else source.withSnapshotRows()
        val total = maxOf(card.total, card.pageOffset + card.listingSize)
        if (offset > 0 && offset >= total) {
            return buildJsonObject {
                put("error", "OFFSET_OUT_OF_RANGE")
                put("total", total)
            }.toString()
        }
        val storedPage = card.pageOffset > 0 || card.total > card.listingSize
        if (turn != null && card.snapshotId == null && storedPage && offset != card.pageOffset &&
            offset !in card.pageOffset until card.pageOffset + card.listingSize
        ) {
            return """{"error":"UNAVAILABLE"}"""
        }
        val stored =
            if (card.snapshotId == null && card.retainedBytes > AssistantLimits.CONTENT_BYTES) {
                card.withSnapshot()
            } else {
                card
            }
        val displayCard = stored.displayPage(offset)
        val data = stored.toAssistantData(
            turn = turn,
            offset = offset,
            initialCardRange = displayCard?.initialDisplayRange,
        ).copy(
            cardId = cardId ?: card.resultId,
            lastShown = turn?.let {
                evidence?.lastShown(
                    turn = it,
                    cardId = cardId ?: card.resultId
                )
            },
        )
        val playlistData = if (turn != null) data else {
            data.copy(
                lists = data.lists.take(AssistantLimits.RESULT_ITEMS),
                media = data.media.take(AssistantLimits.RESULT_ITEMS),
                queueLookup = args.queue || previous?.queueLookup == true,
                emptyQueue = card.media.isEmpty().takeIf { args.queue },
            )
        }
        val ref = "read-${dataByRef.size + 1}"
        dataByRef[ref] = playlistData
        if (displayCard != null) displayCards[ref] = displayCard
        val operation = card.facts.lastOrNull()?.playlistOperation
        val isListing = operation == PlaylistOperation.LIST ||
                operation == PlaylistOperation.VIEW
        if (isListing && stored.confirmation == null && stored.phase == PlaylistPhase.FINISHED && stored.replyError == null && !stored.isConversationPreview) {
            listings[ref] = stored
        }
        for (entry in playlistData.media.take(AssistantLimits.RESULT_ITEMS)) {
            entry.articleId?.let { verifiedArticles[it] = entry.title }
        }
        val result = playlistData.describe(ref = ref, limit = 150, includeFacts = turn != null)
        return if (displayCard != null) {
            result.toString()
        } else {
            JsonObject(result + ("displayError" to JsonPrimitive("BUDGET_EXHAUSTED"))).toString()
        }
    }

    private fun PlaylistCard.displayPage(offset: Int): PlaylistCard? {
        val storedPage = pageOffset > 0 || total > listingSize
        if (snapshotId == null && (!storedPage || offset == pageOffset)) {
            return this
        }
        val page = copy(
            lists = lists.fromOffset(offset - pageOffset).take(AssistantLimits.RESULT_ITEMS),
            media = media.fromOffset(offset - pageOffset).take(AssistantLimits.RESULT_ITEMS),
            pageOffset = offset,
            total = maxOf(total, pageOffset + listingSize),
        )
        if (page.retainedBytes <= AssistantLimits.CONTENT_BYTES) {
            return page
        }
        return page.takeIf { snapshotId != null }
            ?.copy(lists = emptyList(), media = emptyList())
            ?.takeIf { it.retainedBytes <= AssistantLimits.CONTENT_BYTES }
    }
}
