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
    val offset: Int? = null,
    val showCard: Boolean = false,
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
        Open an earlier turn's card by turnId (and optional cardId). Page a read or edit receipt by reference and offset=nextOffset.
        Set showCard=true to display a clickable playlist or queue card in this reply.
    """.trimIndent(),
) {
    val dataByRef = mutableMapOf<String, PlaylistDataForAssistant>()
    val verifiedArticles = evidence?.verifiedArticles ?: mutableMapOf()
    private val listings = mutableMapOf<String, PlaylistCard>()
    private val displayCards = mutableMapOf<String, PlaylistCard>()
    private val displayedEdits = linkedMapOf<String, PlaylistCard>()
    private var explicitReadCard: PlaylistCard? = null

    fun displayedCards(): List<PlaylistCard> =
        explicitReadCard?.let(::listOf) ?: displayedEdits.values.toList()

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
        articles: Map<String, String>,
    ): String {
        verifiedArticles.putAll(articles)
        val ref = "edit-${dataByRef.size + 1}"
        dataByRef[ref] = data.copy(turn = evidence?.currentTurnId)
        displayCards[ref] = card
        explicitReadCard = null
        displayedEdits[card.resultId ?: ref] = card
        return ref
    }

    private inline fun <T> read(block: () -> T): T = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        throw AssistantException(PlaylistQueryError.READ_FAILED)
    }

    fun resolve(ref: String): PlaylistDataForAssistant? {
        listings[ref]?.let { return it.toAssistantData(offset = 0) }
        return dataByRef[ref]
    }

    init {
        evidence?.recent?.forEach { (turn, cards) ->
            cards.forEachIndexed { index, card ->
                val ref = if (cards.size == 1) "turn-$turn" else "turn-$turn-${index + 1}"
                dataByRef[ref] = card.toAssistantData(turn)
                    .copy(cardId = card.resultId ?: (index + 1).toString())
                if (card.retainedBytes <= AssistantLimits.CONTENT_BYTES) {
                    displayCards[ref] = card
                    if (turn == evidence.currentTurnId) {
                        displayedEdits[card.resultId ?: ref] = card
                    }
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
            ).size > 1
        ) {
            return """{"error":"INVALID_LOOKUP"}"""
        }
        val previous = args.reference?.let { dataByRef[it] ?: return """{"error":"UNAVAILABLE"}""" }
        if (previous != null && isEditReference(args.reference)) {
            val offset = args.offset ?: 0
            if (offset > 0 && offset >= previous.total) {
                return buildJsonObject {
                    put("error", "OFFSET_OUT_OF_RANGE")
                    put("total", previous.total)
                }.toString()
            }
            if (args.showCard) {
                displayCards[args.reference]?.let { explicitReadCard = it }
            }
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
                        card.toAssistantData(turn)
                            .copy(cardId = id)
                            .describe(limit = 80, count = 0)
                    }
                    return buildJsonObject {
                        put("cards", JsonArray(descriptions))
                    }.toString()
                }
                evidence?.snapshot(turn, cardId)
            }

            previous != null -> listings[args.reference]
            args.queue -> readQueue()?.listing() ?: playlistResult(
                operation = PlaylistOperation.VIEW,
                outcome = PlaylistOutcome.EMPTY_QUEUE,
                queueTarget = true,
            )

            args.playlistId != null -> readContents(args.playlistId)?.listing()
            else -> {
                val all = read { repository.playlists() }
                    .filter { args.name == null || it.name == args.name }
                val only = all.singleOrNull()?.takeIf { args.name != null }
                if (only != null) {
                    readContents(only.id)?.listing()
                } else {
                    playlistResult(
                        operation = PlaylistOperation.LIST,
                        outcome = PlaylistOutcome.FOUND,
                        targetName = args.name,
                    ) {
                        put(PlaylistFactKey.COUNT, all.size)
                    }.copy(lists = all, total = all.size, openLibrary = true)
                }
            }
        } ?: return """{"error":"UNAVAILABLE"}"""

        val offset = args.offset ?: source.pageOffset
        val total = maxOf(source.total, source.pageOffset + source.listingSize)
        if (offset > 0 && offset >= total) {
            return buildJsonObject {
                put("error", "OFFSET_OUT_OF_RANGE")
                put("total", total)
            }.toString()
        }
        val storedRange = source.pageOffset until (source.pageOffset + source.listingSize)
        if (turn != null && offset != source.pageOffset && offset !in storedRange) {
            return """{"error":"UNAVAILABLE"}"""
        }
        val displayCard = source.boundedPreview(offset)
        val data = source.toAssistantData(turn = turn, offset = offset)
            .copy(cardId = cardId ?: source.resultId)
        val playlistData = if (turn != null) {
            data
        } else {
            data.copy(
                lists = data.lists.take(AssistantLimits.RESULT_ITEMS),
                media = data.media.take(AssistantLimits.RESULT_ITEMS),
                queueLookup = args.queue || previous?.queueLookup == true,
                emptyQueue = source.media.isEmpty().takeIf { args.queue },
            )
        }
        val ref = "read-${dataByRef.size + 1}"
        dataByRef[ref] = playlistData
        val displayFits = displayCard.retainedBytes <= AssistantLimits.CONTENT_BYTES
        if (displayFits) {
            displayCards[ref] = displayCard
            if (args.showCard) {
                explicitReadCard = displayCard
            }
        }
        if (turn == null && (!args.queue || source.queue != null)) {
            listings[ref] = source
        }
        for (entry in playlistData.media.take(AssistantLimits.RESULT_ITEMS)) {
            entry.articleId?.let { verifiedArticles[it] = entry.title }
        }
        val described = playlistData.describe(ref = ref, limit = 150, includeFacts = turn != null)
        return if (displayFits) {
            described.toString()
        } else {
            JsonObject(described + ("displayError" to JsonPrimitive("BUDGET_EXHAUSTED"))).toString()
        }
    }
}
