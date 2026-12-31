package com.skyd.podaura.model.preference.player

import com.skyd.podaura.model.preference.IntPreference

object PlayerForwardSecondsPreference : IntPreference("playerForwardSeconds") {
    override val default = 10

    val range = 2f..300f
}
