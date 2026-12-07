package com.skyd.podaura.nano.model.bean.conversation

import com.skyd.podaura.nano.core.CapabilityRecord
import kotlinx.serialization.Serializable

/** An opaque display record. Lists of these records run from oldest to most recently viewed. */
@Serializable
data class ConversationCardView(val key: String, val record: CapabilityRecord)

/** Stable LazyColumn item key, plus a turn fallback. No Compose objects cross this boundary. */
@Serializable
data class ConversationPosition(
    val turnId: Long? = null,
    val itemKey: String? = null,
    val offset: Int = 0,
    val followLatest: Boolean = true,
    val cardPages: Map<String, Int> = emptyMap(),
    /** Display changes waiting to be captured with the next question. */
    val cardViews: List<ConversationCardView> = emptyList(),
)

data class ConversationWorkspace(
    val selectedId: kotlin.uuid.Uuid? = null,
    val lastModelId: String? = null,
)

data class ConversationWindow(
    val turns: List<AssistantSessionTurn> = emptyList(),
    val hasBefore: Boolean = false,
    val hasAfter: Boolean = false,
)
