package com.skyd.podaura.model.preference.appearance.media.item

import com.skyd.podaura.model.preference.FloatPreference

object MediaItemGridTypeCoverRatioPreference : FloatPreference("mediaItemGridTypeCoverRatio") {
    override val default = 1f

    val range = 0.5f..2.5f
}
