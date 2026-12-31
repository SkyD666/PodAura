package com.skyd.podaura.model.preference.search

import com.skyd.podaura.model.preference.BooleanPreference

object UseRegexSearchPreference : BooleanPreference("useRegexSearch") {
    override val default = false
}
