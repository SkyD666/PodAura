package com.skyd.podaura.nano.model.repository.conversation

import androidx.room3.useWriterConnection
import androidx.room3.withWriteTransaction
import com.skyd.podaura.nano.model.bean.TurnAttachments
import com.skyd.podaura.nano.model.bean.allParts
import com.skyd.podaura.nano.model.bean.capabilityIdOrNull
import com.skyd.podaura.nano.model.bean.conversation.AssistantConversationSummary
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionState
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionTurn
import com.skyd.podaura.nano.model.bean.conversation.AssistantTurnStatus
import com.skyd.podaura.nano.model.bean.conversation.ConversationStorageException
import com.skyd.podaura.nano.model.bean.conversation.ConversationStorageState
import com.skyd.podaura.nano.model.bean.conversation.ConversationWindow
import com.skyd.podaura.nano.model.bean.conversation.ConversationWorkspace
import com.skyd.podaura.nano.model.db.CONVERSATION_DATABASE_VERSION
import com.skyd.podaura.nano.model.db.ConversationDatabase
import com.skyd.podaura.nano.model.db.ConversationDatabaseFiles
import com.skyd.podaura.nano.model.db.ConversationDatabaseLock
import com.skyd.podaura.nano.model.db.ConversationRecordCodec
import com.skyd.podaura.nano.model.db.builder
import com.skyd.podaura.nano.model.db.conversationDatabasePath
import com.skyd.podaura.nano.model.db.dao.update
import com.skyd.podaura.nano.model.db.entity.ConversationTurnRecord
import com.skyd.podaura.nano.model.db.entity.ConversationWorkspaceRecord
import io.github.vinceglb.filekit.PlatformFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import okio.ByteString
import kotlin.uuid.Uuid

