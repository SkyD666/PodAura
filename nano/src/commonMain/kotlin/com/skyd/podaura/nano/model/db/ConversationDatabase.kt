package com.skyd.podaura.nano.model.db

import androidx.room3.ConstructedBy
import androidx.room3.Database
import androidx.room3.RoomDatabase
import androidx.room3.RoomDatabaseConstructor
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.skyd.podaura.nano.model.db.dao.ConversationAttachmentDao
import com.skyd.podaura.nano.model.db.dao.ConversationDao
import com.skyd.podaura.nano.model.db.entity.ConversationAttachmentRecord
import com.skyd.podaura.nano.model.db.entity.ConversationAttachmentReference
import com.skyd.podaura.nano.model.db.entity.ConversationRecord
import com.skyd.podaura.nano.model.db.entity.ConversationTurnRecord
import com.skyd.podaura.nano.model.db.entity.ConversationWorkspaceRecord
import com.skyd.podaura.nano.model.db.migration.migration1To2

internal const val CONVERSATION_DATABASE_VERSION = 2
const val CONVERSATION_DATABASE_FILE_NAME = "nanoConversation.db"

@Suppress("KotlinNoActualForExpect")
expect object ConversationDatabaseConstructor : RoomDatabaseConstructor<ConversationDatabase> {
    override fun initialize(): ConversationDatabase
}

@Database(
    entities = [
        ConversationRecord::class, ConversationTurnRecord::class, ConversationWorkspaceRecord::class,
        ConversationAttachmentRecord::class, ConversationAttachmentReference::class,
    ],
    version = CONVERSATION_DATABASE_VERSION,
    exportSchema = true,
)
@ConstructedBy(ConversationDatabaseConstructor::class)
abstract class ConversationDatabase : RoomDatabase() {
    abstract fun conversationDao(): ConversationDao
    abstract fun conversationAttachmentDao(): ConversationAttachmentDao

    companion object
}

expect fun conversationDatabasePath(): String
expect fun ConversationDatabase.Companion.builder(path: String): RoomDatabase.Builder<ConversationDatabase>

// Conversation attachments can exceed Android's framework CursorWindow size.
internal fun RoomDatabase.Builder<ConversationDatabase>.configureConversationDatabase() =
    setDriver(BundledSQLiteDriver()).addMigrations(migration1To2)
