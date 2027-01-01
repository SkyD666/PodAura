package com.skyd.podaura.model.preference.appearance.feed

import com.skyd.podaura.model.preference.StringPreference
import org.jetbrains.compose.resources.getString
import podaura.shared.generated.resources.Res
import podaura.shared.generated.resources.list_item_type_grid
import podaura.shared.generated.resources.list_item_type_list
import podaura.shared.generated.resources.unknown

object FeedListItemTypePreference : StringPreference("feedListItemType") {
    const val LIST = "List"
    const val GRID = "Grid"

    override val default = LIST

    val values = arrayOf(LIST, GRID)

    suspend fun toDisplayName(value: String): String = getString(
        when (value) {
            LIST -> Res.string.list_item_type_list
            GRID -> Res.string.list_item_type_grid
            else -> Res.string.unknown
        }
    )
}
