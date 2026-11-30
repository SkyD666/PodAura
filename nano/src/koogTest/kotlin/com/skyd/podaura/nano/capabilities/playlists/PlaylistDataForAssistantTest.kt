package com.skyd.podaura.nano.capabilities.playlists

import com.skyd.podaura.nano.model.bean.parts
import com.skyd.podaura.api.model.bean.playlist.PlaylistEntry
import com.skyd.podaura.api.model.bean.playlist.MediaFormat
import com.skyd.podaura.api.model.bean.playlist.QueueIdentity
import com.skyd.podaura.nano.core.AssistantAnswerKind
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.model.bean.AssistantReplyContent
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionTurn
import com.skyd.podaura.nano.model.repository.conversation.ConversationHistory
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PlaylistDataForAssistantTest {
    @Test
    fun aLongBatchKeepsCountsIdsAndConfirmation() {
        val batch = (1..10).map { step ->
            buildJsonObject {
                put("operation", "ADD")
                put("skippedCount", 20)
                put("skippedArticleIds", JsonArray((1..20).map { JsonPrimitive("episode-$step-$it") }))
                put("skippedTitles", JsonArray(List(20) { JsonPrimitive("集".repeat(160)) }))
            }
        }
        val confirmation = PlaylistConfirmation(plan = PlaylistPlan(operation = PlaylistOperation.CLEAR))
        val card = PlaylistCard(
            facts = batch + buildJsonObject { put("matchingCount", 7) },
            confirmation = confirmation,
            resultId = "batch",
            usesTurnReply = true,
        )
        val facts = card.toAssistantData(turn = 3).describe(limit = 100, includeFacts = true)
        assertTrue(facts.toString().encodeToByteArray().size > AssistantLimits.PROMPT_BYTES)
        val result = checkNotNull(card.savedToolReceipt(turnId = 3, compact = true))
        assertEquals(JsonPrimitive(true), result["confirmationRequired"])
        assertEquals(card.facts.map { it - "skippedTitles" }, result.getValue("facts").jsonArray.map { it.jsonObject })
        assertEquals(20, card.facts.first().getValue("skippedTitles").jsonArray.size)
    }

    @Test
    fun aQueueReceiptDoesNotInferOccupancyFromItsNavigationTarget() {
        val queue = QueueIdentity(id = "queue")
        val receipt = PlaylistPlan(operation = PlaylistOperation.CLEAR, queueTarget = true).result("applied").copy(queue = queue)
        val shown = receipt.toAssistantData(turn = 2, offset = 0).describe(ref = "turn-2", limit = 100, includeFacts = true)
        assertFalse("empty" in shown)
        assertFalse("shuffle" in shown)
        val empty = PlaylistDataForAssistant(queueLookup = true, emptyQueue = true).describe(ref = "read-1", limit = 100)
        assertEquals("true", empty["empty"]?.jsonPrimitive?.content)
    }

    @Test
    fun offsetLookupsShareTheOneFullSnapshotForEachTurn() = runTest {
        val saved = PlaylistCard(text = "Full snapshot")
        val preview = PlaylistCard(text = "Full snapshot", total = 55, isConversationPreview = true)
        var reads = 0
        val evidence = PlaylistEvidence(recent = mapOf(3L to listOf(preview), 4L to listOf(saved))) { id ->
            assertEquals(3L, id)
            reads++
            listOf(saved)
        }
        assertSame(saved, evidence.snapshot(4))
        assertSame(saved, evidence.snapshot(3))
        assertSame(saved, evidence.snapshot(3))
        assertEquals(1, reads)
    }

    @Test
    fun anOlderCombinedReplyRetainsItsOriginalPlaylistAndSpokenRecommendation() = runTest {
        val spoken = "a".repeat(400) + "Try episode two."
        val card = PlaylistCard()
        val combined = AssistantReplyContent(parts = listOf(card), kind = AssistantAnswerKind.RESULTS, text = "")
        val plain = AssistantReplyContent(parts = emptyList(), kind = AssistantAnswerKind.CLARIFICATION, text = "Which one?")
        val turns = listOf(
            AssistantSessionTurn(id = 1, question = "", content = card),
            AssistantSessionTurn(id = 2, question = "", reply = spoken, content = combined),
        ) + (3L..18L).map { AssistantSessionTurn(id = it, question = "", content = plain) }
        val history = object : ConversationHistory {
            override suspend fun turn(turnId: Long, allowCached: Boolean) = turns.singleOrNull { it.id == turnId }
            override suspend fun recentTurns(limit: Int, throughTurnId: Long) =
                turns.filter { it.id <= throughTurnId }.takeLast(limit)

            override suspend fun recentCapabilityTurns(capabilityId: String, beforeTurnId: Long, limit: Int) =
                turns.filter { it.id < beforeTurnId && it.content.parts().any { part -> part.historySnapshot()?.capabilityId == capabilityId } }
                    .takeLast(limit)
        }
        val evidence = history.playlistEvidence(history = turns.takeLast(AssistantLimits.HISTORY_TURNS), currentTurnId = 19)
        assertEquals(listOf(1L, 2L), evidence.recent.keys.toList())
        val found = checkNotNull(evidence.snapshot(2)).toAssistantData(turn = 2)
        assertEquals(spoken, found.describe(ref = "turn-2", limit = 100)["message"]?.jsonPrimitive?.content)
    }

    @Test
    fun readingMediaKeepsOriginalPositionsAndAttachmentDetails() {
        val media = listOf("first.mp3", "speech.m4a", "film.mp4").map { file ->
            PlaylistEntry(
                url = "https://media.example/$file?secret=yes", title = "Episode", articleId = null,
                addedAt = 0, finished = null,
                format = if (file.endsWith("mp4")) MediaFormat.VIDEO else MediaFormat.AUDIO,
            )
        }
        val shown = PlaylistCard(media = media).toAssistantData(turn = 3, offset = 1).describe(limit = 24, count = 2)
        val rows = shown.getValue("media").jsonArray.map { it.jsonObject }
        assertEquals(listOf(2, 3), rows.map { it.getValue("position").jsonPrimitive.int })
        assertEquals(listOf("AUDIO", "VIDEO"), rows.map { it.getValue("format").jsonPrimitive.content })
        assertEquals(listOf("speech.m4a", "film.mp4"), rows.map { it.getValue("file").jsonPrimitive.content })
        assertFalse("secret" in shown.toString())
    }

}
