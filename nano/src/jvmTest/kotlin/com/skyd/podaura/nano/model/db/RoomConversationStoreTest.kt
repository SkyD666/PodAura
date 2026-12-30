package com.skyd.podaura.nano.model.db

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.skyd.podaura.api.model.bean.article.ArticleSearchScope
import com.skyd.podaura.nano.capabilities.articles.model.ArticleHistoryCodec
import com.skyd.podaura.nano.capabilities.articles.model.bean.*
import com.skyd.podaura.nano.capabilities.feeds.FeedActionResult
import com.skyd.podaura.nano.capabilities.feeds.FeedManagementHistoryCodec
import com.skyd.podaura.nano.capabilities.feeds.FeedManagementReceipt
import com.skyd.podaura.nano.capabilities.feeds.model.FeedHistoryCodec
import com.skyd.podaura.nano.capabilities.feeds.model.bean.*
import com.skyd.podaura.nano.capabilities.playlists.PlaylistCard
import com.skyd.podaura.nano.capabilities.playlists.PlaylistHistoryCodec
import com.skyd.podaura.nano.core.*
import com.skyd.podaura.nano.model.bean.AssistantReplyContent
import com.skyd.podaura.nano.model.bean.conversation.*
import com.skyd.podaura.nano.model.db.entity.CONVERSATION_TABLE_NAME
import com.skyd.podaura.nano.model.db.entity.CONVERSATION_TURN_TABLE_NAME
import com.skyd.podaura.nano.model.db.entity.CONVERSATION_WORKSPACE_TABLE_NAME
import com.skyd.podaura.nano.model.db.entity.ConversationTurnRecord
import com.skyd.podaura.nano.model.repository.conversation.InMemoryConversationStore
import com.skyd.podaura.nano.model.repository.conversation.RoomConversationStore
import io.github.vinceglb.filekit.PlatformFile
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okio.FileMetadata
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.Path
import okio.Source
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.*
import kotlin.uuid.Uuid

class RoomConversationStoreTest {
    private val codec = ConversationRecordCodec(
        listOf(ArticleHistoryCodec, FeedHistoryCodec, FeedManagementHistoryCodec, PlaylistHistoryCodec)
    )

