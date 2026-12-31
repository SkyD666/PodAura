package com.skyd.podaura.model.preference.player

import com.skyd.podaura.model.preference.BooleanPreference

object PlayerAutoPipPreference : BooleanPreference("playerAutoPip") {
    override val default = false
}