/** Owns the database handle and OS lock, with no second mutable conversation cache. */
class RoomConversationStore(
    private val codec: ConversationRecordCodec,
    path: () -> String = ::conversationDatabasePath,
    private val build: (String) -> ConversationDatabase = {
        ConversationDatabase.builder(it).build()
    },
) : ConversationStore, ConversationBackup {
    private val location by lazy(path)
    private val files by lazy { ConversationDatabaseFiles(location) }
    private var failedSnapshot: Map<String, ByteString>? = null
    private var database: ConversationDatabase? = null
    private var lock: ConversationDatabaseLock? = null
    private val dao get() = checkNotNull(database).conversationDao()

    override suspend fun attachment(conversationId: Uuid, id: String): String? =
        checkNotNull(database).conversationAttachmentDao()
            .content(conversationId = conversationId.toString(), attachmentId = id)

    override suspend fun open() = openDatabase()

    override suspend fun backUpAndStartOver(directory: PlatformFile) {
        val expected = failedSnapshot
            ?: throw ConversationStorageException(ConversationStorageState.OPEN_FAILED)
        openDatabase {
            val moved = try {
                files.archiveIfUnchanged(directory = directory, expected = expected)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                throw ConversationStorageException(ConversationStorageState.BACKUP_FAILED)
            }
            if (!moved) {
                failedSnapshot = null
                throw ConversationStorageException(ConversationStorageState.OPEN_FAILED)
            }
        }
    }

    private suspend fun openDatabase(beforeOpen: suspend () -> Unit = {}) =
        withContext(Dispatchers.IO) {
            if (database != null) return@withContext
            val acquired = ConversationDatabaseLock(location)
            acquired.acquire()
            var opened: ConversationDatabase? = null
            var openingHistory = false
            try {
                beforeOpen()
                failedSnapshot = null
                openingHistory = files.prepareForOpen()
                opened = build(location)
                // Room opens lazily. A failed recovery write after connecting is retryable.
                opened.useWriterConnection {
                    openingHistory = false
                    opened.conversationDao().recover()
                }
                database = opened
                lock = acquired
            } catch (failure: Throwable) {
                opened?.close()
                if (failure is CancellationException || failure is ConversationStorageException) {
                    throw failure
                }
                // Room reports an unsupported downgrade before any destructive action. Never fall back.
                val newer = generateSequence(failure) { it.cause }.any {
                    it.message?.contains("migration from", ignoreCase = true) == true &&
                            it.message?.contains("to $CONVERSATION_DATABASE_VERSION") == true ||
                            it.message?.contains("downgrade", ignoreCase = true) == true
                }
                if (openingHistory && !newer) {
                    failedSnapshot = files.snapshot()
                }
                throw ConversationStorageException(
                    when {
                        newer -> ConversationStorageState.NEWER_VERSION
                        failedSnapshot != null -> ConversationStorageState.BACKUP_AVAILABLE
                        else -> ConversationStorageState.OPEN_FAILED
                    }
                )
            } finally {
                if (database == null) acquired.release()
            }
        }

    override suspend fun workspace(): ConversationWorkspace {
        val value = dao.workspace() ?: return ConversationWorkspace()
        return ConversationWorkspace(
            selectedId = value.selectedConversationId?.let { runCatching { Uuid.parse(it) }.getOrNull() },
            lastModelId = value.lastModelConfigId,
        )
    }

    override suspend fun metadata(id: Uuid) = dao.metadata(id.toString())?.let(codec::decode)
    override suspend fun blank() = dao.blank()?.let(codec::decode)
    override suspend fun summaries(offset: Int, limit: Int) =
        dao.summaries(offset = offset, limit = limit).mapNotNull {
            val id =
                runCatching { Uuid.parse(it.conversationId) }.getOrNull() ?: return@mapNotNull null
            AssistantConversationSummary(
                id = id,
                title = it.title,
                createdAt = it.createdAt,
                activityAt = it.activityAt,
                status = it.lastStatus?.let { raw ->
                    runCatching { AssistantTurnStatus.valueOf(raw) }
                        .getOrDefault(AssistantTurnStatus.INTERRUPTED)
                },
                retained = it.retained,
            )
        }

    override suspend fun tail(id: Uuid, limit: Int, throughTurnId: Long) =
        dao.before(id = id.toString(), anchor = throughTurnId, limit = limit)
            .asReversed()
            .historyTurns()

    override suspend fun turn(id: Uuid, turnId: Long) = withContext(Dispatchers.IO) {
        dao.turn(id = id.toString(), turnId = turnId)?.let(codec::decode)
    }

    override suspend fun cardViewsByTurn(
        id: Uuid,
        throughTurnId: Long,
        limit: Int,
        afterTurnId: Long
    ) = dao.cardViewsByTurn(
        id = id.toString(),
        throughTurnId = throughTurnId,
        limit = limit,
        afterTurnId = afterTurnId,
    ).associate { it.turnId to codec.cardViews(it.cardViews) }

    override suspend fun recentCapabilityTurns(
        id: Uuid,
        capabilityId: String,
        beforeTurnId: Long,
        limit: Int
    ): List<AssistantSessionTurn> {
        if (limit <= 0) return emptyList()
        val matches = ArrayList<AssistantSessionTurn>(limit)
        val pageSize = 50
        var before = beforeTurnId
        while (matches.size < limit && before > Long.MIN_VALUE) {
            val page = dao.capabilityBefore(
                id = id.toString(),
                capabilityId = capabilityId,
                anchor = before - 1,
                limit = pageSize,
            )
            if (page.isEmpty()) {
                break
            }
            val turns = withContext(Dispatchers.Default) { page.map(codec::decode) }
            for (turn in turns) {
                if (turn.content.allParts()
                        .any { it.capabilityIdOrNull() == capabilityId }
                ) {
                    matches.add(turn.forModelHistory())
                }
                if (matches.size == limit) break
            }
            before = page.last().turnId
            if (page.size < pageSize) break
        }
        return matches.asReversed()
    }

    override suspend fun window(id: Uuid, anchor: Long?, limit: Int): ConversationWindow {
        require(limit in 2..100)
        val before = dao.before(
            id = id.toString(),
            anchor = anchor ?: Long.MAX_VALUE,
            limit = if (anchor == null) limit + 1 else limit / 2 + 1
        )
        val left = before.take(if (anchor == null) limit else limit / 2).asReversed()
        val after = if (anchor == null) emptyList() else dao.after(
            id = id.toString(),
            anchor = anchor,
            limit = limit - left.size + 1
        )
        val right = after.take(limit - left.size)
        return ConversationWindow(
            turns = withContext(Dispatchers.Default) { (left + right).map(codec::decode) },
            hasBefore = before.size > left.size,
            hasAfter = after.size > right.size,
        )
    }

    private suspend fun List<ConversationTurnRecord>.historyTurns() =
        withContext(Dispatchers.Default) {
            map { codec.decode(it).forModelHistory() }
        }

    override suspend fun commit(
        metadata: AssistantSessionState?,
        turn: AssistantSessionTurn?,
        workspace: ConversationWorkspace?,
    ) {
        require(turn == null || metadata != null)
        persist(
            id = metadata?.id,
            metadata = metadata,
            turns = listOfNotNull(turn),
            workspace = workspace
        )
    }

    private suspend fun persist(
        id: Uuid?,
        metadata: AssistantSessionState?,
        turns: List<AssistantSessionTurn>,
        workspace: ConversationWorkspace?,
    ) = withContext(Dispatchers.IO) {
        val records = turns.map { codec.encode(id = checkNotNull(id), value = it) }
        val attachments = turns.associate { it.id to TurnAttachments(it.content) }
        val db = checkNotNull(database)
        db.withWriteTransaction {
            dao.commit(
                metadata = metadata?.let(codec::encode),
                turns = records,
                workspace = workspace?.record(),
            )
            if (attachments.isNotEmpty()) {
                db.conversationAttachmentDao()
                    .update(conversationId = checkNotNull(id).toString(), turns = attachments)
            }
        }
    }

    override suspend fun delete(
        id: Uuid,
        workspace: ConversationWorkspace,
        replacement: AssistantSessionState?
    ) = dao.delete(
        id = id.toString(),
        workspace = workspace.record(),
        replacement = replacement?.let(codec::encode)
    )

    override suspend fun commitTurns(
        id: Uuid,
        turns: List<AssistantSessionTurn>,
        metadata: AssistantSessionState?,
    ) = persist(id = id, metadata = metadata, turns = turns, workspace = null)

    override suspend fun close() = withContext(Dispatchers.IO) {
        try {
            database?.close()
        } finally {
            database = null
            failedSnapshot = null
            lock?.release()
            lock = null
        }
        Unit
    }

    private fun ConversationWorkspace.record() = ConversationWorkspaceRecord(
        selectedConversationId = selectedId?.toString(),
        lastModelConfigId = lastModelId,
    )
}
