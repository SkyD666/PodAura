package com.skyd.podaura.model.preference.player

import com.skyd.podaura.model.preference.BooleanPreference

object PauseOnScreenOffPreference : BooleanPreference("pauseOnScreenOff") {
    override val default = false
}
