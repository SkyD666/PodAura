package com.skyd.podaura.model.preference.player

import com.skyd.podaura.model.preference.BooleanPreference

object PlayerShowProgressIndicatorPreference : BooleanPreference("playerShowProgressIndicator") {
    override val default = false
}
