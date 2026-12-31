package com.skyd.podaura.model.preference.behavior.playlist

object PlaylistSortByPreference : BasePlaylistSortByPreference("playlistSortBy") {
    override val default = MANUAL

    val values = listOf(MANUAL, NAME, MEDIA_COUNT, CREATE_TIME)
}
