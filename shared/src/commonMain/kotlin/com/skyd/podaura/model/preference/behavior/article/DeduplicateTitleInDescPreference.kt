package com.skyd.podaura.model.preference.behavior.article

import com.skyd.podaura.model.preference.BooleanPreference

object DeduplicateTitleInDescPreference : BooleanPreference("deduplicateTitleInDesc") {
    override val default = true
}
