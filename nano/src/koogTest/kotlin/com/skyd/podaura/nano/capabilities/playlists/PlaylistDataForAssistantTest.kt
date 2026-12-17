package com.skyd.podaura.nano.capabilities.playlists

import com.skyd.podaura.nano.model.bean.parts
import com.skyd.podaura.api.model.bean.article.ArticleSearchScope
import com.skyd.podaura.api.model.bean.playlist.EpisodeMediaSelection
import com.skyd.podaura.api.model.bean.playlist.Playlist
import com.skyd.podaura.api.model.bean.playlist.PlaylistEdit
import com.skyd.podaura.api.model.bean.playlist.PlaylistEditOptions
import com.skyd.podaura.api.model.bean.playlist.PlaylistEntry
import com.skyd.podaura.api.model.bean.playlist.MediaFormat
import com.skyd.podaura.api.model.bean.playlist.PlaylistMediaSort
import com.skyd.podaura.api.model.bean.playlist.PlaylistSort
import com.skyd.podaura.api.model.bean.playlist.PlaylistSortSettings
import com.skyd.podaura.api.model.bean.playlist.QueueIdentity
import com.skyd.podaura.api.model.repository.IPlayerController
import com.skyd.podaura.api.model.repository.IPlaylistRepository
import com.skyd.podaura.nano.capabilities.ArticleTargets
import com.skyd.podaura.nano.core.AssistantAnswerKind
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.CapabilityRecord
import com.skyd.podaura.nano.model.bean.AssistantReplyContent
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionTurn
import com.skyd.podaura.nano.model.bean.conversation.ConversationCardView
import com.skyd.podaura.nano.model.repository.conversation.ConversationHistory
import com.skyd.podaura.nano.model.repository.conversation.ConversationToolTurn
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
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class PlaylistDataForAssistantTest {
    @Test
    fun playlistEditsUseKnownIdsAndResolveAmbiguousNamesBeforeEpisodes() = runTest {
        val first = Playlist(
            id = "one",
            name = "Commute",
            count = 0,
            createdAt = 0,
            mediaSort = PlaylistMediaSort.MANUAL,
        )
        val matches = listOf(first, first.copy(id = "two"))
        var nameLookups = 0
        val repository = object : IPlaylistRepository by UnusedLibrary {
            override suspend fun playlists(): List<Playlist> {
                nameLookups++
                return matches
            }
        }
        val plans = PlaylistPlanBuilder(
            repository = repository,
            tool = ReadPlaylistsTool(repository = repository, player = UnusedPlayer, evidence = null),
            articles = ArticleTargets(emptyList()),
            scope = ArticleSearchScope.All,
        )
        val remove = PlaylistSelection(
            operation = PlaylistOperation.REMOVE,
            id = first.id,
            urls = listOf("https://example.org/episode.mp3"),
        )
        assertEquals(
            PlaylistPlan(operation = remove.operation, id = first.id, urls = remove.urls),
            plans.build(remove),
        )
        val invalidRename = assertFailsWith<AssistantException> {
            plans.build(
                PlaylistSelection(operation = PlaylistOperation.RENAME, name = first.name, newName = " ")
            )
        }
        assertEquals(PlaylistQueryError.INVALID_NEW_NAME, invalidRename.error)
        assertEquals(0, nameLookups)

        val add = PlaylistSelection(
            operation = PlaylistOperation.ADD,
            name = first.name,
            articleIds = listOf("episode"),
        )
        assertEquals(
            PlaylistPlan(operation = add.operation, targetName = first.name, candidates = matches),
            plans.build(add),
        )
        assertEquals(1, nameLookups)
    }

    @Test
    fun replayingAnInterruptedCreateReportsWhatTheTargetLookupVerified() = runTest {
        val playlist = Playlist(
            id = "commute-id", name = "Commute", count = 0, createdAt = 0, mediaSort = PlaylistMediaSort.MANUAL,
        )
        val selection = PlaylistSelection(operation = PlaylistOperation.CREATE, newName = playlist.name)
        suspend fun verify(
            outcome: PlaylistOutcome,
            lookup: String? = null,
            targetId: String? = playlist.id,
            read: () -> Playlist?,
        ) {
            val repository = object : IPlaylistRepository by UnusedLibrary {
                override suspend fun playlist(id: String): Playlist? {
                    assertEquals(targetId, id)
                    return read()
                }
            }
            val action = PlaylistRecordedAction(
                key = playlist.id, operation = selection.operation, targetId = targetId,
                inputHash = "original input", planHash = "original plan", newName = selection.newName,
            )
            val pending = PlaylistCard(
                resultId = "receipt", actions = listOf(action), pendingActionKey = action.key,
                phase = PlaylistPhase.APPLYING, usesTurnReply = true,
            )
            var saved: PlaylistCard? = null
            val operations = PlaylistOperations(repository = repository, player = UnusedPlayer)
            val evidence = PlaylistConversation(operations).evidence(
                conversation = History(turns = emptyList()),
                history = emptyList(),
                currentTurnId = 1,
                tools = ConversationToolTurn(
                    conversationId = Uuid.random(), resumed = pending,
                    save = { _, content, _, _ -> saved = content as PlaylistCard },
                ),
            )
            val tool = EditPlaylistTool(
                read = ReadPlaylistsTool(repository = repository, player = UnusedPlayer, evidence = evidence),
                trackedEdit = checkNotNull(evidence.trackedEdit),
                planFor = { PlaylistPlan(operation = it.operation, newName = it.newName) },
                choose = checkNotNull(evidence.choose),
                apply = checkNotNull(evidence.execute),
            )
            val result = PlaylistHistoryCodec.json.parseToJsonElement(tool.execute(selection)).jsonObject
            val fact = result.getValue("facts").jsonArray.single().jsonObject
            assertEquals(JsonPrimitive(true), result["replayed"])
            assertEquals(JsonPrimitive(targetId), fact["targetId"])
            assertEquals(outcome, fact.playlistOutcome)
            assertEquals(lookup, fact[PlaylistFactKey.TARGET_LOOKUP]?.jsonPrimitive?.content)
            assertEquals(fact, saved?.facts?.single())
        }

        val unknown = PlaylistOutcome.EDIT_OUTCOME_UNKNOWN
        verify(outcome = PlaylistOutcome.APPLIED, read = { playlist })
        verify(outcome = unknown, lookup = PlaylistOutcome.PLAYLIST_MISSING.name, read = { null })
        verify(outcome = unknown, lookup = PlaylistQueryError.READ_FAILED.name, read = { error("Read failed") })
        verify(outcome = unknown, targetId = null, read = { error("Unexpected read without a target ID") })
    }

    @Test
    fun anUnknownPlaybackDoesNotBlockASeparatelyRequestedCreate() = runTest {
        val create = PlaylistOperation.CREATE
        for (created in listOf(true, false)) {
            val facts = listOf(buildJsonObject {
                put(PlaylistFactKey.OPERATION, PlaylistOperation.CREATE.name)
                put(PlaylistFactKey.OUTCOME, if (created) PlaylistOutcome.APPLIED.name else PlaylistOutcome.EDIT_OUTCOME_UNKNOWN.name)
            }, buildJsonObject {
                put(PlaylistFactKey.OPERATION, PlaylistOperation.PLAY.name)
                put(PlaylistFactKey.OUTCOME, PlaylistOutcome.PLAYBACK_OUTCOME_UNKNOWN.name)
            })
            val action = PlaylistRecordedAction(
                key = "first", operation = create, targetId = "first", inputHash = "first input",
                providerInputs = mapOf("p" to setOf("first input")),
                planHash = "first plan", newName = "Twins", play = true, facts = facts, recovery = PlaylistRecovery.UNKNOWN,
            )
            val card = PlaylistCard(resultId = "saved", facts = facts, actions = listOf(action))
            val history = PlaylistActionHistory(
                tools = ConversationToolTurn(conversationId = Uuid.random(), resumed = card, save = { _, _, _, _ -> }),
                recover = { it },
            )
            var wrote = false
            val second = PlaylistToolCall(
                operation = create,
                inputHash = "new input",
                providerId = "q",
                usesReferences = false,
                newName = "Twins",
                actionId = "action:second",
            )
            val result = history.execute(
                call = second,
                resolve = { PlaylistPlan(operation = create, newName = "Twins") },
                apply = { plan ->
                    wrote = true
                    PlaylistStep(display = card, receipt = card, targetId = plan.id)
                },
            )
            assertEquals(created, wrote)
            assertEquals(!created, result.replayed)
            assertEquals(!created, result.targetId == "first")
            assertEquals(action.providerInputs, history.current(card).actions.single().providerInputs)
            if (!created) {
                val first = history.execute(
                    call = second.copy(inputHash = "first input", providerId = "p", actionId = "action:first"),
                    resolve = { error("The original input is already recorded") },
                    apply = { error("Unverified creation must not run again") },
                )
                assertTrue(first.replayed)
                assertEquals(setOf("p", "action:first"), history.current(card).actions.single().providerInputs.keys)
            }
        }
    }

    @Test
    fun aLongBatchKeepsCountsIdsAndConfirmation() {
        val batch = (1..10).map { step ->
            buildJsonObject {
                put(PlaylistFactKey.OPERATION, PlaylistOperation.ADD.name)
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
        val receipt = PlaylistPlan(operation = PlaylistOperation.CLEAR, queueTarget = true).result(PlaylistOutcome.APPLIED).copy(queue = queue)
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
        val turns = listOf(
            AssistantSessionTurn(id = 3, question = "", content = saved),
            AssistantSessionTurn(id = 4, question = "", content = saved),
        )
        val history = History(turns = turns, recent = listOf(turns.first().copy(content = preview), turns.last()))
        val evidence = history.playlistEvidence(history = emptyList(), currentTurnId = 5)
        val recent = evidence.snapshot(4)
        assertEquals(saved, recent)
        assertSame(recent, evidence.snapshot(4))
        assertSame(saved, evidence.snapshot(3))
        assertSame(saved, evidence.snapshot(3))
        assertEquals(mapOf(3L to 1), history.turnReads)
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
        val history = History(turns = turns, recent = turns)
        val evidence = history.playlistEvidence(history = turns.takeLast(AssistantLimits.HISTORY_TURNS), currentTurnId = 19)
        assertEquals(listOf(1L, 2L), evidence.recent.keys.toList())
        val found = checkNotNull(evidence.snapshot(2)).toAssistantData(turn = 2)
        assertEquals(spoken, found.describe(ref = "turn-2", limit = 100)["message"]?.jsonPrimitive?.content)
    }

    @Test
    fun displayedRangesIdentifyTheVisibleCardInsideAnOlderMixedReply() = runTest {
        val card = PlaylistCard(total = 123)
        val hidden = PlaylistCard(resultId = "receipt", usesTurnReply = true)
        val unrelated = AssistantReplyContent(parts = emptyList(), kind = AssistantAnswerKind.RESULTS, text = "Other capability")
        val old = AssistantSessionTurn(
            id = 1,
            question = "Show the list",
            content = AssistantReplyContent(
                parts = listOf(unrelated, card),
                kind = AssistantAnswerKind.RESULTS,
                text = "",
                savedResults = listOf(hidden),
            ),
        )
        val shown = PlaylistDisplay(turn = 1, first = 51, last = 100, shownAt = 1234)
        val current = AssistantSessionTurn(
            id = 20,
            question = "Remove the last displayed item",
            cardViews = listOf(ConversationCardView(key = "1-part-1-playlist", record = shown.record())),
        )
        val history = History(turns = listOf(old, current))
        val evidence = history.playlistEvidence(history = emptyList(), currentTurnId = current.id)
        assertEquals(shown, evidence.displayed.getValue(old.id).getValue("1"))
        assertFalse("receipt" in evidence.displayed.getValue(old.id))
        assertEquals(listOf(old.id), evidence.recent.keys.toList())
        assertSame(card, evidence.snapshot(turn = old.id, cardId = "1-part-1-playlist"))
        assertNull(evidence.snapshot(turn = old.id, cardId = "missing-card-key"))
    }

    @Test
    fun olderDisplayFactsRemainReadablePastTheDefaultContextAndKeepTheQuestionsCutoff() = runTest {
        val original = PlaylistDisplay(turn = 1, first = 51, last = 100, shownAt = 1)
        val changedLater = original.copy(first = 101, last = 123, shownAt = 1000)
        val full = PlaylistCard(media = (1..123).map {
            PlaylistEntry(url = "$it.mp3", title = "Track $it", articleId = null, addedAt = 0, finished = null)
        })
        val turns = (1L..102L).map { id ->
            AssistantSessionTurn(
                id = id,
                question = "Question $id",
                content = if (id == 1L) full else PlaylistCard(),
                cardViews = when (id) {
                    1L -> emptyList()
                    102L -> listOf(ConversationCardView(key = "1-playlist", record = changedLater.record()))
                    else -> listOf(ConversationCardView(
                        key = "${id - 1}-playlist",
                        record = if (id == 2L) original.record() else PlaylistDisplay(
                            turn = id - 1, first = 1, last = 50, shownAt = id,
                        ).record(),
                    ))
                },
            )
        }
        val history = History(turns = turns)
        val preview = turns.first().copy(content = full.copy(media = full.media.take(20), total = 123, isConversationPreview = true))
        val evidence = history.playlistEvidence(history = listOf(preview), currentTurnId = 101)
        assertEquals(AssistantLimits.HISTORY_TURNS, evidence.displayed.values.sumOf { it.size })
        assertTrue(evidence.displayed[1L].orEmpty().isEmpty())
        val readsBeforeEnumeration = history.turnReads.values.sum()
        val oldPage = evidence.displayPage(offset = 94, count = 6)
        assertEquals(6, oldPage.size)
        assertEquals("1-playlist" to original, oldPage.last())
        assertEquals(readsBeforeEnumeration, history.turnReads.values.sum())
        val cardId = oldPage.last().first
        assertEquals(full.media, evidence.snapshot(turn = 1, cardId = cardId)?.media)
        assertEquals(original, evidence.lastShown(turn = 1, cardId = cardId))
        assertEquals(1, history.turnReads[1L])
        val afterLookup = history.displayReads
        assertEquals(original, evidence.lastShown(turn = 1, cardId = "1"))
        assertEquals(afterLookup, history.displayReads)
        assertEquals(1, history.turnReads[1L])
        assertEquals(oldPage, evidence.displayPage(offset = 94, count = 6))
        assertEquals(afterLookup, history.displayReads)
        val later = history.playlistEvidence(history = emptyList(), currentTurnId = 103)
        assertEquals(changedLater, later.lastShown(turn = 1, cardId = null))

        val repeated = History(turns = (2L..201L).map {
            AssistantSessionTurn(
                id = it,
                question = "",
                cardViews = listOf(ConversationCardView(key = "1-playlist", record = original.record())),
            )
        })
        val repeatedDisplays = PlaylistDisplayHistory(history = repeated, questionTurnId = 201)
        assertEquals(1, repeatedDisplays.recent(count = AssistantLimits.HISTORY_TURNS).size)
        assertEquals(1, repeated.displayReads)
    }

    @Test
    fun anUnshownNewCardDoesNotScanBeforeItsCreationAndOlderCardsRemainQueryable() = runTest {
        val turns = (1L..1001L).map { id ->
            AssistantSessionTurn(
                id = id,
                question = "Question $id",
                content = PlaylistCard(),
                cardViews = if (id == 1L) {
                    emptyList()
                } else {
                    listOf(ConversationCardView(
                        key = "${id - 1}-playlist",
                        record = PlaylistDisplay(turn = id - 1, first = 1, last = 50, shownAt = id).record(),
                    ))
                },
            )
        }
        val history = History(turns = turns)
        val evidence = history.playlistEvidence(history = listOf(turns.last()), currentTurnId = 1002)
        val initialReads = history.displayReads
        assertNull(evidence.lastShown(turn = 1001, cardId = null))
        assertEquals(initialReads, history.displayReads)
        assertEquals(1L, evidence.lastShown(turn = 1, cardId = null)?.turn)
        assertTrue(history.displayReads > initialReads)
    }

    @Test
    fun aSparseHistoryLookupStopsInStorageAndCanStillFindAnOlderCardLater() = runTest {
        val old = AssistantSessionTurn(
            id = 1,
            question = "Old card",
            content = PlaylistCard(media = listOf(
                PlaylistEntry(url = "old.mp3", title = "Old", articleId = null, addedAt = 0, finished = null)
            )),
        )
        val unshown = old.copy(id = 49_949, question = "New card")
        val oldestView = PlaylistDisplay(turn = old.id, first = 1, last = 1, shownAt = 5)
        val recent = (49_950L..50_000L).map { id ->
            AssistantSessionTurn(
                id = id,
                question = "Question $id",
                cardViews = listOf(ConversationCardView(
                    key = "$id-other",
                    record = CapabilityRecord(capabilityId = "other", version = 1, payload = "{}", fallback = ""),
                )),
            )
        }
        val history = History(turns = listOf(
            old,
            AssistantSessionTurn(
                id = 5,
                question = "Viewed old card",
                cardViews = listOf(ConversationCardView(key = "1-playlist", record = oldestView.record())),
            ),
            unshown,
        ) + recent)
        val evidence = history.playlistEvidence(history = listOf(unshown), currentTurnId = 50_001)
        assertNull(evidence.lastShown(turn = unshown.id, cardId = null))
        assertFalse(5L in history.displayTurnsRead)
        assertEquals(oldestView, evidence.lastShown(turn = old.id, cardId = null))
        assertTrue(5L in history.displayTurnsRead)
    }

    @Test
    fun pastTheEndLookupsDoNotCreateAnInvalidCardOrDamageTheSnapshot() = runTest {
        val full = PlaylistCard(media = (1..123).map {
            PlaylistEntry(url = "$it.mp3", title = "Track $it", articleId = null, addedAt = 0, finished = null)
        })
        val saved = full.copy(
            media = full.media.drop(20).take(20), pageOffset = 20, total = 123,
            snapshotId = "snapshot", snapshot = full,
        )
        val turn = AssistantSessionTurn(id = 1, question = "Show", content = saved)
        val history = History(turns = listOf(turn))
        val tool = ReadPlaylistsTool(
            repository = UnusedLibrary,
            player = UnusedPlayer,
            evidence = history.playlistEvidence(history = listOf(turn), currentTurnId = 2),
        )
        for (offset in listOf(123, 150)) {
            val result = PlaylistHistoryCodec.json.parseToJsonElement(
                tool.execute(PlaylistLookup(turnId = 1, offset = offset))
            ).jsonObject
            assertEquals(JsonPrimitive("OFFSET_OUT_OF_RANGE"), result["error"])
            assertEquals(JsonPrimitive(123), result["total"])
            assertFalse("reference" in result)
        }
        val result = PlaylistHistoryCodec.json.parseToJsonElement(
            tool.execute(PlaylistLookup(turnId = 1, offset = 20))
        ).jsonObject
        val shown = assertNotNull(tool.display(result.getValue("reference").jsonPrimitive.content))
        assertEquals(full.media, shown.withRowsFrom(full)?.media)
    }

    @Test
    fun selectingManyRowsReusesTheValidatedSnapshot() = runTest {
        val rows = CountedRows(size = 2000)
        val full = PlaylistCard(media = rows)
        val saved = full.copy(media = rows.take(20), total = rows.size, snapshotId = "snapshot", snapshot = full)
        val turn = AssistantSessionTurn(id = 1, question = "Show", content = saved)
        val history = History(turns = listOf(turn))
        val tool = ReadPlaylistsTool(
            repository = UnusedLibrary,
            player = UnusedPlayer,
            evidence = history.playlistEvidence(history = listOf(turn), currentTurnId = 2),
        )
        val resolved = assertNotNull(tool.resolve("turn-1"))
        val initialReads = rows.reads
        for (position in 1..100) {
            assertEquals("$position.mp3", tool.resolve("turn-1")?.row(position)?.url)
        }
        assertEquals(initialReads + 100, rows.reads)
        assertSame(resolved, tool.resolve("turn-1"))
    }

    @Test
    fun readingTenPagesDoesNotRescanTheWholeListing() = runTest {
        for (attached in listOf(false, true)) {
            val rows = CountedRows(size = 2000)
            val full = PlaylistCard(media = rows)
            val saved = if (attached) {
                full.copy(
                    media = rows.subList(20, 40), pageOffset = 20, total = rows.size,
                    snapshotId = "snapshot", snapshot = full,
                )
            } else {
                full
            }
            val turn = AssistantSessionTurn(id = 1, question = "Show", content = saved)
            val history = History(turns = listOf(turn))
            val tool = ReadPlaylistsTool(
                repository = UnusedLibrary,
                player = UnusedPlayer,
                evidence = history.playlistEvidence(history = listOf(turn), currentTurnId = 2),
            )
            tool.execute(PlaylistLookup(turnId = 1, offset = 0))
            val initialReads = rows.reads
            for (page in 1 until 10) {
                val offset = page * AssistantLimits.RESULT_ITEMS
                val result = PlaylistHistoryCodec.json.parseToJsonElement(
                    tool.execute(PlaylistLookup(turnId = 1, offset = offset))
                ).jsonObject
                val first = result.getValue("media").jsonArray.first().jsonObject
                assertEquals(offset + 1, first.getValue("position").jsonPrimitive.int)
                val cardFirst = if (attached) offset / PLAYLIST_PAGE_SIZE * PLAYLIST_PAGE_SIZE + 1 else 1
                assertEquals(
                    listOf(cardFirst, cardFirst + PLAYLIST_PAGE_SIZE - 1),
                    result.getValue("initialCardRange").jsonArray.map { it.jsonPrimitive.int },
                )
            }
            assertTrue(rows.reads - initialReads < rows.size, "Paging scanned the full listing again (attached=$attached)")
        }
    }

    @Test
    fun snapshotRecoveryRequiresAllOriginalRowsAndOnlyThenPredictsTheDisplayRange() {
        val full = PlaylistCard(media = (1..123).map {
            PlaylistEntry(url = "$it.mp3", title = "Track $it", articleId = null, addedAt = 0, finished = null)
        })
        val saved = full.copy(media = full.media.drop(20).take(20), pageOffset = 20, total = 123, snapshotId = "snapshot")
        assertNull(saved.toAssistantData().initialCardRange)
        assertFalse("initialCardRange" in saved.toAssistantData().describe(limit = 80, count = 0))
        assertEquals(1..50, saved.copy(snapshot = full).initialDisplayRange)
        assertEquals(full.media, saved.withRowsFrom(full)?.media)
        assertNull(saved.withRowsFrom(PlaylistCard()))
        assertNull(saved.withRowsFrom(full.copy(media = full.media.dropLast(1))))
        assertNull(saved.withRowsFrom(full.copy(pageOffset = 20)))
        assertNull(saved.withRowsFrom(full.copy(media = full.media.reversed())))
        assertNull(saved.copy(snapshot = PlaylistCard()).initialDisplayRange)
        assertEquals(emptyList(), PlaylistCard().withRowsFrom(PlaylistCard())?.media)
    }

    @Test
    fun attachmentOnlyListingStartsAtZeroAndRejectsAnotherSnapshotOfTheSameSize() {
        val owner = Playlist(id = "jazz", name = "Jazz", count = 12, createdAt = 0, mediaSort = PlaylistMediaSort.MANUAL)
        val rows = (1..12).map { PlaylistEntry(url = "$it.mp3", title = "Track $it", articleId = null, addedAt = 0, finished = null) }
        val list = PlaylistCard(playlist = owner, media = rows)
        val header = list.compactForStorage()
        val payload = checkNotNull(header.encodeAttachment).invoke()
        val stored = checkNotNull(PlaylistHistoryCodec.decodeSnapshot(payload = payload, id = header.snapshotId))
        assertEquals(rows, header.withRowsFrom(stored)?.media)
        assertNull(header.withRowsFrom(stored.copy(playlist = owner.copy(id = "other"))))
        val other = list.copy(media = rows.reversed()).compactForStorage()
        assertNull(header.withRowsFrom(checkNotNull(other.snapshot)))
        assertNull(PlaylistHistoryCodec.decodeSnapshot(payload = payload, id = other.snapshotId))
        val preview = assertNotNull(header.modelHistoryPreview).toAssistantData(turn = 5).describe(limit = 80, count = 8)
        assertEquals(JsonPrimitive(5), preview["readTurnId"])
        assertEquals(JsonPrimitive(0), preview["nextOffset"])
    }

    @Test
    fun sourceTitlesAreDecodedAndRedactedOnlyWhenDescribingPlaylistRows() {
        val entry = PlaylistEntry(
            url = "https://media.test/track.mp3?signature=local",
            title = "Episode at https://episodes.test/1",
            articleId = "episode",
            addedAt = 0,
            finished = null,
            feedTitle = "<b>Morning</b> HTTPS&#58;//other.test/?token=secret news",
            feedUrl = "https://source.test/private",
        )
        val card = PlaylistCard(media = listOf(entry))
        val record = assertNotNull(PlaylistHistoryCodec.encodeContent(card))
        val restored = PlaylistHistoryCodec.decodeContent(record) as PlaylistCard
        for (item in listOf(card, restored)) {
            val data = item.toAssistantData(turn = 3)
            val row = data.describe(limit = 40).getValue("media").jsonArray.single().jsonObject
            assertEquals("Morning [link] news", row.getValue("sourceTitle").jsonPrimitive.content)
            assertEquals(entry.title, row.getValue("title").jsonPrimitive.content)
            assertEquals(entry.feedUrl, data.source(row.getValue("sourceRef").jsonPrimitive.content))
            assertEquals(entry, data.row(1))
        }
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

    private class History(
        private val turns: List<AssistantSessionTurn>,
        private val recent: List<AssistantSessionTurn> = emptyList(),
    ) : ConversationHistory {
        val turnReads = mutableMapOf<Long, Int>()
        var displayReads = 0
        val displayTurnsRead = mutableListOf<Long>()

        override suspend fun attachment(attachmentId: String): String? = null

        override suspend fun turn(turnId: Long, allowCached: Boolean): AssistantSessionTurn? {
            turnReads[turnId] = turnReads.getOrElse(turnId) { 0 } + 1
            return turns.firstOrNull { it.id == turnId }
        }

        override suspend fun recentTurns(limit: Int, throughTurnId: Long) =
            turns.filter { it.id <= throughTurnId }.takeLast(limit).map { turn -> recent.firstOrNull { it.id == turn.id } ?: turn }

        override suspend fun cardViewsByTurn(throughTurnId: Long, limit: Int, afterTurnId: Long): Map<Long, List<ConversationCardView>> {
            displayReads++
            return turns.asReversed().filter { it.id > afterTurnId && it.id <= throughTurnId && it.cardViews.isNotEmpty() }
                .take(limit).associate { it.id to it.cardViews }
                .also { displayTurnsRead.addAll(it.keys) }
        }

        override suspend fun recentCapabilityTurns(capabilityId: String, beforeTurnId: Long, limit: Int) =
            recent.filter { it.id < beforeTurnId && it.content.parts().any { part -> part.historySnapshot()?.capabilityId == capabilityId } }
                .takeLast(limit)
    }

    private class CountedRows(override val size: Int) : AbstractList<PlaylistEntry>() {
        var reads = 0
            private set

        override fun get(index: Int): PlaylistEntry {
            reads++
            return PlaylistEntry(url = "${index + 1}.mp3", title = "Track $index", articleId = null, addedAt = 0, finished = null)
        }
    }

    private object UnusedLibrary : IPlaylistRepository {
        override suspend fun playlists() = error("Unexpected library access")
        override suspend fun playlist(id: String) = error("Unexpected library access")
        override suspend fun sortPlaylists(sortBy: PlaylistSort, ascending: Boolean?) = error("Unexpected library access")
        override suspend fun sortSettings() = error("Unexpected library access")
        override suspend fun movePlaylist(id: String, toId: String, manualFrom: PlaylistSortSettings?) = error("Unexpected library access")
        override suspend fun create(id: String, name: String, episodes: List<EpisodeMediaSelection>, ifNameAbsent: Boolean, entries: List<PlaylistEntry>) = error("Unexpected library access")
        override suspend fun rename(id: String, expectedName: String, newName: String) = error("Unexpected library access")
        override suspend fun delete(id: String, expectedName: String, expectedUrls: Set<String>) = error("Unexpected library access")
        override suspend fun contents(id: String) = error("Unexpected library access")
        override suspend fun resolveEpisodeMedia(articleIds: List<String>, format: MediaFormat) = error("Unexpected library access")
        override suspend fun edit(id: String, edit: PlaylistEdit, editOptions: PlaylistEditOptions) = error("Unexpected library access")
    }

    private object UnusedPlayer : IPlayerController {
        override suspend fun currentQueue() = error("Unexpected player access")
        override suspend fun editQueue(queue: QueueIdentity, edit: PlaylistEdit, editOptions: PlaylistEditOptions) = error("Unexpected player access")
        override fun play(playlistId: String, url: String) = error("Unexpected player access")
    }
}
