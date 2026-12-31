package com.skyd.podaura.model.preference.behavior.article

import com.skyd.podaura.model.preference.BooleanPreference

object AlwaysShowArticleFilterPreference : BooleanPreference("alwaysShowArticleFilter") {
    override val default = false
}
