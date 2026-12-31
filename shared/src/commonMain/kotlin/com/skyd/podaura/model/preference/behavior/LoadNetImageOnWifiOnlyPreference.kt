package com.skyd.podaura.model.preference.behavior

import com.skyd.podaura.model.preference.BooleanPreference

object LoadNetImageOnWifiOnlyPreference : BooleanPreference("loadNetImageOnWifiOnly") {
    override val default = false
}
