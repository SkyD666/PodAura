package com.skyd.podaura.model.preference.appearance.media

import com.skyd.podaura.model.preference.BooleanPreference

object MediaShowThumbnailPreference : BooleanPreference("mediaShowThumbnail") {
    override val default = true
}
