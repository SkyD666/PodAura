package com.skyd.podaura.model.preference.behavior.feed

import com.skyd.podaura.model.preference.BooleanPreference

object HideEmptyDefaultPreference : BooleanPreference("hideEmptyDefault") {
    override val default = true
}
