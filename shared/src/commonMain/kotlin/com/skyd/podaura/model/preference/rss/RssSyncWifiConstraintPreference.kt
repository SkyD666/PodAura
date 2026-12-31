package com.skyd.podaura.model.preference.rss

import com.skyd.podaura.model.preference.BooleanPreference

object RssSyncWifiConstraintPreference : BooleanPreference("rssSyncWifiConstraint") {
    override val default = false
}
