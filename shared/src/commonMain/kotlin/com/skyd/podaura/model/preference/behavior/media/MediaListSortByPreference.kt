package com.skyd.podaura.model.preference.behavior.media

object MediaListSortByPreference : BaseMediaListSortByPreference("mediaListSortBy") {
    override val default = DATE

    val values = listOf(DATE, NAME, FILE_COUNT)
}
