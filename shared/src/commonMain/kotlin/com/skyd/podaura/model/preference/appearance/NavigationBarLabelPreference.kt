package com.skyd.podaura.model.preference.appearance

import com.skyd.podaura.model.preference.StringPreference
import org.jetbrains.compose.resources.getString
import podaura.shared.generated.resources.Res
import podaura.shared.generated.resources.navigation_bar_label_none
import podaura.shared.generated.resources.navigation_bar_label_show
import podaura.shared.generated.resources.navigation_bar_label_show_on_active
import podaura.shared.generated.resources.unknown

object NavigationBarLabelPreference : StringPreference("navigationBarLabel") {
    override val default = SHOW

    const val SHOW = "Show"
    const val SHOW_ON_ACTIVE = "ShowOnActive"
    const val NONE = "None"
    val values = arrayOf(SHOW, SHOW_ON_ACTIVE, NONE)

    suspend fun toDisplayName(value: String): String = getString(
        when (value) {
            SHOW -> Res.string.navigation_bar_label_show
            SHOW_ON_ACTIVE -> Res.string.navigation_bar_label_show_on_active
            NONE -> Res.string.navigation_bar_label_none
            else -> Res.string.unknown
        }
    )
}