    @Test
    fun realDiskRoundTripRecoversWorkspaceCardsNavigationDraftAndInterruptedReply() = runBlocking {
        val directory = Files.createTempDirectory("nano-room").toFile()
        val path = directory.resolve("history.db").path
        val id = Uuid.random()
        val article = AssistantArticle(articleId = "article-id", title = "Title", sourceName = "Source", dateMillis = 123, snippet = "Full snippet")
        val articleContent = ArticleSearchContent.recommendations(ValidatedAssistantAnswer(
            kind = AssistantAnswerKind.RESULTS,
            text = "Recommendation",
            articles = listOf(RecommendedArticle(article = article, reason = "Article reason")),
            resultsChanged = true,
            hadCandidates = true,
        ))
        val feeds = FeedSearchContent(
            feeds = listOf(RecommendedFeed(
                feed = AssistantFeed(feedId = "F1", title = "Feed title", description = "Description", muted = true),
                reason = "Feed reason",
                feedUrl = "https://private.example/feed.xml",
            )),
            hadCandidates = true,
            resultsChanged = true,
        )
        val context = ArticleSearchContext(ArticleSearchScope.Restricted(feedUrls = setOf("https://example/feed"), articleIds = setOf("article-id")))
        val position = ConversationPosition(turnId = 1, itemKey = "1-article-article-id", offset = 31, followLatest = false)
        val meta = AssistantSessionState(
            id = id,
            title = "Manual title",
            manuallyNamed = true,
            draft = "draft text",
            selectionStart = 2,
            selectionEnd = 7,
            editorId = "editor",
            draftRevision = 8,
            context = context,
            modelConfigId = "model-config",
            destinations = setOf("https://model.example/prefix/"),
            position = position,
            lastTurnId = 1,
            lastStatus = AssistantTurnStatus.RUNNING,
        )
        val turn = AssistantSessionTurn(
            id = 1,
            question = "Original question",
            reply = "Partial reply",
            context = context,
            source = AssistantReplySource(
                configId = "model-config",
                revision = 5,
                baseUrl = "https://api.openai.com/v1/",
                modelId = "gpt-6.1-terra",
                reasoningEffort = "max",
            ),
            content = AssistantReplyContent(parts = listOf(articleContent, feeds), kind = AssistantAnswerKind.RESULTS, text = "Combined"),
        )
        val first = RoomConversationStore(codec = codec, path = { path })
        try {
            first.open()
            first.commit(metadata = meta, turn = turn, workspace = ConversationWorkspace(selectedId = id, lastModelId = "model-config"))
            assertEquals(AssistantTurnStatus.RUNNING, first.summaries(offset = 0, limit = 10).single().status)
            first.close()
            val reopened = RoomConversationStore(codec = codec, path = { path })
            try {
                reopened.open()
                val saved = reopened.metadata(id)!!
                assertEquals(meta.copy(lastStatus = AssistantTurnStatus.INTERRUPTED), saved)
                assertEquals(ConversationWorkspace(selectedId = id, lastModelId = "model-config"), reopened.workspace())
                val recovered = reopened.tail(id = id, limit = 1).single()
                assertEquals(AssistantTurnStatus.INTERRUPTED, recovered.status)
                assertEquals("Partial reply", recovered.reply)
                assertEquals(turn.source, recovered.source)
                assertEquals(context, recovered.context)
                val aggregate = recovered.content as AssistantReplyContent
                val recoveredArticle = aggregate.parts[0] as ArticleSearchContent
                assertEquals(articleContent.answer, recoveredArticle.answer)
                val recoveredFeeds = aggregate.parts[1] as FeedSearchContent
                assertEquals(feeds, recoveredFeeds)
                assertFalse(recoveredFeeds.historySnapshot().payload.contains("private.example"))
                reopened.delete(id = id, workspace = ConversationWorkspace())
                assertTrue(reopened.tail(id = id, limit = 10).isEmpty())
            } finally {
                reopened.close()
            }
        } finally {
            first.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun pagingQueriesAreBoundedAndFailedTransactionDoesNotChangeSummary() = runBlocking {
        val directory = Files.createTempDirectory("nano-room-pages").toFile()
        val path = directory.resolve("history.db").path
        var database: ConversationDatabase? = null
        val store = RoomConversationStore(codec = codec, path = { path }, build = {
            ConversationDatabase.builder(it).build().also { database = it }
        })
        try {
            store.open()
            val id = Uuid.random()
            repeat(150) { index ->
                val turn = AssistantSessionTurn(id = index + 1L, question = "Question $index", status = AssistantTurnStatus.COMPLETED)
                store.commit(metadata = AssistantSessionState(id = id, title = "Long", lastTurnId = turn.id, lastStatus = turn.status), turn = turn)
            }
            repeat(121) { index ->
                store.commit(metadata = AssistantSessionState(title = "Draft $index", draft = "draft", activityAt = index.toLong()))
            }
            assertEquals(50, store.summaries(offset = 0, limit = 50).size)
            assertEquals(22, store.summaries(offset = 100, limit = 50).size)
            val window = store.window(id = id, anchor = 75, limit = 40)
            assertEquals(40, window.turns.size)
            assertTrue(window.hasBefore && window.hasAfter)
            assertTrue(window.turns.any { it.id == 75L })
            assertEquals((145L..150L).toList(), store.tail(id = id, limit = 6).map { it.id })
            assertEquals((70L..75L).toList(), store.tail(id = id, limit = 6, throughTurnId = 75L).map { it.id })
            val dao = database!!.conversationDao()
            val original = dao.metadata(id.toString())!!
            val originalTurn = dao.turn(id = id.toString(), turnId = 75)!!
            assertFails {
                dao.commit(
                    metadata = original.copy(title = "Should roll back"),
                    turns = listOf(
                        originalTurn.copy(question = "Should roll back"),
                        ConversationTurnRecord(
                            conversationId = Uuid.random().toString(),
                            turnId = 1,
                            question = "invalid FK",
                            createdAt = 0,
                        ),
                    ),
                    workspace = null,
                )
            }
            assertEquals(original, dao.metadata(id.toString()))
            assertEquals(originalTurn, dao.turn(id = id.toString(), turnId = 75))
        } finally {
            store.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun recentCapabilityTurnsSkipMalformedAndUnrelatedRecordsAndLimitMatches() = runBlocking {
        val directory = Files.createTempDirectory("nano-room-capability").toFile()
        val path = directory.resolve("history.db").path
        val store = RoomConversationStore(codec = codec, path = { path })
        val metadata = AssistantSessionState()
        val capabilityId = PlaylistHistoryCodec.capabilityId
        val card = PlaylistCard(text = "Saved playlist")
        val unrelated = AssistantReplyContent(parts = emptyList(), kind = AssistantAnswerKind.RESULTS, text = capabilityId)
        val unknown = Json.encodeToString(CapabilityRecord(capabilityId = capabilityId, version = 99, payload = "{}", fallback = ""))
        val contents = listOf(
            card,
            unrelated,
            unrelated.copy(savedResults = listOf(card)),
            UnreadableContent(raw = unknown, fallback = ""),
            UnreadableContent(raw = "{invalid $capabilityId", fallback = ""),
            null,
        )
        try {
            store.open()
            store.commit(metadata = metadata)
            store.commitTurns(
                id = metadata.id,
                turns = contents.mapIndexed { index, content ->
                    AssistantSessionTurn(id = index + 1L, question = "Question $index", content = content)
                },
            )
            assertEquals(listOf(1L, 3L), store.recentCapabilityTurns(
                id = metadata.id,
                capabilityId = capabilityId,
                limit = 2,
            ).map { it.id })
            assertEquals(listOf(3L), store.recentCapabilityTurns(
                id = metadata.id,
                capabilityId = capabilityId,
                limit = 1,
            ).map { it.id })

            // Hidden saved tool receipts (historySnapshot() == null) remain queryable by capabilityId
            // in both RoomConversationStore and InMemoryConversationStore.
            val feedCapabilityId = FeedManagementHistoryCodec.capabilityId
            val receipt = FeedManagementReceipt(
                turn = 7L,
                operation = "refresh_feeds",
                toolSlot = "feed-action-7-1",
                subscriptionId = "managed-7-1",
                result = FeedActionResult(
                    data = buildJsonObject {
                        put("outcome", "PARTIAL")
                        put("failed", 1)
                    },
                    failedUrls = listOf("https://example.test/feed"),
                ),
            )
            val unknownFeedRecord = Json.encodeToString(
                CapabilityRecord(capabilityId = feedCapabilityId, version = 99, payload = "{}", fallback = "")
            )
            val feedTurns = listOf(
                AssistantSessionTurn(
                    id = 7L,
                    question = "Refresh",
                    reply = "One failed.",
                    content = AssistantReplyContent(
                        parts = emptyList(),
                        kind = AssistantAnswerKind.RESULTS,
                        text = "One failed.",
                        savedResults = listOf(receipt),
                    ),
                    status = AssistantTurnStatus.COMPLETED,
                ),
                AssistantSessionTurn(
                    id = 8L,
                    question = "Corrupt",
                    content = UnreadableContent(raw = unknownFeedRecord, fallback = ""),
                    status = AssistantTurnStatus.COMPLETED,
                ),
            )
            store.commitTurns(id = metadata.id, turns = feedTurns)
            assertNull(receipt.historySnapshot())
            assertEquals(
                listOf(7L),
                store.recentCapabilityTurns(
                    id = metadata.id,
                    capabilityId = feedCapabilityId,
                    beforeTurnId = 15L,
                    limit = 5,
                ).map { it.id },
            )
            val memory = InMemoryConversationStore()
            memory.open()
            memory.commit(metadata = metadata)
            memory.commitTurns(id = metadata.id, turns = feedTurns)
            assertEquals(
                listOf(7L),
                memory.recentCapabilityTurns(
                    id = metadata.id,
                    capabilityId = feedCapabilityId,
                    beforeTurnId = 15L,
                    limit = 5,
                ).map { it.id },
            )
        } finally {
            store.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun unknownAndCorruptPayloadsSurviveLocalEditsAndNeverBecomeSearchOrNavigation() = runBlocking {
        val unknown = Json.encodeToString(CapabilityRecord(capabilityId = "future", version = 8, payload = "{secret-shaped-data}", fallback = "Readable result"))
        val content = codec.content(unknown) as UnreadableContent
        assertEquals("Readable result", content.fallback)
        assertNull(content.historySnapshot())
        assertEquals(unknown, codec.content(content))
        val context = codec.context(unknown)
        assertIs<UnreadableContext>(context)
        assertEquals(unknown, codec.context(context))
        for (failure in listOf(ArticleSearchError.LOCAL_SEARCH, FeedSearchError.LOCAL_SEARCH)) {
            val turn = AssistantSessionTurn(id = 1, question = "question", status = AssistantTurnStatus.FAILED, error = failure)
            assertEquals(failure, codec.decode(codec.encode(id = Uuid.random(), value = turn)).error)
        }
        val broken = "{invalid"
        assertEquals(broken, codec.content(codec.content(broken)))
        val nested = AssistantReplyContent(parts = listOf(content), kind = AssistantAnswerKind.RESULTS, text = "Summary")
        val decoded = codec.content(codec.content(nested)) as AssistantReplyContent
        assertEquals(unknown, (decoded.parts.single() as UnreadableContent).raw)
    }

    @Test
    fun exclusiveOwnershipPrecedesRecoveryAndCanBeRetriedAfterRelease() = runBlocking {
        val directory = Files.createTempDirectory("nano-room-lock").toFile()
        val path = directory.resolve("history.db").path
        val first = RoomConversationStore(codec = codec, path = { path })
        val second = RoomConversationStore(codec = codec, path = { path })
        try {
            first.open()
            val meta = AssistantSessionState(lastTurnId = 1, lastStatus = AssistantTurnStatus.RUNNING)
            first.commit(metadata = meta, turn = AssistantSessionTurn(id = 1, question = "active"))
            val failure = assertFailsWith<ConversationStorageException> { second.open() }
            assertEquals(ConversationStorageState.OCCUPIED, failure.state)
            assertEquals(AssistantTurnStatus.RUNNING, first.tail(id = meta.id, limit = 1).single().status)
            first.close()
            second.open()
            assertEquals(AssistantTurnStatus.INTERRUPTED, second.tail(id = meta.id, limit = 1).single().status)
        } finally {
            second.close()
            first.close()
            directory.deleteRecursively()
        }
    }

    private fun withHistoryFiles(
        build: (String) -> ConversationDatabase = { ConversationDatabase.builder(it).build() },
        test: suspend (File, File, RoomConversationStore) -> Unit,
    ) = runBlocking {
        val directory = Files.createTempDirectory("nano-room-backup").toFile()
        val history = directory.resolve("history.db")
        val backup = directory.resolve("backup").apply { mkdir() }
        val store = RoomConversationStore(codec = codec, path = { history.path }, build = build)
        try {
            test(history, backup, store)
        } finally {
            store.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun aFailedRecoveryWritePreservesReadableHistoryForRetry() =
        withHistoryFiles { history, _, store ->
            val driver = BundledSQLiteDriver()
            store.open()
            val meta = AssistantSessionState(lastTurnId = 1, lastStatus = AssistantTurnStatus.RUNNING)
            store.commit(metadata = meta, turn = AssistantSessionTurn(id = 1, question = "active"))
            store.close()
            driver.open(history.path).use {
                it.execSQL(
                    "CREATE TRIGGER fail_recovery BEFORE UPDATE ON $CONVERSATION_TURN_TABLE_NAME " +
                            "BEGIN SELECT RAISE(ABORT, 'write failed'); END"
                )
            }
            val failure = assertFailsWith<ConversationStorageException> { store.open() }
            assertEquals(ConversationStorageState.OPEN_FAILED, failure.state)
            driver.open(history.path).use { it.execSQL("DROP TRIGGER fail_recovery") }
            store.open()
            assertEquals("active", store.tail(id = meta.id, limit = 1).single().question)
        }

    @Test
    fun newerAndDamagedDatabasesAreNotReplaced() = runBlocking {
        val directory = Files.createTempDirectory("nano-room-version").toFile()
        val path = directory.resolve("history.db").path
        val store = RoomConversationStore(codec = codec, path = { path })
        try {
            store.open()
            val meta = AssistantSessionState(draft = "preserve")
            store.commit(metadata = meta)
            store.close()
            val driver = BundledSQLiteDriver()
            for (offset in listOf(1L, 100L)) {
                val version = CONVERSATION_DATABASE_VERSION + offset
                driver.open(path).use { it.execSQL("PRAGMA user_version = $version") }
                val failure = assertFailsWith<ConversationStorageException> { store.open() }
                assertEquals(ConversationStorageState.NEWER_VERSION, failure.state)
                driver.open(path).use { connection ->
                    connection.prepare("PRAGMA user_version").use {
                        assertTrue(it.step())
                        assertEquals(version, it.getLong(0))
                    }
                }
            }
            val brokenPath = directory.resolve("broken.db")
            val bytes = "not a SQLite database".toByteArray()
            brokenPath.writeBytes(bytes)
            val broken = RoomConversationStore(codec = codec, path = { brokenPath.path })
            val failure = assertFailsWith<ConversationStorageException> { broken.open() }
            assertEquals(ConversationStorageState.BACKUP_AVAILABLE, failure.state)
            assertContentEquals(bytes, brokenPath.readBytes())
            broken.close()
        } finally {
            store.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun migratesVersion1AndVersion2DatabasesToVersion3PreservingBetaHistory() = runBlocking {
        val directory = Files.createTempDirectory("nano-room-migrate").toFile()
        val driver = BundledSQLiteDriver()
        try {
            // Case 1: v1 -> v3 (identical schema, direct no-op migration).
            val v1Path = directory.resolve("v1.db").path
            val v1Id = Uuid.random()
            driver.open(v1Path).use { connection ->
                connection.execSQL(
                    """
                    CREATE TABLE `$CONVERSATION_TABLE_NAME` (
                        `conversationId` TEXT NOT NULL, `title` TEXT NOT NULL, `manuallyNamed` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL, `activityAt` INTEGER NOT NULL, `draft` TEXT NOT NULL,
                        `editorId` TEXT NOT NULL, `draftRevision` INTEGER NOT NULL, `selectionStart` INTEGER NOT NULL,
                        `selectionEnd` INTEGER NOT NULL, `context` TEXT NOT NULL, `modelConfigId` TEXT,
                        `destinations` TEXT NOT NULL, `position` TEXT NOT NULL, `lastTurnId` INTEGER NOT NULL,
                        `lastStatus` TEXT, `retained` INTEGER NOT NULL, PRIMARY KEY(`conversationId`)
                    )
                    """.trimIndent()
                )
                connection.execSQL(
                    "CREATE INDEX `index_Conversation_activityAt_createdAt_conversationId` ON `$CONVERSATION_TABLE_NAME` (`activityAt`, `createdAt`, `conversationId`)"
                )
                connection.execSQL(
                    """
                    CREATE TABLE `$CONVERSATION_TURN_TABLE_NAME` (
                        `conversationId` TEXT NOT NULL, `turnId` INTEGER NOT NULL, `question` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL, `source` TEXT, `reply` TEXT NOT NULL, `content` TEXT,
                        `context` TEXT NOT NULL, `status` TEXT NOT NULL, `error` TEXT,
                        PRIMARY KEY(`conversationId`, `turnId`),
                        FOREIGN KEY(`conversationId`) REFERENCES `$CONVERSATION_TABLE_NAME`(`conversationId`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                connection.execSQL(
                    "CREATE INDEX `index_ConversationTurn_conversationId_turnId` ON `$CONVERSATION_TURN_TABLE_NAME` (`conversationId`, `turnId`)"
                )
                connection.execSQL(
                    """
                    CREATE TABLE `$CONVERSATION_WORKSPACE_TABLE_NAME` (
                        `workspaceId` INTEGER NOT NULL, `selectedConversationId` TEXT, `lastModelConfigId` TEXT,
                        PRIMARY KEY(`workspaceId`)
                    )
                    """.trimIndent()
                )
                connection.execSQL(
                    """
                    INSERT INTO `$CONVERSATION_TABLE_NAME` VALUES (
                        '$v1Id', 'V1 Chat', 0, 10, 20, '', '', 0, 0, 0, '', NULL, '[]', '{}', 1, 'COMPLETED', 1
                    )
                    """.trimIndent()
                )
                connection.execSQL(
                    """
                    INSERT INTO `$CONVERSATION_TURN_TABLE_NAME` VALUES (
                        '$v1Id', 1, 'Hello v1', 10, NULL, 'World v1', NULL, '', 'COMPLETED', NULL
                    )
                    """.trimIndent()
                )
                connection.execSQL(
                    "INSERT INTO `$CONVERSATION_WORKSPACE_TABLE_NAME` VALUES (0, '$v1Id', NULL)"
                )
                connection.execSQL("PRAGMA user_version = 1")
            }
            val v1Store = RoomConversationStore(codec = codec, path = { v1Path })
            try {
                v1Store.open()
                assertEquals(v1Id, v1Store.workspace().selectedId)
                assertEquals("V1 Chat", v1Store.metadata(v1Id)?.title)
                assertEquals("World v1", v1Store.turn(v1Id, 1L)?.reply)
            } finally {
                v1Store.close()
            }
            driver.open(v1Path).use { connection ->
                connection.prepare("PRAGMA user_version").use {
                    assertTrue(it.step())
                    assertEquals(3L, it.getLong(0))
                }
            }

            // Case 2: v2 -> v3 (beta database with cardViews column, attachment tables, and legacy JSON fields).
            val v2Path = directory.resolve("v2.db").path
            val v2Id = Uuid.random()
            val legacyPlaylistContent = Json.encodeToString(
                CapabilityRecord(
                    capabilityId = PlaylistHistoryCodec.capabilityId,
                    version = 3,
                    payload = """{"text":"Legacy card","actions":[{"key":"a"}],"pendingActionKey":"a","snapshotId":"att-1","isConversationPreview":false,"confirmation":{"plan":{"operation":"DELETE","id":"p1","targetName":"Old"},"token":"tok-1"}}""",
                    fallback = "Legacy card",
                )
            )
            val legacyFeedReceipt = Json.encodeToString(
                CapabilityRecord(
                    capabilityId = FeedManagementHistoryCodec.capabilityId,
                    version = 1,
                    payload = """{"turn":2,"operation":"refresh_feeds","toolSlot":"slot-2","subscriptionId":"sub-1","attachmentId":"att-2","result":{"data":{"outcome":"PARTIAL","failed":1},"failedUrls":["https://feed.test/a"]}}""",
                    fallback = "refresh_feeds",
                )
            )
            driver.open(v2Path).use { connection ->
                connection.execSQL("PRAGMA foreign_keys = ON")
                connection.execSQL(
                    """
                    CREATE TABLE `$CONVERSATION_TABLE_NAME` (
                        `conversationId` TEXT NOT NULL, `title` TEXT NOT NULL, `manuallyNamed` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL, `activityAt` INTEGER NOT NULL, `draft` TEXT NOT NULL,
                        `editorId` TEXT NOT NULL, `draftRevision` INTEGER NOT NULL, `selectionStart` INTEGER NOT NULL,
                        `selectionEnd` INTEGER NOT NULL, `context` TEXT NOT NULL, `modelConfigId` TEXT,
                        `destinations` TEXT NOT NULL, `position` TEXT NOT NULL, `lastTurnId` INTEGER NOT NULL,
                        `lastStatus` TEXT, `retained` INTEGER NOT NULL, PRIMARY KEY(`conversationId`)
                    )
                    """.trimIndent()
                )
                connection.execSQL(
                    "CREATE INDEX `index_Conversation_activityAt_createdAt_conversationId` ON `$CONVERSATION_TABLE_NAME` (`activityAt`, `createdAt`, `conversationId`)"
                )
                connection.execSQL(
                    """
                    CREATE TABLE `$CONVERSATION_TURN_TABLE_NAME` (
                        `conversationId` TEXT NOT NULL, `turnId` INTEGER NOT NULL, `question` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL, `source` TEXT, `reply` TEXT NOT NULL, `content` TEXT,
                        `context` TEXT NOT NULL, `status` TEXT NOT NULL, `error` TEXT,
                        `cardViews` TEXT NOT NULL DEFAULT '[]',
                        PRIMARY KEY(`conversationId`, `turnId`),
                        FOREIGN KEY(`conversationId`) REFERENCES `$CONVERSATION_TABLE_NAME`(`conversationId`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                connection.execSQL(
                    "CREATE INDEX `index_ConversationTurn_conversationId_turnId` ON `$CONVERSATION_TURN_TABLE_NAME` (`conversationId`, `turnId`)"
                )
                connection.execSQL(
                    """
                    CREATE TABLE `$CONVERSATION_WORKSPACE_TABLE_NAME` (
                        `workspaceId` INTEGER NOT NULL, `selectedConversationId` TEXT, `lastModelConfigId` TEXT,
                        PRIMARY KEY(`workspaceId`)
                    )
                    """.trimIndent()
                )
                connection.execSQL(
                    """
                    CREATE TABLE `ConversationAttachment` (
                        `attachmentId` TEXT NOT NULL, `conversationId` TEXT NOT NULL, `turnId` INTEGER NOT NULL,
                        `content` TEXT NOT NULL, PRIMARY KEY(`attachmentId`),
                        FOREIGN KEY(`conversationId`, `turnId`) REFERENCES `$CONVERSATION_TURN_TABLE_NAME`(`conversationId`, `turnId`) ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                connection.execSQL(
                    """
                    CREATE TABLE `ConversationAttachmentReference` (
                        `conversationId` TEXT NOT NULL, `turnId` INTEGER NOT NULL, `attachmentId` TEXT NOT NULL,
                        PRIMARY KEY(`conversationId`, `turnId`, `attachmentId`),
                        FOREIGN KEY(`conversationId`, `turnId`) REFERENCES `$CONVERSATION_TURN_TABLE_NAME`(`conversationId`, `turnId`) ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                connection.prepare(
                    "INSERT INTO `$CONVERSATION_TABLE_NAME` VALUES (?, 'Beta Chat', 0, 10, 30, 'draft', '', 1, 0, 5, '', NULL, '[]', ?, 2, 'COMPLETED', 1)"
                ).use { stmt ->
                    stmt.bindText(1, v2Id.toString())
                    stmt.bindText(2, """{"turnId":1,"itemKey":"1-playlist","offset":12,"followLatest":false,"cardPages":{"1-playlist":2}}""")
                    stmt.step()
                }
                connection.prepare(
                    "INSERT INTO `$CONVERSATION_TURN_TABLE_NAME` VALUES (?, 1, 'Delete Old', 10, NULL, 'Confirm?', ?, '', 'COMPLETED', NULL, ?)"
                ).use { stmt ->
                    stmt.bindText(1, v2Id.toString())
                    stmt.bindText(2, legacyPlaylistContent)
                    stmt.bindText(3, """[{"key":"1-playlist","record":{"capabilityId":"playlists","version":1,"payload":"{}","fallback":""}}]""")
                    stmt.step()
                }
                connection.prepare(
                    "INSERT INTO `$CONVERSATION_TURN_TABLE_NAME` VALUES (?, 2, 'Refresh', 20, NULL, 'Done', ?, '', 'COMPLETED', NULL, '[]')"
                ).use { stmt ->
                    stmt.bindText(1, v2Id.toString())
                    stmt.bindText(2, legacyFeedReceipt)
                    stmt.step()
                }
                connection.execSQL(
                    "INSERT INTO `ConversationAttachment` VALUES ('att-1', '$v2Id', 1, '{}')"
                )
                connection.execSQL(
                    "INSERT INTO `ConversationAttachmentReference` VALUES ('$v2Id', 1, 'att-1')"
                )
                connection.execSQL(
                    "INSERT INTO `$CONVERSATION_WORKSPACE_TABLE_NAME` VALUES (0, '$v2Id', 'cfg-1')"
                )
                connection.execSQL("PRAGMA user_version = 2")
            }

            val v2Store = RoomConversationStore(codec = codec, path = { v2Path })
            try {
                v2Store.open()
                assertEquals(v2Id, v2Store.workspace().selectedId)
                assertEquals("cfg-1", v2Store.workspace().lastModelId)
                val meta = assertNotNull(v2Store.metadata(v2Id))
                assertEquals("Beta Chat", meta.title)
                assertEquals(1L, meta.position.turnId)
                assertEquals(12, meta.position.offset)

                val turn1 = assertNotNull(v2Store.turn(v2Id, 1L))
                val card = assertIs<PlaylistCard>(turn1.content)
                assertEquals("Legacy card", card.text)
                assertEquals("tok-1", card.confirmation?.token)
                assertNull(card.confirmation?.plan?.confirmedMembership)

                val turn2 = assertNotNull(v2Store.turn(v2Id, 2L))
                val receipt = assertIs<FeedManagementReceipt>(turn2.content)
                assertEquals(listOf("https://feed.test/a"), receipt.result.failedUrls)

                // Foreign key ON DELETE CASCADE still works on the rebuilt ConversationTurn table.
                v2Store.delete(id = v2Id, workspace = ConversationWorkspace(), replacement = null)
                assertNull(v2Store.turn(v2Id, 1L))
            } finally {
                v2Store.close()
            }
            driver.open(v2Path).use { connection ->
                connection.prepare("PRAGMA user_version").use {
                    assertTrue(it.step())
                    assertEquals(3L, it.getLong(0))
                }
                val tables = mutableSetOf<String>()
                connection.prepare("SELECT name FROM sqlite_master WHERE type = 'table'").use { stmt ->
                    while (stmt.step()) tables += stmt.getText(0)
                }
                assertFalse("ConversationAttachment" in tables)
                assertFalse("ConversationAttachmentReference" in tables)
                val columns = mutableSetOf<String>()
                connection.prepare("PRAGMA table_info(`$CONVERSATION_TURN_TABLE_NAME`)").use { stmt ->
                    while (stmt.step()) columns += stmt.getText(1)
                }
                assertFalse("cardViews" in columns)
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun archiveRequiresExclusiveOwnershipAndIncludesOnlyTheFailedDatabaseFiles() =
        withHistoryFiles(build = { path ->
            check(!File(path).exists())
            ConversationDatabase.builder(path).build()
        }) { history, backup, store ->
            val names = listOf("", "-wal", "-shm", "-journal").map { history.name + it }
            names.forEach { history.resolveSibling(it).writeText(it) }
            val unrelated = history.resolveSibling("history.db.old").apply { writeText("unrelated") }
            assertFailsWith<ConversationStorageException> { store.open() }

            val destination = PlatformFile(backup)
            val other = ConversationDatabaseLock(history.path)
            other.acquire()
            try {
                val busy = assertFailsWith<ConversationStorageException> {
                    store.backUpAndStartOver(destination)
                }
                assertEquals(ConversationStorageState.OCCUPIED, busy.state)
            } finally {
                other.release()
            }
            store.backUpAndStartOver(destination)
            assertEquals(names.toSet(), backup.list()!!.toSet())
            names.forEach { assertEquals(it, backup.resolve(it).readText()) }
            assertEquals("unrelated", unrelated.readText())
            assertFalse(history.resolveSibling("history.db.move-pending").exists())
            assertTrue(store.summaries(offset = 0, limit = 1).isEmpty())
            assertFailsWith<ConversationStorageException> { store.backUpAndStartOver(destination) }
            assertFailsWith<ConversationStorageException> { other.acquire() }
        }

    @Test
    fun emptyDatabaseCannotBeBackedUpAfterMovingTheOriginal() =
        withHistoryFiles(build = { path ->
            File(path).createNewFile()
            error("cannot create tables")
        }) { history, backup, store ->
            history.writeText("original")
            assertFailsWith<ConversationStorageException> { store.open() }
            val failure = assertFailsWith<ConversationStorageException> {
                store.backUpAndStartOver(PlatformFile(backup))
            }
            assertEquals(ConversationStorageState.OPEN_FAILED, failure.state)
            assertEquals("original", backup.resolve(history.name).readText())
            val retry = assertFailsWith<ConversationStorageException> { store.open() }
            assertEquals(ConversationStorageState.OPEN_FAILED, retry.state)
        }

    @Test
    fun missingOrUnreadableFilesOnlyAllowRetryingOpen() =
        withHistoryFiles(build = { error("open failed") }) { history, _, store ->
            val missing = assertFailsWith<ConversationStorageException> { store.open() }
            assertFalse(missing.state.canBackUpAndStartOver)
            history.writeText("original")
            assertTrue(history.resolveSibling("history.db-wal").mkdir())
            val invalidWal = assertFailsWith<ConversationStorageException> { store.open() }
            assertFalse(invalidWal.state.canBackUpAndStartOver)
        }

    @Test
    fun failedCopiesCleanUpOnlyNewFilesAndAllowRetry() = withHistoryFiles { history, backup, _ ->
        val wal = history.resolveSibling("history.db-wal")
        history.writeText("original")
        wal.writeText("journal")
        val target = backup.resolve(history.name)
        val copiedWal = backup.resolve(wal.name)
        val destination = PlatformFile(backup)
        val files = ConversationDatabaseFiles(history.path)
        val expected = assertNotNull(files.snapshot())

        suspend fun failCopy(onRead: () -> Unit) {
            val failing = object : ForwardingFileSystem(FileSystem.SYSTEM) {
                override fun source(file: Path): Source {
                    onRead()
                    return super.source(file)
                }
            }
            assertFailsWith<IOException> {
                ConversationDatabaseFiles(path = history.path, files = failing)
                    .archiveIfUnchanged(directory = destination, expected = expected)
            }
        }

        failCopy { if (copiedWal.exists()) target.writeText("concurrent backup") }
        assertEquals("concurrent backup", target.readText())
        assertFalse(copiedWal.exists())
        assertTrue(target.delete())

        failCopy { if (target.exists()) throw IOException("copy interrupted") }
        assertTrue(backup.list()!!.isEmpty())

        failCopy {
            if (target.exists()) {
                check(copiedWal.renameTo(backup.resolve("moved-wal")))
                copiedWal.writeText("another file")
                throw IOException("copy interrupted")
            }
        }
        assertEquals("another file", copiedWal.readText())
        assertTrue(copiedWal.delete())
        assertEquals("original", history.readText())
        assertEquals("journal", wal.readText())
        assertTrue(files.archiveIfUnchanged(directory = destination, expected = expected))
        assertEquals("original", target.readText())
        assertEquals("journal", copiedWal.readText())
    }

    @Test
    fun unreadableWalMetadataStopsTheBackupBeforeAnyMove() = withHistoryFiles { history, _, _ ->
        val wal = history.resolveSibling("history.db-wal")
        history.writeText("database")
        wal.writeText("recent transactions")
        val failing = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun metadataOrNull(path: Path): FileMetadata? =
                if (path.name == wal.name) null else super.metadataOrNull(path)
        }
        val files = ConversationDatabaseFiles(path = history.path, files = failing)
        assertNull(files.snapshot())
        assertEquals("database", history.readText())
        assertEquals("recent transactions", wal.readText())
    }

    @Test
    fun archiveCommitsOnlyWhenTheDatabaseIsMovedAside() = withHistoryFiles { history, backup, store ->
        val wal = history.resolveSibling("history.db-wal")
        history.writeText("original")
        wal.writeText("journal")
        val failing = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                throw IOException("rename failed")
            }
        }
        val files = ConversationDatabaseFiles(path = history.path, files = failing)
        assertFailsWith<IOException> {
            files.archiveIfUnchanged(directory = PlatformFile(backup), expected = assertNotNull(files.snapshot()))
        }
        assertEquals("original", history.readText())
        assertEquals("journal", wal.readText())

        // Simulate a process exit just after the verified database was moved aside.
        assertEquals("original", backup.resolve(history.name).readText())
        assertEquals("journal", backup.resolve(wal.name).readText())
        val pending = history.resolveSibling("history.db.move-pending")
        assertTrue(history.renameTo(pending))
        assertNull(files.snapshot())
        store.open()
        assertTrue(store.summaries(offset = 0, limit = 1).isEmpty())
        assertFalse(pending.exists())
    }

    @Test
    fun aChangedDatabaseIsNotArchivedAfterPickingADirectory() =
        withHistoryFiles { history, backup, store ->
            history.writeText("damaged")
            assertFailsWith<ConversationStorageException> { store.open() }
            val modified = history.lastModified()
            history.writeText("changed")
            assertTrue(history.setLastModified(modified))
            val failure = assertFailsWith<ConversationStorageException> {
                store.backUpAndStartOver(PlatformFile(backup))
            }
            assertFalse(failure.state.canBackUpAndStartOver)
            assertTrue(backup.list()!!.isEmpty())
            assertEquals("changed", history.readText())
        }

    @Test
    fun operatingSystemLockIsReleasedAfterOwnerProcessIsKilled() {
        val directory = Files.createTempDirectory("nano-process-lock").toFile()
        val path = directory.resolve("history.db").path
        val classpath = generateSequence(javaClass.classLoader) { it.parent }
            .filterIsInstance<java.net.URLClassLoader>().flatMap { it.urLs.asSequence() }
            .map { java.io.File(it.toURI()).path }.toList()
            .plus(System.getProperty("java.class.path").split(java.io.File.pathSeparator))
            .distinct().joinToString(java.io.File.pathSeparator)
        val process = ProcessBuilder(
            java.io.File(System.getProperty("java.home"), "bin/java").path,
            "-cp", classpath, ConversationLockProcess::class.java.name, path,
        ).redirectErrorStream(true).start()
        try {
            assertEquals("owned", process.inputStream.bufferedReader().readLine())
            val contender = ConversationDatabaseLock(path)
            assertEquals(ConversationStorageState.OCCUPIED, assertFailsWith<ConversationStorageException> { contender.acquire() }.state)
            process.destroyForcibly()
            assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS))
            contender.acquire()
            contender.release()
        } finally {
            process.destroyForcibly()
            process.waitFor()
            directory.deleteRecursively()
        }
    }

}


object ConversationLockProcess {
    @JvmStatic
    fun main(args: Array<String>) {
        val lock = ConversationDatabaseLock(args.single())
        lock.acquire()
        println("owned")
        readlnOrNull()
        lock.release()
    }
}
