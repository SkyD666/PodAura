package com.skyd.podaura.model.preference.rss

import com.skyd.podaura.model.preference.BooleanPreference

object RssSyncBatteryNotLowConstraintPreference : BooleanPreference("rssSyncBatteryNotLowConstraint") {
    override val default = true
}
