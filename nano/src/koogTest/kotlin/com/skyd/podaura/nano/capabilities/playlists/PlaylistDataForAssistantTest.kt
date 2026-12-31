package com.skyd.podaura.nano.capabilities.playlists

import com.skyd.podaura.api.model.bean.article.ArticleSearchScope
import com.skyd.podaura.api.model.bean.playlist.EpisodeMediaSelection
import com.skyd.podaura.api.model.bean.playlist.MediaFormat
import com.skyd.podaura.api.model.bean.playlist.Playlist
import com.skyd.podaura.api.model.bean.playlist.PlaylistChanges
import com.skyd.podaura.api.model.bean.playlist.PlaylistContents
import com.skyd.podaura.api.model.bean.playlist.PlaylistEdit
import com.skyd.podaura.api.model.bean.playlist.PlaylistEditOptions
import com.skyd.podaura.api.model.bean.playlist.PlaylistEditResult
import com.skyd.podaura.api.model.bean.playlist.PlaylistEntry
import com.skyd.podaura.api.model.bean.playlist.PlaylistMediaSort
import com.skyd.podaura.api.model.bean.playlist.PlaylistSort
import com.skyd.podaura.api.model.bean.playlist.PlaylistSortSettings
import com.skyd.podaura.api.model.bean.playlist.QueueIdentity
import com.skyd.podaura.api.model.repository.IPlayerController
import com.skyd.podaura.api.model.repository.IPlaylistRepository
import com.skyd.podaura.nano.capabilities.ArticleTargets
import com.skyd.podaura.nano.core.AssistantAnswerKind
import com.skyd.podaura.nano.core.AssistantContent
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantFailure
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.model.bean.AssistantReplyContent
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionTurn
import com.skyd.podaura.nano.model.bean.conversation.AssistantTurnStatus
import com.skyd.podaura.nano.model.bean.fitStoredSize
import com.skyd.podaura.nano.model.bean.parts
import com.skyd.podaura.nano.model.repository.conversation.ConversationAccess
import com.skyd.podaura.nano.model.repository.conversation.ConversationHistory
import com.skyd.podaura.nano.model.repository.conversation.ConversationToolTurn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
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
        val resolver = PlaylistToolResolver(
            repository = repository,
            read = ReadPlaylistsTool(repository = repository, player = UnusedPlayer, evidence = null),
            articles = ArticleTargets(emptyList()),
            scope = ArticleSearchScope.All,
        )
        val remove = EditPlaylistItemsArgs(
            action = PlaylistItemAction.REMOVE,
            id = first.id,
            urls = listOf("https://example.org/episode.mp3"),
        )
        assertEquals(
            PlaylistCommand.Remove(
                target = PlaylistTarget(id = first.id),
                urls = remove.urls,
            ),
            resolver.resolveItemEdit(remove),
        )
        val invalidRename = assertFailsWith<AssistantException> {
            resolver.resolveManage(
                ManagePlaylistArgs(
                    action = PlaylistManageAction.RENAME,
                    name = first.name,
                    newName = " ",
                )
            )
        }
        assertEquals(PlaylistQueryError.INVALID_NEW_NAME, invalidRename.error)
        assertEquals(0, nameLookups)

        val add = EditPlaylistItemsArgs(
            action = PlaylistItemAction.ADD,
            name = first.name,
            articleIds = listOf("episode"),
        )
        assertEquals(
            PlaylistCommand.Add(
                target = PlaylistTarget(name = first.name, candidates = matches),
            ),
            resolver.resolveItemEdit(add),
        )
        assertEquals(1, nameLookups)
    }

    @Test
    fun restoringAnInterruptedCreateReportsWhatTheTargetLookupVerified() = runTest {
        val playlist = Playlist(
            id = "commute-id",
            name = "Commute",
            count = 0,
            createdAt = 0,
            mediaSort = PlaylistMediaSort.MANUAL,
        )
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
            val pending = PlaylistCard(
                resultId = "receipt",
                phase = PlaylistPhase.APPLYING,
                pendingCreateId = targetId,
                usesTurnReply = true,
            )
            val turn = AssistantSessionTurn(
                id = 1,
                question = "Create Commute",
                content = pending,
                status = AssistantTurnStatus.FAILED,
            )
            val conversation = PlaylistConversation(
                PlaylistOperations(repository = repository, player = UnusedPlayer)
            )
            val restored = conversation.restore(UnusedAccess, turn)
            val card = restored.content as PlaylistCard
            val fact = card.facts.single()
            assertEquals(PlaylistPhase.FINISHED, card.phase)
            assertNull(card.pendingCreateId)
            assertEquals(AssistantError.STREAM_INTERRUPTED, card.replyError)
            assertEquals(targetId?.let(::JsonPrimitive), fact["targetId"])
            assertEquals(outcome, fact.playlistOutcome)
            assertEquals(lookup, fact[PlaylistFactKey.TARGET_LOOKUP]?.jsonPrimitive?.content)
        }

        val unknown = PlaylistOutcome.EDIT_OUTCOME_UNKNOWN
        verify(outcome = PlaylistOutcome.APPLIED, read = { playlist })
        verify(outcome = unknown, lookup = PlaylistOutcome.PLAYLIST_MISSING.name, read = { null })
        verify(outcome = unknown, lookup = PlaylistQueryError.READ_FAILED.name, read = { error("Read failed") })
        verify(outcome = unknown, targetId = null, read = { error("Unexpected read without a target ID") })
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
        val confirmation = PlaylistConfirmation(
            plan = PlaylistRemovalPlan(
                operation = PlaylistOperation.CLEAR,
                confirmedMembership = "hash",
            )
        )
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
        val receipt = playlistResult(
            operation = PlaylistOperation.CLEAR,
            outcome = PlaylistOutcome.APPLIED,
            queueTarget = true,
        ).copy(queue = queue)
        val shown = receipt.toAssistantData(turn = 2, offset = 0)
            .describe(ref = "turn-2", limit = 100, includeFacts = true)
        assertFalse("empty" in shown)
        assertFalse("shuffle" in shown)
        val empty = PlaylistDataForAssistant(queueLookup = true, emptyQueue = true)
            .describe(ref = "read-1", limit = 100)
        assertEquals("true", empty["empty"]?.jsonPrimitive?.content)
    }

    @Test
    fun offsetLookupsShareTheCachedTurnSnapshot() = runTest {
        val saved = PlaylistCard(text = "Saved snapshot")
        val turns = listOf(AssistantSessionTurn(id = 3, question = "", content = saved)) +
            (4L..50L).map { id ->
                AssistantSessionTurn(
                    id = id,
                    question = "",
                    content = if (id == 50L) saved else null,
                )
            }
        val history = History(turns = turns)
        val evidence = history.playlistEvidence(history = emptyList(), currentTurnId = 51)
        val recent = evidence.snapshot(50)
        assertEquals(saved, recent)
        assertSame(recent, evidence.snapshot(50))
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
    fun pastTheEndAndOutOfPreviewLookupsReturnStructuredErrors() = runTest {
        val full = PlaylistCard(media = (1..123).map {
            PlaylistEntry(url = "$it.mp3", title = "Track $it", articleId = null, addedAt = 0, finished = null)
        })
        val preview = full.boundedPreview(offset = 20)
        val turn = AssistantSessionTurn(id = 1, question = "Show", content = preview)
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
        val beforePreview = PlaylistHistoryCodec.json.parseToJsonElement(
            tool.execute(PlaylistLookup(turnId = 1, offset = 0))
        ).jsonObject
        assertEquals(JsonPrimitive("UNAVAILABLE"), beforePreview["error"])

        val result = PlaylistHistoryCodec.json.parseToJsonElement(
            tool.execute(PlaylistLookup(turnId = 1, offset = 20))
        ).jsonObject
        val shown = assertNotNull(tool.display(result.getValue("reference").jsonPrimitive.content))
        assertEquals(20, shown.media.size)
        assertEquals(20, shown.pageOffset)
        assertEquals(123, shown.total)
        assertEquals("21.mp3", shown.media.first().url)
    }

    @Test
    fun selectingManyRowsReusesTheInMemoryLiveListing() = runTest {
        val rows = CountedRows(size = 2000)
        val playlist = Playlist(
            id = "big",
            name = "Big",
            count = rows.size,
            createdAt = 0,
            mediaSort = PlaylistMediaSort.MANUAL,
        )
        var contentReads = 0
        val repository = object : IPlaylistRepository by UnusedLibrary {
            override suspend fun contents(id: String): PlaylistContents {
                contentReads++
                return PlaylistContents(playlist = playlist, media = rows)
            }
        }
        val tool = ReadPlaylistsTool(repository = repository, player = UnusedPlayer, evidence = null)
        val result = PlaylistHistoryCodec.json.parseToJsonElement(
            tool.execute(PlaylistLookup(playlistId = "big"))
        ).jsonObject
        val ref = result.getValue("reference").jsonPrimitive.content
        val display = assertNotNull(tool.display(ref))
        assertEquals(AssistantLimits.RESULT_ITEMS, display.media.size)
        assertEquals(rows.size, display.total)

        val resolved = assertNotNull(tool.resolve(ref))
        val initialReads = rows.reads
        for (position in 1..100) {
            assertEquals("$position.mp3", resolved.row(position)?.url)
        }
        assertEquals(initialReads + 100, rows.reads)
        assertEquals(1, contentReads)
    }

    @Test
    fun readingTenPagesDoesNotRescanTheWholeListing() = runTest {
        val rows = CountedRows(size = 2000)
        val playlist = Playlist(
            id = "big",
            name = "Big",
            count = rows.size,
            createdAt = 0,
            mediaSort = PlaylistMediaSort.MANUAL,
        )
        var contentReads = 0
        val repository = object : IPlaylistRepository by UnusedLibrary {
            override suspend fun contents(id: String): PlaylistContents {
                contentReads++
                return PlaylistContents(playlist = playlist, media = rows)
            }
        }
        val tool = ReadPlaylistsTool(repository = repository, player = UnusedPlayer, evidence = null)
        val first = PlaylistHistoryCodec.json.parseToJsonElement(
            tool.execute(PlaylistLookup(playlistId = "big", offset = 0))
        ).jsonObject
        val ref = first.getValue("reference").jsonPrimitive.content
        val initialReads = rows.reads
        for (page in 1 until 10) {
            val offset = page * AssistantLimits.RESULT_ITEMS
            val result = PlaylistHistoryCodec.json.parseToJsonElement(
                tool.execute(PlaylistLookup(reference = ref, offset = offset))
            ).jsonObject
            val row = result.getValue("media").jsonArray.first().jsonObject
            assertEquals(offset + 1, row.getValue("position").jsonPrimitive.int)
            assertEquals(offset + AssistantLimits.RESULT_ITEMS, result.getValue("nextOffset").jsonPrimitive.int)
        }
        assertEquals(1, contentReads)
        assertTrue(rows.reads - initialReads < rows.size, "Paging scanned the full listing again")
    }

    @Test
    fun boundedPreviewLimitsStoredRowsAndPreservesTotal() {
        val owner = Playlist(
            id = "jazz",
            name = "Jazz",
            count = 55,
            createdAt = 0,
            mediaSort = PlaylistMediaSort.MANUAL,
        )
        val rows = (1..55).map {
            PlaylistEntry(url = "$it.mp3", title = "Track $it", articleId = null, addedAt = 0, finished = null)
        }
        val preview = PlaylistCard(playlist = owner, media = rows).boundedPreview(offset = 10)
        assertEquals(AssistantLimits.RESULT_ITEMS, preview.media.size)
        assertEquals(10, preview.pageOffset)
        assertEquals(55, preview.total)
        assertEquals(11..30, preview.listingRange)
        assertEquals("11.mp3", preview.media.first().url)
        assertEquals("30.mp3", preview.media.last().url)
        assertFalse("nextOffset" in preview.toAssistantData(turn = 5).describe(limit = 80))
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
                url = "https://media.example/$file?secret=yes",
                title = "Episode",
                articleId = null,
                addedAt = 0,
                finished = null,
                format = if (file.endsWith("mp4")) MediaFormat.VIDEO else MediaFormat.AUDIO,
            )
        }
        val shown = PlaylistCard(media = media).toAssistantData(turn = 3, offset = 1)
            .describe(limit = 24, count = 2)
        val rows = shown.getValue("media").jsonArray.map { it.jsonObject }
        assertEquals(listOf(2, 3), rows.map { it.getValue("position").jsonPrimitive.int })
        assertEquals(listOf("AUDIO", "VIDEO"), rows.map { it.getValue("format").jsonPrimitive.content })
        assertEquals(listOf("speech.m4a", "film.mp4"), rows.map { it.getValue("file").jsonPrimitive.content })
        assertFalse("secret" in shown.toString())
    }

    @Test
    fun manageOperationsRejectConcurrentRenameWithTargetChanged() = runTest {
        val renamed = Playlist(
            id = "one",
            name = "Work",
            count = 1,
            createdAt = 0,
            mediaSort = PlaylistMediaSort.MANUAL,
        )
        val entry = PlaylistEntry(
            url = "track.mp3",
            title = "Track",
            articleId = null,
            addedAt = 0,
            finished = null,
        )
        val repository = object : IPlaylistRepository by UnusedLibrary {
            override suspend fun playlist(id: String): Playlist? = renamed.takeIf { it.id == id }
            override suspend fun contents(id: String): PlaylistContents? =
                PlaylistContents(playlist = renamed, media = listOf(entry)).takeIf { renamed.id == id }
            override suspend fun rename(id: String, expectedName: String, newName: String): Boolean =
                error("Should not rename after concurrent name change")
            override suspend fun movePlaylist(id: String, toId: String, manualFrom: PlaylistSortSettings?) =
                error("Should not move after concurrent name change")
        }
        val operations = PlaylistOperations(repository = repository, player = UnusedPlayer)
        val staleTarget = PlaylistTarget(id = "one", name = "Morning")
        val commands = listOf(
            PlaylistCommand.Rename(target = staleTarget, newName = "Commute"),
            PlaylistCommand.Play(target = staleTarget),
            PlaylistCommand.MoveList(target = staleTarget, toList = "two"),
        )
        for (command in commands) {
            val result = operations.execute(command) {}
            assertEquals(PlaylistOutcome.TARGET_CHANGED, result.facts.single().playlistOutcome)
        }
        val legacyRemoval = operations.executeRemoval(
            PlaylistRemovalPlan(
                operation = PlaylistOperation.DELETE,
                id = renamed.id,
                targetName = renamed.name,
                confirmedMembership = null,
            )
        )
        assertEquals(PlaylistOutcome.TARGET_CHANGED, legacyRemoval.facts.single().playlistOutcome)
    }

    @Test
    fun createWithoutPlayDoesNotForgePlaybackNotRequestedWhenReadbackFails() = runTest {
        val repository = object : IPlaylistRepository by UnusedLibrary {
            override suspend fun create(
                id: String,
                name: String,
                episodes: List<EpisodeMediaSelection>,
                ifNameAbsent: Boolean,
                entries: List<PlaylistEntry>,
            ): PlaylistEditResult = PlaylistEditResult.Applied(PlaylistChanges(playlistId = id))

            override suspend fun playlist(id: String): Playlist? = error("Readback failed")
        }
        val conversation = PlaylistConversation(
            PlaylistOperations(repository = repository, player = UnusedPlayer)
        )
        val checkpoints = mutableListOf<PlaylistCard>()
        val evidence = conversation.evidence(
            conversation = History(turns = emptyList()),
            history = emptyList(),
            currentTurnId = 1,
            tools = ConversationToolTurn(
                conversationId = Uuid.random(),
                save = { _, content, _, _ -> checkpoints += content as PlaylistCard },
            ),
        )
        val step = checkNotNull(evidence.execute).invoke(
            PlaylistCommand.Create(id = "new-id", newName = "Morning", play = false)
        )
        assertEquals(PlaylistPhase.FINISHED, step.display.phase)
        assertTrue(step.display.openLibrary)
        assertEquals(1, step.display.facts.size)
        assertEquals(PlaylistOperation.CREATE, step.display.facts.single().playlistOperation)
        assertEquals(PlaylistOutcome.APPLIED, step.display.facts.single().playlistOutcome)
        assertFalse(checkpoints.any { it.phase == PlaylistPhase.SAVED })
    }

    @Test
    fun confirmingRemovalWithPriorFactsInterruptsAsEditOutcomeUnknown() = runTest {
        val playlist = Playlist(
            id = "one",
            name = "Morning",
            count = 0,
            createdAt = 0,
            mediaSort = PlaylistMediaSort.MANUAL,
        )
        val repository = object : IPlaylistRepository by UnusedLibrary {
            override suspend fun contents(id: String): PlaylistContents? =
                PlaylistContents(playlist = playlist, media = emptyList()).takeIf { id == playlist.id }
            override suspend fun delete(id: String, expectedName: String, expectedUrls: Set<String>): Boolean =
                error("Delete interrupted")
        }
        val operations = PlaylistOperations(repository = repository, player = UnusedPlayer)
        val preview = operations.execute(
            PlaylistCommand.PreviewRemoval(
                operation = PlaylistOperation.DELETE,
                target = PlaylistTarget(id = playlist.id, name = playlist.name),
            )
        ) {}
        val confirmation = checkNotNull(preview.confirmation).copy(originTurnId = 1)
        val priorAdd = playlistResult(operation = PlaylistOperation.ADD, outcome = PlaylistOutcome.APPLIED).facts
        val originCard = preview.copy(
            facts = priorAdd + preview.facts,
            confirmation = confirmation,
            usesTurnReply = true,
        )
        val originTurn = AssistantSessionTurn(
            id = 1,
            question = "Add then delete Morning",
            reply = "Confirm delete?",
            content = originCard,
            status = AssistantTurnStatus.COMPLETED,
        )
        val conversation = PlaylistConversation(operations)
        val checkpoints = mutableListOf<PlaylistCard>()
        val evidence = conversation.evidence(
            conversation = History(turns = listOf(originTurn)),
            history = listOf(originTurn),
            currentTurnId = 2,
            tools = ConversationToolTurn(
                conversationId = Uuid.random(),
                save = { _, content, _, _ -> checkpoints += content as PlaylistCard },
            ),
        )
        val step = checkNotNull(evidence.choose).invoke(
            confirmation.choice(turn = 1, option = PlaylistDecision.CONFIRM)
        )
        assertEquals(PlaylistPhase.APPLYING, checkpoints.first().phase)
        assertEquals(PlaylistPhase.FINISHED, step.display.phase)
        assertEquals(PlaylistOutcome.EDIT_OUTCOME_UNKNOWN, step.display.facts.last().playlistOutcome)
    }

    @Test
    fun nameWithNonPlaylistReferenceRejectsRowPositionEdits() = runTest {
        val list = Playlist(
            id = "one",
            name = "Commute",
            count = 1,
            createdAt = 0,
            mediaSort = PlaylistMediaSort.MANUAL,
        )
        val repository = object : IPlaylistRepository by UnusedLibrary {
            override suspend fun playlists(): List<Playlist> = listOf(list)
        }
        val read = ReadPlaylistsTool(repository = repository, player = UnusedPlayer, evidence = null)
        val listResult = PlaylistHistoryCodec.json.parseToJsonElement(
            read.execute(PlaylistLookup())
        ).jsonObject
        val listRef = listResult.getValue("reference").jsonPrimitive.content
        val resolver = PlaylistToolResolver(
            repository = repository,
            read = read,
            articles = ArticleTargets(emptyList()),
            scope = ArticleSearchScope.All,
        )
        assertFailsWith<IllegalArgumentException> {
            resolver.resolveItemEdit(
                EditPlaylistItemsArgs(
                    action = PlaylistItemAction.REMOVE,
                    name = list.name,
                    reference = listRef,
                    mediaPositions = listOf(1),
                )
            )
        }
    }

    @Test
    fun emptyPreviewHistoricalCardRejectsNonMatchingOffsets() = runTest {
        val dropped = PlaylistCard(total = 25, pageOffset = 0, media = emptyList())
        val turn = AssistantSessionTurn(id = 1, question = "Show", content = dropped)
        val history = History(turns = listOf(turn))
        val tool = ReadPlaylistsTool(
            repository = UnusedLibrary,
            player = UnusedPlayer,
            evidence = history.playlistEvidence(history = listOf(turn), currentTurnId = 2),
        )
        val result = PlaylistHistoryCodec.json.parseToJsonElement(
            tool.execute(PlaylistLookup(turnId = 1, offset = 10))
        ).jsonObject
        assertEquals(JsonPrimitive("UNAVAILABLE"), result["error"])
    }

    @Test
    fun oversizedCombinedReplyCompactsPlaylistPreviewRowsToFitStoredSize() {
        val playlist = Playlist(
            id = "big",
            name = "Big",
            count = 20,
            createdAt = 0,
            mediaSort = PlaylistMediaSort.MANUAL,
        )
        val token = "x".repeat(16 * 1024)
        val card = PlaylistCard(
            playlist = playlist,
            media = (1..20).map {
                PlaylistEntry(
                    url = "/local/$it.mp3?token=$token",
                    title = "Track $it",
                    articleId = null,
                    addedAt = 0,
                    finished = null,
                )
            },
            total = 20,
        )
        val heavySibling = object : AssistantContent {
            override val retainedBytes = AssistantLimits.CONTENT_BYTES - 16 * 1024
            override fun historySnapshot() = null
        }
        val combined = AssistantReplyContent(
            parts = listOf(card, heavySibling),
            kind = AssistantAnswerKind.RESULTS,
            text = "",
        )
        assertTrue(combined.retainedBytes > AssistantLimits.CONTENT_BYTES)
        val fitted = combined.fitStoredSize() as AssistantReplyContent
        assertTrue(fitted.retainedBytes <= AssistantLimits.CONTENT_BYTES)
        val compactedCard = fitted.parts.first() as PlaylistCard
        assertEquals(playlist, compactedCard.playlist)
        assertEquals(20, compactedCard.total)
        assertTrue(compactedCard.media.isEmpty())
    }

    @Test
    fun readPlaylistsStagesDisplayCardOnlyWhenRequestedWhileEditsAndResumedCardsStageAutomatically() = runTest {
        val playlist = Playlist(
            id = "p1",
            name = "Tech",
            count = 1,
            createdAt = 0,
            mediaSort = PlaylistMediaSort.MANUAL,
        )
        val library = object : IPlaylistRepository by UnusedLibrary {
            override suspend fun playlists() = listOf(playlist)
        }
        val readTool = ReadPlaylistsTool(
            repository = library,
            player = UnusedPlayer,
            evidence = null,
        )
        readTool.execute(PlaylistLookup())
        assertTrue(readTool.displayedCards().isEmpty())

        readTool.execute(PlaylistLookup(showCard = true))
        assertEquals(listOf(playlist), readTool.displayedCards().single().lists)

        val editCard1 = PlaylistCard(playlist = playlist, resultId = "slot-1")
        val editCard2 = PlaylistCard(playlist = playlist.copy(id = "p2", name = "News"), resultId = "slot-2")
        val editRef = readTool.recordEdit(
            data = editCard1.toAssistantData(),
            card = editCard1,
            articles = emptyMap(),
        )
        readTool.recordEdit(
            data = editCard2.toAssistantData(),
            card = editCard2,
            articles = emptyMap(),
        )
        assertEquals(listOf(editCard1, editCard2), readTool.displayedCards())

        // Paging an earlier edit reference with showCard=true selects that card explicitly.
        readTool.execute(PlaylistLookup(reference = editRef, offset = 0, showCard = true))
        assertEquals(listOf(editCard1), readTool.displayedCards())

        // Oversized read cards (BUDGET_EXHAUSTED) must not replace displayedCards.
        val oversized = PlaylistCard(
            text = "x".repeat(AssistantLimits.CONTENT_BYTES + 128),
            total = 1,
        )
        val oversizedTurn = AssistantSessionTurn(id = 3, question = "Big", content = oversized)
        val oversizedTool = ReadPlaylistsTool(
            repository = UnusedLibrary,
            player = UnusedPlayer,
            evidence = History(turns = listOf(oversizedTurn)).playlistEvidence(
                history = listOf(oversizedTurn),
                currentTurnId = 4,
            ),
        )
        val oversizedReply = PlaylistHistoryCodec.json.parseToJsonElement(
            oversizedTool.execute(PlaylistLookup(turnId = 3, showCard = true))
        ).jsonObject
        assertEquals(JsonPrimitive("BUDGET_EXHAUSTED"), oversizedReply["displayError"])
        assertTrue(oversizedTool.displayedCards().isEmpty())

        val resumedTurn = AssistantSessionTurn(id = 4, question = "Create", content = editCard1)
        val resumedTool = ReadPlaylistsTool(
            repository = UnusedLibrary,
            player = UnusedPlayer,
            evidence = History(turns = listOf(resumedTurn)).playlistEvidence(
                history = emptyList(),
                currentTurnId = 4,
                currentCards = listOf(editCard1),
            ),
        )
        assertEquals(listOf(editCard1), resumedTool.displayedCards())
    }

    private class History(
        private val turns: List<AssistantSessionTurn>,
        private val recent: List<AssistantSessionTurn> = emptyList(),
    ) : ConversationHistory {
        val turnReads = mutableMapOf<Long, Int>()

        override suspend fun turn(turnId: Long, allowCached: Boolean): AssistantSessionTurn? {
            turnReads[turnId] = turnReads.getOrElse(turnId) { 0 } + 1
            return turns.firstOrNull { it.id == turnId }
        }

        override suspend fun recentTurns(limit: Int, throughTurnId: Long) =
            turns.filter { it.id <= throughTurnId }.takeLast(limit)
                .map { turn -> recent.firstOrNull { it.id == turn.id } ?: turn }

        override suspend fun recentCapabilityTurns(capabilityId: String, beforeTurnId: Long, limit: Int) =
            recent.filter {
                it.id < beforeTurnId &&
                        it.content.parts().any { part -> part.historySnapshot()?.capabilityId == capabilityId }
            }.takeLast(limit)
    }

    private object UnusedAccess : ConversationAccess {
        override val id = Uuid.random()
        override val scope: CoroutineScope get() = error("Unused")
        override suspend fun turn(turnId: Long, allowCached: Boolean) = error("Unused")
        override suspend fun recentTurns(limit: Int, throughTurnId: Long) = error("Unused")
        override suspend fun recentCapabilityTurns(capabilityId: String, beforeTurnId: Long, limit: Int) = error("Unused")
        override suspend fun <T> write(block: suspend () -> T) = error("Unused")
        override suspend fun updateTurns(turns: List<AssistantSessionTurn>, showOnSaveFailure: Boolean) = error("Unused")
        override suspend fun refresh(turn: AssistantSessionTurn) = error("Unused")
        override fun continueFromReceipts(
            turn: AssistantSessionTurn,
            data: JsonObject,
            compactData: JsonObject,
        ) = error("Unused")
        override fun reject(error: AssistantFailure) = error("Unused")
    }

    private class CountedRows(override val size: Int) : AbstractList<PlaylistEntry>() {
        var reads = 0
            private set

        override fun get(index: Int): PlaylistEntry {
            reads++
            return PlaylistEntry(
                url = "${index + 1}.mp3",
                title = "Track $index",
                articleId = null,
                addedAt = 0,
                finished = null,
            )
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
