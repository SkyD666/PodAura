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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable
internal data class PlaylistLookup(
    val name: String? = null,
    val playlistId: String? = null,
    val queue: Boolean = false,
    val turnId: Long? = null,
    val cardId: String? = null,
    val reference: String? = null,
    val offset: Int = 0,
)

internal class ReadPlaylistsTool(
    private val repository: IPlaylistRepository,
    private val player: IPlayerController,
    private val evidence: PlaylistEvidence?,
) : Tool<PlaylistLookup, String>(
    argsType = typeToken<PlaylistLookup>(),
    resultType = typeToken<String>(),
    name = "read_playlists",
    description = "Read saved playlists, a playlist by exact name or ID, the current queue, an earlier card by turnId, or an edit receipt by reference. Pass nextOffset as offset for more rows. Receipt pages keep the original reference.",
) {
    val dataByRef = mutableMapOf<String, PlaylistDataForAssistant>()
    val verifiedArticles = evidence?.verifiedArticles ?: mutableMapOf()
    private val listings = mutableMapOf<String, PlaylistCard>()
    private val displayCards = mutableMapOf<String, PlaylistCard>()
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

    suspend fun resolve(ref: String): PlaylistDataForAssistant? {
        val playlistData = dataByRef[ref] ?: return null
        val turn = playlistData.turn ?: return playlistData
        if (!playlistData.preview) return playlistData
        return evidence?.snapshot(turn, playlistData.cardId)
            ?.toAssistantData(turn, playlistData.offset)
            ?.copy(cardId = playlistData.cardId)?.also { dataByRef[ref] = it }
    }

    init {
        evidence?.recent?.forEach { (turn, cards) ->
            cards.forEachIndexed { index, card ->
                val ref = if (cards.size == 1) "turn-$turn" else "turn-$turn-${index + 1}"
                dataByRef[ref] = card.toAssistantData(turn)
                    .copy(cardId = card.resultId ?: (index + 1).toString())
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
        if (args.offset < 0 || listOfNotNull(
                args.name,
                args.playlistId,
                args.turnId,
                args.reference,
                true.takeIf { args.queue }).size > 1
        ) {
            return """{"error":"INVALID_LOOKUP"}"""
        }
        val previous = args.reference?.let { resolve(it) ?: return """{"error":"UNAVAILABLE"}""" }
        if (previous != null && isEditReference(args.reference)) {
            return previous.copy(
                lists = previous.lists.fromOffset(args.offset),
                media = previous.media.fromOffset(args.offset),
                offset = args.offset,
            ).describe(ref = args.reference, limit = 100, includeFacts = args.offset == 0)
                .toString()
        }
        val turn = args.turnId ?: previous?.turn
        val cardId = args.cardId ?: previous?.cardId
        val card = when {
            turn != null -> {
                val cards = evidence?.cards(turn).orEmpty()
                if (cardId == null && cards.size > 1) {
                    return buildJsonObject {
                        put("cards", buildJsonArray {
                            cards.forEachIndexed { index, card ->
                                val id = card.resultId ?: (index + 1).toString()
                                add(
                                    card.toAssistantData(turn).copy(cardId = id)
                                        .describe(limit = 80, count = 0)
                                )
                            }
                        })
                    }.toString()
                }
                evidence?.snapshot(turn, cardId)
            }

            previous != null -> listings[args.reference]
            args.queue -> readQueue()?.listing() ?: PlaylistPlan(
                operation = PlaylistOperation.VIEW,
                queueTarget = true
            ).result("emptyQueue")

            args.playlistId != null -> readContents(args.playlistId)?.listing()
            else -> {
                val all =
                    read { repository.playlists() }.filter { args.name == null || it.name == args.name }
                val only = all.singleOrNull()?.takeIf { args.name != null }
                if (only != null) {
                    readContents(only.id)?.listing()
                } else {
                    PlaylistPlan(operation = PlaylistOperation.LIST, targetName = args.name)
                        .result("found") { put("count", all.size) }
                        .copy(lists = all, openLibrary = true)
                }
            }
        } ?: return """{"error":"UNAVAILABLE"}"""
        val storedPage = card.pageOffset > 0 || card.total > card.listingSize
        val offset =
            if (turn != null && args.offset == 0 && storedPage) card.pageOffset else args.offset
        if (turn != null && storedPage && offset != card.pageOffset &&
            offset !in card.pageOffset until card.pageOffset + card.listingSize
        ) {
            return """{"error":"UNAVAILABLE"}"""
        }
        val displayCard = card.displayPage(offset)
        val data = card.toAssistantData(turn = turn, offset = offset).copy(
            cardId = cardId ?: card.resultId,
            cardRange = displayCard?.listingRange,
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
        val operation = card.facts.lastOrNull()?.get("operation")
        val isListing = operation == JsonPrimitive(PlaylistOperation.LIST.name) ||
                operation == JsonPrimitive(PlaylistOperation.VIEW.name)
        if (isListing && card.confirmation == null && card.phase == PlaylistPhase.FINISHED && card.replyError == null && !card.isConversationPreview) {
            listings[ref] = card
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
        if (retainedBytes <= AssistantLimits.CONTENT_BYTES && (!storedPage || offset == pageOffset)) {
            return this
        }
        return copy(
            lists = lists.fromOffset(offset - pageOffset).take(AssistantLimits.RESULT_ITEMS),
            media = media.fromOffset(offset - pageOffset).take(AssistantLimits.RESULT_ITEMS),
            pageOffset = offset,
            total = maxOf(total, pageOffset + listingSize),
        ).takeIf { it.retainedBytes <= AssistantLimits.CONTENT_BYTES }
    }
}
