package com.skyd.podaura.nano.model.db.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import com.skyd.podaura.nano.model.bean.TurnAttachments
import com.skyd.podaura.nano.model.db.entity.CONVERSATION_ATTACHMENT_REFERENCE_TABLE_NAME
import com.skyd.podaura.nano.model.db.entity.CONVERSATION_ATTACHMENT_TABLE_NAME
import com.skyd.podaura.nano.model.db.entity.ConversationAttachmentRecord
import com.skyd.podaura.nano.model.db.entity.ConversationAttachmentRecord.Companion.ATTACHMENT_ID_COLUMN
import com.skyd.podaura.nano.model.db.entity.ConversationAttachmentRecord.Companion.CONTENT_COLUMN
import com.skyd.podaura.nano.model.db.entity.ConversationAttachmentRecord.Companion.CONVERSATION_ID_COLUMN
import com.skyd.podaura.nano.model.db.entity.ConversationAttachmentRecord.Companion.TURN_ID_COLUMN
import com.skyd.podaura.nano.model.db.entity.ConversationAttachmentReference

@Dao
interface ConversationAttachmentDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun put(record: ConversationAttachmentRecord)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertReferences(references: List<ConversationAttachmentReference>)

    @Query("DELETE FROM $CONVERSATION_ATTACHMENT_REFERENCE_TABLE_NAME WHERE $CONVERSATION_ID_COLUMN = :conversationId AND $TURN_ID_COLUMN = :turnId AND $ATTACHMENT_ID_COLUMN NOT IN (:keep)")
    suspend fun unlinkExcept(conversationId: String, turnId: Long, keep: Set<String>): Int

    @Query("SELECT EXISTS (SELECT 1 FROM $CONVERSATION_ATTACHMENT_TABLE_NAME WHERE $ATTACHMENT_ID_COLUMN = :id)")
    suspend fun contains(id: String): Boolean

    @Query(
        """
        DELETE FROM $CONVERSATION_ATTACHMENT_TABLE_NAME
        WHERE $CONVERSATION_ID_COLUMN = :conversationId AND NOT EXISTS (
            SELECT 1 FROM $CONVERSATION_ATTACHMENT_REFERENCE_TABLE_NAME r
            WHERE r.$CONVERSATION_ID_COLUMN = :conversationId
              AND r.$ATTACHMENT_ID_COLUMN = $CONVERSATION_ATTACHMENT_TABLE_NAME.$ATTACHMENT_ID_COLUMN
        )
        """
    )
    suspend fun removeUnreferenced(conversationId: String)

    @Query("SELECT $CONTENT_COLUMN FROM $CONVERSATION_ATTACHMENT_TABLE_NAME WHERE $CONVERSATION_ID_COLUMN = :conversationId AND $ATTACHMENT_ID_COLUMN = :attachmentId")
    suspend fun content(conversationId: String, attachmentId: String): String?
}

/** Called inside the message write transaction. Reclaim payloads after all turns have their new references. */
internal suspend fun ConversationAttachmentDao.update(
    conversationId: String,
    turns: Map<Long, TurnAttachments>
) {
    var removed = 0
    for ((turnId, content) in turns) {
        val ids = content.entries.keys
        if (content.complete) {
            removed += unlinkExcept(conversationId = conversationId, turnId = turnId, keep = ids)
        }
        if (ids.isEmpty()) continue
        for ((id, encode) in content.entries) {
            if (encode != null && !contains(id)) {
                put(
                    ConversationAttachmentRecord(
                        attachmentId = id,
                        conversationId = conversationId,
                        turnId = turnId,
                        content = encode(),
                    )
                )
            }
        }
        insertReferences(ids.map { id ->
            ConversationAttachmentReference(
                conversationId = conversationId,
                turnId = turnId,
                attachmentId = id
            )
        })
    }
    if (removed > 0) removeUnreferenced(conversationId)
}
