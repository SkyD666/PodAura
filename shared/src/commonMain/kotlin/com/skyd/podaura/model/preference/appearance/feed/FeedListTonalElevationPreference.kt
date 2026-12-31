package com.skyd.podaura.model.preference.appearance.feed

import com.skyd.fundation.ext.format
import com.skyd.podaura.model.preference.FloatPreference

object FeedListTonalElevationPreference : FloatPreference("feedListTonalElevation") {
    override val default = 0f
}

object TonalElevationPreferenceUtil {
    fun toDisplay(value: Float): String {
        return value.format(2) + " dp"
    }
}
