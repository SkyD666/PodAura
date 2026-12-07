package com.skyd.podaura.nano.model.db.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import com.skyd.podaura.nano.model.db.entity.ConversationAttachmentRecord.Companion.ATTACHMENT_ID_COLUMN
import com.skyd.podaura.nano.model.db.entity.ConversationAttachmentRecord.Companion.CONVERSATION_ID_COLUMN
import com.skyd.podaura.nano.model.db.entity.ConversationAttachmentRecord.Companion.TURN_ID_COLUMN

const val CONVERSATION_ATTACHMENT_TABLE_NAME = "ConversationAttachment"
const val CONVERSATION_ATTACHMENT_REFERENCE_TABLE_NAME = "ConversationAttachmentReference"

@Entity(
    tableName = CONVERSATION_ATTACHMENT_TABLE_NAME,
    primaryKeys = [ATTACHMENT_ID_COLUMN],
    foreignKeys = [ForeignKey(
        entity = ConversationTurnRecord::class,
        parentColumns = [ConversationTurnRecord.CONVERSATION_ID_COLUMN, ConversationTurnRecord.TURN_ID_COLUMN],
        childColumns = [CONVERSATION_ID_COLUMN, TURN_ID_COLUMN],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index(value = [CONVERSATION_ID_COLUMN, TURN_ID_COLUMN])],
)
data class ConversationAttachmentRecord(
    @ColumnInfo(name = ATTACHMENT_ID_COLUMN) val attachmentId: String,
    @ColumnInfo(name = CONVERSATION_ID_COLUMN) val conversationId: String,
    @ColumnInfo(name = TURN_ID_COLUMN) val turnId: Long,
    @ColumnInfo(name = CONTENT_COLUMN) val content: String,
) {
    companion object {
        const val ATTACHMENT_ID_COLUMN = "attachmentId"
        const val CONVERSATION_ID_COLUMN = "conversationId"
        const val TURN_ID_COLUMN = "turnId"
        const val CONTENT_COLUMN = "content"
    }
}

@Entity(
    tableName = CONVERSATION_ATTACHMENT_REFERENCE_TABLE_NAME,
    primaryKeys = [CONVERSATION_ID_COLUMN, TURN_ID_COLUMN, ATTACHMENT_ID_COLUMN],
    foreignKeys = [ForeignKey(
        entity = ConversationTurnRecord::class,
        parentColumns = [ConversationTurnRecord.CONVERSATION_ID_COLUMN, ConversationTurnRecord.TURN_ID_COLUMN],
        childColumns = [CONVERSATION_ID_COLUMN, TURN_ID_COLUMN],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index(value = [ATTACHMENT_ID_COLUMN])],
)
data class ConversationAttachmentReference(
    @ColumnInfo(name = CONVERSATION_ID_COLUMN) val conversationId: String,
    @ColumnInfo(name = TURN_ID_COLUMN) val turnId: Long,
    @ColumnInfo(name = ATTACHMENT_ID_COLUMN) val attachmentId: String,
)
