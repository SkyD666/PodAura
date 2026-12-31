package com.skyd.podaura.model.preference.behavior.feed

import com.skyd.podaura.model.preference.BooleanPreference

object HideMutedFeedPreference : BooleanPreference("hideMutedFeed") {
    override val default = true
}
