package com.skyd.podaura.model.preference.behavior.playlist

object PlaylistMediaSortByPreference : BasePlaylistSortByPreference("playlistMediaSortBy") {
    override val default = MANUAL

    val values = listOf(MANUAL, CREATE_TIME)
}
