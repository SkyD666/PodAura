package com.skyd.podaura.model.preference.data.delete.autodelete

import com.skyd.podaura.model.preference.LongPreference
import org.jetbrains.compose.resources.getPluralString
import podaura.shared.generated.resources.Res
import podaura.shared.generated.resources.before_day
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds

object AutoDeleteArticleBeforePreference : LongPreference("autoDeleteArticleBefore") {
    override val default = 14.days.inWholeMilliseconds

    suspend fun toDisplayNameMilliseconds(
        milliseconds: Long,
    ): String = getPluralString(
        Res.plurals.before_day,
        milliseconds.milliseconds.inWholeDays.toInt(),
        milliseconds.milliseconds.inWholeDays.toInt(),
    )

    suspend fun toDisplayNameDays(days: Long): String = getPluralString(
        Res.plurals.before_day,
        days.toInt(),
        days.toInt(),
    )
}
