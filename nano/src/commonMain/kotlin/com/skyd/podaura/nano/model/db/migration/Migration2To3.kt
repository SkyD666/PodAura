package com.skyd.podaura.nano.model.db.migration

import androidx.room3.migration.Migration
import androidx.sqlite.execSQL
import com.skyd.podaura.nano.model.db.entity.CONVERSATION_TABLE_NAME
import com.skyd.podaura.nano.model.db.entity.CONVERSATION_TURN_TABLE_NAME
import com.skyd.podaura.nano.model.db.entity.ConversationRecord
import com.skyd.podaura.nano.model.db.entity.ConversationTurnRecord

private const val LEGACY_ATTACHMENT_TABLE_NAME = "ConversationAttachment"
private const val LEGACY_ATTACHMENT_REFERENCE_TABLE_NAME = "ConversationAttachmentReference"

internal val migration2To3 = Migration(startVersion = 2, endVersion = 3) { connection ->
    connection.execSQL("DROP TABLE IF EXISTS `$LEGACY_ATTACHMENT_REFERENCE_TABLE_NAME`")
    connection.execSQL("DROP TABLE IF EXISTS `$LEGACY_ATTACHMENT_TABLE_NAME`")
    val columns = listOf(
        ConversationTurnRecord.CONVERSATION_ID_COLUMN,
        ConversationTurnRecord.TURN_ID_COLUMN,
        ConversationTurnRecord.QUESTION_COLUMN,
        ConversationTurnRecord.CREATED_AT_COLUMN,
        ConversationTurnRecord.SOURCE_COLUMN,
        ConversationTurnRecord.REPLY_COLUMN,
        ConversationTurnRecord.CONTENT_COLUMN,
        ConversationTurnRecord.CONTEXT_COLUMN,
        ConversationTurnRecord.STATUS_COLUMN,
        ConversationTurnRecord.ERROR_COLUMN,
    ).joinToString(", ") { "`$it`" }
    val tempTable = "${CONVERSATION_TURN_TABLE_NAME}_new"
    connection.execSQL(
        """
        CREATE TABLE `$tempTable` (
            `${ConversationTurnRecord.CONVERSATION_ID_COLUMN}` TEXT NOT NULL,
            `${ConversationTurnRecord.TURN_ID_COLUMN}` INTEGER NOT NULL,
            `${ConversationTurnRecord.QUESTION_COLUMN}` TEXT NOT NULL,
            `${ConversationTurnRecord.CREATED_AT_COLUMN}` INTEGER NOT NULL,
            `${ConversationTurnRecord.SOURCE_COLUMN}` TEXT,
            `${ConversationTurnRecord.REPLY_COLUMN}` TEXT NOT NULL,
            `${ConversationTurnRecord.CONTENT_COLUMN}` TEXT,
            `${ConversationTurnRecord.CONTEXT_COLUMN}` TEXT NOT NULL,
            `${ConversationTurnRecord.STATUS_COLUMN}` TEXT NOT NULL,
            `${ConversationTurnRecord.ERROR_COLUMN}` TEXT,
            PRIMARY KEY(`${ConversationTurnRecord.CONVERSATION_ID_COLUMN}`, `${ConversationTurnRecord.TURN_ID_COLUMN}`),
            FOREIGN KEY(`${ConversationTurnRecord.CONVERSATION_ID_COLUMN}`)
                REFERENCES `$CONVERSATION_TABLE_NAME`(`${ConversationRecord.CONVERSATION_ID_COLUMN}`)
                ON UPDATE NO ACTION ON DELETE CASCADE
        )
        """.trimIndent()
    )
    connection.execSQL(
        "INSERT INTO `$tempTable` ($columns) SELECT $columns FROM `$CONVERSATION_TURN_TABLE_NAME`"
    )
    connection.execSQL("DROP TABLE `$CONVERSATION_TURN_TABLE_NAME`")
    connection.execSQL("ALTER TABLE `$tempTable` RENAME TO `$CONVERSATION_TURN_TABLE_NAME`")
    connection.execSQL(
        "CREATE INDEX IF NOT EXISTS `index_${CONVERSATION_TURN_TABLE_NAME}_${ConversationTurnRecord.CONVERSATION_ID_COLUMN}_${ConversationTurnRecord.TURN_ID_COLUMN}` " +
                "ON `$CONVERSATION_TURN_TABLE_NAME` (`${ConversationTurnRecord.CONVERSATION_ID_COLUMN}`, `${ConversationTurnRecord.TURN_ID_COLUMN}`)"
    )
}
