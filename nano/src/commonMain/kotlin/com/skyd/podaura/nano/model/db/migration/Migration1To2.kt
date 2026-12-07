package com.skyd.podaura.nano.model.db.migration

import androidx.room3.migration.Migration
import androidx.sqlite.execSQL
import com.skyd.podaura.nano.model.db.entity.CONVERSATION_ATTACHMENT_REFERENCE_TABLE_NAME
import com.skyd.podaura.nano.model.db.entity.CONVERSATION_ATTACHMENT_TABLE_NAME
import com.skyd.podaura.nano.model.db.entity.CONVERSATION_TURN_TABLE_NAME
import com.skyd.podaura.nano.model.db.entity.ConversationAttachmentRecord.Companion.ATTACHMENT_ID_COLUMN
import com.skyd.podaura.nano.model.db.entity.ConversationAttachmentRecord.Companion.CONTENT_COLUMN
import com.skyd.podaura.nano.model.db.entity.ConversationAttachmentRecord.Companion.CONVERSATION_ID_COLUMN
import com.skyd.podaura.nano.model.db.entity.ConversationAttachmentRecord.Companion.TURN_ID_COLUMN
import com.skyd.podaura.nano.model.db.entity.ConversationTurnRecord

internal val migration1To2 = Migration(startVersion = 1, endVersion = 2) { connection ->
    connection.execSQL(
        "ALTER TABLE $CONVERSATION_TURN_TABLE_NAME ADD COLUMN ${ConversationTurnRecord.CARD_VIEWS_COLUMN} TEXT NOT NULL DEFAULT '[]'"
    )
    connection.execSQL(
        """
        CREATE TABLE IF NOT EXISTS $CONVERSATION_ATTACHMENT_TABLE_NAME (
            $ATTACHMENT_ID_COLUMN TEXT NOT NULL,
            $CONVERSATION_ID_COLUMN TEXT NOT NULL,
            $TURN_ID_COLUMN INTEGER NOT NULL,
            $CONTENT_COLUMN TEXT NOT NULL,
            PRIMARY KEY ($ATTACHMENT_ID_COLUMN),
            FOREIGN KEY ($CONVERSATION_ID_COLUMN, $TURN_ID_COLUMN)
                REFERENCES $CONVERSATION_TURN_TABLE_NAME (${ConversationTurnRecord.CONVERSATION_ID_COLUMN}, ${ConversationTurnRecord.TURN_ID_COLUMN})
                ON DELETE CASCADE
        )
        """.trimIndent()
    )
    connection.execSQL(
        "CREATE INDEX IF NOT EXISTS index_${CONVERSATION_ATTACHMENT_TABLE_NAME}_${CONVERSATION_ID_COLUMN}_$TURN_ID_COLUMN " +
                "ON $CONVERSATION_ATTACHMENT_TABLE_NAME ($CONVERSATION_ID_COLUMN, $TURN_ID_COLUMN)"
    )
    connection.execSQL(
        """
        CREATE TABLE IF NOT EXISTS $CONVERSATION_ATTACHMENT_REFERENCE_TABLE_NAME (
            $CONVERSATION_ID_COLUMN TEXT NOT NULL,
            $TURN_ID_COLUMN INTEGER NOT NULL,
            $ATTACHMENT_ID_COLUMN TEXT NOT NULL,
            PRIMARY KEY ($CONVERSATION_ID_COLUMN, $TURN_ID_COLUMN, $ATTACHMENT_ID_COLUMN),
            FOREIGN KEY ($CONVERSATION_ID_COLUMN, $TURN_ID_COLUMN)
                REFERENCES $CONVERSATION_TURN_TABLE_NAME (${ConversationTurnRecord.CONVERSATION_ID_COLUMN}, ${ConversationTurnRecord.TURN_ID_COLUMN})
                ON DELETE CASCADE
        )
        """.trimIndent()
    )
    connection.execSQL(
        "CREATE INDEX IF NOT EXISTS index_${CONVERSATION_ATTACHMENT_REFERENCE_TABLE_NAME}_$ATTACHMENT_ID_COLUMN " +
                "ON $CONVERSATION_ATTACHMENT_REFERENCE_TABLE_NAME ($ATTACHMENT_ID_COLUMN)"
    )
}
