package com.skyd.podaura.model.preference.appearance

import com.skyd.podaura.model.preference.StringPreference
import org.jetbrains.compose.resources.getString
import podaura.shared.generated.resources.Res
import podaura.shared.generated.resources.date_style_full
import podaura.shared.generated.resources.date_style_relative
import podaura.shared.generated.resources.unknown

object DateStylePreference : StringPreference("dateStyle") {
    override val default = RELATIVE

    const val RELATIVE = "Relative"
    private const val FULL = "Full"
    val values = arrayOf(RELATIVE, FULL)

    suspend fun toDisplayName(value: String): String = getString(
        when (value) {
            RELATIVE -> Res.string.date_style_relative
            FULL -> Res.string.date_style_full
            else -> Res.string.unknown
        }
    )
}
