package com.skyd.podaura.model.preference.player

import com.skyd.podaura.model.preference.BooleanPreference

object HardwareDecodePreference : BooleanPreference("hardwareDecode") {
    override val default = true
}
