package com.skyd.podaura.model.preference.appearance

import com.skyd.compone.component.ComponeTextFieldStyle
import com.skyd.podaura.model.preference.StringPreference
import org.jetbrains.compose.resources.getString
import podaura.shared.generated.resources.Res
import podaura.shared.generated.resources.normal_text_field_style
import podaura.shared.generated.resources.outlined_text_field_style
import podaura.shared.generated.resources.unknown

object TextFieldStylePreference : StringPreference("textFieldStyle") {
    override val default = ComponeTextFieldStyle.Normal.value

    val values = ComponeTextFieldStyle.entries.map { it.value }
    suspend fun toDisplayName(value: String): String = getString(
        when (value) {
            ComponeTextFieldStyle.Normal.value -> Res.string.normal_text_field_style
            ComponeTextFieldStyle.Outlined.value -> Res.string.outlined_text_field_style
            else -> Res.string.unknown
        }
    )
}
