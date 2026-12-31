package com.skyd.podaura.model.preference.rss

import com.skyd.podaura.model.preference.BooleanPreference

object RssSyncChargingConstraintPreference : BooleanPreference("rssSyncChargingConstraint") {
    override val default = false
}
