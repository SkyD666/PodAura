package com.skyd.podaura.nano.capabilities.feeds

import com.skyd.podaura.api.model.bean.feed.FeedRecord
import com.skyd.podaura.nano.capabilities.feeds.model.bean.FeedSearchLimits
import com.skyd.podaura.nano.capabilities.plainFeedText
import com.skyd.podaura.nano.capabilities.toModelFeedText
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal val feedToolJson = Json {
    encodeDefaults = true
    explicitNulls = false
}

/** Editable metadata returned when managing feeds or searching with includeSettings=true. */
@Serializable
internal data class FeedEditableSettings(
    val publisherTitle: String?,
    val nickname: String?,
    val hasCustomDescription: Boolean,
    val hasCustomIcon: Boolean,
    val notificationsEnabled: Boolean,
    val sortXmlArticlesOnUpdate: Boolean,
)

/** Only the tool response carries editable state. Saved search cards keep their existing shape. */
@Serializable
internal data class FeedToolDetails(
    val feedId: String? = null,
    val title: String,
    val description: String,
    val groupId: String,
    val groupName: String?,
    val position: Int,
    val muted: Boolean,
    val settings: FeedEditableSettings? = null,
)

internal fun FeedRecord.plainDescription() = (customDescription ?: description).orEmpty().plainFeedText()

internal fun FeedRecord.toolDetails(
    feedId: String? = null,
    plainDescription: String = plainDescription(),
    includeSettings: Boolean = false,
): FeedToolDetails {
    val publisherTitle = title?.plainFeedText()?.toModelFeedText()
    val modelNickname = nickname?.plainFeedText()?.toModelFeedText()
    return FeedToolDetails(
        feedId = feedId,
        title = if (nickname.isNullOrBlank()) publisherTitle.orEmpty() else modelNickname.orEmpty(),
        description = plainDescription.toModelFeedText(FeedSearchLimits.DESCRIPTION_CHARS),
        groupId = groupId,
        groupName = groupName?.plainFeedText()?.toModelFeedText(),
        position = position,
        muted = muted,
        settings = if (includeSettings) {
            FeedEditableSettings(
                publisherTitle = publisherTitle,
                nickname = modelNickname,
                hasCustomDescription = customDescription != null,
                hasCustomIcon = customIcon != null,
                notificationsEnabled = notificationsEnabled,
                sortXmlArticlesOnUpdate = sortXmlArticlesOnUpdate,
            )
        } else {
            null
        },
    )
}
