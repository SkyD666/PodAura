package com.skyd.podaura.model.preference.appearance.feed

import com.skyd.podaura.model.preference.IntPreference
import org.jetbrains.compose.resources.getString
import podaura.shared.generated.resources.Res
import podaura.shared.generated.resources.feed_number_badge_all
import podaura.shared.generated.resources.feed_number_badge_unread
import podaura.shared.generated.resources.feed_number_badge_unread_all
import podaura.shared.generated.resources.unknown

object FeedNumberBadgePreference : IntPreference("feedNumberBadge") {
    override val default = ALL

    const val UNREAD = 1
    const val ALL = 1 shl 1
    const val UNREAD_ALL = UNREAD + ALL
    val values = arrayOf(UNREAD, ALL, UNREAD_ALL)

    suspend fun toDisplayName(value: Int): String = getString(
        when (value) {
            UNREAD -> Res.string.feed_number_badge_unread
            ALL -> Res.string.feed_number_badge_all
            UNREAD_ALL -> Res.string.feed_number_badge_unread_all
            else -> Res.string.unknown
        }
    )
}
