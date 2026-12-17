package com.skyd.podaura.api.model.bean.feed

import kotlinx.serialization.Serializable

/** A null [value] removes the override and restores the publisher's value. */
@Serializable
data class FeedOverride(val value: String?)

/** A null field leaves the setting unchanged. Use `FeedOverride(null)` to clear an override. */
@Serializable
data class FeedChanges(
    val nickname: FeedOverride? = null,
    val customDescription: FeedOverride? = null,
    val customIcon: FeedOverride? = null,
    val groupId: String? = null,
    val muted: Boolean? = null,
    val notificationsEnabled: Boolean? = null,
    val sortXmlArticlesOnUpdate: Boolean? = null,
)

/** Fields that can fail validation independently during a write. */
enum class FeedField { NICKNAME, ICON, GROUP }

enum class FeedWriteError {
    INVALID_URL,
    FETCH_FAILED,
    ALREADY_SUBSCRIBED,
    FEED_NOT_FOUND,
    GROUP_NOT_FOUND,
    DEFAULT_GROUP,
    DUPLICATE_GROUP_NAME,
    INVALID_NAME,
    INVALID_POSITION,
    INVALID_FIELDS,
    NO_CHANGES,
}

/** [error] prevents the write. With a partial write, only fields in [fieldErrors] were skipped. */
data class FeedWriteResult(
    val feed: FeedRecord? = null,
    val error: FeedWriteError? = null,
    val fieldErrors: Map<FeedField, FeedWriteError> = emptyMap(),
)
