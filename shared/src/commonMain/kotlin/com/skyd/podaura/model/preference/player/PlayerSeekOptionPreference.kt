package com.skyd.podaura.model.preference.player

import com.skyd.podaura.ext.getOrDefault
import com.skyd.podaura.model.preference.StringPreference
import com.skyd.podaura.model.preference.dataStore
import org.jetbrains.compose.resources.getString
import podaura.shared.generated.resources.Res
import podaura.shared.generated.resources.player_seek_exact
import podaura.shared.generated.resources.player_seek_fast
import podaura.shared.generated.resources.unknown

object PlayerSeekOptionPreference : StringPreference("playerSeekOption") {
    override val default = FAST

    const val FAST = "Fast"
    const val EXACT = "Exact"

    val values = arrayOf(FAST, EXACT)

    fun isPrecise(
        value: String = dataStore.getOrDefault(this),
    ): Boolean = value == EXACT

    suspend fun toDisplayName(
        value: String = dataStore.getOrDefault(this),
    ): String = when (value) {
        FAST -> getString(Res.string.player_seek_fast)
        EXACT -> getString(Res.string.player_seek_exact)
        else -> getString(Res.string.unknown)
    }
}
