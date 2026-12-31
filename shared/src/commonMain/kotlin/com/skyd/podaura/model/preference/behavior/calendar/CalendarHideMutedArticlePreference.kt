package com.skyd.podaura.model.preference.behavior.calendar

import com.skyd.podaura.model.preference.BooleanPreference

object CalendarHideMutedArticlePreference : BooleanPreference("calendarHideMutedFeed") {
    override val default = true
}
