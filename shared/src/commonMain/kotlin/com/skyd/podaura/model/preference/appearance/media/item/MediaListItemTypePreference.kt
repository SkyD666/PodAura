package com.skyd.podaura.model.preference.appearance.media.item

object MediaListItemTypePreference : BaseMediaItemTypePreference("mediaListItemType") {
    override val default = LIST

    val values = listOf(LIST, COMPACT_GRID, COMFORTABLE_GRID, COVER_GRID)
}
