package com.skyd.podaura.model.preference.behavior.media

object MediaSubListSortByPreference : BaseMediaListSortByPreference("mediaSubListSortBy") {
    override val default = DATE

    val values = listOf(DATE, NAME)
}
