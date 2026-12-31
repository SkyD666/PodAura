package com.skyd.podaura.model.preference.behavior.article

import com.skyd.podaura.model.preference.StringPreference
import org.jetbrains.compose.resources.getString
import podaura.shared.generated.resources.Res
import podaura.shared.generated.resources.article_action_read
import podaura.shared.generated.resources.article_action_show_enclosures
import podaura.shared.generated.resources.unknown

object ArticleTapActionPreference : StringPreference("articleTapAction") {
    override val default = READ

    const val READ = "Read"
    const val SHOW_ENCLOSURES = "ShowEnclosures"

    val values = arrayOf(READ, SHOW_ENCLOSURES)

    suspend fun toDisplayName(value: String): String = getString(
        when (value) {
            READ -> Res.string.article_action_read
            SHOW_ENCLOSURES -> Res.string.article_action_show_enclosures
            else -> Res.string.unknown
        }
    )
}
